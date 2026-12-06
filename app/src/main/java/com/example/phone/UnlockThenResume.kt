package com.example.phone

/**
 * «Desbloquear y seguir»: the one place where a panel request stopped only by the lock screen waits for the person
 * to unlock. The request was already interpreted ([R] is what resumes it: never a transcription nor a model again);
 * it lives in memory only, for [ttlMillis] at most, for one request ([generation]) and one unlock attempt
 * ([operation]). A late unlock, another request, a closed panel or a new attempt make it unusable: [take] then returns
 * null and nothing runs. Pure and confined to the main thread, like the view model that holds it.
 */
class UnlockThenResume<R : Any>(private val clock: () -> Long, val ttlMillis: Long = TTL_MILLIS) {
  /** One held request. [message] is what the panel says if the unlock does not happen (as before this feature). */
  data class Pending<R>(val operation: Long, val generation: Long, val at: Long, val message: String, val request: R)

  private var pending: Pending<R>? = null
  private var operations = 0L
  private var claimed = 0L

  /** Holds [request] of [generation]; any earlier one is dropped. Returns the attempt's operation number. */
  fun hold(generation: Long, message: String, request: R): Long {
    operations++
    pending = Pending(operations, generation, clock(), message, request)
    return operations
  }

  /** The held attempt still valid now, if any. */
  fun current(): Pending<R>? = pending?.takeIf { fresh(it) }

  /**
   * True once per [operation] still held: the system is asked to dismiss the lock screen once, even if the panel is
   * recreated (a rotation) while it waits.
   */
  fun claim(operation: Long): Boolean {
    val held = current() ?: return false
    if (held.operation != operation || claimed == operation) return false
    claimed = operation
    return true
  }

  /**
   * The unlock succeeded: the request to resume, only if it is the same attempt and the same request, within
   * [ttlMillis]. Taken once; otherwise null and nothing is resumed.
   */
  fun take(operation: Long, generation: Long): R? {
    val held = pending ?: return null
    if (held.operation != operation) return null
    pending = null
    return held.request.takeIf { held.generation == generation && fresh(held) }
  }

  /** The unlock was cancelled, failed or lapsed: the held attempt, removed, so its message can be shown again. */
  fun cancel(operation: Long): Pending<R>? {
    val held = pending?.takeIf { it.operation == operation } ?: return null
    pending = null
    return held
  }

  /** Another request, a closed panel, a cancellation: nothing held runs after this. */
  fun drop() { pending = null }

  private fun fresh(held: Pending<R>): Boolean = clock() - held.at in 0..ttlMillis

  companion object {
    const val TTL_MILLIS = 60_000L
    const val PROMPT = "Desbloqueá para seguir…"

    /** Whether [result] was stopped by the lock screen and nothing else (it did not run at all). */
    fun lockedOnly(result: PhoneActionResult): Boolean =
      result.outcome == PhoneActionOutcome.REJECTED && result.message in lockedMessages

    private val lockedMessages = setOf(PhoneActionExecutor.LOCKED, AndroidShortcutEngine.LOCKED_MESSAGE)
  }
}
