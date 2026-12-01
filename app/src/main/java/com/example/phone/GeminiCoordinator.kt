package com.example.phone

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
) {
  /** An extraction started ahead of need, measured: used when awaited, discarded when cancelled first. */
  private class Speculative(
    val deferred: Deferred<Result<InterpretationResult>>,
    private val track: SpeculationTrack,
    private val demand: CompletableDeferred<Unit>,
    private val started: AtomicBoolean,
  ) {
    @Volatile private var awaited = false

    suspend fun await(): InterpretationResult? {
      awaited = true
      track.needed()
      val startedBeforeDemand = started.get()
      val finishedEarly = deferred.isCompleted
      demand.complete(Unit)
      val result = try {
        deferred.await()
      } catch (cancelled: CancellationException) {
        track.discarded()
        throw cancelled
      }
      val value = result.getOrNull()
      val failure = (value as? InterpretationResult.Failure)?.kind ?: (result.exceptionOrNull() as? DecisionException)?.kind
      when {
        startedBeforeDemand && (failure == GeminiFailureKind.TIMEOUT ||
          finishedEarly && failure in setOf(GeminiFailureKind.NETWORK, GeminiFailureKind.SERVER)) -> {
          track.failed(quota = false)
          // An early timeout or completed transient failure cannot consume the demand-time attempt. The enclosing request still owns the total budget.
          return null
        }
        failure != null || value == null -> track.failed(quota = failure == GeminiFailureKind.QUOTA)
        else -> track.used()
      }
      return result.getOrThrow()
    }

    fun cancelBeforeStart(): Boolean {
      if (!started.compareAndSet(false, true)) return false
      cancel()
      return true
    }

    fun cancel() {
      if (!awaited) if (deferred.isCompleted) track.unused() else track.discarded()
      deferred.cancel()
    }
  }

  private fun CoroutineScope.speculate(op: SpeculativeOp, graceMillis: Long = 0,
    block: suspend () -> Result<InterpretationResult>): Speculative {
    val track = SpeculationTrack(op, speculationGate)
    val demand = CompletableDeferred<Unit>()
    val started = AtomicBoolean(false)
    val operation = async(track) {
      try {
        if (graceMillis > 0) withTimeoutOrNull(graceMillis) { demand.await() }
        if (!started.compareAndSet(false, true)) throw CancellationException()
        block()
      } finally { track.finished() }
    }
    return Speculative(operation, track, demand, started)
  }

  /**
   * Every interpretation, whatever produced it, passes the final [SemanticCommandGuard] here, once, before the
   * caller can preview or execute it. Confirmed plans run exactly the commands that passed this check.
   */
  suspend fun interpret(
    request: InterpretationRequest,
    local: PhoneRoute,
    stage: (String) -> Unit = {},
  ): InterpretationResult {
    // Voice latency (Centro de salud): what is not spent waiting for a provider is local work.
    val timings = currentCoroutineContext()[InterpretationTimings]
    val began = System.nanoTime()
    val providersBefore = timings?.providerMillis() ?: 0L
    try {
      val result = SemanticCommandGuard.review(request, interpretUnchecked(request, local, stage))
      currentCoroutineContext().ensureActive()
      onTerminal(result, (System.nanoTime() - began) / 1_000_000L)
      return result
    } finally {
      timings?.let {
        it.add(InterpretationStage.LOCAL, (System.nanoTime() - began) / 1_000_000L - (it.providerMillis() - providersBefore))
      }
    }
  }

  private suspend fun interpretUnchecked(
    request: InterpretationRequest,
    local: PhoneRoute,
    stage: (String) -> Unit,
  ): InterpretationResult {
    RequestSafetyPolicy.refusal(request.text)?.let { return it.asResult() }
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
        PhoneRoute.Instinct -> if (PhoneCommandParser.isExplicitGeneralRequest(request.text) ||
          canDeferToInstinct && RequestSafetyPolicy.isExplicitQuery(request.text)) return InterpretationResult.Query()
        else -> Unit
      }
    }
    learnedOrContextual(request, local, isSingleNewTurn)?.let { return it }
    // Without Internet only what the phone resolves by itself remains; a query still goes on, so the caller can say
    // that it needs Internet instead of sending it.
    if (!online()) return when (local) {
      is PhoneRoute.Local -> if (isSingleNewTurn) InterpretationResult.Direct(local.command)
        else InterpretationResult.Rejected(OFFLINE_MESSAGE, RejectionReason.UNAVAILABLE)
      PhoneRoute.Instinct -> if (request.draft != null) InterpretationResult.Incomplete(request.draft, OFFLINE_MESSAGE)
        else InterpretationResult.Query()
      is PhoneRoute.Clarify -> InterpretationResult.Clarification(local.prompt, local.context)
      is PhoneRoute.Unsupported -> InterpretationResult.Rejected(if (local.recoverable) OFFLINE_MESSAGE else local.message,
        if (local.recoverable) RejectionReason.UNAVAILABLE else local.reason)
      PhoneRoute.Cancel -> InterpretationResult.Rejected("Pedido cancelado.", RejectionReason.UNSAFE_OR_HYPOTHETICAL)
    }
    // A general-knowledge question needs no classifier: it goes to Instinct as any query would (see OpenQuestionFilter).
    if (isSingleNewTurn && local == PhoneRoute.Instinct && request.sourceContext == null && canDeferToInstinct &&
      router.isEnabled() && OpenQuestionFilter.matches(request.text)) return InterpretationResult.Query()
    if (isSingleNewTurn && local == PhoneRoute.Instinct && resolveShortcutWithDecisions != null && ShortcutResolver.explicitTarget(request.text) != null) {
      return when (val route = timedStage(InterpretationStage.DECISIONS) { resolveShortcutWithDecisions.invoke(request.text) }) {
        is PhoneRoute.Local -> InterpretationResult.Direct(route.command)
        is PhoneRoute.Clarify -> InterpretationResult.Clarification(route.prompt, route.context)
        is PhoneRoute.Unsupported -> InterpretationResult.Rejected(route.message, route.reason)
        else -> InterpretationResult.Clarification("Indicá el nombre del acceso directo y su aplicación, o revisá Configuración → Accesos directos.",
          ShortcutResolver.CONTEXT)
      }
    }
    if (!router.needsDecision(request.text, local)) return when (local) {
      is PhoneRoute.Local -> if (isSingleNewTurn) InterpretationResult.Direct(local.command)
        else InterpretationResult.Rejected("No pude interpretar todos los pasos del pedido")
      PhoneRoute.Instinct -> when {
        request.draft != null -> InterpretationResult.Incomplete(request.draft)
        indirectPhoneRequest -> InterpretationResult.Rejected("Indicá la acción concreta del teléfono. En IA podés activar Gemini para interpretar pedidos menos directos.", RejectionReason.NOT_UNDERSTOOD)
        steps.size > 1 -> InterpretationResult.Rejected("No pude interpretar todos los pasos del pedido")
        else -> InterpretationResult.Query()
      }
      is PhoneRoute.Clarify -> InterpretationResult.Clarification(local.prompt, local.context)
      is PhoneRoute.Unsupported -> InterpretationResult.Rejected(local.message, local.reason)
      PhoneRoute.Cancel -> InterpretationResult.Rejected("Pedido cancelado.", RejectionReason.UNSAFE_OR_HYPOTHETICAL)
    }
    if (isSingleNewTurn && local is PhoneRoute.Unsupported && !local.recoverable)
      return InterpretationResult.Rejected(local.message, local.reason)
    if (request.modelInput().length > 16000) return unavailableRoute(request, local,
      GeminiFailureKind.INVALID_REQUEST, "El pedido o su contexto es demasiado largo. Se conserva para editarlo.")
    try {
      // Each stage gets what is left of the global deadline, never a fixed limit that outlives it.
      return withContext(InterpretationBudget(TOTAL_MILLIS)) { withTimeout(TOTAL_MILLIS) {
        if (request.draft != null || directSequence || isSingleNewTurn && (
            local is PhoneRoute.Unsupported && local.recoverable ||
              local is PhoneRoute.Clarify && request.sourceContext != null
          )) {
          return@withTimeout resolveStructured(request, local, steps, stage)
        }
        val attempt = breaker.acquire()
        val sharedGroq = fallback != null && fallback === verifier
        val speculate = attempt != null && fallback != null && when (speculation) {
          FallbackSpeculation.ALWAYS -> true
          FallbackSpeculation.WHEN_DEGRADED -> attempt.probe || breaker.degraded() || extractionHealth.openRecently()
          FallbackSpeculation.NEVER -> false
        } && speculationGate.allow(SpeculativeOp.FALLBACK_EXTRACTION)
        // Give a quick Decisions result first use of the shared Groq endpoint. A demanded fallback skips the grace period.
        var speculative: Speculative? = if (speculate) speculate(SpeculativeOp.FALLBACK_EXTRACTION,
          graceMillis = if (sharedGroq) 750 else 0) {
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
            if (error.kind == GeminiFailureKind.INVALID_REQUEST) throw error
            return@withTimeout interpretWithFallback(request, local, steps, stage, error.asFailure(), speculative)
          }
          val simpleTurn = isSingleNewTurn && request.sourceContext == null &&
            !RequestSafetyPolicy.fixedActionHasExtraParameters(request.text)
          var verifiedByGroq = false
          when (router.policy.action(decision, simpleTurn, request.text)) {
            DecisionAction.RETAIN -> {
              if (router.policy.hasAffirmativeSafety(decision) && fallback != null && !canDeferToInstinct) {
                return@withTimeout interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative)
              }
              if (canDeferToInstinct) return@withTimeout InterpretationResult.Query()
              return@withTimeout InterpretationResult.Rejected(invalidDecision().message)
            }
            DecisionAction.VERIFY -> {
              // The extraction the choice needs starts with Groq's confirmation, in the same budget, instead of after
              // it. Nothing of it is used, or runs, unless Groq confirms; the finally below cancels it on every exit.
              if (verifier != null && extractsAfterVerification(request, local, steps, decision.choice) &&
                !extractionHealth.openRecently() && speculationGate.allow(SpeculativeOp.PARALLEL_EXTRACTION)) {
                GeminiDiagnostics.extraction()
                prefetched = speculate(SpeculativeOp.PARALLEL_EXTRACTION) { primaryExtraction(request) }
              }
              if (sharedGroq && speculative?.cancelBeforeStart() == true) speculative = null
              val verification = verify(request, decision.choice)
              if (verification != VerificationResult.Confirmed) {
                prefetched?.let {
                  it.cancel()
                  prefetched = null
                  LocalCounters.add(LocalCounters.Key.EXTRACTION_DISCARDED_UNVERIFIED)
                }
                when (verification) {
                  VerificationResult.Denied -> return@withTimeout InterpretationResult.Rejected(
                    "Groq no confirmó que el pedido coincida con la acción propuesta. Revisá la acción y sus datos.")
                  is VerificationResult.Failed -> {
                    val cause = verification.failure
                    // Groq verification and extraction share credentials and the model's rate limit in production.
                    if (fallback != null && !(sharedGroq && cause.kind in setOf(GeminiFailureKind.AUTH, GeminiFailureKind.QUOTA))) {
                      val backup = interpretWithFallback(request, local, steps, stage, cause, speculative, decision.choice)
                      when (backup) {
                        is InterpretationResult.Plan, is InterpretationResult.Rejected -> return@withTimeout backup
                        is InterpretationResult.Incomplete -> if (backup.failure == null) return@withTimeout backup
                        else -> Unit
                      }
                    }
                    return@withTimeout unavailableRoute(request, local, cause)
                  }
                  VerificationResult.Confirmed -> Unit
                }
              }
              verifiedByGroq = true
            }
            DecisionAction.ACCEPT -> Unit
          }
          currentCoroutineContext().ensureActive()
          if (request.draft == null && decision.choice in setOf("instinct", "unsupported"))
            router.recoverSearch(request.text)?.let { return@withTimeout InterpretationResult.Direct(it.command) }
          if (request.draft == null && steps.size > 1 && decision.choice != "workflow")
            return@withTimeout InterpretationResult.Rejected("No pude interpretar todos los pasos del pedido")
          if (request.draft == null && router.hasIntent(decision.choice)) {
            when (val registered = router.resolve(decision.choice, request.text)) {
              is PhoneRoute.Local -> return@withTimeout if (verifiedByGroq)
                InterpretationResult.Plan(listOf(registered.command)) else InterpretationResult.Direct(registered.command)
              is PhoneRoute.Unsupported -> return@withTimeout InterpretationResult.Rejected(registered.message, registered.reason)
              is PhoneRoute.Clarify -> {
                val type = CapabilityCatalog.extractionType(decision.choice)
                if (type !in CapabilityCatalog.specs || local is PhoneRoute.Clarify && request.sourceContext == null)
                  return@withTimeout InterpretationResult.Clarification(registered.prompt, registered.context)
              }
              else -> Unit
            }
          }
          when {
            decision.choice == "unsupported" && canDeferToInstinct -> InterpretationResult.Query()
            decision.choice == "unsupported" && fallback != null ->
              interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative)
            decision.choice == "instinct" -> if (request.draft != null || local != PhoneRoute.Instinct || indirectPhoneRequest)
              InterpretationResult.Rejected("Hay un pedido del teléfono pendiente. Completalo o cancelalo; no se envió a Instinct.", RejectionReason.BLOCKING_CONDITION)
              else InterpretationResult.Query()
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
            else -> if (canDeferToInstinct && !verifiedByGroq) InterpretationResult.Query()
              else InterpretationResult.Rejected("Ese pedido no está disponible o tiene restricciones no admitidas. No se ejecutó ni se envió.", RejectionReason.UNAVAILABLE)
          }
        } finally {
          speculative?.cancel()
          prefetched?.cancel()
        }
      } }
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
      withTimeoutOrNull(remaining(1_500)) { provider.confirm(request, choice) } ?: timeout()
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

  /**
   * Whether the Instinct choice may be shown before any provider answers: a new, single general request the phone
   * did not recognize ([canDeferToInstinct]: the requests that go to Instinct today when no provider turns them into
   * a phone action) that no safety refusal, learned phrase or structure, or operational context resolves on the
   * phone. Those stay on the usual path, so they keep running, asking or refusing as before.
   * Reads only local stores; never calls a provider.
   */
  suspend fun offersInstinctEarly(request: InterpretationRequest, local: PhoneRoute): Boolean {
    if (!canDeferToInstinct(request, local) || request.sourceContext != null) return false
    if (RequestSafetyPolicy.refusal(request.text) != null) return false
    // Already answered without a provider (see interpretUnchecked): the card shows at once on the usual path.
    if (!router.isEnabled() || PhoneCommandParser.isExplicitGeneralRequest(request.text) ||
      RequestSafetyPolicy.isExplicitQuery(request.text) || OpenQuestionFilter.matches(request.text) ||
      !router.needsDecision(request.text, local)) return false
    val steps = ConversationSession.splitSteps(request.text)
      .let { if (operationalContext != null) OperationalContext.withoutDiscourseLead(it) else it }
    return learnedOrContextual(request, local, isSingleNewTurn = steps.size == 1) == null
  }

  companion object {
    /** A request the phone cannot resolve by itself, while a local transcription has no Internet. */
    const val OFFLINE_MESSAGE = "Para eso hace falta Internet. El audio se conserva para reintentar."
    /** The whole interpretation with providers, from the first request to the last answer. */
    private const val TOTAL_MILLIS = 12_000L
  }

  private suspend fun classify(request: InterpretationRequest, attempt: CircuitAttempt): SemanticDecision {
    GeminiDiagnostics.decision()
    try {
      val result = try {
        timedStage(InterpretationStage.DECISIONS) { withTimeoutOrNull(remaining(4_000)) { router.classify(request) } }
      } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        null
      } ?: throw DecisionException("Decisions tardó demasiado. El pedido se conserva.", GeminiFailureKind.TIMEOUT)
      currentCoroutineContext().ensureActive()
      try {
        router.policy.validate(result)
      } catch (_: IllegalArgumentException) {
        throw DecisionException("Invalid Decisions response", GeminiFailureKind.INVALID_RESPONSE)
      }
      breaker.complete(attempt, null)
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
  ): InterpretationResult {
    val proposal = try {
      timedStage(InterpretationStage.EXTRACTION) {
        prefetched?.await() ?: run {
          GeminiDiagnostics.extraction()
          extract(request, extractor, fallback = false, timeout = primaryExtractionMillis())
        }
      }
    } catch (error: DecisionException) {
      error.asFailure()
    } catch (_: IllegalArgumentException) {
      InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE, "Gemini devolvió datos inválidos.")
    }
    extractionHealth.record((proposal as? InterpretationResult.Failure)?.kind)
    val result = validateProposal(request, local, steps, proposal, choice)
    if (result is InterpretationResult.Failure) {
      if (fallback != null && result.kind != GeminiFailureKind.INVALID_REQUEST)
        return interpretWithFallback(request, local, steps, stage, result, speculative, choice)
      return unavailableRoute(request, local, result)
    }
    if (result is InterpretationResult.Rejected && proposal !is InterpretationResult.Rejected && fallback != null)
      return interpretWithFallback(request, local, steps, stage, invalidDecision(), speculative, choice)
    return result
  }

  private fun primaryExtractionMillis(): Long = if (fallback == null) 8_000 else 4_000

  /** [resolveStructured]'s extraction, with its errors kept as a result for whoever awaits it. */
  private suspend fun primaryExtraction(request: InterpretationRequest): Result<InterpretationResult> = try {
    Result.success(extract(request, extractor, fallback = false, timeout = primaryExtractionMillis()))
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
  ): InterpretationResult {
    val provider = fallback ?: return unavailableRoute(request, local, failure)
    stage("Gemini no completó la interpretación. Probando con Groq")
    GeminiDiagnostics.fallback()
    val result = try {
      timedStage(InterpretationStage.FALLBACK) {
        speculative?.await() ?: extract(request, provider, fallback = true, timeout = 6_000)
      }
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      error.asFailure()
    } catch (_: Exception) {
      InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE, "Groq devolvió datos inválidos.")
    }
    GeminiDiagnostics.observe("ai.fallback", (result as? InterpretationResult.Failure)?.healthCode() ?: HealthCode.VERIFIED)
    if (result is InterpretationResult.Failure) return unavailableRoute(request, local, result)
    if (result is InterpretationResult.Query && choice == null && request.draft == null &&
      local == PhoneRoute.Instinct && steps.size == 1 && !RequestSafetyPolicy.isIndirectPhoneRequest(request.text) &&
      !canDeferToInstinct(request, local)) return InterpretationResult.Query(needsConfirmation = true)
    return validateProposal(request, local, steps, result, choice)
  }

  /** Provider output never defines how many explicit actions there were or overwrites locally known fields. */
  private fun validateProposal(
    request: InterpretationRequest, local: PhoneRoute, steps: List<String>,
    result: InterpretationResult, choice: String?,
  ): InterpretationResult {
    if (result is InterpretationResult.Query) return if (canDeferToInstinct(request, local))
      InterpretationResult.Query()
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
    else if (canDeferToInstinct(request, local)) InterpretationResult.Query()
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

  private fun canDeferToInstinct(request: InterpretationRequest, local: PhoneRoute): Boolean =
    request.draft == null && local == PhoneRoute.Instinct &&
      RequestSafetyPolicy.isGeneralRequest(request.text) &&
      !RequestSafetyPolicy.hasJoinedActions(PhoneCommandParser.normalize(request.text)) &&
      ConversationSession.splitSteps(request.text).size == 1

  private fun unavailableRoute(request: InterpretationRequest, local: PhoneRoute, kind: GeminiFailureKind, message: String) =
    unavailableRoute(request, local, InterpretationResult.Failure(kind, message))

  private fun unavailableRoute(request: InterpretationRequest, local: PhoneRoute, failure: InterpretationResult.Failure): InterpretationResult =
    if (canDeferToInstinct(request, local)) InterpretationResult.Query(failure = failure)
    else if (request.draft != null) InterpretationResult.Incomplete(request.draft, failure.message, failure = failure)
    else failure

  private suspend fun extract(
    request: InterpretationRequest, provider: StructuredCommandExtractor, fallback: Boolean, timeout: Long,
  ): InterpretationResult {
    val result = try {
      withTimeoutOrNull(remaining(timeout)) { provider.interpret(request) }
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      null
    } ?: throw DecisionException("Interpretation timeout", GeminiFailureKind.TIMEOUT)
    currentCoroutineContext().ensureActive()
    return when (result) {
      is InterpretationResult.Query -> if (request.draft == null) InterpretationResult.Query()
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

/** The deadline of one interpretation, carried in the coroutine context so every stage can read what is left. */
private class InterpretationBudget(totalMillis: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<InterpretationBudget>
  private val deadline = System.nanoTime() + totalMillis * 1_000_000L
  fun remainingMillis(): Long = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0)
}

/**
 * The limit of a stage: its own ([stageMillis]: Decisions 4 s, extraction 4 or 8 s, Groq 6 s, verification 1,5 s)
 * or what is left of the interpretation's deadline, whichever is less. Zero times out at once, as a timeout.
 */
private suspend fun remaining(stageMillis: Long): Long =
  currentCoroutineContext()[InterpretationBudget]?.let { minOf(stageMillis, it.remainingMillis()) } ?: stageMillis

/** Patterns used inside functions, compiled once instead of on every call. */
private object GeminiCoordinatorPatterns {
  val r1 = Regex("\\b(?:hoy|manana)\\b")
}
