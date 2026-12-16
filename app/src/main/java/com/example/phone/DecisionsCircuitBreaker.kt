package com.example.phone

/**
 * In-memory circuit for Decisions, on the shared [ProviderCircuit]. The same circuit also observes Gemini extraction
 * through [record], without ever blocking its calls.
 */
class DecisionsCircuitBreaker(
  failureLimit: Int = 2,
  private val recoveryMillis: Long = 30_000,
  private val quotaRecoveryMillis: Long = 60_000,
  clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  init {
    require(quotaRecoveryMillis > 0)
  }

  private val circuit = ProviderCircuit(failureLimit, recoveryMillis, clock)

  internal fun acquire(): CircuitAttempt? = circuit.acquire()

  internal fun complete(attempt: CircuitAttempt, failure: GeminiFailureKind?, retryAfterMillis: Long? = null) {
    circuit.complete(attempt, outcome(failure, retryAfterMillis))
  }

  /** Decisions failed recently: the next interpretation is likely to need the fallback provider. */
  internal fun degraded(): Boolean = circuit.degraded()

  /** Records a call this circuit only observes (Gemini extraction): same failure rules, no gating, no probe. */
  internal fun record(failure: GeminiFailureKind?) { circuit.record(outcome(failure)) }

  /** Repeated failures (or a quota or unavailable answer) opened the circuit and its recovery window is still running. */
  internal fun openRecently(): Boolean = circuit.openRecently()

  internal fun abandon(attempt: CircuitAttempt) = circuit.abandon(attempt)

  // The shared table ([com.example.ai.AiCircuitPolicy]): an answer that is not an outage (authentication, a bad
  // request) closes this circuit, as it always did.
  private fun outcome(failure: GeminiFailureKind?, retryAfterMillis: Long? = null): ProviderCircuit.Outcome =
    com.example.ai.AiCircuitPolicy.outcome(com.example.ai.AiCircuitPolicy.Service.DECISIONS,
      failure?.let { com.example.ai.AiFailure.of(it) }, retryAfterMillis, recoveryMillis, quotaRecoveryMillis)
}
