package com.example.speech

import java.io.File

/**
 * Speech to text on the phone, used only as a fallback of Groq ([FallbackAudioTranscriber]). One open-vocabulary
 * pass over the same recording; never a second pass, never a new recording.
 */
interface LocalTranscriber {
  /** The model is installed with all its files. Cheap: no load, no decoding. */
  fun isReady(): Boolean

  /** Throws [LocalTranscriptionException] when no text can be produced; respects cancellation. */
  suspend fun transcribe(file: File): LocalTranscription
}

data class LocalTranscription(
  val text: String,
  val confidence: WordConfidence,
  /** Time spent loading the model for this call; null when it was already in memory. */
  val modelLoadMillis: Long? = null,
)

class LocalTranscriptionException(val kind: Kind, message: String) : Exception(message) {
  enum class Kind(val id: String) {
    /** The model is not installed or its files are incomplete. */
    NOT_INSTALLED("not_installed"),
    /** The native model could not be loaded. */
    MODEL_LOAD("model_load"),
    /** The recording is longer than the local limits: kept, never cut silently. */
    TOO_LONG("too_long"),
    /** Not the AAC 16 kHz mono recording of the panel, or unreadable. */
    UNSUPPORTED_AUDIO("unsupported_audio"),
    /** Decoding did not finish within its deadline. */
    TIMEOUT("timeout"),
    /** Decoded, but no word was recognized. */
    NO_SPEECH("no_speech"),
  }

  companion object {
    fun notInstalled() = LocalTranscriptionException(Kind.NOT_INSTALLED,
      "El reconocimiento local no está instalado. Podés descargarlo en Voz e IA → Transcripción.")
    fun tooLong(maxSeconds: Long) = LocalTranscriptionException(Kind.TOO_LONG,
      "El audio es demasiado largo para el reconocimiento local (máximo $maxSeconds s). Se conserva para reintentar con Groq.")
    fun noSpeech() = LocalTranscriptionException(Kind.NO_SPEECH,
      "El reconocimiento local no entendió el audio. Se conserva para reintentar.")
  }
}

/**
 * Limits of one local decoding. The panel's recordings are AAC at 16 kHz mono, so [maxAudioMillis] of audio is at
 * most [maxPcmBytes] of 16-bit PCM. The decoding deadline grows with the audio: [baseDecodeMillis] plus
 * [decodeMillisPerAudioSecond] per second. The values are generous estimates, not measurements on a phone: see
 * docs/TRANSCRIPCION-RESPALDO.md.
 */
data class PcmLimits(
  val maxAudioMillis: Long = 30_000,
  val baseDecodeMillis: Long = 4_000,
  val decodeMillisPerAudioSecond: Long = 600,
) {
  val maxPcmBytes: Int get() = (maxAudioMillis * SAMPLE_RATE / 1000 * 2 + 64_000).toInt()

  fun decodeDeadlineMillis(audioMillis: Long?): Long =
    baseDecodeMillis + (audioMillis ?: maxAudioMillis).coerceIn(0, maxAudioMillis) / 1000 * decodeMillisPerAudioSecond

  companion object {
    const val SAMPLE_RATE = 16_000
  }
}
