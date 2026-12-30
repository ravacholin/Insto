package com.example.phone

/** One call admitted by a [ProviderCircuit]. [probe] is the half-open trial after a recovery window. */
internal data class CircuitAttempt(val epoch: Long, val probe: Boolean)

/**
 * In-memory circuit shared by the providers' breakers ([DecisionsCircuitBreaker], the transcription breaker). No
 * timer, no polling: an open circuit only waits for its window to pass, and the next real call is the single probe
 * (half-open). Epochs prevent late calls from resetting a newer circuit.
 */
internal class ProviderCircuit(
  private val failureLimit: Int,
  private val recoveryMillis: Long,
  private val clock: () -> Long,
  /** Changes with the phone's default network: outages counted on the previous one are forgotten; a quota is not. */
  private val network: () -> Long = { ConnectionFreshness.networkEpoch },
) {
  init { require(failureLimit > 0 && recoveryMillis > 0) }

  /** What a completed call says about the provider. Each breaker maps its own failure kinds to one of these. */
  sealed interface Outcome {
    /** The provider answered: the circuit closes and consecutive failures reset. */
    data object Success : Outcome
    /** Says nothing about the provider (a bad request, a cancelled call): only the probe, if any, is released. */
    data object Neutral : Outcome
    /** A failure that counts: [failureLimit] in a row, or a failed probe, open the circuit for [recoveryMillis]. */
    data object Failure : Outcome
    /** Opens at once for [millis]; [UNTIL_RESET] keeps it open until [reset]. */
    data class Open(val millis: Long) : Outcome
  }

  private var epoch = 0L
  private var failures = 0
  private var retryAt: Long? = null
  private var probing = false
  private var seenNetwork = network()
  /** The provider itself asked to wait or refused ([Outcome.Open]): another network does not change that. */
  private var refused = false
  /** How many times the circuit opened since the process started. Counts only. */
  var openings = 0L
    @Synchronized get
    private set

  /** The epoch moves too, so a call that left on the previous network does not count when it fails later. */
  private fun syncNetwork() {
    val now = network()
    if (now == seenNetwork) return
    seenNetwork = now
    if (!refused) reset()
  }

  @Synchronized fun acquire(): CircuitAttempt? {
    syncNetwork()
    val deadline = retryAt ?: return CircuitAttempt(epoch, false)
    if (clock() < deadline || probing) return null
    probing = true
    return CircuitAttempt(epoch, true)
  }

  /** Returns true when this outcome opened the circuit. */
  @Synchronized fun complete(attempt: CircuitAttempt, outcome: Outcome): Boolean {
    syncNetwork()
    if (attempt.epoch != epoch) return false
    probing = false
    return when (outcome) {
      is Outcome.Open -> { open(outcome.millis); refused = true; true }
      Outcome.Failure -> if (attempt.probe || ++failures >= failureLimit) { open(recoveryMillis); true } else false
      Outcome.Success -> {
        failures = 0
        retryAt = null
        refused = false
        if (attempt.probe) epoch++
        false
      }
      Outcome.Neutral -> {
        // A later probe can start before this attempt reaches its finally block.
        if (attempt.probe) epoch++
        false
      }
    }
  }

  /** A call this circuit only observes: same failure rules, no gating, no probe. */
  @Synchronized fun record(outcome: Outcome): Boolean {
    syncNetwork()
    return complete(CircuitAttempt(epoch, false), outcome)
  }

  /** Failed recently: the next call is likely to fail too. */
  @Synchronized fun degraded(): Boolean {
    syncNetwork()
    return failures > 0 || retryAt != null
  }

  /** Open and its recovery window is still running. */
  @Synchronized fun openRecently(): Boolean {
    syncNetwork()
    return retryAt?.let { clock() < it } == true
  }

  @Synchronized fun abandon(attempt: CircuitAttempt) {
    if (attempt.epoch == epoch && attempt.probe && probing) {
      probing = false
      epoch++
    }
  }

  /** Closes the circuit whatever its state (for example, a new key after an authentication failure). */
  @Synchronized fun reset() {
    epoch++
    failures = 0
    retryAt = null
    probing = false
    refused = false
  }

  private fun open(delay: Long) {
    epoch++
    openings++
    refused = false
    val now = clock()
    retryAt = if (delay >= Long.MAX_VALUE - now) Long.MAX_VALUE else now + delay
  }

  companion object {
    const val UNTIL_RESET = Long.MAX_VALUE
  }
}
