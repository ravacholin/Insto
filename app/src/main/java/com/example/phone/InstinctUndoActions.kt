package com.example.phone

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager

/**
 * Reads the state a reversible command is about to change and puts it back on «Deshacer». A state the user changed
 * after the order is never overwritten: undo leaves it and says so ([UndoPolicy.decide]). The state put back is always
 * the one observed before the order, never the inverse of the order: without that reading there is no «Deshacer», and
 * none either when the phone already was as asked (nothing changed).
 */
internal object InstinctUndoActions {
  /** The state before a command runs. Null for commands without a reversible state. */
  class Capture(val command: PhoneCommand, val before: Int?)

  /** A seam for tests: Robolectric has no torch. Returns true when the torch took the requested state. */
  internal var torch: (Context, Boolean) -> Boolean = { context, on ->
    PhoneActionExecutor(context).torch(on).outcome == PhoneActionOutcome.COMPLETED
  }

  /** A seam for tests: the torch as the camera last reported it ([TorchState]); null while unknown. */
  internal var torchReading: (Context) -> Boolean? = { TorchState.await(it, 300) }

  private fun audio(context: Context) = context.getSystemService(AudioManager::class.java)
  private fun notifications(context: Context) = context.getSystemService(NotificationManager::class.java)

  fun capture(context: Context, command: PhoneCommand): Capture? = if (!UndoPolicy.reversible(command)) null else runCatching {
    Capture(command, when (command) {
      is PhoneCommand.Volume -> audio(context).getStreamVolume(AudioManager.STREAM_MUSIC)
      is PhoneCommand.Platform -> if (command.action == PlatformAction.DND_ON || command.action == PlatformAction.DND_OFF)
        notifications(context).currentInterruptionFilter else audio(context).ringerMode
      // As the camera last reported it: unknown (never reported yet) leaves the capture without a state.
      is PhoneCommand.Torch -> torchReading(context)?.let { if (it) 1 else 0 }
      else -> null // A temporary mode keeps its own lease.
    })
  }.getOrNull()

  /**
   * The same capture from a reading the verifier already took ([AndroidActionOutcomeVerifier.read]) when it holds the
   * same value: the music stream's volume, the ringer mode, the interruption filter, the torch as last reported, or a
   * temporary mode (whose lease is read on completion). Null when the reading lacks it: the caller then reads with
   * [capture]. One reading then serves the state before, the comparison, the check and the undo.
   */
  fun captureFrom(command: PhoneCommand, reading: DeviceReading?): Capture? {
    if (!UndoPolicy.reversible(command) || reading == null) return null
    return when (command) {
      is PhoneCommand.Volume -> reading.volume?.let { Capture(command, it) }
      is PhoneCommand.Platform -> (if (command.action == PlatformAction.DND_ON || command.action == PlatformAction.DND_OFF)
        reading.interruptionFilter else reading.ringerMode)?.let { Capture(command, it) }
      is PhoneCommand.Torch -> reading.torch?.let { Capture(command, if (it) 1 else 0) }
      is PhoneCommand.TemporaryMode -> Capture(command, null)
      else -> null
    }
  }

  /**
   * After a successful run: the reversal, or null when the state before is unknown, cannot be read back, or did not
   * change (the phone already was as asked: there is nothing to put back).
   */
  fun complete(capture: Capture, result: PhoneActionResult, observation: Observation): Reversal? {
    if (observation.verdict != OutcomeVerdict.VERIFIED) return null
    val reading = observation.reading ?: return null
    val previous = capture.before
    val reversal = when (val command = capture.command) {
      is PhoneCommand.Volume -> if (previous != null && reading.volume != null) Reversal.Volume(command, previous, reading.volume) else null
      is PhoneCommand.Torch -> UndoPolicy.torch(command, previous?.let { it == 1 }, reading.torch)
      is PhoneCommand.TemporaryMode -> result.modeLease?.let { Reversal.Temporary(command, it.id, it.original) }
      is PhoneCommand.Platform -> if (command.action == PlatformAction.DND_ON || command.action == PlatformAction.DND_OFF) {
        if (previous != null && reading.interruptionFilter != null) Reversal.Interruptions(command, previous, reading.interruptionFilter) else null
      } else if (previous != null && reading.ringerMode != null) Reversal.Ringer(command, previous, reading.ringerMode) else null
      else -> null
    }
    return reversal?.takeIf(UndoPolicy::changed)
  }

  /** Issues the restoration once, after checking that the setting is still the one we left. */
  fun dispatch(context: Context, reversal: Reversal): Boolean = runCatching {
    when (reversal) {
      is Reversal.Volume -> when (val d = UndoPolicy.decide(reversal.previous, reversal.applied, audio(context).getStreamVolume(AudioManager.STREAM_MUSIC))) {
        is UndoPolicy.Decision.Restore -> { audio(context).setStreamVolume(AudioManager.STREAM_MUSIC, d.value, 0); true }
        UndoPolicy.Decision.ManualChange -> false
      }
      is Reversal.Ringer -> when (val d = UndoPolicy.decide(reversal.previous, reversal.applied, audio(context).ringerMode)) {
        is UndoPolicy.Decision.Restore -> { audio(context).ringerMode = d.value; true }
        UndoPolicy.Decision.ManualChange -> false
      }
      is Reversal.Interruptions -> when (val d = UndoPolicy.decide(reversal.previous, reversal.applied, notifications(context).currentInterruptionFilter)) {
        is UndoPolicy.Decision.Restore -> { notifications(context).setInterruptionFilter(d.value); true }
        UndoPolicy.Decision.ManualChange -> false
      }
      // Only while the torch still is as the order left it: switched by hand afterwards, or unknown, it is left alone.
      is Reversal.Torch -> if (torchReading(context) == reversal.applied) torch(context, reversal.restore) else false
      is Reversal.Temporary -> TemporaryModeManager(context).undo(reversal.leaseId)
    }
  }.getOrDefault(false)

  fun observe(verifier: AndroidActionOutcomeVerifier, reversal: Reversal, dispatched: Boolean): Observation =
    ResultUndoPolicy.judgeUndo(reversal, dispatched, if (dispatched) runCatching { verifier.read(reversal.command) }.getOrNull() else null)

  fun revert(context: Context, reversal: Reversal): Boolean {
    val reservation = ActionResources.acquire(reversal.command) ?: return false
    return reservation.use { verifyRestoration(context, reversal) }
  }

  private fun verifyRestoration(context: Context, reversal: Reversal): Boolean {
    val verifier = AndroidActionOutcomeVerifier(context)
    val dispatched = dispatch(context, reversal)
    val first = observe(verifier, reversal, dispatched)
    val wait = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) 0L else
      OutcomeSettling.undoTimeoutMillis(reversal, dispatched)
    return OutcomeSettling.conclusive(OutcomeSettling.settleBlocking(first, wait, verifier.watch(reversal.command)) {
      observe(verifier, reversal, dispatched)
    })
  }
}
