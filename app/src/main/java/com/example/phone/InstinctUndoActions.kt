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
    PhoneActionExecutor(context).execute(PhoneCommand.Torch(on)).outcome == PhoneActionOutcome.COMPLETED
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
  fun complete(context: Context, capture: Capture): Reversal? = runCatching {
    when (val command = capture.command) {
      is PhoneCommand.Volume -> Reversal.Volume(command, capture.before!!, audio(context).getStreamVolume(AudioManager.STREAM_MUSIC))
      is PhoneCommand.Torch -> UndoPolicy.torch(command, capture.before?.let { it == 1 }, torchReading(context))
      is PhoneCommand.TemporaryMode -> TemporaryModeManager(context).read()?.let { Reversal.Temporary(command, it.id) }
      is PhoneCommand.Platform -> if (command.action == PlatformAction.DND_ON || command.action == PlatformAction.DND_OFF)
        Reversal.Interruptions(command, capture.before!!, notifications(context).currentInterruptionFilter)
        else Reversal.Ringer(command, capture.before!!, audio(context).ringerMode)
      else -> null
    }
  }.getOrNull()?.takeIf(UndoPolicy::changed)

  /** Undoes one reversal. True: reverted. False: the user changed it after the order, or Android refused. */
  fun revert(context: Context, reversal: Reversal): Boolean = runCatching {
    when (reversal) {
      is Reversal.Volume -> when (val d = UndoPolicy.decide(reversal.previous, reversal.applied, audio(context).getStreamVolume(AudioManager.STREAM_MUSIC))) {
        is UndoPolicy.Decision.Restore -> { audio(context).setStreamVolume(AudioManager.STREAM_MUSIC, d.value, 0); true }
        UndoPolicy.Decision.ManualChange -> false
      }
      is Reversal.Ringer -> when (val d = UndoPolicy.decide(reversal.previous, reversal.applied, audio(context).ringerMode)) {
        is UndoPolicy.Decision.Restore -> { audio(context).ringerMode = d.value; audio(context).ringerMode == d.value }
        UndoPolicy.Decision.ManualChange -> false
      }
      is Reversal.Interruptions -> when (val d = UndoPolicy.decide(reversal.previous, reversal.applied, notifications(context).currentInterruptionFilter)) {
        is UndoPolicy.Decision.Restore -> { notifications(context).setInterruptionFilter(d.value); notifications(context).currentInterruptionFilter == d.value }
        UndoPolicy.Decision.ManualChange -> false
      }
      // Only while the torch still is as the order left it: switched by hand afterwards, or unknown, it is left alone.
      is Reversal.Torch -> if (torchReading(context) == reversal.applied) torch(context, reversal.restore) else false
      is Reversal.Temporary -> {
        // Its own lease, still owned and unchanged: end it, restoring the previous state. Otherwise leave it.
        val manager = TemporaryModeManager(context)
        val lease = manager.read()
        if (lease == null || lease.id != reversal.leaseId || !TemporaryModePolicy.canRestore(lease, manager.current(lease.kind))) false
        else { manager.end(); true }
      }
    }
  }.getOrDefault(false)
}
