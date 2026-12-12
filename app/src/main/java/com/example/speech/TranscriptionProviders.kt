package com.example.speech

/**
 * The recognizer chosen in Ajustes → Voz e IA → Transcripción, and the chain it means (docs/TRANSCRIPCION-GEMINI.md and
 * docs/TRANSCRIPCION-GEMINI-LIVE.md):
 *
 * - [GEMINI_LIVE] (default): the panel's microphone streams to Gemini Transcribe Live 1 while the person speaks; the
 *   recording itself (and every file: retries, shared audio, the music second hearing) takes the chain of [GEMINI];
 * - [GEMINI]: Gemini Transcribe 1, then Groq Whisper, then the local recognizer;
 * - [GROQ]: Groq Whisper, then the local recognizer: exactly what Insto did before Gemini Transcribe 1;
 * - [LOCAL]: only the phone. Nothing is uploaded, not even when the local model is missing.
 *
 * The local step always depends on «Usar reconocimiento local si falla» and on the installed model, as before. Only
 * an absent preference follows [DEFAULT]: a choice saved before (Gemini Transcribe 1, Groq, Local) is kept.
 */
enum class TranscriptionProvider(val id: String, val label: String) {
  GEMINI_LIVE("gemini_live", "Gemini Live + Transcribe"),
  GEMINI("gemini", "Gemini Transcribe 1"),
  GROQ("groq", "Groq Whisper"),
  LOCAL("local", "Local");

  /** The remote providers tried, in order, for one recording. Empty for [LOCAL]. */
  val remoteChain: List<TranscriptionSource>
    get() = when (this) {
      GEMINI_LIVE, GEMINI -> listOf(TranscriptionSource.GEMINI, TranscriptionSource.GROQ)
      GROQ -> listOf(TranscriptionSource.GROQ)
      LOCAL -> emptyList()
    }

  /** The microphone of the panel streams to Gemini Transcribe Live 1 while the person speaks. */
  val streams: Boolean get() = this == GEMINI_LIVE

  /** Files go to Gemini Transcribe 1 first. */
  val usesGeminiFiles: Boolean get() = this == GEMINI_LIVE || this == GEMINI

  companion object {
    val DEFAULT = GEMINI_LIVE
    fun of(id: String?): TranscriptionProvider = entries.firstOrNull { it.id == id || it.name == id } ?: DEFAULT
  }
}

/** The Centro de salud check of each recognizer. Groq keeps «ai.transcription», its id since before Gemini. */
object TranscriptionHealth {
  const val GEMINI = "ai.transcription_gemini"
  const val GEMINI_LIVE = "ai.transcription_gemini_live"
  /** The active tests ([TranscriptionHealthProbe]) that verify [GEMINI] and [GEMINI_LIVE] with the real model. */
  const val GEMINI_TEST = "ai.transcription_gemini.test"
  const val GEMINI_LIVE_TEST = "ai.transcription_gemini_live.test"
  const val GROQ = "ai.transcription"
  const val LOCAL = "voice.local_transcription"

  fun id(source: TranscriptionSource): String = when (source) {
    TranscriptionSource.GEMINI -> GEMINI
    TranscriptionSource.GEMINI_LIVE -> GEMINI_LIVE
    TranscriptionSource.GROQ -> GROQ
    TranscriptionSource.LOCAL -> LOCAL
  }
}
