package com.example.speech

/**
 * The Whisper model Groq uses (Ajustes → Voz e IA → Transcripción). Groq's speech-to-text page (checked 2026-12-07):
 * Large V3 has the lower word error rate (10,3 % vs 12 %) and costs about 2,8 times as much per audio hour; Turbo is
 * the best price-performance. Both bill at least 10 s per request.
 */
enum class GroqWhisperModel(val id: String, val label: String) {
  LARGE_V3("whisper-large-v3", "Large V3"),
  TURBO("whisper-large-v3-turbo", "Large V3 Turbo");

  companion object {
    val DEFAULT = LARGE_V3
    fun of(id: String?): GroqWhisperModel = entries.firstOrNull { it.id == id || it.name == id } ?: DEFAULT
  }
}

/**
 * What each Groq transcription request asks for besides the audio and the prompt. [language] null lets Whisper
 * detect it; «es» is the default (Groq: supplying it improves accuracy and latency).
 */
data class GroqTranscriptionSettings(
  val model: GroqWhisperModel = GroqWhisperModel.DEFAULT,
  val language: String? = SPANISH,
) {
  companion object {
    const val SPANISH = "es"
    fun of(model: GroqWhisperModel, autoLanguage: Boolean) =
      GroqTranscriptionSettings(model, if (autoLanguage) null else SPANISH)
  }
}
