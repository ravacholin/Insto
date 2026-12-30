package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The calls to the providers, each inside its own stage limit: Decisions' classification (with the circuit
 * breaker), Groq's verification and the structured extractions. What to do with their answers is decided
 * by [GeminiCoordinator]; this class only asks, times and normalizes.
 */
internal class InterpretationProviders(
  private val router: HybridPhoneRouter,
  private val extractor: StructuredCommandExtractor,
  private val verifier: IntentVerifier?,
  private val fallback: StructuredCommandExtractor?,
  private val breaker: DecisionsCircuitBreaker,
) {
  suspend fun classify(request: InterpretationRequest, attempt: CircuitAttempt): SemanticDecision {
    GeminiDiagnostics.decision()
    try {
      val result = try {
        timedStage(InterpretationStage.DECISIONS) { providerStage(4_000) {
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
      return result
    } catch (error: DecisionException) {
      breaker.complete(attempt, error)
      throw error
    } finally {
      breaker.abandon(attempt)
      GeminiDiagnostics.observe("ai.breaker", if (breaker.openRecently()) HealthCode.CIRCUIT_OPEN else HealthCode.PREFLIGHT)
    }
  }

  /**
   * A specialized question set ([DecisionQuestionSet]) inside the same stage limit, circuit and AI ledger as the
   * classification. A classifier that cannot ask it ([DecisionQuestionsUnavailable]) leaves the circuit untouched.
   */
  suspend fun ask(set: DecisionQuestionSet, input: String, attempt: CircuitAttempt): DecisionAnswers {
    try {
      val result = try {
        timedStage(InterpretationStage.DECISIONS) { providerStage(4_000) {
          com.example.ai.forAiFunction(com.example.ai.AiFunction.CLASSIFICATION) { router.ask(set, input) }
        } }
      } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        null
      } ?: throw DecisionException("Decisions tardó demasiado. El pedido se conserva.", GeminiFailureKind.TIMEOUT)
      breaker.complete(attempt, null)
      return result
    } catch (unavailable: DecisionQuestionsUnavailable) {
      throw unavailable
    } catch (error: DecisionException) {
      breaker.complete(attempt, error)
      throw error
    } finally {
      breaker.abandon(attempt)
    }
  }

  suspend fun verify(request: InterpretationRequest, choice: String): VerificationResult {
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

  fun primaryExtractionMillis(): Long = if (fallback == null) 8_000 else 4_000

  /** [resolveStructured]'s extraction, with its errors kept as a result for whoever awaits it. */
  suspend fun primaryExtraction(request: InterpretationRequest, choice: String? = null): Result<InterpretationResult> = try {
    Result.success(extract(request, extractor, fallback = false, timeout = primaryExtractionMillis(), choice = choice))
  } catch (error: CancellationException) {
    throw error
  } catch (error: Exception) {
    Result.failure(error)
  }

  suspend fun extract(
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

/** The outer interpretation deadline owns cancellation; this limit belongs only to the provider stage. */
internal class ProviderStageLimit(val millis: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<ProviderStageLimit>
}

/**
 * 1.114.0: how long a call is waited for while another provider may answer the same request: [first], or [whole] once
 * the other one failed ([extend]) before [first] ended. The transport carries it too, so a call that runs out of time is
 * classified there as always (a real timeout, or a connection that was already dead).
 */
internal class ProviderPatience(val first: Long, val whole: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<ProviderPatience>

  @Volatile private var extended = false
  fun extend() { extended = true }

  /** [block], or null when its time ended; never more than [limit]. [margin]: how much earlier than its stage. */
  suspend fun <T> within(limit: Long, margin: Long = 0, block: suspend () -> T): T? = withTimeoutOrNull(limit) {
    coroutineScope {
      val work = async { block() }
      val ended = withTimeoutOrNull(first - margin) { work.join(); true } != null
      if (ended || extended) work.await() else { work.cancel(); null }
    }
  }
}

internal suspend fun <T> providerStage(millis: Long, patience: ProviderPatience? = null, block: suspend () -> T): T? {
  // Never longer than what is left of the request (com.example.ai.AiDeadline); a stage that cannot finish is not started.
  val limit = com.example.ai.AiDeadline.cap(millis)
  if (limit < com.example.ai.AiBudgets.MIN_ATTEMPT_MILLIS) throw DecisionException(
    "Se agotó el presupuesto de interpretación. El pedido se conserva.", GeminiFailureKind.TIMEOUT, HealthCode.BUDGET_EXHAUSTED)
  // Give the transport time to classify its own timeout before the stage cancels it.
  if (patience != null) return patience.within(limit) { withContext(ProviderStageLimit(limit - 50) + patience) { block() } }
  return withTimeoutOrNull(limit) { withContext(ProviderStageLimit(limit - 50)) { block() } }
}
