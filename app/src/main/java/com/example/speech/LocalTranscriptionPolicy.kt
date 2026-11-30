package com.example.speech

import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.VolumeOp

/**
 * When a command whose text came from the local recognizer runs at once, and when it first shows the recognized text
 * and asks for confirmation. Pure, so it is tested without Android.
 *
 * There is no global threshold that rejects a transcription: with an open vocabulary it would reject almost every
 * request with a name. Instead:
 * - a sensitive command (messages, calls, sharing, files, calendar changes, shortcuts, routines, Instinct's
 *   capabilities) always asks first;
 * - a command with parameters (names, quantities, times) asks when a word was uncertain ([lowWord]) or the request
 *   as a whole was ([lowMean]);
 * - a simple, fixed command (flashlight, volume up, media, stopwatch, battery…) runs at once unless the whole request
 *   was very uncertain.
 * The existing confirmations of each command (a WhatsApp message, a temporary mode) still apply after this one.
 * The thresholds are first estimates, not measured on real speech: see docs/TRANSCRIPCION-RESPALDO.md.
 */
object LocalTranscriptionPolicy {
  /** Below this, a single word (usually the name or number) is doubtful. */
  const val LOW_WORD = 0.55
  /** Below this mean, the request as a whole is doubtful. */
  const val LOW_MEAN = 0.75
  /** Below this mean, even a fixed command asks. */
  const val VERY_LOW_MEAN = 0.5

  enum class Decision { EXECUTE, CONFIRM }

  fun decide(command: PhoneCommand, confidence: WordConfidence?): Decision {
    if (sensitive(command)) return Decision.CONFIRM
    val mean = confidence?.mean
    val min = confidence?.min
    // No confidence at all (the recognizer gave none): treat as uncertain.
    if (mean == null || min == null) return if (hasParameters(command)) Decision.CONFIRM else Decision.EXECUTE
    return when {
      hasParameters(command) && (min < LOW_WORD || mean < LOW_MEAN) -> Decision.CONFIRM
      mean < VERY_LOW_MEAN -> Decision.CONFIRM
      else -> Decision.EXECUTE
    }
  }

  /** An effect outside the phone, or one hard to undo. */
  fun sensitive(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Dial, is PhoneCommand.CalendarEvent, is PhoneCommand.SavePlace -> true
    is PhoneCommand.Platform -> command.action in SENSITIVE_ACTIONS
    else -> false
  }

  /** Carries a name, a quantity or a time the recognizer may have misheard. */
  fun hasParameters(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Timer, is PhoneCommand.Alarm, is PhoneCommand.TemporaryMode, is PhoneCommand.Navigate,
    is PhoneCommand.MapSearch, is PhoneCommand.YouTubeSearch, is PhoneCommand.SpotifySearch,
    is PhoneCommand.MusicSearch, is PhoneCommand.OpenApp -> true
    is PhoneCommand.Volume -> command.operation == VolumeOp.SET
    is PhoneCommand.Platform -> command.argument != null || command.percent != null || command.content != null
    else -> false
  }

  private val SENSITIVE_ACTIONS = setOf(
    PlatformAction.CALL_DIRECT, PlatformAction.MESSAGE_SEND, PlatformAction.TEXT_SHARE, PlatformAction.FILE_SHARE,
    PlatformAction.FILE_RENAME, PlatformAction.FILE_COPY, PlatformAction.FILE_MOVE, PlatformAction.FILE_DELETE,
    PlatformAction.CALENDAR_UPDATE, PlatformAction.CALENDAR_DELETE, PlatformAction.ROUTINE_RUN,
    PlatformAction.ROUTINE_IMPORT, PlatformAction.EXECUTE_APP_SHORTCUT, PlatformAction.INSTINCT_CAPABILITY,
    PlatformAction.NOTIFICATION_DISMISS, PlatformAction.CAPTURE_PHOTO, PlatformAction.CAPTURE_VIDEO,
    PlatformAction.CAPTURE_AUDIO,
  )
}
