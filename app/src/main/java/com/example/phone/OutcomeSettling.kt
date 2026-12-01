package com.example.phone

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Waiting for Android to report what an action did, the pure part. The torch, a media session, the ringer and Do not
 * disturb report their new state asynchronously: right after the action a reading can still show the old one. Rather
 * than sleeping and reading again, the verifier waits for Android's own change signal (the camera's torch callback, the
 * media session's callback, the ringer and interruption-filter broadcasts) and reads again on each, up to a bounded
 * time per kind of action. Nothing here runs the action again: it only reads.
 */
object OutcomeSettling {
  const val TORCH_MILLIS = 1_500L
  const val MEDIA_MILLIS = 2_500L
  const val PLATFORM_MILLIS = 1_500L

  /** How long a result of [command] may take to show; 0 when the first reading already is all there is. */
  fun timeoutMillis(command: PhoneCommand, result: PhoneActionResult): Long {
    if (result.verifiedLocally) return 0
    val ran = result.outcome == PhoneActionOutcome.COMPLETED
    return when (command) {
      is PhoneCommand.Torch -> if (ran) TORCH_MILLIS else 0
      // A media app may take the order through an intent (a handoff) and still report it through its session.
      is PhoneCommand.Media -> if ((ran || result.outcome == PhoneActionOutcome.HANDOFF) &&
        command.operation in setOf(MediaOp.PLAY, MediaOp.PAUSE, MediaOp.STOP)) MEDIA_MILLIS else 0
      is PhoneCommand.Platform -> if (ran && command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF,
          PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF)) PLATFORM_MILLIS else 0
      else -> 0
    }
  }

  /** Only an observed success ends the wait early: anything else may still be Android's old report. */
  fun conclusive(observation: Observation): Boolean = observation.verdict == OutcomeVerdict.VERIFIED

  /**
   * Starts listening for Android's change signal and calls back on each change; null when nothing reports it. The
   * returned handle stops listening.
   */
  fun interface Watch {
    fun start(onChange: () -> Unit): AutoCloseable?
  }

  /**
   * Suspends until [reverify] is [conclusive] or [timeoutMillis] pass, reading again only when [watch] signals a change
   * (and once right after it starts listening, so a change between the first reading and the listener is not lost).
   * Cancelling the caller stops listening at once.
   */
  suspend fun settle(first: Observation, timeoutMillis: Long, watch: Watch, reverify: () -> Observation): Observation {
    if (conclusive(first) || timeoutMillis <= 0) return first
    val changes = Channel<Unit>(Channel.CONFLATED)
    val handle = runCatching { watch.start { changes.trySend(Unit) } }.getOrNull() ?: return first
    try {
      var observation = reverify()
      withTimeoutOrNull(timeoutMillis) {
        while (!conclusive(observation)) {
          changes.receive()
          observation = reverify()
        }
      }
      return observation
    } finally {
      runCatching { handle.close() }
      changes.close()
    }
  }

  /**
   * The same wait for callers already on a worker thread (Instinct's orders, an undo): it blocks on the change signal,
   * never sleeps. Never called on the main thread.
   */
  fun settleBlocking(
    first: Observation,
    timeoutMillis: Long,
    watch: Watch,
    nanoTime: () -> Long = System::nanoTime,
    reverify: () -> Observation,
  ): Observation {
    if (conclusive(first) || timeoutMillis <= 0) return first
    val changes = Semaphore(0)
    val handle = runCatching { watch.start { changes.release() } }.getOrNull() ?: return first
    try {
      var observation = reverify()
      val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
      while (!conclusive(observation)) {
        val left = deadline - nanoTime()
        if (left <= 0 || !changes.tryAcquire(left, TimeUnit.NANOSECONDS)) break
        changes.drainPermits()
        observation = reverify()
      }
      return observation
    } finally {
      runCatching { handle.close() }
    }
  }
}
