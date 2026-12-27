package com.example.phone

import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/** Process-local aggregate only: no user text, credentials, request bodies or persistence. */
object GeminiDiagnostics {
  data class Snapshot(
    val interpretations: Long = 0,
    val decisions: Long = 0,
    val extractions: Long = 0,
    val fallbacks: Long = 0,
    val verifications: Long = 0,
    val lastDurationMillis: Long = 0,
    val groqConnectionMillis: Long? = null,
    val geminiConnectionMillis: Long? = null,
    val lastFailure: GeminiFailureKind? = null,
    val lastExtractionModel: String? = null,
    val cancelledInterpretations: Long = 0,
    /** Logical Decisions classifications (routing, shortcuts, tests of the connection), one per call of the client. */
    val decisionsCalls: Long = 0,
    /** HTTP requests actually sent to Decisions: more than [decisionsCalls] only after a model fallback. */
    val decisionsRequests: Long = 0,
    /** Answers that came from the compatibility model, and why the last one did. */
    val decisionsModelFallbacks: Long = 0,
    val lastDecisionsFallback: DecisionsFallbackReason? = null,
    /** Times Google rejected a Decisions model itself (404 or 400 naming the model). */
    val decisionsModelRejections: Long = 0,
    val decisionsInvalidResponses: Long = 0,
    val decisionsQuotaFailures: Long = 0,
    /** The model that gave the last valid Decisions answer, and how long that classification took. */
    val lastDecisionsModel: String? = null,
    val lastDecisionsMillis: Long? = null,
  )
  @Volatile internal var healthObserver: ((String, HealthCode, Long?, String?) -> Unit)? = null
  private val interpretationRef = ThreadLocal<String?>()
  private val manualProbe = ThreadLocal<Boolean>()

  internal suspend fun <T> withoutHealthObservations(block: suspend () -> T): T =
    withContext(manualProbe.asContextElement(true)) { block() }

  internal suspend fun <T> correlate(block: suspend () -> T): T {
    if (interpretationRef.get() != null) return block()
    // The request's own reference when the panel gave one: its transcription, its calls and its execution share it.
    val ref = com.example.ai.AiRequestCalls.current()?.id ?: com.example.ai.AiRequestCalls.reference()
    return try {
      withContext(interpretationRef.asContextElement(ref)) { block() }
    } catch (error: kotlinx.coroutines.CancellationException) {
      if (manualProbe.get() != true) cancelled()
      throw error
    }
  }

  /** «Probar IA» and other manual probes: what they call is not the person's use. */
  internal val probing get() = manualProbe.get() == true

  internal fun observe(capability: String, code: HealthCode, duration: Long? = null) {
    if (manualProbe.get() == true) return
    healthObserver?.invoke(capability, code, duration, interpretationRef.get())
  }

  internal suspend fun <T> measure(capability: String, block: suspend () -> T): T {
    val started = System.nanoTime()
    fun report(code: HealthCode) = observe(capability, code, (System.nanoTime() - started) / 1_000_000L)
    return try {
      block().also {
        report(when (it) {
          is InterpretationResult -> resultCode(it)
          VerificationResult.Denied -> HealthCode.SEMANTIC_REJECTION
          is VerificationResult.Failed -> resultCode(it.failure)
          else -> HealthCode.VERIFIED
        })
      }
    } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
      if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isCancelled != true) report(HealthCode.TIMEOUT)
        // The stage or the request that was waiting ended first: nothing is known of the provider.
        else report(HealthCode.CANCELLED)
      throw error
    } catch (error: kotlinx.coroutines.CancellationException) {
      report(HealthCode.CANCELLED)
      throw error
    } catch (error: DecisionException) {
      report(error.operationalCode)
      throw error
    } catch (error: Exception) {
      report(HealthCode.RESPONSE)
      throw error
    }
  }

  @Volatile private var current = Snapshot()
  fun snapshot(): Snapshot = current
  @Synchronized internal fun decision() { if (Simulation.running) return; current = current.copy(decisions = current.decisions + 1) }
  @Synchronized internal fun extraction() { if (Simulation.running) return; current = current.copy(extractions = current.extractions + 1) }
  @Synchronized internal fun extractionModel(model: String) { if (Simulation.running) return; current = current.copy(lastExtractionModel = model) }
  @Synchronized internal fun decisionsCall() { if (Simulation.running) return; current = current.copy(decisionsCalls = current.decisionsCalls + 1) }
  @Synchronized internal fun decisionsRequest() { if (Simulation.running) return; current = current.copy(decisionsRequests = current.decisionsRequests + 1) }
  @Synchronized internal fun decisionsModelRejected() {
    if (Simulation.running) return
    current = current.copy(decisionsModelRejections = current.decisionsModelRejections + 1)
  }
  @Synchronized internal fun decisionsAnswered(model: String, millis: Long, fallback: DecisionsFallbackReason?) {
    if (Simulation.running) return
    current = current.copy(lastDecisionsModel = model, lastDecisionsMillis = millis,
      decisionsModelFallbacks = current.decisionsModelFallbacks + if (fallback != null) 1 else 0,
      lastDecisionsFallback = fallback ?: current.lastDecisionsFallback)
  }
  @Synchronized internal fun decisionsFailure(kind: GeminiFailureKind) {
    if (Simulation.running) return
    current = when (kind) {
      GeminiFailureKind.INVALID_RESPONSE -> current.copy(decisionsInvalidResponses = current.decisionsInvalidResponses + 1)
      GeminiFailureKind.QUOTA -> current.copy(decisionsQuotaFailures = current.decisionsQuotaFailures + 1)
      else -> current
    }
  }
  @Synchronized internal fun verification() { if (Simulation.running) return; current = current.copy(verifications = current.verifications + 1) }
  @Synchronized internal fun fallback() { if (Simulation.running) return; current = current.copy(fallbacks = current.fallbacks + 1) }
  @Synchronized internal fun connection(provider: GeminiTransport.Provider, millis: Long) {
    current = when (provider) {
      GeminiTransport.Provider.GEMINI -> current.copy(geminiConnectionMillis = millis)
      GeminiTransport.Provider.GROQ -> current.copy(groqConnectionMillis = millis)
    }
  }
  internal fun routerResult(result: InterpretationResult, durationMillis: Long? = null) {
    if (Simulation.running) return
    val failure = result.failureCause()
    if (durationMillis != null) finish(durationMillis, failure?.kind)
    observe("ai.router", resultCode(result), durationMillis)
  }

  internal fun resultCode(result: InterpretationResult) = result.failureCause()?.healthCode() ?: when (result) {
    is InterpretationResult.Rejected -> HealthCode.SEMANTIC_REJECTION
    is InterpretationResult.Incomplete, is InterpretationResult.Clarification -> HealthCode.CLARIFICATION
    else -> HealthCode.VERIFIED
  }

  @Synchronized private fun cancelled() {
    current = current.copy(cancelledInterpretations = current.cancelledInterpretations + 1)
  }

  @Synchronized private fun finish(durationMillis: Long, failure: GeminiFailureKind?) {
    current = current.copy(interpretations = current.interpretations + 1, lastDurationMillis = durationMillis, lastFailure = failure)
  }
}
