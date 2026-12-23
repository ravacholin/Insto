package com.example.phone

/**
 * When the agent's inbox may read Slack (1.95.0). A read runs at once if the wait since the last one and Slack's
 * Retry-After are over; otherwise exactly one read stays pending for the end of that wait, however many notices arrive
 * meanwhile. Before, a notice inside the wait was dropped and its order could expire (15 minutes) unread. Nothing
 * repeats: without a new notice there is no other read, except after a 429, which is asked again when Slack allows it
 * while an order that was waiting could still be alive ([giveUpMillis]). Pure: the clocks and the timer are injected.
 */
internal class DotReadGate(
  /** Monotonic, for the spacing between reads. */
  private val elapsed: () -> Long,
  /** Wall clock, for Slack's Retry-After, which is kept across restarts. */
  private val wall: () -> Long,
  /** Runs the block once, after the delay. */
  private val later: (Long, () -> Unit) -> Unit,
  private val giveUpMillis: Long = InstinctMailboxSignature.MAX_AGE_MILLIS,
) {
  private var lastReadAt: Long? = null
  /** When the pending read is due; null when none is pending. */
  private var pendingAt: Long? = null
  private var ticket = 0
  /** The first notice not answered yet by a read Slack accepted. */
  private var askedAt: Long? = null

  /**
   * Somebody wants a read. [read] starts it and returns false when it could not be queued; it then waits its turn as
   * any other. [again] runs at the end of the wait, to ask again with the limits of that moment.
   */
  fun request(spacingMillis: Long, blockedUntil: Long, again: () -> Unit, read: () -> Boolean) {
    if (!enter(spacingMillis, blockedUntil, again)) return
    // A full queue: one pending read instead of losing the notice. The spacing just started, so this never spins.
    if (!read()) enter(spacingMillis, blockedUntil, again)
  }

  /** True: read now. False: a read is pending (this call left it, or it joined the one there was). */
  private fun enter(spacingMillis: Long, blockedUntil: Long, again: () -> Unit): Boolean {
    val (wait, mine) = synchronized(this) {
      val now = elapsed()
      if (askedAt == null) askedAt = now
      val wait = maxOf(lastReadAt?.let { it + spacingMillis - now } ?: 0L, blockedUntil - wall())
      if (wait <= 0) {
        lastReadAt = now
        // This read also answers whoever was waiting.
        pendingAt = null
        ticket++
        return true
      }
      // Past due, its timer was lost (Android can drop it with a frozen process): it does not hold the next one.
      if (pendingAt?.let { now <= it + LOST_TIMER_MILLIS } == true) return false
      pendingAt = now + wait
      wait to ++ticket
    }
    later(wait) {
      val valid = synchronized(this) { (ticket == mine).also { if (it) pendingAt = null } }
      if (valid) again()
    }
    return false
  }

  /** A read ended. True when Slack refused it with a 429 and it is worth asking again after its wait. */
  @Synchronized fun finished(rateLimited: Boolean): Boolean {
    val asked = askedAt
    val again = rateLimited && asked != null && elapsed() - asked < giveUpMillis
    if (!again) askedAt = null
    return again
  }

  private companion object {
    const val LOST_TIMER_MILLIS = 5_000L
  }
}
