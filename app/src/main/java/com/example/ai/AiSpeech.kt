package com.example.ai

import com.example.speech.GroqWhisperModel
import com.example.speech.TranscriptionProvider

/**
 * The recognizers under a profile (docs/MODELOS-IA.md). Their chain (Live, Transcribe 1, Whisper, the local model)
 * stays where it always was, in Ajustes › Voz e IA › Transcripción: those settings are the manual choice of
 * Personalizado, so there is one stored value per decision. The other profiles decide it here.
 */
object AiSpeech {
  /** The recognizer the panel uses: the stored one only in Personalizado. */
  fun provider(config: AiModelConfig, stored: TranscriptionProvider): TranscriptionProvider = when (config.profile) {
    AiProfile.CUSTOM -> stored
    AiProfile.AUTO, AiProfile.SMART, AiProfile.FAST -> TranscriptionProvider.DEFAULT
    AiProfile.LOCAL_ONLY -> TranscriptionProvider.LOCAL
  }

  /** Groq's Whisper model: Turbo, the fastest and the default, unless chosen by hand in Personalizado. */
  fun whisper(config: AiModelConfig, stored: GroqWhisperModel): GroqWhisperModel =
    if (config.profile == AiProfile.CUSTOM) stored else GroqWhisperModel.DEFAULT

  /**
   * Whether the phone transcribes when the remote ones fail: always in Solo local (it is the only recognizer), the
   * stored switch otherwise.
   */
  fun localFallback(config: AiModelConfig, stored: Boolean): Boolean = config.profile == AiProfile.LOCAL_ONLY || stored

  /** What a speech function uses, for the center's list. */
  fun plan(function: AiFunction, provider: TranscriptionProvider, whisper: GroqWhisperModel, localFallback: Boolean): AiPlan {
    val whisperModel = if (whisper == GroqWhisperModel.LARGE_V3) AiModelCatalog.WHISPER_V3 else AiModelCatalog.WHISPER_TURBO
    fun of(vararg models: AiModel) = AiPlan(function, models.map { AiStep(it, null) })
    return when (function) {
      AiFunction.FILE_TRANSCRIPTION -> when (provider) {
        TranscriptionProvider.GEMINI_LIVE, TranscriptionProvider.GEMINI -> of(AiModelCatalog.GEMINI_TRANSCRIBE, whisperModel)
        TranscriptionProvider.GROQ -> of(whisperModel)
        TranscriptionProvider.LOCAL -> of(AiModelCatalog.VOSK)
      }
      AiFunction.LIVE_TRANSCRIPTION ->
        if (provider.streams) of(AiModelCatalog.GEMINI_LIVE)
        else AiPlan(function, emptyList(), if (provider == TranscriptionProvider.LOCAL) "El motor elegido es el del teléfono."
          else "El motor elegido transcribe al terminar de hablar.")
      AiFunction.OFFLINE_RECOGNITION ->
        if (localFallback || provider == TranscriptionProvider.LOCAL) of(AiModelCatalog.VOSK)
        else AiPlan(function, emptyList(), "Apagado: «Usar reconocimiento local si falla» está desactivado.")
      else -> error("No es una función de voz: $function")
    }
  }
}
