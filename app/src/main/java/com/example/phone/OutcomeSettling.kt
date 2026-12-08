package com.example.phone

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
    if (result.outcome == PhoneActionOutcome.HANDOFF &&
      PlaybackDispatch.of(result.executionData)?.mechanism == PlaybackMechanism.SPOTIFY_API)
      return SpotifyStage.entries.sumOf { it.budget }
    val ran = result.outcome == PhoneActionOutcome.COMPLETED
    return when (command) {
      is PhoneCommand.Torch -> if (ran) TORCH_MILLIS else 0
      is PhoneCommand.TemporaryMode -> if (ran && command.kind != ModeKind.MEDIA_VOLUME) PLATFORM_MILLIS else 0
      // A media app may take the order through an intent (a handoff) and still report it through its session.
      is PhoneCommand.Media -> if ((ran || result.outcome == PhoneActionOutcome.HANDOFF) &&
        command.operation in setOf(MediaOp.PLAY, MediaOp.PAUSE, MediaOp.STOP)) MEDIA_MILLIS else 0
      // 1.50.0: a playback request sent to an app waits for its session ([MediaPlaybackCoordinator.follow]).
      is PhoneCommand.MusicSearch -> if (result.outcome == PhoneActionOutcome.HANDOFF &&
        PlaybackDispatch.of(result.executionData)?.awaits == true) MediaPlaybackCoordinator.PLAYBACK_MILLIS else 0
      is PhoneCommand.Platform -> if (ran && command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF,
          PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF)) PLATFORM_MILLIS else 0
      else -> 0
    }
  }

  fun undoTimeoutMillis(reversal: Reversal, dispatched: Boolean): Long = if (!dispatched) 0 else when (reversal) {
    is Reversal.Ringer, is Reversal.Interruptions -> PLATFORM_MILLIS
    is Reversal.Torch -> TORCH_MILLIS
    is Reversal.Temporary -> if ((reversal.command as? PhoneCommand.TemporaryMode)?.kind == ModeKind.MEDIA_VOLUME) 0 else PLATFORM_MILLIS
    else -> 0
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
   * Without a change signal (the callback or the receiver could not be registered) the state is read at this pace
   * until the limit: bounded, and only in that case.
   */
  const val POLL_MILLIS = 250L

  /**
   * Suspends until [reverify] is [conclusive] or [timeoutMillis] pass, reading again only when [watch] signals a change
   * (and once right after it starts listening, so a change between the first reading and the listener is not lost).
   * When the limit is reached, one last reading of the real state decides (a signal may have been missed or merged)
   * before the result is left unconfirmed. If [watch] cannot listen, the state is read every [POLL_MILLIS] instead.
   * Cancelling the caller stops listening at once. Nothing here runs the action again.
   */
  suspend fun settle(first: Observation, timeoutMillis: Long, watch: Watch, reverify: () -> Observation): Observation {
    if (conclusive(first) || timeoutMillis <= 0) return first
    val changes = Channel<Unit>(Channel.CONFLATED)
    val handle = runCatching { watch.start { changes.trySend(Unit) } }.getOrNull()
    try {
      var observation = reverify()
      val settled = withTimeoutOrNull(timeoutMillis) {
        while (!conclusive(observation)) {
          if (handle != null) changes.receive() else delay(POLL_MILLIS)
          observation = reverify()
        }
        true
      }
      if (settled == null) observation = reverify()
      return observation
    } finally {
      runCatching { handle?.close() }
      changes.close()
    }
  }

  /**
   * The same wait for callers already on a worker thread whose interface is blocking (Instinct's orders through
   * [ActionOutcomeVerifier.verify]): it blocks on the change signal, never sleeps, with the same final reading and
   * the same pace without a signal. Never called on the main thread; the panel and «Deshacer» use [settle].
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
    val handle = runCatching { watch.start { changes.release() } }.getOrNull()
    try {
      var observation = reverify()
      val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
      while (!conclusive(observation)) {
        val left = deadline - nanoTime()
        if (left <= 0) break
        val wait = if (handle != null) left else minOf(left, TimeUnit.MILLISECONDS.toNanos(POLL_MILLIS))
        if (!changes.tryAcquire(wait, TimeUnit.NANOSECONDS) && handle != null) break
        changes.drainPermits()
        observation = reverify()
      }
      // The limit: one last reading of the real state before leaving it unconfirmed.
      if (!conclusive(observation)) observation = reverify()
      return observation
    } finally {
      runCatching { handle?.close() }
    }
  }
}
