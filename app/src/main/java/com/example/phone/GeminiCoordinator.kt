package com.example.phone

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
) {
  private val externalPolicy: ExternalRoutingPolicy = externalPolicy ?: ExternalRoutingPolicy(router.policy)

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
    request: InterpretationRequest,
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
      val taught = corrected(request, local)
      val result = taught ?: heldByCondition(request, SemanticCommandGuard.review(request,
        withContext(fallbackTiming + config) { interpretUnchecked(request, local, stage) }))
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

  /**
   * Execution conditions (docs/ENRUTAMIENTO-SEMANTICO.md, «Intención y lenguaje»): a condition never decided the
   * destination, so a question or a task with one reached its reading. A phone action that reading proposes for a
   * request that makes it depend on something that has not happened («si fuera de noche, prendería la linterna») is
   * held here, whichever reading proposed it, and never runs now. A draft's answer is the draft's own business.
   */
  private fun heldByCondition(request: InterpretationRequest, result: InterpretationResult): InterpretationResult {
    if (request.draft != null || result !is InterpretationResult.Direct && result !is InterpretationResult.Plan) return result
    return RequestSafetyPolicy.executionCondition(request.text)?.asResult() ?: result
  }

  private suspend fun interpretUnchecked(
    request: InterpretationRequest,
    local: PhoneRoute,
    stage: (String) -> Unit,
  ): InterpretationResult {
    RequestSafetyPolicy.refusal(request.text)?.let { return it.asResult() }
    mixedRequest(request)?.let { return it }
    val canDeferToInstinct = canDeferToInstinct(request, local)
    val indirectPhoneRequest = RequestSafetyPolicy.isIndirectPhoneRequest(request.text)
    val steps = ConversationSession.splitSteps(request.text)
      .let { if (operationalContext != null) OperationalContext.withoutDiscourseLead(it) else it }
    val explicitQuestion = '?' in request.text || '¿' in request.text || RequestSafetyPolicy.isGeneralRequest(request.text)
    if (request.draft == null && steps.size > 1 && !explicitQuestion) {
      steps.firstNotNullOfOrNull(RequestSafetyPolicy::refusal)?.let { return it.asResult() }
      parseWithShortcuts?.let { parse ->
        val routes = steps.map { parse(it) }
        val hasShortcut = routes.any { route ->
          val command = (route as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
          command?.action == PlatformAction.EXECUTE_APP_SHORTCUT ||
            route is PhoneRoute.Clarify && route.context.startsWith(ShortcutResolver.CONTEXT)
        } || steps.any(ShortcutResolver::isShortcutOrder)
        if (hasShortcut) {
          if (routes.all { it is PhoneRoute.Local })
            return InterpretationResult.Plan(routes.filterIsInstance<PhoneRoute.Local>().map { it.command })
          val prompt = routes.filterIsInstance<PhoneRoute.Clarify>().firstOrNull()?.prompt
          return InterpretationResult.Rejected(listOfNotNull(prompt,
            "Indicá el acceso directo y la aplicación al repetir la secuencia completa.").joinToString(" "))
        }
      }
      // Plan locally only when the existing conversation parser understands every step.
      // Local and model plans enter the same confirmation flow.
      when (val plan = ConversationSession { request.now }.accept(request.text, allowSemantic = router.isEnabled())) {
        is ConversationResult.Plan -> {
          // Parsing an app's name does not resolve it to an installed handler.
          if (plan.commands.none { it is PhoneCommand.OpenApp }) return InterpretationResult.Plan(plan.commands)
        }
        is ConversationResult.Prompt -> return InterpretationResult.Rejected(plan.message, plan.reason)
        else -> Unit
      }
    }
    val directSequence = request.draft == null && steps.size in 2..10 &&
      !explicitQuestion &&
      steps.all { step ->
        val head = PhoneCommandParser.leadingWord.find(PhoneCommandParser.normalize(step))?.groupValues?.get(1)
        val explicit = head?.let(PhoneCommandParser::canonicalVerb) != null
        explicit && when (val route = PhoneCommandParser { request.now }.parse(step)) {
          is PhoneRoute.Local -> true
          is PhoneRoute.Clarify -> route.context in setOf("alarm", "timer", "volume", "app")
          else -> false
        }
      }
    val isSingleNewTurn = request.draft == null && steps.size == 1
    if (isSingleNewTurn) {
      when (local) {
        is PhoneRoute.Local -> {
          // Context only fills the media app of a music request that named none; the parsed order prevails.
          val command = operationalContext?.enrich(local.command) ?: local.command
          return InterpretationResult.Direct(command, contextual = command != local.command)
        }
        is PhoneRoute.Clarify -> {
          // Missing fields may be present in the explicit reference. Otherwise retain the local fast path.
          if (local.context.startsWith(ShortcutResolver.CONTEXT) || request.sourceContext == null || !router.isEnabled()) {
            // A date-bearing alarm needs the registry continuation's source-date guard.
            val datedAlarm = local.context == "alarm" && GeminiCoordinatorPatterns.r1
              .containsMatchIn(PhoneCommandParser.normalize(request.text).replace("de la manana", ""))
            return InterpretationResult.Clarification(local.prompt, if (datedAlarm) "intent:alarm" else local.context)
          }
        }
        // «Instinct, …»: the agent's legacy address, sent whole as it always was.
        PhoneRoute.Instinct -> if (legacyAgentAddress.containsMatchIn(PhoneCommandParser.normalize(request.text)))
          return InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.EXPLICIT)
          // An unequivocal general request («¿cómo se prende la linterna?», «escribime un cuento…») needs no model.
          else if (PhoneCommandParser.isExplicitGeneralRequest(request.text) ||
            canDeferToInstinct && RequestSafetyPolicy.isExplicitQuery(request.text))
            return InterpretationResult.External.recognized(
              DestinationCues.recognized(request.text) ?: Destination.CHATGPT, DestinationBasis.LOCAL_RULE)
        else -> Unit
      }
    }
    // An ACTIVE rule extends the local grammar (step 3 of docs/LOCAL-LEARNING.md): after it, before learned phrases.
    if (isSingleNewTurn && (local == PhoneRoute.Instinct || local is PhoneRoute.Unsupported && local.recoverable))
      activeRules.takeIf { it.isNotEmpty() }?.let { rules -> LocalRules.active(request, rules)?.let { return it } }
    learnedOrContextual(request, local, isSingleNewTurn)?.let { return it }
    if (isSingleNewTurn && request.sourceContext == null && canGoExternal(request, local, steps)) {
      // A destination the person taught (precedence 6), then unequivocal local readings (precedence 7).
      lookupDestination(request)?.let {
        currentCoroutineContext().ensureActive()
        return InterpretationResult.External.recognized(it, DestinationBasis.LEARNED)
      }
      DestinationCues.recognized(request.text)?.let {
        return InterpretationResult.External.recognized(it, DestinationBasis.LOCAL_RULE)
      }
    }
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
      return when (val route = timedStage(InterpretationStage.DECISIONS) { resolveShortcutWithDecisions.invoke(request.text) }) {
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
        indirectPhoneRequest -> InterpretationResult.Rejected("Indicá la acción concreta del teléfono. En IA podés activar Gemini para interpretar pedidos menos directos.", RejectionReason.NOT_UNDERSTOOD)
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
    if (request.modelInput().length > 16000) return unavailableRoute(request, local,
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
            Result.success(extract(request, checkNotNull(fallback), fallback = true, timeout = 6_000))
          } catch (error: CancellationException) {
            throw error
          } catch (error: Exception) {
            Result.failure(error)
          }
        } else null
        var prefetched: Speculative? = null
        try {
          val decision = try {
            if (attempt == null) throw DecisionException("Decisions está temporalmente suspendido.",
              GeminiFailureKind.UNAVAILABLE, HealthCode.CIRCUIT_OPEN)
            classify(request, attempt)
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
          when (router.policy.action(decision, simpleTurn, request.text)) {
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
                prefetched = speculate(SpeculativeOp.PARALLEL_EXTRACTION) { primaryExtraction(request, decision.choice) }
              }
              when (val verification = verify(request, decision.choice)) {
                VerificationResult.Denied -> {
                  if (prefetched != null) LocalCounters.add(LocalCounters.Key.EXTRACTION_DISCARDED_UNVERIFIED)
                  return@withTimeoutOrNull InterpretationResult.Rejected(
                    "Groq no confirmó que el pedido coincida con la acción propuesta. Revisá la acción y sus datos.")
                }
                is VerificationResult.Failed -> {
                  if (verifier == null) return@withTimeoutOrNull unavailableRoute(request, local, verification.failure)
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
      ?: unavailableRoute(request, local, InterpretationResult.Failure(
        GeminiFailureKind.TIMEOUT, "Se agotó el presupuesto de interpretación. El pedido se conserva.", HealthCode.BUDGET_EXHAUSTED.name)) }
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      return unavailableRoute(request, local, GeminiFailureKind.TIMEOUT, "La interpretación tardó demasiado. Reintentá el pedido.")
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      return unavailableRoute(request, local, error.asFailure())
    } catch (_: Exception) {
      return unavailableRoute(request, local, GeminiFailureKind.INVALID_RESPONSE,
        "La respuesta del intérprete fue inválida. Revisá el pedido y reintentá.")
    }
  }

  private fun invalidDecision() = InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE,
    "Gemini no pudo validar la intención o sus condiciones. Revisá el pedido e indicá la acción y sus datos.")

  private suspend fun verify(request: InterpretationRequest, choice: String): VerificationResult {
    val provider = verifier ?: return VerificationResult.Failed(InterpretationResult.Failure(GeminiFailureKind.AUTH,
      "Configurá tu clave de Groq. El pedido se conserva.", HealthCode.CREDENTIAL_MISSING.name))
    GeminiDiagnostics.verification()
    fun timeout() = VerificationResult.Failed(GeminiTransport.failure("Groq", ProviderHttp.FailureKind.TIMEOUT).asFailure())
    return try {
      timedStage(InterpretationStage.VERIFICATION) { providerStage(1_500) {
        com.example.ai.forAiFunction(com.example.ai.AiFunction.VERIFICATION) { provider.confirm(request, choice) }
      } } ?: timeout()
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      timeout()
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      VerificationResult.Failed(error.asFailure())
    } catch (_: Exception) {
      VerificationResult.Failed(InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE, "Groq devolvió una verificación inválida."))
    }
  }

  /** Learned phrases and structures, then the operational context: local readings, before any provider. */
  private suspend fun learnedOrContextual(
    request: InterpretationRequest, local: PhoneRoute, isSingleNewTurn: Boolean,
  ): InterpretationResult? {
    if (local == PhoneRoute.Cancel || local is PhoneRoute.Local || local is PhoneRoute.Clarify ||
      local is PhoneRoute.Unsupported && !local.recoverable) return null
    lookupLearnedPhrase(request)?.let {
      currentCoroutineContext().ensureActive()
      return InterpretationResult.Direct(it, learned = true)
    }
    if (isSingleNewTurn && request.sourceContext == null) {
      lookupLearnedPattern(request)?.let { match ->
        currentCoroutineContext().ensureActive()
        return when (match) {
          is PhrasePatterns.Match.Command -> InterpretationResult.Direct(match.command, learned = true, pattern = match.template)
          // The structure is known but the value is not complete: the usual clarification, never a guess.
          is PhrasePatterns.Match.Clarify -> InterpretationResult.Clarification(match.prompt, match.context, source = match.source)
        }
      }
      operationalContext?.resolve(request.text) { request.now.clone() as java.util.Calendar }?.let { resolution ->
        when (val route = resolution.route) {
          // Local readings, never model proposals: marked so they teach neither phrases nor structures.
          is PhoneRoute.Local -> return InterpretationResult.Direct(route.command, contextual = true)
          is PhoneRoute.Clarify -> return InterpretationResult.Clarification(route.prompt, route.context, source = resolution.source)
          else -> Unit
        }
      }
    }
    return null
  }

  companion object {
    /** A request the phone cannot resolve by itself, while a local transcription has no Internet. */
    const val OFFLINE_MESSAGE = "Para eso hace falta Internet. El audio se conserva para reintentar."
    private val legacyAgentAddress = Regex("^instinct\\b")
    const val MIXED_MESSAGE = "El pedido mezcla una acción del teléfono con una consulta o una tarea. No se ejecutó ni se " +
      "envió nada: pedilo en dos partes."
    const val PENDING_PHONE_MESSAGE = "Hay un pedido del teléfono pendiente. Completalo o cancelalo; no se envió a otro destino."
  }

  /**
   * «Bajá el volumen y revisá mis correos»: a phone step joined to an unequivocal query or task. Nothing runs
   * partially and nothing is delegated whole (docs/ENRUTAMIENTO-SEMANTICO.md).
   */
  private val mixedBreak = Regex("\\s*(?:[,;]\\s*(?:y\\s+)?(?:despu[eé]s\\s+|luego\\s+)?|\\s+y\\s+(?:despu[eé]s\\s+|luego\\s+)?|\\s+(?:despu[eé]s|luego)\\s+)",
    RegexOption.IGNORE_CASE)

  private fun mixedRequest(request: InterpretationRequest): InterpretationResult? {
    if (request.draft != null) return null
    // The step splitter only cuts before verbs the phone knows; «bajá el volumen y revisá mis correos» also splits
    // before a ChatGPT or Dot request.
    val steps = ConversationSession.splitSteps(request.text).flatMap { step ->
      step.split(mixedBreak).map(String::trim).filter(String::isNotEmpty)
    }
    if (steps.size < 2) return null
    val parser = PhoneCommandParser { request.now }
    val phone = steps.any { step ->
      val route = parser.parse(step)
      (route is PhoneRoute.Local || route is PhoneRoute.Clarify) && !DestinationCues.futureTask(step) &&
        RequestSafetyPolicy.startsAction(PhoneCommandParser.normalize(step))
    }
    val external = steps.any { DestinationCues.recognized(it) != null || DestinationCues.explicit(it) != null }
    return if (phone && external) InterpretationResult.Rejected(MIXED_MESSAGE, RejectionReason.MIXED) else null
  }

  /**
   * Whether a request may leave for ChatGPT or the Dot: new, not a phone order (no step the local grammar reads as
   * one), no draft pending, not an indirect phone request («avisame en 10 minutos»).
   */
  private fun canGoExternal(request: InterpretationRequest, local: PhoneRoute, steps: List<String>): Boolean {
    if (request.draft != null || local != PhoneRoute.Instinct || RequestSafetyPolicy.isIndirectPhoneRequest(request.text)) return false
    if (steps.size == 1) return true
    val parser = PhoneCommandParser { request.now }
    return steps.none { val route = parser.parse(it); route is PhoneRoute.Local || route is PhoneRoute.Clarify }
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

  private fun correctable(request: InterpretationRequest, local: PhoneRoute): Boolean =
    request.draft == null && request.sourceContext == null && local != PhoneRoute.Cancel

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

  private suspend fun classify(request: InterpretationRequest, attempt: CircuitAttempt): SemanticDecision {
    GeminiDiagnostics.decision()
    try {
      val result = try {
        timedStage(InterpretationStage.DECISIONS) { providerStage(4_000) {
          // The person waits for the whole interpretation, marked interactive by PanelInterpreter: the Lab and the
          // shadow mode hold their requests meanwhile (com.example.ai.InteractivePriority).
          com.example.ai.forAiFunction(com.example.ai.AiFunction.CLASSIFICATION) { router.classify(request) }
        } }
      } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        null
      } ?: throw DecisionException("Decisions tardó demasiado. El pedido se conserva.", GeminiFailureKind.TIMEOUT)
      currentCoroutineContext().ensureActive()
      try {
        router.policy.validate(result)
      } catch (_: IllegalArgumentException) {
        // It arrived but failed the policy's validation: discarded, not used ([com.example.ai.AiRequestCalls]).
        com.example.ai.AiRequestCalls.current()?.discardLast(com.example.ai.AiFunction.CLASSIFICATION)
        throw DecisionException("Invalid Decisions response", GeminiFailureKind.INVALID_RESPONSE)
      }
      breaker.complete(attempt, null)
      // The shadow mode (off by default) compares this answer after the request's stage ends; it never waits here.
      com.example.shadow.ShadowDecisions.offer(request, result, com.example.ai.AiModelCenter.requestConfig(),
        currentCoroutineContext()[kotlinx.coroutines.Job])
      return result
    } catch (error: DecisionException) {
      breaker.complete(attempt, error.kind, error.retryAfterMillis)
      throw error
    } finally {
      breaker.abandon(attempt)
      GeminiDiagnostics.observe("ai.breaker", if (breaker.openRecently()) HealthCode.CIRCUIT_OPEN else HealthCode.PREFLIGHT)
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
          extract(request, extractor, fallback = false, timeout = primaryExtractionMillis(), choice = choice)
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
    val result = validateProposal(request, local, steps, proposal, choice)
    if (result is InterpretationResult.Failure) {
      if (allowFallback && fallback != null &&
        (result.kind != GeminiFailureKind.INVALID_REQUEST || result.healthCode() == HealthCode.HTTP_REQUEST_REJECTED))
        return interpretWithFallback(request, local, steps, stage, result, speculative, choice)
      return unavailableRoute(request, local,
        if (result.healthCode() == HealthCode.SAFETY_BLOCK) result else verificationFailure ?: result)
    }
    if (result is InterpretationResult.Rejected && proposal !is InterpretationResult.Rejected && verificationFailure == null && fallback != null)
      return interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative, choice)
    return result
  }

  private fun primaryExtractionMillis(): Long = if (fallback == null) 8_000 else 4_000

  /** [resolveStructured]'s extraction, with its errors kept as a result for whoever awaits it. */
  private suspend fun primaryExtraction(request: InterpretationRequest, choice: String? = null): Result<InterpretationResult> = try {
    Result.success(extract(request, extractor, fallback = false, timeout = primaryExtractionMillis(), choice = choice))
  } catch (error: CancellationException) {
    throw error
  } catch (error: Exception) {
    Result.failure(error)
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
    val provider = fallback ?: return unavailableRoute(request, local, failure)
    // The shared recovery policy (com.example.ai.AiRecoveryPolicy): Groq answers what Gemini could not, except a
    // cancellation, a semantic refusal, an invalid request or a budget already spent, which a second call never fixes.
    // A provider's safety refusal is final even when Groq's extraction already ran ahead (ProviderSafety): its answer
    // is discarded, never used to get around the refusal.
    val failed = com.example.ai.AiFailure.of(failure.kind, failure.healthCode())
    if (failed == com.example.ai.AiFailure.SAFETY_BLOCK || speculative == null && !com.example.ai.AiRecoveryPolicy.allowsNext(
        failed, com.example.ai.AiProvider.GEMINI, com.example.ai.AiProvider.GROQ))
      return unavailableRoute(request, local, failure)
    // «Interpretación alternativa» off in this profile (docs/MODELOS-IA.md): the first failure stands, nothing is sent.
    if (com.example.ai.AiModelCenter.requestPlan(com.example.ai.AiFunction.ALTERNATIVE).steps.isEmpty())
      return unavailableRoute(request, local, failure)
    stage(if (direct) "Interpretando con Groq" else "Gemini no completó la interpretación. Probando con Groq")
    if (direct) LocalCounters.add(LocalCounters.Key.ROUTE_ALTERNATIVE_DIRECT) else GeminiDiagnostics.fallback()
    val started = System.nanoTime()
    val result = try {
      timedStage(InterpretationStage.FALLBACK) {
        // A choice Decisions already made narrows the alternative's schema (GroqIntentVerifier.extractionPrompt).
        speculative?.await() ?: withContext(choice?.let(::ExpectedChoice) ?: kotlin.coroutines.EmptyCoroutineContext) {
          extract(request, provider, fallback = true, timeout = 6_000)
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
      result is InterpretationResult.Failure -> unavailableRoute(request, local, result)
      else -> validateProposal(request, local, steps, result, choice)
    }
    currentCoroutineContext()[FallbackTiming]?.millis = (System.nanoTime() - started) / 1_000_000
    return validated
  }

  /** Provider output never defines how many explicit actions there were or overwrites locally known fields. */
  private fun validateProposal(
    request: InterpretationRequest, local: PhoneRoute, steps: List<String>,
    result: InterpretationResult, choice: String?,
  ): InterpretationResult {
    // A fallback provider's destination has no calibrated probability: at most a suggestion to confirm.
    if (result is InterpretationResult.External) return if (choice == null && canGoExternal(request, local, steps))
      if (result.destination != null) result.copy(mode = DeliveryMode.CONFIRM, basis = DestinationBasis.FALLBACK,
        reason = ExternalReason.FALLBACK) else result
    else InterpretationResult.Rejected("El intérprete no identificó una acción válida del teléfono. Revisá la acción y los datos.")
    val commands = (result as? InterpretationResult.Plan)?.commands
    val drafts = when (result) {
      is InterpretationResult.Plan -> result.draft?.steps
      is InterpretationResult.Incomplete -> result.draft.steps
      else -> null
    }
    val count = commands?.size ?: drafts?.size ?: return result
    val expectedCount = request.draft?.steps?.size ?: steps.size
    val inferredWorkflow = choice == "workflow" && request.draft == null && steps.size == 1 && count in 2..10
    if (count != expectedCount && !inferredWorkflow)
      return InterpretationResult.Rejected("La propuesta cambió la cantidad de pasos. Revisá las acciones del pedido.")
    if (!preservesSteps(request, local, steps, result))
      return InterpretationResult.Rejected("La propuesta cambió datos o pasos ya reconocidos. Revisá el pedido.")
    if (request.draft == null && steps.size == 1 && commands != null &&
      RequestSafetyPolicy.fixedActionHasExtraParameters(request.text) &&
      commands.any(router::isFixedCommand)) {
      return InterpretationResult.Rejected("La acción propuesta omite detalles del pedido. Indicá la acción y su duración u horario.")
    }
    if (choice == null || choice == "workflow") return result
    val index = request.draft?.let { active -> active.steps.indexOfFirst { it.id == active.selectedStepId } }
      ?.takeIf { it >= 0 } ?: 0
    val matches = commands?.getOrNull(index)?.let { CapabilityCatalog.accepts(choice, it) }
      ?: drafts?.getOrNull(index)?.let { CapabilityCatalog.acceptsDraft(choice, it) } ?: false
    return if (matches) result
    else if (canDeferToInstinct(request, local)) InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS)
    else InterpretationResult.Rejected("La clasificación y los datos no coinciden. Revisá el pedido.")
  }

  private fun preservesSteps(request: InterpretationRequest, local: PhoneRoute, steps: List<String>, result: InterpretationResult): Boolean {
    if (request.draft != null || steps.size == 1 && local !is PhoneRoute.Clarify) return true
    val proposed = when (result) {
      is InterpretationResult.Plan -> result.draft?.steps
      is InterpretationResult.Incomplete -> result.draft.steps
      else -> null
    }
    if (result !is InterpretationResult.Plan && result !is InterpretationResult.Incomplete) return true
    if (proposed?.size != steps.size) return false
    return steps.zip(proposed).all { (text, step) ->
      RequestSafetyPolicy.rejection(text) == null && when (val route = if (steps.size == 1) local else PhoneCommandParser { request.now }.parse(text)) {
        is PhoneRoute.Local -> {
          val completed = step.complete(request.now)
          if (completed is PhoneCommand.Platform && route.command is PhoneCommand.Platform &&
            completed.action == route.command.action && completed.action in CalendarSelection.actions)
            CalendarSelection.decode(completed) == CalendarSelection.decode(route.command)
          else if (completed is PhoneCommand.OpenApp && route.command is PhoneCommand.OpenApp)
            PhoneCommandParser.normalize(completed.name) == PhoneCommandParser.normalize(route.command.name)
          else completed == route.command
        }
        is PhoneRoute.Clarify -> {
          val expected = when (route.context.removePrefix("intent:")) {
            "app", "app_open" -> "open_app"
            "volume_set" -> "volume"
            else -> route.context.removePrefix("intent:")
          }
          val known = ConversationSession.seedDraft(text, expected)?.steps?.single()?.json()
          val proposedFields = step.json()
          val fieldsPreserved = known?.keys()?.asSequence()?.all { key ->
            val value = known.get(key).toString()
            proposedFields.opt(key)?.toString() == value ||
              !proposedFields.has(key) && (value.isEmpty() || value == "[]")
          } ?: true
          step.type == expected && fieldsPreserved && (request.sourceContext != null || step.complete(request.now) == null)
        }
        is PhoneRoute.Unsupported -> route.recoverable
        else -> true
      }
    }
  }

  /**
   * Deterministic evidence that a new turn is not a phone action: nothing the grammar reads, no phone order inside, and
   * a question, an indirect question or a watch over an external event. Only used to skip speculative extraction.
   */
  private fun clearlyExternal(request: InterpretationRequest, local: PhoneRoute, isSingleNewTurn: Boolean): Boolean =
    isSingleNewTurn && request.sourceContext == null && local == PhoneRoute.Instinct &&
      !RequestSafetyPolicy.isIndirectPhoneRequest(request.text) &&
      !RequestSafetyPolicy.hasJoinedActions(PhoneCommandParser.normalize(request.text)) &&
      (RequestSafetyPolicy.isGeneralRequest(request.text) || DestinationCues.indirectQuestion(request.text) ||
        DestinationCues.futureTask(request.text))

  private fun canDeferToInstinct(request: InterpretationRequest, local: PhoneRoute): Boolean =
    request.draft == null && local == PhoneRoute.Instinct &&
      RequestSafetyPolicy.isGeneralRequest(request.text) &&
      !RequestSafetyPolicy.hasJoinedActions(PhoneCommandParser.normalize(request.text)) &&
      ConversationSession.splitSteps(request.text).size == 1

  private fun unavailableRoute(request: InterpretationRequest, local: PhoneRoute, kind: GeminiFailureKind, message: String) =
    unavailableRoute(request, local, InterpretationResult.Failure(kind, message))

  private fun unavailableRoute(request: InterpretationRequest, local: PhoneRoute, failure: InterpretationResult.Failure): InterpretationResult =
    // A safety refusal is not a technical failure: it is said as such and never offered to another destination.
    if (failure.healthCode() == HealthCode.SAFETY_BLOCK)
      if (request.draft != null) InterpretationResult.Incomplete(request.draft, failure.message, failure = failure) else failure
    // A technical failure never delivers anywhere: the request stays for a manual decision.
    else if (canDeferToInstinct(request, local))
      InterpretationResult.External.undecided(ExternalReason.TECHNICAL_FAILURE, failure)
    else if (request.draft != null) InterpretationResult.Incomplete(request.draft, failure.message, failure = failure)
    else failure

  private suspend fun extract(
    request: InterpretationRequest, provider: StructuredCommandExtractor, fallback: Boolean, timeout: Long,
    /** A choice Decisions already made: the extraction narrows its schema to it ([ExpectedChoice]). */
    choice: String? = null,
  ): InterpretationResult {
    val result = try {
      withContext(choice?.let(::ExpectedChoice) ?: kotlin.coroutines.EmptyCoroutineContext) {
        providerStage(timeout) {
          com.example.ai.forAiFunction(if (fallback) com.example.ai.AiFunction.ALTERNATIVE else com.example.ai.AiFunction.EXTRACTION) {
            provider.interpret(request)
          }
        }
      }
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      null
    } ?: throw DecisionException("Interpretation timeout", GeminiFailureKind.TIMEOUT)
    currentCoroutineContext().ensureActive()
    return when (result) {
      is InterpretationResult.External -> if (request.draft == null) result
        else InterpretationResult.Rejected("Hay un pedido pendiente. Completalo o cancelalo antes de enviar una consulta.", RejectionReason.BLOCKING_CONDITION)
      is InterpretationResult.Plan -> {
        require(result.commands.size in 1..10)
        // Registry-backed proposals were already decoded locally and may have no structured draft schema.
        if (fallback && result.fallback && request.draft == null && result.draft == null) return result
        val plan = result.draft ?: DraftPlan.fromCommands(result.commands, request.now)
        val merged = request.draft?.merge(plan) ?: plan
        merged.result(request.now, fallback)
      }
      is InterpretationResult.Incomplete -> (request.draft?.merge(result.draft) ?: result.draft).result(request.now, fallback)
      else -> result
    }
  }
}

private class FallbackTiming : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<FallbackTiming>
  var millis: Long? = null
}

/** The outer interpretation deadline owns cancellation; this limit belongs only to the provider stage. */
internal class ProviderStageLimit(val millis: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<ProviderStageLimit>
}

private suspend fun <T> providerStage(millis: Long, block: suspend () -> T): T? {
  // Never longer than what is left of the request (com.example.ai.AiDeadline); a stage that cannot finish is not started.
  val limit = com.example.ai.AiDeadline.cap(millis)
  if (limit < com.example.ai.AiBudgets.MIN_ATTEMPT_MILLIS) throw DecisionException(
    "Se agotó el presupuesto de interpretación. El pedido se conserva.", GeminiFailureKind.TIMEOUT, HealthCode.BUDGET_EXHAUSTED)
  // Give the transport time to classify its own timeout before the stage cancels it.
  return withTimeoutOrNull(limit) { withContext(ProviderStageLimit(limit - 50)) { block() } }
}

/** Patterns used inside functions, compiled once instead of on every call. */
private object GeminiCoordinatorPatterns {
  val r1 = Regex("\\b(?:hoy|manana)\\b")
}
