package com.example.phone

import com.example.phone.InterpretationRules.canDeferToInstinct
import com.example.phone.InterpretationRules.canGoExternal
import com.example.phone.InterpretationRules.clearlyExternal
import com.example.phone.InterpretationRules.correctable
import com.example.phone.InterpretationRules.heldByCondition
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * When the fallback provider (Groq) is asked in parallel with Decisions, before knowing it is needed.
 * [ALWAYS] was the original behaviour; [WHEN_DEGRADED] keeps it only after recent Decisions failures, or after
 * recent, repeated failures of Gemini extraction, where the fallback is likely. See docs/metrics/reliability-before-after.md for the replay that chose the default.
 */
enum class FallbackSpeculation { ALWAYS, WHEN_DEGRADED, NEVER }

/** Interpretation only. The caller owns session freshness, previews and Android side effects. */
class GeminiCoordinator(
  private val router: HybridPhoneRouter,
  private val extractor: StructuredCommandExtractor,
  private val verifier: IntentVerifier? = null,
  private val fallback: StructuredCommandExtractor? = null,
  private val breaker: DecisionsCircuitBreaker = DecisionsCircuitBreaker(),
  private val lookupLearnedPhrase: suspend (InterpretationRequest) -> PhoneCommand? = { null },
  /** Learned structures with a typed slot. Consulted after exact phrases, before any provider. */
  private val lookupLearnedPattern: suspend (InterpretationRequest) -> PhrasePatterns.Match? = { null },
  /** Brief operational context. Never added to provider input. */
  private val operationalContext: OperationalContext? = null,
  private val speculation: FallbackSpeculation = FallbackSpeculation.WHEN_DEGRADED,
  /** Observes Gemini extraction only to decide speculation; it never skips an extraction. */
  private val extractionHealth: DecisionsCircuitBreaker = DecisionsCircuitBreaker(),
  private val parseWithShortcuts: (suspend (String) -> PhoneRoute)? = null,
  private val resolveShortcutWithDecisions: (suspend (String) -> PhoneRoute?)? = null,
  /**
   * False while the request must not reach any remote service (a local transcription without Internet): Decisions,
   * extraction, Groq's chat and the shortcut resolver are skipped instead of left to fail. Local paths are unchanged.
   */
  private val online: () -> Boolean = { true },
  /**
   * Whether to start the extractions that run ahead of need (alongside Groq's confirmation, the fallback's alongside
   * Decisions), from local evidence of their use ([SpeculationPolicy]). Never changes what is checked or accepted:
   * without speculation the same extraction runs when it is needed, as it did before.
   */
  private val speculationGate: SpeculationGate = SpeculationGate.Always,
  private val onTerminal: (InterpretationResult, Long) -> Unit = { _, _ -> },
  /** Local rules ([LocalRules]): only the ACTIVE ones resolve a request here; SHADOW ones are compared elsewhere. */
  private val localRules: List<LocalRules.Rule>? = null,
  /** Delivery of ChatGPT and the Dot; by default on the router's own [DecisionsPolicy], one set of thresholds. */
  externalPolicy: ExternalRoutingPolicy? = null,
  /**
   * A destination the person authorized for this exact request ([DestinationPreferences]): consulted after learned
   * phrases and rules, before any provider. It never overrides a safety refusal, a local action or an explicit address.
   */
  private val lookupDestination: suspend (InterpretationRequest) -> Destination? = { null },
  /**
   * 1.85.0 (docs/APRENDIZAJE.md): a correction the person saved on purpose for this exact request, to the phone or to
   * an external destination. Consulted after safety, mixed requests and explicit addresses, before the phone's own
   * reading (precedence 4), so a deliberate correction never loses to the reading it corrects.
   */
  private val lookupCorrection: suspend (InterpretationRequest) -> LearnedCorrection? = { null },
  /** Monotonic milliseconds of the request's budget ([com.example.ai.AiDeadline]); tests pass the virtual clock. */
  private val budgetClock: () -> Long = { System.nanoTime() / 1_000_000 },
  /**
   * Gemini cannot classify now (no usable key, or paused) while the alternative interpretation can: a request the
   * phone did not resolve goes to it directly, in one call, instead of ending unclassified. False keeps Decisions as
   * the only classifier (tests, the lab, a classification the person set to the phone's rules).
   */
  private val directAlternative: () -> Boolean = { false },
  /**
   * Real candidates of a kind of entity ([SemanticEntityResolver]): installed apps today. Null: no semantic entity
   * resolution (tests, the Lab); the executor keeps asking the person or saying nothing matched, as before.
   */
  private val entityCandidates: (suspend (SemanticEntityResolver.Kind) -> List<SemanticEntityResolver.Candidate>)? = null,
  /** Specialized questions a request may add when it doubts ([RecoveryBudget]); by profile ([com.example.ai.AiProfile]). */
  private val recoveryLimit: suspend () -> Int = { com.example.ai.AiModelCenter.requestConfig().profile.semanticBudget },
  /** Whether Decisions reviews plans of several steps ([PlanReview]); only the Inteligente profile. */
  private val reviewsPlans: suspend () -> Boolean = { com.example.ai.AiModelCenter.requestConfig().profile.reviewsPlans },
) {
  private val externalPolicy: ExternalRoutingPolicy = externalPolicy ?: ExternalRoutingPolicy(router.policy)

  /** The stages: the phone's own reading, the provider calls, and the checks on what a provider proposed. */
  private val localStage = LocalInterpretationStage(router, operationalContext, parseWithShortcuts, { activeRules },
    lookupLearnedPhrase, lookupLearnedPattern, lookupDestination, ::reviewsRefusal)
  private val providers = InterpretationProviders(router, extractor, verifier, fallback, breaker)
  private val validator = ProposalValidator(router)
  private val refusalReview = SemanticRefusalReview(providers, breaker)
  private val recovery = SemanticRecoveryCoordinator(router, providers, breaker, operationalContext)
  private val planReview = PlanReview(providers, breaker)

  /**
   * Whether [refusal], a reading of the wording only, is reviewed by Decisions before it is final
   * ([SemanticRefusalReview]): Decisions on and the request may leave the phone. The panel asks the same before its own
   * early refusal, so both gates agree.
   */
  fun reviewsRefusal(refusal: RequestSafetyPolicy.Refusal): Boolean =
    refusal.reviewable && router.isEnabled() && online() && com.example.ai.AiModelCenter.remoteAllowedNow()

  /** Without [localRules], the registry with the rules the person activated in the Centro de salud ([ActivatedRules]). */
  private val activeRules: List<LocalRules.Rule>
    get() = (localRules ?: ActivatedRules.effective()).filter { it.state == LocalRules.State.ACTIVE }

  /** An extraction started ahead of need, measured: used when awaited, discarded when cancelled first. */
  private class Speculative(
    val deferred: Deferred<Result<InterpretationResult>>,
    private val track: SpeculationTrack,
    private val calls: com.example.ai.AiRequestCalls?,
  ) {
    @Volatile private var awaited = false

    suspend fun await(): InterpretationResult {
      awaited = true
      track.needed()
      val result = try {
        deferred.await()
      } catch (cancelled: CancellationException) {
        track.discarded()
        throw cancelled
      }
      val value = result.getOrNull()
      val failure = (value as? InterpretationResult.Failure)?.kind ?: (result.exceptionOrNull() as? DecisionException)?.kind
      if (failure != null || value == null) track.failed(quota = failure == GeminiFailureKind.QUOTA)
      else track.used()
      // Its answers were read by the request ([com.example.ai.AiRequestCalls]); a failed one stays as it was settled.
      calls?.used(track.opId)
      return result.getOrThrow()
    }

    fun cancel() {
      if (!awaited) if (deferred.isCompleted) track.unused() else track.discarded()
      // An answer that arrived and was never used cost its call for nothing ([com.example.ai.AiRequestCalls]): also
      // one that arrived but was still being read, or arrives after this; a call still waiting ends up cancelled.
      if (!awaited) calls?.wasted(track.opId)
      deferred.cancel()
    }
  }

  private fun CoroutineScope.speculate(op: SpeculativeOp,
    block: suspend () -> Result<InterpretationResult>): Speculative {
    val track = SpeculationTrack(op, speculationGate)
    val operation = async(track) {
      try {
        block()
      } finally { track.finished() }
    }
    return Speculative(operation, track, coroutineContext[com.example.ai.AiRequestCalls])
  }

  /**
   * Every interpretation, whatever produced it, passes the final [SemanticCommandGuard] here, once, before the
   * caller can preview or execute it. Confirmed plans run exactly the commands that passed this check.
   */
  suspend fun interpret(
    asked: InterpretationRequest,
    local: PhoneRoute,
    stage: (String) -> Unit = {},
  ): InterpretationResult = GeminiDiagnostics.correlate {
    // Voice latency (Centro de salud): what is not spent waiting for a provider is local work.
    val timings = currentCoroutineContext()[InterpretationTimings]
    val began = System.nanoTime()
    val providersBefore = timings?.providerMillis() ?: 0L
    try {
      val fallbackTiming = FallbackTiming()
      // Every stage of this request plans with the configuration in force now (com.example.ai.AiRequestConfig).
      val config = currentCoroutineContext()[com.example.ai.AiRequestConfig] ?: com.example.ai.AiModelCenter.snapshot()
      // An exact association the person taught (docs/APRENDIZAJE.md, «Precedencia») is the person's own reading of
      // these words: it answers before the safety heuristics, the local grammar and every model, and the semantic
      // guard does not second-guess it. The executor still applies its permissions and confirmations.
      val taught = corrected(asked, local)
      // «Si podés, prendé la linterna» is the order without its courtesy (CourtesyFormulas), for every reading below.
      val request = if (taught != null || asked.draft != null) asked
        else CourtesyFormulas.strip(asked.text)?.let { asked.copy(text = it) } ?: asked
      val budget = currentCoroutineContext()[RecoveryBudget] ?: RecoveryBudget(recoveryLimit())
      // One end-to-end deadline for everything below: the reading, the entities and the plan's review. A later step gets
      // what the earlier ones left; when nothing is left, the reading they produced stands.
      val deadline = currentCoroutineContext()[com.example.ai.AiDeadline] ?: com.example.ai.AiBudgets.command(budgetClock)
      val result = withContext(deadline) {
        taught ?: heldByCondition(request, SemanticCommandGuard.review(request,
          withContext(fallbackTiming + config + budget) { interpretUnchecked(request, local, stage) }))
          .let { reading -> withinDeadline(deadline) { resolveEntities(request, reading) } ?: reading }
          .let { reviewed ->
            if (reviewed !is InterpretationResult.Plan) reviewed
            // The deterministic checks need no time: they hold also when nothing is left for the model's review.
            else withinDeadline(deadline) { withContext(budget) { reviewPlan(request, reviewed) } }
              ?: planReview.review(request, reviewed, semantic = false)
          }
      }
      currentCoroutineContext().ensureActive()
      fallbackTiming.millis?.let { GeminiDiagnostics.observe("ai.fallback", GeminiDiagnostics.resultCode(result), it) }
      onTerminal(result, (System.nanoTime() - began) / 1_000_000L)
      result
    } finally {
      timings?.let {
        it.add(InterpretationStage.LOCAL, (System.nanoTime() - began) / 1_000_000L - (it.providerMillis() - providersBefore))
      }
    }
  }


  /** [step] with what is left of [deadline]; null when too little is left to start it, or it ran out before it finished. */
  private suspend fun <T> withinDeadline(deadline: com.example.ai.AiDeadline, step: suspend () -> T): T? {
    val left = deadline.remaining()
    return if (left < com.example.ai.AiBudgets.MIN_ATTEMPT_MILLIS) null else withTimeoutOrNull(left) { step() }
  }

  private suspend fun interpretUnchecked(
    request: InterpretationRequest,
    local: PhoneRoute,
    stage: (String) -> Unit,
  ): InterpretationResult {
    val reading = localStage.read(request, local)
    reading.result?.let { return it }
    reading.provisionalRefusal?.let { refusal -> return reviewRefusal(request, refusal) }
    val steps = reading.steps
    val directSequence = reading.directSequence
    val isSingleNewTurn = reading.isSingleNewTurn
    val canDeferToInstinct = canDeferToInstinct(request, local)
    // Without Internet only what the phone resolves by itself remains; a query still goes on, so the caller can say
    // that it needs Internet instead of sending it.
    if (!online()) return when (local) {
      is PhoneRoute.Local -> if (isSingleNewTurn) InterpretationResult.Direct(local.command)
        else InterpretationResult.Rejected(OFFLINE_MESSAGE, RejectionReason.UNAVAILABLE)
      PhoneRoute.Instinct -> if (request.draft != null) InterpretationResult.Incomplete(request.draft, OFFLINE_MESSAGE)
        else InterpretationResult.External.undecided(ExternalReason.OFFLINE)
      is PhoneRoute.Clarify -> InterpretationResult.Clarification(local.prompt, local.context)
      is PhoneRoute.Unsupported -> InterpretationResult.Rejected(if (local.recoverable) OFFLINE_MESSAGE else local.message,
        if (local.recoverable) RejectionReason.UNAVAILABLE else local.reason)
      PhoneRoute.Cancel -> InterpretationResult.Rejected("Pedido cancelado.", RejectionReason.CANCELLED)
    }
    if (isSingleNewTurn && local == PhoneRoute.Instinct && resolveShortcutWithDecisions != null && ShortcutResolver.explicitTarget(request.text) != null) {
      val deadline = currentCoroutineContext()[com.example.ai.AiDeadline] ?: com.example.ai.AiBudgets.command(budgetClock)
      return when (val route = withinDeadline(deadline) { timedStage(InterpretationStage.DECISIONS) { resolveShortcutWithDecisions.invoke(request.text) } }) {
        is PhoneRoute.Local -> InterpretationResult.Direct(route.command)
        is PhoneRoute.Clarify -> InterpretationResult.Clarification(route.prompt, route.context)
        is PhoneRoute.Unsupported -> InterpretationResult.Rejected(route.message, route.reason)
        else -> InterpretationResult.Clarification("Indicá el nombre del acceso directo y su aplicación, o revisá Configuración → Accesos directos.",
          ShortcutResolver.CONTEXT)
      }
    }
    // Precedence 3 without Gemini: the alternative interpretation answers directly, never after a foreseeable failure.
    val alternativeOnly = !router.isEnabled() && fallback != null && local != PhoneRoute.Cancel &&
      (local == PhoneRoute.Instinct || local is PhoneRoute.Unsupported && local.recoverable ||
        request.draft != null && local !is PhoneRoute.Local) &&
      com.example.ai.AiModelCenter.requestPlan(com.example.ai.AiFunction.ALTERNATIVE).steps.isNotEmpty() && directAlternative()
    if (!alternativeOnly && !router.needsDecision(request.text, local)) return when (local) {
      is PhoneRoute.Local -> if (isSingleNewTurn) InterpretationResult.Direct(local.command)
        else InterpretationResult.Rejected("No pude interpretar todos los pasos del pedido")
      PhoneRoute.Instinct -> when {
        request.draft != null -> InterpretationResult.Incomplete(request.draft)
        request.indirectPhoneRequest -> InterpretationResult.Rejected("Indicá la acción concreta del teléfono. En IA podés activar Gemini para interpretar pedidos menos directos.", RejectionReason.NOT_UNDERSTOOD)
        steps.size > 1 -> InterpretationResult.Rejected("No pude interpretar todos los pasos del pedido")
        // Nothing classifies it (automatic routing or Decisions off): the person chooses the destination.
        else -> InterpretationResult.External.undecided(ExternalReason.UNCLASSIFIED)
      }
      is PhoneRoute.Clarify -> InterpretationResult.Clarification(local.prompt, local.context)
      is PhoneRoute.Unsupported -> InterpretationResult.Rejected(local.message, local.reason)
      PhoneRoute.Cancel -> InterpretationResult.Rejected("Pedido cancelado.", RejectionReason.CANCELLED)
    }
    if (isSingleNewTurn && local is PhoneRoute.Unsupported && !local.recoverable)
      return InterpretationResult.Rejected(local.message, local.reason)
    if (request.modelInput().length > 16000) return validator.unavailableRoute(request, local,
      GeminiFailureKind.INVALID_REQUEST, "El pedido o su contexto es demasiado largo. Se conserva para editarlo.")
    try {
      // Each stage gets what is left of the global deadline, never a fixed limit that outlives it: the deadline travels
      // in the context (com.example.ai.AiDeadline), so every provider call and every fallback sees what is left.
      val deadline = currentCoroutineContext()[com.example.ai.AiDeadline] ?: com.example.ai.AiBudgets.command(budgetClock)
      return withContext(deadline) { withTimeoutOrNull(deadline.remaining()) {
        if (alternativeOnly) return@withTimeoutOrNull interpretWithFallback(request, local, steps, stage, InterpretationResult.Failure(
          GeminiFailureKind.UNAVAILABLE, "Gemini no está disponible para interpretar. El pedido se conserva.", HealthCode.DISABLED.name),
          direct = true)
        if (request.draft != null || directSequence || isSingleNewTurn && (
            local is PhoneRoute.Unsupported && local.recoverable ||
              local is PhoneRoute.Clarify && request.sourceContext != null
          )) {
          return@withTimeoutOrNull resolveStructured(request, local, steps, stage)
        }
        val attempt = breaker.acquire()
        val sharedGroq = fallback != null && (fallback === verifier ||
          fallback is GroqIntentVerifier && verifier is GroqIntentVerifier)
        val wouldSpeculate = attempt != null && fallback != null && !sharedGroq && when (speculation) {
          FallbackSpeculation.ALWAYS -> true
          FallbackSpeculation.WHEN_DEGRADED -> attempt.probe || breaker.degraded() || extractionHealth.openRecently()
          FallbackSpeculation.NEVER -> false
        }
        // 1.84.0: a request the phone already reads as external (a question, an indirect question, a watch over an
        // event) needs no phone parameters: the fallback's extraction runs only if Decisions fails, never ahead.
        val external = clearlyExternal(request, local, isSingleNewTurn)
        if (wouldSpeculate && external) LocalCounters.add(LocalCounters.Key.ROUTE_SPECULATION_SKIPPED)
        val speculate = wouldSpeculate && !external && speculationGate.allow(SpeculativeOp.FALLBACK_EXTRACTION)
        // The shared Groq endpoint serves one purpose per turn until Decisions has answered.
        val speculative: Speculative? = if (speculate) speculate(SpeculativeOp.FALLBACK_EXTRACTION) {
          try {
            Result.success(providers.extract(request, checkNotNull(fallback), fallback = true, timeout = 6_000))
          } catch (error: CancellationException) {
            throw error
          } catch (error: Exception) {
            Result.failure(error)
          }
        } else null
        var prefetched: Speculative? = null
        try {
          var decision = try {
            if (attempt == null) throw DecisionException("Decisions está temporalmente suspendido.",
              GeminiFailureKind.UNAVAILABLE, HealthCode.CIRCUIT_OPEN)
            providers.classify(request, attempt)
          } catch (error: DecisionException) {
            if (error.kind == GeminiFailureKind.INVALID_REQUEST && error.operationalCode != HealthCode.HTTP_REQUEST_REJECTED) throw error
            return@withTimeoutOrNull interpretWithFallback(request, local, steps, stage, error.asFailure(), speculative)
          }
          // ChatGPT, the Dot, ambiguity and unsupported come from the same classification: never a second call.
          if (decision.choice in ExternalChoices.ids)
            return@withTimeoutOrNull external(decision, request, local, steps, stage, speculative)
          val simpleTurn = isSingleNewTurn && request.sourceContext == null &&
            !RequestSafetyPolicy.fixedActionHasExtraParameters(request.text)
          var verifiedByGroq = false
          var action = router.policy.action(decision, simpleTurn, request.text)
          // The doubt is which phone action, not whether: read it again with a specialized question, once.
          if (action == DecisionAction.RETAIN && !canDeferToInstinct)
            recovery.reconsider(request, decision, local)?.let { reconsidered ->
              decision = reconsidered
              action = router.policy.action(reconsidered, simpleTurn, request.text)
            }
          when (action) {
            DecisionAction.RETAIN -> {
              if (router.policy.hasAffirmativeSafety(decision) && fallback != null && !canDeferToInstinct) {
                return@withTimeoutOrNull interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative)
              }
              if (canDeferToInstinct)
                return@withTimeoutOrNull InterpretationResult.External.undecided(ExternalReason.LOW_CONFIDENCE)
              return@withTimeoutOrNull InterpretationResult.Rejected(invalidDecision().message)
            }
            DecisionAction.VERIFY -> {
              // Start the extraction the choice already needs while Groq verifies it. A technical failure can
              // use the same proposal for recovery. A semantic denial always discards it.
              if (verifier != null && extractsAfterVerification(request, local, steps, decision.choice) &&
                ParameterRecovery.recover(request, decision.choice) == null &&
                !extractionHealth.openRecently() && speculationGate.allow(SpeculativeOp.PARALLEL_EXTRACTION)) {
                GeminiDiagnostics.extraction()
                prefetched = speculate(SpeculativeOp.PARALLEL_EXTRACTION) { providers.primaryExtraction(request, decision.choice) }
              }
              when (val verification = providers.verify(request, decision.choice)) {
                VerificationResult.Denied -> {
                  if (prefetched != null) LocalCounters.add(LocalCounters.Key.EXTRACTION_DISCARDED_UNVERIFIED)
                  return@withTimeoutOrNull InterpretationResult.Rejected(
                    "Groq no confirmó que el pedido coincida con la acción propuesta. Revisá la acción y sus datos.")
                }
                is VerificationResult.Failed -> {
                  if (verifier == null) return@withTimeoutOrNull validator.unavailableRoute(request, local, verification.failure)
                  // Recover only with an independent structured proposal. Fixed actions still require a valid
                  // proposal matching the original category and pass the same final guard and preview.
                  return@withTimeoutOrNull resolveStructured(request, local, steps, stage, decision.choice,
                    speculative = speculative, prefetched = prefetched, verificationFailure = verification.failure,
                    allowFallback = !sharedGroq)
                }
                VerificationResult.Confirmed -> Unit
              }
              verifiedByGroq = true
            }
            DecisionAction.ACCEPT -> Unit
          }
          currentCoroutineContext().ensureActive()
          if (request.draft == null && steps.size > 1 && decision.choice != "workflow")
            return@withTimeoutOrNull InterpretationResult.Rejected("No pude interpretar todos los pasos del pedido")
          if (request.draft == null && router.hasIntent(decision.choice)) {
            when (val registered = router.resolve(decision.choice, request.text)) {
              is PhoneRoute.Local -> return@withTimeoutOrNull if (verifiedByGroq)
                InterpretationResult.Plan(listOf(registered.command)) else InterpretationResult.Direct(registered.command)
              is PhoneRoute.Unsupported -> return@withTimeoutOrNull InterpretationResult.Rejected(registered.message, registered.reason)
              is PhoneRoute.Clarify -> {
                val type = CapabilityCatalog.extractionType(decision.choice)
                if (type !in CapabilityCatalog.specs || local is PhoneRoute.Clarify && request.sourceContext == null)
                  return@withTimeoutOrNull InterpretationResult.Clarification(registered.prompt, registered.context)
              }
              else -> Unit
            }
          }
          when {
            decision.choice in CapabilityCatalog.fixed && request.draft == null -> {
              if (RequestSafetyPolicy.fixedActionHasExtraParameters(request.text) || RequestSafetyPolicy.isQuestion(request.text)) InterpretationResult.Rejected("La acción simple no representa todos los datos del pedido. No se ejecutó ni se envió.")
              else {
                val command = CapabilityCatalog.fixed.getValue(decision.choice)
                if (verifiedByGroq) InterpretationResult.Plan(listOf(command)) else InterpretationResult.Direct(command)
              }
            }
            decision.choice in CapabilityCatalog.parameterChoices || decision.choice in setOf("app_open", "spotify") -> {
              resolveStructured(request, local, steps, stage, decision.choice, speculative, prefetched)
            }
            else -> if (canDeferToInstinct && !verifiedByGroq) InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS)
              else InterpretationResult.Rejected("Ese pedido no está disponible o tiene restricciones no admitidas. No se ejecutó ni se envió.", RejectionReason.UNAVAILABLE)
          }
        } finally {
          speculative?.cancel()
          prefetched?.cancel()
        }
      }
      ?: validator.unavailableRoute(request, local, InterpretationResult.Failure(
        GeminiFailureKind.TIMEOUT, "Se agotó el presupuesto de interpretación. El pedido se conserva.", HealthCode.BUDGET_EXHAUSTED.name)) }
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      return validator.unavailableRoute(request, local, GeminiFailureKind.TIMEOUT, "La interpretación tardó demasiado. Reintentá el pedido.")
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      return validator.unavailableRoute(request, local, error.asFailure())
    } catch (_: Exception) {
      return validator.unavailableRoute(request, local, GeminiFailureKind.INVALID_RESPONSE,
        "La respuesta del intérprete fue inválida. Revisá el pedido y reintentá.")
    }
  }

  /**
   * An app the interpretation named but the phone cannot match exactly («abrí el guasap»): Decisions chooses among the
   * installed apps closest to the name ([SemanticEntityResolver]). An exact local match only fixes the package; a model's
   * near-certain choice becomes a plan the person confirms; anything else is left to the executor, which asks the
   * person or says nothing matched, as before. Never for a taught association, a draft or offline.
   */
  private suspend fun resolveEntities(request: InterpretationRequest, result: InterpretationResult): InterpretationResult {
    val provider = entityCandidates ?: return result
    val command = when (result) {
      is InterpretationResult.Direct -> result.command.takeUnless { result.learned }
      is InterpretationResult.Plan -> result.commands.singleOrNull()
      else -> null
    } as? PhoneCommand.OpenApp ?: return result
    if (command.packageName != null || request.draft != null || !router.isEnabled() || !online() ||
      !com.example.ai.AiModelCenter.remoteAllowedNow()) return result
    val apps = try { provider(SemanticEntityResolver.Kind.APP) } catch (error: CancellationException) { throw error }
      catch (_: Exception) { return result }
    val name = PhoneCommandParser.normalize(command.name)
    // The executor's own rule (PhoneActionExecutor.matchingApps): a label equal to the name, or one that contains it,
    // opens without help; several that contain it are its own choice for the person.
    val labels = apps.map { PhoneCommandParser.normalize(it.label) }
    if (labels.any { it == name } || labels.any { it.contains(name) }) return result
    val attempt = breaker.acquire() ?: return result
    val resolution = try {
      SemanticEntityResolver.resolve(SemanticEntityResolver.Kind.APP, command.name, apps, threshold = .95,
        ask = { set, input -> providers.ask(set, input, attempt) })
    } catch (error: CancellationException) {
      throw error
    } catch (_: Exception) {
      return result
    } finally {
      // Also when the request's deadline ends it: a recovery probe never stays held.
      breaker.abandon(attempt)
    }
    val selected = resolution as? SemanticEntityResolver.Resolution.Selected ?: return result
    val resolved = command.copy(name = selected.candidate.label, packageName = selected.candidate.id)
    if (selected.semantic) LocalCounters.add(LocalCounters.Key.HYBRID_ENTITY_RESOLVED)
    return when (result) {
      is InterpretationResult.Direct -> if (selected.semantic) InterpretationResult.Plan(listOf(resolved)) else result.copy(command = resolved)
      is InterpretationResult.Plan -> result.copy(commands = listOf(resolved))
      else -> result
    }
  }

  /** [PlanReview]: the deterministic checks always; Decisions' review only when the profile asks and it can be reached. */
  private suspend fun reviewPlan(request: InterpretationRequest, plan: InterpretationResult.Plan): InterpretationResult =
    planReview.review(request, plan, semantic = reviewsPlans() && router.isEnabled() && online() &&
      com.example.ai.AiModelCenter.remoteAllowedNow())

  /** [SemanticRefusalReview] inside the request's own deadline: when it runs out, the refusal stands. */
  private suspend fun reviewRefusal(request: InterpretationRequest, refusal: RequestSafetyPolicy.Refusal): InterpretationResult {
    val deadline = currentCoroutineContext()[com.example.ai.AiDeadline] ?: com.example.ai.AiBudgets.command(budgetClock)
    return try {
      withContext(deadline) { withTimeoutOrNull(deadline.remaining()) { refusalReview.review(request, refusal) } } ?: refusal.asResult()
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      refusal.asResult()
    }
  }

  private fun invalidDecision() = InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE,
    "Gemini no pudo validar la intención o sus condiciones. Revisá el pedido e indicá la acción y sus datos.")


  companion object {
    /** A request the phone cannot resolve by itself, while a local transcription has no Internet. */
    const val OFFLINE_MESSAGE = "Para eso hace falta Internet. El audio se conserva para reintentar."
    const val MIXED_MESSAGE = "El pedido mezcla una acción del teléfono con una consulta o una tarea. No se ejecutó ni se " +
      "envió nada: pedilo en dos partes."
    const val PENDING_PHONE_MESSAGE = "Hay un pedido del teléfono pendiente. Completalo o cancelalo; no se envió a otro destino."
  }


  /**
   * An exact association the person saved (docs/APRENDIZAJE.md, «Precedencia»): the exact words they taught, whatever
   * their form (one word, a question, a condition, a negation, several steps, an address). It is the person's own
   * configuration, so it comes before safety heuristics, mixed requests, explicit addresses, the local grammar and
   * every model. Never for a draft that waits (an operational confirmation), shared text, or a cancellation; what runs
   * keeps its usual permissions and confirmations, and an external destination its usual delivery checks
   * ([ExternalDelivery]). Local: no provider is called.
   */
  private suspend fun corrected(request: InterpretationRequest, local: PhoneRoute): InterpretationResult? {
    if (!correctable(request, local)) return null
    val resolved = request.resolvedCorrection?.takeIf { it.text == request.text }
    val correction = (if (resolved != null) resolved.correction else lookupCorrection(request)) ?: return null
    currentCoroutineContext().ensureActive()
    LocalCounters.add(LocalCounters.Key.LEARNING_APPLIED)
    // Without the correction a request the grammar did not read would have needed a provider.
    if (local !is PhoneRoute.Local && router.isEnabled() && online()) LocalCounters.add(LocalCounters.Key.LEARNING_AI_AVOIDED)
    return when (correction) {
      is LearnedCorrection.Internal -> InterpretationResult.Direct(correction.command, learned = true)
      is LearnedCorrection.External -> InterpretationResult.External.recognized(correction.destination, DestinationBasis.LEARNED)
    }
  }


  /**
   * 1.86.0: whether an exact association would answer [request] ([corrected]'s same rules; no counters, no provider).
   * The panel's own capabilities that answer before this coordinator (catalogue, notes, reminders, briefings, weather,
   * searches) step aside for it, so a correction never loses to the reading it corrects.
   */
  suspend fun hasCorrection(request: InterpretationRequest): Boolean = correctionFor(request).correction != null

  /** [hasCorrection]'s lookup, kept so the interpretation of the same turn applies it without a second one. */
  suspend fun correctionFor(request: InterpretationRequest): ResolvedCorrection =
    ResolvedCorrection(request.text, if (correctable(request, PhoneRoute.Instinct)) lookupCorrection(request) else null)

  /** A Decisions answer outside the local catalogue ([ExternalChoices]). */
  private suspend fun external(
    decision: SemanticDecision, request: InterpretationRequest, local: PhoneRoute, steps: List<String>,
    stage: (String) -> Unit, speculative: Speculative?,
  ): InterpretationResult {
    currentCoroutineContext().ensureActive()
    // A search the local grammar can still run («buscá en YouTube…»), as before for queries and unsupported requests.
    if (request.draft == null && decision.choice != ExternalChoices.AMBIGUOUS)
      router.recoverSearch(request.text)?.let { return InterpretationResult.Direct(it.command) }
    val open = canGoExternal(request, local, steps)
    val confidence = minOf(decision.probability, decision.confidence)
    return when (decision.choice) {
      ExternalChoices.UNSUPPORTED -> when {
        !open && fallback != null && router.policy.hasAffirmativeSafety(decision) ->
          interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative)
        // A plain question nobody can execute is still a question: it is kept for the person to send, never lost.
        canDeferToInstinct(request, local) ->
          InterpretationResult.External(null, DeliveryMode.CHOOSE, DestinationBasis.DECISIONS, confidence, ExternalReason.AMBIGUOUS)
        else -> InterpretationResult.Rejected(
          "Eso no es algo que Insto pueda hacer así. No se ejecutó ni se envió.", RejectionReason.UNAVAILABLE)
      }
      ExternalChoices.AMBIGUOUS -> when {
        request.draft != null -> InterpretationResult.Incomplete(request.draft)
        open -> InterpretationResult.External(null, DeliveryMode.CHOOSE, DestinationBasis.DECISIONS, confidence, ExternalReason.AMBIGUOUS)
        steps.size > 1 -> InterpretationResult.Rejected(MIXED_MESSAGE, RejectionReason.MIXED)
        else -> InterpretationResult.Rejected("No pude saber qué querés hacer. Revisá el pedido.")
      }
      else -> {
        if (!open) return if (request.draft != null || local != PhoneRoute.Instinct ||
          RequestSafetyPolicy.isIndirectPhoneRequest(request.text))
          InterpretationResult.Rejected(PENDING_PHONE_MESSAGE, RejectionReason.BLOCKING_CONDITION)
        else InterpretationResult.Rejected(MIXED_MESSAGE, RejectionReason.MIXED)
        val verdict = externalPolicy.decide(decision)
        val destination = ExternalChoices.destination(decision.choice)
        if (destination == null) InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS)
        else InterpretationResult.External(destination, verdict.mode, DestinationBasis.DECISIONS, confidence, verdict.reason)
      }
    }
  }


  private suspend fun resolveStructured(
    request: InterpretationRequest, local: PhoneRoute, steps: List<String>,
    stage: (String) -> Unit, choice: String? = null,
    speculative: Speculative? = null,
    /** The same extraction, already started alongside Groq's confirmation: only what is still left is waited. */
    prefetched: Speculative? = null,
    verificationFailure: InterpretationResult.Failure? = null,
    allowFallback: Boolean = true,
  ): InterpretationResult {
    // Parameters the local parser reads by itself save the generative call (ParameterRecovery).
    val recovered = choice?.let { ParameterRecovery.recover(request, it) }
    if (recovered != null) prefetched?.cancel()
    val proposal = if (recovered != null) InterpretationResult.Plan(listOf(recovered)) else try {
      timedStage(InterpretationStage.EXTRACTION) {
        prefetched?.await() ?: run {
          GeminiDiagnostics.extraction()
          providers.extract(request, extractor, fallback = false, timeout = providers.primaryExtractionMillis(), choice = choice)
        }
      }
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      error.asFailure()
    } catch (_: Exception) {
      InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE, "Gemini devolvió datos inválidos.")
    }
    // A budget spent by earlier stages says nothing about Gemini's health.
    if (recovered == null) (proposal as? InterpretationResult.Failure).let { failed ->
      if (failed?.healthCode() != HealthCode.BUDGET_EXHAUSTED) extractionHealth.record(failed?.kind)
    }
    val result = validator.validateProposal(request, local, steps, proposal, choice)
    if (result is InterpretationResult.Failure) {
      if (allowFallback && fallback != null &&
        (result.kind != GeminiFailureKind.INVALID_REQUEST || result.healthCode() == HealthCode.HTTP_REQUEST_REJECTED))
        return interpretWithFallback(request, local, steps, stage, result, speculative, choice)
      return validator.unavailableRoute(request, local,
        if (result.healthCode() == HealthCode.SAFETY_BLOCK) result else verificationFailure ?: result)
    }
    if (result is InterpretationResult.Rejected && proposal !is InterpretationResult.Rejected && verificationFailure == null && fallback != null)
      return interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative, choice)
    return result
  }


  /**
   * Whether a verified [choice] reaches [resolveStructured], read from the same local checks that follow the
   * verification. Only decides whether to start the extraction early: a wrong «yes» is cancelled, a wrong «no»
   * extracts afterwards, as before.
   */
  private fun extractsAfterVerification(
    request: InterpretationRequest, local: PhoneRoute, steps: List<String>, choice: String,
  ): Boolean {
    if (choice !in CapabilityCatalog.parameterChoices && choice !in setOf("app_open", "spotify")) return false
    if (request.draft == null && steps.size > 1 && choice != "workflow") return false
    if (request.draft == null && router.hasIntent(choice)) return when (router.resolve(choice, request.text)) {
      is PhoneRoute.Local, is PhoneRoute.Unsupported -> false
      is PhoneRoute.Clarify -> CapabilityCatalog.extractionType(choice) in CapabilityCatalog.specs &&
        !(local is PhoneRoute.Clarify && request.sourceContext == null)
      else -> true
    }
    return true
  }

  private suspend fun interpretWithFallback(
    request: InterpretationRequest, local: PhoneRoute, steps: List<String>,
    stage: (String) -> Unit, failure: InterpretationResult.Failure,
    speculative: Speculative? = null, choice: String? = null,
    /** Gemini was not asked at all ([directAlternative]): the alternative is the first provider, not a recovery. */
    direct: Boolean = false,
  ): InterpretationResult {
    val provider = fallback ?: return validator.unavailableRoute(request, local, failure)
    // The shared recovery policy (com.example.ai.AiRecoveryPolicy): Groq answers what Gemini could not, except a
    // cancellation, a semantic refusal, an invalid request or a budget already spent, which a second call never fixes.
    // A provider's safety refusal is final even when Groq's extraction already ran ahead (ProviderSafety): its answer
    // is discarded, never used to get around the refusal.
    val failed = com.example.ai.AiFailure.of(failure.kind, failure.healthCode())
    if (failed == com.example.ai.AiFailure.SAFETY_BLOCK || speculative == null && !com.example.ai.AiRecoveryPolicy.allowsNext(
        failed, com.example.ai.AiProvider.GEMINI, com.example.ai.AiProvider.GROQ))
      return validator.unavailableRoute(request, local, failure)
    // «Interpretación alternativa» off in this profile (docs/MODELOS-IA.md): the first failure stands, nothing is sent.
    if (com.example.ai.AiModelCenter.requestPlan(com.example.ai.AiFunction.ALTERNATIVE).steps.isEmpty())
      return validator.unavailableRoute(request, local, failure)
    stage(if (direct) "Interpretando con Groq" else "Gemini no completó la interpretación. Probando con Groq")
    if (direct) LocalCounters.add(LocalCounters.Key.ROUTE_ALTERNATIVE_DIRECT) else GeminiDiagnostics.fallback()
    val started = System.nanoTime()
    val result = try {
      timedStage(InterpretationStage.FALLBACK) {
        // A choice Decisions already made narrows the alternative's schema (GroqIntentVerifier.extractionPrompt).
        speculative?.await() ?: withContext(choice?.let(::ExpectedChoice) ?: kotlin.coroutines.EmptyCoroutineContext) {
          providers.extract(request, provider, fallback = true, timeout = 6_000)
        }
      }
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      error.asFailure()
    } catch (_: Exception) {
      InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE, "Groq devolvió datos inválidos.")
    }
    val validated = when {
      result is InterpretationResult.Failure -> validator.unavailableRoute(request, local, result)
      else -> validator.validateProposal(request, local, steps, result, choice)
    }
    currentCoroutineContext()[FallbackTiming]?.millis = (System.nanoTime() - started) / 1_000_000
    return validated
  }



}

private class FallbackTiming : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<FallbackTiming>
  var millis: Long? = null
}

