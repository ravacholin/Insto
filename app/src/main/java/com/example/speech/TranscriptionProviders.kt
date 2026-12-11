package com.example.speech

/**
 * The recognizer chosen in Ajustes → Voz e IA → Transcripción, and the chain it means (docs/TRANSCRIPCION-GEMINI.md):
 *
 * - [GEMINI] (default): Gemini Transcribe 1, then Groq Whisper, then the local recognizer;
 * - [GROQ]: Groq Whisper, then the local recognizer: exactly what Insto did before Gemini Transcribe 1;
 * - [LOCAL]: only the phone. Nothing is uploaded, not even when the local model is missing.
 *
 * The local step always depends on «Usar reconocimiento local si falla» and on the installed model, as before.
 * A future streaming provider (Gemini Transcribe Live 1) would be another value here and another
 * [RemoteTranscriptionProvider] of the chain for the final audio; it is not implemented.
 */
enum class TranscriptionProvider(val id: String, val label: String) {
  GEMINI("gemini", "Gemini Transcribe 1"),
  GROQ("groq", "Groq Whisper"),
  LOCAL("local", "Local");

  /** The remote providers tried, in order, for one recording. Empty for [LOCAL]. */
  val remoteChain: List<TranscriptionSource>
    get() = when (this) {
      GEMINI -> listOf(TranscriptionSource.GEMINI, TranscriptionSource.GROQ)
      GROQ -> listOf(TranscriptionSource.GROQ)
      LOCAL -> emptyList()
    }

  companion object {
    val DEFAULT = GEMINI
    fun of(id: String?): TranscriptionProvider = entries.firstOrNull { it.id == id || it.name == id } ?: DEFAULT
  }
}

/** The Centro de salud check of each recognizer. Groq keeps «ai.transcription», its id since before Gemini. */
object TranscriptionHealth {
  const val GEMINI = "ai.transcription_gemini"
  const val GROQ = "ai.transcription"
  const val LOCAL = "voice.local_transcription"

  fun id(source: TranscriptionSource): String = when (source) {
    TranscriptionSource.GEMINI -> GEMINI
    TranscriptionSource.GROQ -> GROQ
    TranscriptionSource.LOCAL -> LOCAL
  }
}
