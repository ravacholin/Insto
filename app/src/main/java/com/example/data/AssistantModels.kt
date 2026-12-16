package com.example.data

enum class AssistantActivationMode(val title: String, val subtitle: String) {
  TAP_CHAT_HOLD_AUDIO(
    title = "Tap = Chat · Hold = Voice Note",
    subtitle = "Press the hotkey once to open the chat; keep it held to record and send on release",
  ),
  DYNAMIC_VOICE_OR_CHAT(
    title = "Dynamic Smart Window (Auto)",
    subtitle = "Silent launch opens chat directly (~2s); speaking or holding records & sends audio automatically",
  ),
  INSTANT_OPEN_CHAT(
    title = "Always Open Chat Directly",
    subtitle = "System assist jumps straight into your WhatsApp contact with no delay",
  ),
  INSTANT_RECORD_AUDIO(
    title = "Always Record Audio Immediately",
    subtitle = "System assist starts recording right away and sends straight to your contact",
  ),
}

enum class OrbHoldBehavior(val title: String, val subtitle: String) {
  PROGRESSIVE_CHAT_THEN_AUDIO(
    title = "Progressive (0–2.5s Chat → 2.5s+ Audio)",
    subtitle = "Tap or hold up to 2.5s to open chat; keep holding longer to record & auto-send audio",
  ),
  INSTANT_HOLD_TO_RECORD(
    title = "Instant (Tap Chat · Hold 0.3s Audio)",
    subtitle = "Quick tap opens chat; holding immediately records audio and sends on release",
  ),
}

enum class WhatsAppFlavor(val label: String, val packageName: String?) {
  AUTO("Auto Detect", null),
  WHATSAPP("WhatsApp", "com.whatsapp"),
  WHATSAPP_BUSINESS("WhatsApp Business", "com.whatsapp.w4b"),
}

enum class VoiceRecordingMode(val label: String, val description: String) {
  NATIVE_WHATSAPP_PTT(
    label = "Native WhatsApp PTT",
    description = "Opens chat and holds WhatsApp's native voice note mic via Accessibility (falls back to audio file if unavailable)",
  ),
  AUDIO_FILE_AUTO_SEND(
    label = "Audio File + Auto-Send",
    description = "Records locally with waveform visualizer and dispatches straight to the contact's JID",
  ),
}

enum class VolumeKeyTrigger(val label: String) {
  DISABLED("Off"),
  VOLUME_DOWN_HOLD("Hold Vol -"),
  VOLUME_UP_HOLD("Hold Vol +"),
}

enum class FloatingPillMode(val label: String) {
  OFF("Off"),
  ALWAYS_ON("Always On"),
  /** Visible, except while an app is in full screen (videos, games, immersive mode). */
  ALWAYS_EXCEPT_FULLSCREEN("Always, except fullscreen"),
}

data class ContextRuleConfig(
  val nightWindowEnabled: Boolean = false,
  val nightStartHour: Int = 21,
  val nightEndHour: Int = 7,
)

enum class PingActionType {
  OPEN_CHAT,
  AUDIO_SENT,
  NATIVE_PTT,
}

data class PinnedContact(
  val displayName: String,
  val phoneNumber: String,
) {
  val initials: String
    get() {
      val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
      return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> "${parts.first().first()}${parts.last().first()}".uppercase()
      }
    }
}

data class PingActionLog(
  val id: String,
  val type: PingActionType,
  val contactName: String,
  val timestampMillis: Long,
  val durationSeconds: Int? = null,
  val statusLabel: String,
)

data class AssistantPreferences(
  val pinnedContact: PinnedContact? = null,
  val activationMode: AssistantActivationMode = AssistantActivationMode.TAP_CHAT_HOLD_AUDIO,
  val orbHoldBehavior: OrbHoldBehavior = OrbHoldBehavior.PROGRESSIVE_CHAT_THEN_AUDIO,
  val preferredFlavor: WhatsAppFlavor = WhatsAppFlavor.AUTO,
  val voiceRecordingMode: VoiceRecordingMode = VoiceRecordingMode.AUDIO_FILE_AUTO_SEND,
  val volumeKeyTrigger: VolumeKeyTrigger = VolumeKeyTrigger.DISABLED,
  val floatingPillMode: FloatingPillMode = FloatingPillMode.OFF,
  val eyesFreeAudioCues: Boolean = true,
  val boomerangReturnEnabled: Boolean = false,
  val hasPromptedMicPermission: Boolean = false,
  val contextRule: ContextRuleConfig = ContextRuleConfig(),
  val recentLogs: List<PingActionLog> = emptyList(),
  val groqVocabularyEnabled: Boolean = true,
  val groqPinnedContactHintsEnabled: Boolean = false,
  /** The Whisper model of Groq's transcription; Turbo by default (as up to 1.46.0), Large V3 selectable. */
  val groqWhisperModel: com.example.speech.GroqWhisperModel = com.example.speech.GroqWhisperModel.DEFAULT,
  /** Let Whisper detect the language instead of asking for Spanish. Off by default. */
  val groqLanguageAuto: Boolean = false,
  /** Ajustes → Voz e IA → Transcripción: Gemini Transcribe 1 (default, then Groq), Groq Whisper or local only. */
  val transcriptionProvider: com.example.speech.TranscriptionProvider = com.example.speech.TranscriptionProvider.DEFAULT,
  /** Ajustes › Voz e IA › Modelos de IA (docs/MODELOS-IA.md): the profile and the manual choice of each function. */
  val aiModels: com.example.ai.AiModelConfig = com.example.ai.AiModelConfig(),
  /** «Transcripción anticipada»: upload the utterance during a pause, before the end of the trailing silence. */
  val earlyTranscriptionEnabled: Boolean = true,
  val openKeyboardWithAssistant: Boolean = true,
  /**
   * «Usar reconocimiento local si Groq falla»: when Groq Whisper or the network fails, the same audio is transcribed
   * on the phone with the Vosk model. On by default; without the downloaded model it does nothing.
   */
  val localTranscriptionFallbackEnabled: Boolean = true,
  /** «Leer respuestas en voz alta» (1.39.0). */
  val answerSpeech: com.example.speech.AnswerSpeechMode = com.example.speech.AnswerSpeechMode.PRIVATE,
  /** «Sugerencias según tus hábitos» (1.39.0): computed on the phone from the panel's journal. */
  val habitSuggestions: Boolean = true,
  /** «No sugerir esto» (1.39.0): the keys of the suggestions the person turned off ([com.example.phone.HabitSuggestions.key]). */
  val habitSuggestionsMuted: Set<String> = emptySet(),
  /** «Seguir escuchando después de responder» (1.40.0). */
  val followUpListening: com.example.phone.FollowUpMode = com.example.phone.FollowUpMode.PRIVATE,
  /** «Mantener para confirmar llamadas, mensajes y borrados» (1.49.0): [com.example.phone.ConfirmHoldPolicy]. */
  val confirmHold: Boolean = true,
) {
  /** What the panel uses under the profile of Modelos de IA: the stored recognizer only in Personalizado. */
  val effectiveTranscriptionProvider: com.example.speech.TranscriptionProvider
    get() = com.example.ai.AiSpeech.provider(aiModels, transcriptionProvider)
  val effectiveWhisperModel: com.example.speech.GroqWhisperModel
    get() = com.example.ai.AiSpeech.whisper(aiModels, groqWhisperModel)
  val effectiveLocalFallback: Boolean
    get() = com.example.ai.AiSpeech.localFallback(aiModels, localTranscriptionFallbackEnabled)
}
