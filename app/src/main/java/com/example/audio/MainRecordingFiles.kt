package com.example.audio

/**
 * Names of the main screen's recordings in the shared `voice_notes` folder.
 *
 * The MPEG-4 recordings use the `instinct_main_*.m4a` form: WhatsApp's audio preview can only be verified for Insto's
 * own `instinct_*.m4a` names, so this is what lets the main screen's audio be sent automatically with the same checks
 * as the floating panel. The AMR fallback (`ping_voice_*.3gp`) cannot be verified and is only ever sent by hand.
 * These files are swept by [VoiceRecorderManager] after an hour and, as any `instinct_*` recording, by the floating
 * capture's 24 h sweep; neither sweep touches the other recorder's live files.
 */
object MainRecordingFiles {
  const val PREFIX = "instinct_main_"
  private const val FALLBACK_PREFIX = "ping_voice_"

  fun name(extension: String, nowMillis: Long): String =
    if (extension == "m4a") "$PREFIX$nowMillis.m4a" else "$FALLBACK_PREFIX$nowMillis.$extension"

  /** Only this recorder's own files: the floating capture's `instinct_<digits>.m4a` and speculative copies never match. */
  fun isOwn(name: String): Boolean = name.startsWith(PREFIX) || name.startsWith(FALLBACK_PREFIX)
}
