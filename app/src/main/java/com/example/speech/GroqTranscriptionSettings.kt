package com.example.speech

/**
 * The Whisper model Groq uses (Ajustes → Voz e IA → Transcripción). Turbo is the default: it is what Insto used up to
 * 1.46.0, when Groq transcribed well, and the request is the same as then. Large V3 stays selectable on purpose: Groq
 * reports a lower word error rate on its own benchmarks (10,3 % vs 12 %), at about 2,8 times the cost per audio hour
 * and more latency; on this phone's short Spanish orders that is not proven (scripts/voice/compare-whisper.py).
 */
enum class GroqWhisperModel(val id: String, val label: String) {
  TURBO("whisper-large-v3-turbo", "Large V3 Turbo"),
  LARGE_V3("whisper-large-v3", "Large V3");

  companion object {
    val DEFAULT = TURBO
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
