package com.example.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.assistantDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "ping_assist_prefs", produceMigrations = { listOf(RetiredPreferences.migration) })

/**
 * 1.73.0: the driving mode (car mode or Bluetooth audio, with a WhatsApp «contacto de conducción») is gone. Its keys
 * are removed once, before the first read, and the pill's «only in the car or with Bluetooth» becomes «off» (what it
 * did without either). Every other key is left exactly as it was. Idempotent: with nothing retired, nothing is written.
 */
internal object RetiredPreferences {
  const val PILL_KEY = "floating_pill_mode"
  const val RETIRED_PILL_MODE = "CAR_OR_BLUETOOTH_ONLY"
  // Never read again, and not part of a backup.
  private val booleanKey = booleanPreferencesKey("car_bt_auto_voice")
  private val stringKeys = listOf(stringPreferencesKey("driving_contact_name"), stringPreferencesKey("driving_contact_phone"))
  private val pillKey = stringPreferencesKey(PILL_KEY)

  fun needed(prefs: Preferences): Boolean =
    booleanKey in prefs || stringKeys.any { it in prefs } || prefs[pillKey] == RETIRED_PILL_MODE

  fun apply(prefs: Preferences): Preferences {
    if (!needed(prefs)) return prefs
    val out = prefs.toMutablePreferences()
    out.remove(booleanKey)
    stringKeys.forEach { out.remove(it) }
    if (out[pillKey] == RETIRED_PILL_MODE) out[pillKey] = FloatingPillMode.OFF.name
    return out.toPreferences()
  }

  val migration = object : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = needed(currentData)
    override suspend fun migrate(currentData: Preferences) = apply(currentData)
    override suspend fun cleanUp() = Unit
  }
}

class AssistantPreferencesRepository(private val context: Context) {

  private object Keys {
    val CONTACT_NAME = stringPreferencesKey("contact_name")
    val CONTACT_PHONE = stringPreferencesKey("contact_phone")
    val ACTIVATION_MODE = stringPreferencesKey("activation_mode")
    val ORB_HOLD_BEHAVIOR = stringPreferencesKey("orb_hold_behavior")
    val WHATSAPP_FLAVOR = stringPreferencesKey("whatsapp_flavor")
    val VOICE_RECORDING_MODE = stringPreferencesKey("voice_recording_mode")
    val VOLUME_KEY_TRIGGER = stringPreferencesKey("volume_key_trigger")
    val FLOATING_PILL_MODE = stringPreferencesKey("floating_pill_mode")
    val EYES_FREE_CUES = booleanPreferencesKey("eyes_free_cues")
    val BOOMERANG_RETURN = booleanPreferencesKey("boomerang_return")
    val MIC_PROMPTED_ONCE = booleanPreferencesKey("mic_prompted_once")
    val NIGHT_WINDOW_ENABLED = booleanPreferencesKey("night_window_enabled")
    val NIGHT_START_HOUR = intPreferencesKey("night_start_hour")
    val NIGHT_END_HOUR = intPreferencesKey("night_end_hour")
    val GROQ_VOCABULARY = booleanPreferencesKey("groq_vocabulary")
    val GROQ_PINNED_CONTACT_HINTS = booleanPreferencesKey("groq_pinned_contact_hints")
    /**
     * The Whisper model chosen in Ajustes. Not `groq_whisper_model`, the key of #177/#178: Large V3 was their
     * preselected default, so a value saved there may not have been a real choice. That key is left as it was (never
     * deleted) and no longer read: everyone starts again on Turbo, the model of 1.46.0, and Large V3 is chosen again
     * on purpose.
     */
    val GROQ_WHISPER_MODEL = stringPreferencesKey("groq_whisper_model_choice")
    val GROQ_LANGUAGE_AUTO = booleanPreferencesKey("groq_language_auto")
    val TRANSCRIPTION_PROVIDER = stringPreferencesKey("transcription_provider")
    /** Modelos de IA (docs/MODELOS-IA.md): profile and manual choices, JSON by stable ids ([AiModelConfig.encode]). */
    val AI_MODELS = stringPreferencesKey("ai_models")
    val EARLY_TRANSCRIPTION = booleanPreferencesKey("early_transcription")
    val OPEN_KEYBOARD_WITH_ASSISTANT = booleanPreferencesKey("open_keyboard_with_assistant")
    val LOCAL_TRANSCRIPTION_FALLBACK = booleanPreferencesKey("local_transcription_fallback")
    val ANSWER_SPEECH = stringPreferencesKey("answer_speech")
    val FOLLOW_UP_LISTENING = stringPreferencesKey("follow_up_listening")
    val HABIT_SUGGESTIONS = booleanPreferencesKey("habit_suggestions")
    val HABIT_SUGGESTIONS_MUTED = stringPreferencesKey("habit_suggestions_muted")
    val CONFIRM_HOLD = booleanPreferencesKey("confirm_hold")
    val RECENT_LOGS = stringPreferencesKey("recent_logs_json")
  }

  val preferencesFlow: Flow<AssistantPreferences> =
    context.assistantDataStore.data.map { prefs -> mapPreferences(prefs) }

  suspend fun getCurrentPreferences(): AssistantPreferences = preferencesFlow.first()

  suspend fun savePinnedContact(displayName: String, phoneNumber: String) {
    val trimmedName = displayName.trim().ifEmpty { phoneNumber.trim() }
    val trimmedPhone = phoneNumber.trim()
    context.assistantDataStore.edit { prefs ->
      prefs[Keys.CONTACT_NAME] = trimmedName
      prefs[Keys.CONTACT_PHONE] = trimmedPhone
    }
  }

  suspend fun clearPinnedContact() {
    context.assistantDataStore.edit { prefs ->
      prefs.remove(Keys.CONTACT_NAME)
      prefs.remove(Keys.CONTACT_PHONE)
    }
  }

  suspend fun setActivationMode(mode: AssistantActivationMode) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.ACTIVATION_MODE] = mode.name }
  }

  suspend fun setOrbHoldBehavior(behavior: OrbHoldBehavior) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.ORB_HOLD_BEHAVIOR] = behavior.name }
  }

  suspend fun setPreferredFlavor(flavor: WhatsAppFlavor) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.WHATSAPP_FLAVOR] = flavor.name }
  }

  suspend fun setVoiceRecordingMode(mode: VoiceRecordingMode) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.VOICE_RECORDING_MODE] = mode.name }
  }

  suspend fun setVolumeKeyTrigger(trigger: VolumeKeyTrigger) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.VOLUME_KEY_TRIGGER] = trigger.name }
  }

  suspend fun setFloatingPillMode(mode: FloatingPillMode) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.FLOATING_PILL_MODE] = mode.name }
  }

  suspend fun setEyesFreeAudioCues(enabled: Boolean) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.EYES_FREE_CUES] = enabled }
  }

  suspend fun setBoomerangReturn(enabled: Boolean) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.BOOMERANG_RETURN] = enabled }
  }

  suspend fun markMicPermissionPrompted() {
    context.assistantDataStore.edit { prefs -> prefs[Keys.MIC_PROMPTED_ONCE] = true }
  }

  suspend fun setNightWindowEnabled(enabled: Boolean) {
    context.assistantDataStore.edit { prefs -> prefs[Keys.NIGHT_WINDOW_ENABLED] = enabled }
  }

  suspend fun setGroqVocabularyEnabled(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.GROQ_VOCABULARY] = enabled }
  }

  suspend fun setGroqWhisperModel(model: com.example.speech.GroqWhisperModel) {
    context.assistantDataStore.edit { it[Keys.GROQ_WHISPER_MODEL] = model.name }
  }

  suspend fun setGroqLanguageAuto(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.GROQ_LANGUAGE_AUTO] = enabled }
  }

  suspend fun setTranscriptionProvider(provider: com.example.speech.TranscriptionProvider) {
    context.assistantDataStore.edit { it[Keys.TRANSCRIPTION_PROVIDER] = provider.name }
  }

  /** Modelos de IA: the whole configuration at once, so profile and choices never disagree. */
  suspend fun setAiModels(config: com.example.ai.AiModelConfig) {
    context.assistantDataStore.edit { it[Keys.AI_MODELS] = config.copy(explicit = true).encode() }
  }

  /** «Restaurar configuración recomendada»: Automático and no manual choice. The recognizer's own settings stay. */
  suspend fun resetAiModels() {
    context.assistantDataStore.edit { it[Keys.AI_MODELS] = com.example.ai.AiModelConfig(explicit = true).encode() }
  }

  /** «Restaurar valores de transcripción»: provider, model, language and vocabulary switch back to their defaults. */
  suspend fun resetGroqTranscription() {
    context.assistantDataStore.edit {
      it.remove(Keys.TRANSCRIPTION_PROVIDER)
      it.remove(Keys.GROQ_WHISPER_MODEL)
      it.remove(Keys.GROQ_LANGUAGE_AUTO)
      it.remove(Keys.GROQ_VOCABULARY)
    }
  }

  suspend fun setEarlyTranscriptionEnabled(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.EARLY_TRANSCRIPTION] = enabled }
  }

  suspend fun setOpenKeyboardWithAssistant(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.OPEN_KEYBOARD_WITH_ASSISTANT] = enabled }
  }

  suspend fun setLocalTranscriptionFallbackEnabled(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.LOCAL_TRANSCRIPTION_FALLBACK] = enabled }
  }

  suspend fun setAnswerSpeech(mode: com.example.speech.AnswerSpeechMode) {
    context.assistantDataStore.edit { it[Keys.ANSWER_SPEECH] = mode.name }
  }

  suspend fun setFollowUpListening(mode: com.example.phone.FollowUpMode) {
    context.assistantDataStore.edit { it[Keys.FOLLOW_UP_LISTENING] = mode.name }
  }

  suspend fun setConfirmHold(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.CONFIRM_HOLD] = enabled }
  }

  suspend fun setHabitSuggestions(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.HABIT_SUGGESTIONS] = enabled }
    // Insto Ambient (1.47.0) follows the same switch: off, it stops learning at once.
    com.example.ambient.AmbientStore.setEnabled(context, enabled)
  }

  /** «No sugerir esto»: kept on the phone and in backups (only the keys, never the journal). */
  suspend fun muteHabitSuggestion(key: String) {
    context.assistantDataStore.edit { prefs ->
      val muted = com.example.phone.HabitSuggestions.decodeMuted(prefs[Keys.HABIT_SUGGESTIONS_MUTED]) + key
      prefs[Keys.HABIT_SUGGESTIONS_MUTED] = com.example.phone.HabitSuggestions.encodeMuted(muted)
    }
  }

  suspend fun clearMutedHabitSuggestions() {
    context.assistantDataStore.edit { it.remove(Keys.HABIT_SUGGESTIONS_MUTED) }
  }

  suspend fun setGroqPinnedContactHintsEnabled(enabled: Boolean) {
    context.assistantDataStore.edit { it[Keys.GROQ_PINNED_CONTACT_HINTS] = enabled }
  }

  suspend fun appendActionLog(entry: PingActionLog) {
    context.assistantDataStore.edit { prefs ->
      val current = decodeLogs(prefs[Keys.RECENT_LOGS])
      val updated = (listOf(entry) + current).take(MAX_LOG_ENTRIES)
      prefs[Keys.RECENT_LOGS] = encodeLogs(updated)
    }
  }

  suspend fun clearLogs() {
    context.assistantDataStore.edit { prefs -> prefs.remove(Keys.RECENT_LOGS) }
  }

  /**
   * The configuration values present now, by stable backup name (the DataStore name). Absent keys use their defaults
   * and are not listed. Logs and the microphone-prompt state are never part of a backup.
   */
  suspend fun backupValues(): Map<String, Any> {
    val prefs = context.assistantDataStore.data.first()
    return buildMap {
      for ((name, type) in BACKUP_KEYS) {
        val value: Any? = when (type) {
          BackupType.STRING -> prefs[stringPreferencesKey(name)]
          BackupType.BOOLEAN -> prefs[booleanPreferencesKey(name)]
          BackupType.INT -> prefs[intPreferencesKey(name)]
        }
        if (value != null) put(name, value)
      }
    }
  }

  /** Writes validated backup values and removes [remove] in a single DataStore transaction. */
  suspend fun restoreBackupValues(set: Map<String, Any>, remove: Set<String>) {
    require((set.keys + remove).all { it in BACKUP_KEYS })
    context.assistantDataStore.edit { prefs ->
      for (name in remove) when (BACKUP_KEYS.getValue(name)) {
        BackupType.STRING -> prefs.remove(stringPreferencesKey(name))
        BackupType.BOOLEAN -> prefs.remove(booleanPreferencesKey(name))
        BackupType.INT -> prefs.remove(intPreferencesKey(name))
      }
      for ((name, value) in set) when (BACKUP_KEYS.getValue(name)) {
        BackupType.STRING -> prefs[stringPreferencesKey(name)] = value as String
        BackupType.BOOLEAN -> prefs[booleanPreferencesKey(name)] = value as Boolean
        BackupType.INT -> prefs[intPreferencesKey(name)] = value as Int
      }
    }
  }

  enum class BackupType { STRING, BOOLEAN, INT }

  companion object {
    private const val MAX_LOG_ENTRIES = 12

    /** Stable names and types of the user configuration a backup carries. */
    val BACKUP_KEYS: Map<String, BackupType> = linkedMapOf(
      "contact_name" to BackupType.STRING, "contact_phone" to BackupType.STRING,
      "activation_mode" to BackupType.STRING, "orb_hold_behavior" to BackupType.STRING,
      "whatsapp_flavor" to BackupType.STRING, "voice_recording_mode" to BackupType.STRING,
      "volume_key_trigger" to BackupType.STRING, "floating_pill_mode" to BackupType.STRING,
      "eyes_free_cues" to BackupType.BOOLEAN, "boomerang_return" to BackupType.BOOLEAN,
      "night_window_enabled" to BackupType.BOOLEAN,
      "night_start_hour" to BackupType.INT, "night_end_hour" to BackupType.INT,
      "groq_vocabulary" to BackupType.BOOLEAN, "groq_pinned_contact_hints" to BackupType.BOOLEAN,
      "groq_whisper_model_choice" to BackupType.STRING, "groq_language_auto" to BackupType.BOOLEAN,
      "transcription_provider" to BackupType.STRING, "ai_models" to BackupType.STRING,
      "open_keyboard_with_assistant" to BackupType.BOOLEAN,
      "early_transcription" to BackupType.BOOLEAN, "local_transcription_fallback" to BackupType.BOOLEAN,
      "answer_speech" to BackupType.STRING, "habit_suggestions" to BackupType.BOOLEAN,
      "habit_suggestions_muted" to BackupType.STRING, "follow_up_listening" to BackupType.STRING,
      "confirm_hold" to BackupType.BOOLEAN,
    )
  }

  /**
   * The model configuration, published to [com.example.ai.AiModelCenter] at every read. An installation that never
   * saved one and had chosen a recognizer or a Whisper model by hand starts in Personalizado, so updating changes
   * nothing it uses.
   */
  private fun aiModels(prefs: Preferences): com.example.ai.AiModelConfig {
    val legacyCustom = prefs[Keys.TRANSCRIPTION_PROVIDER]?.let {
      com.example.speech.TranscriptionProvider.of(it) != com.example.speech.TranscriptionProvider.DEFAULT
    } == true || com.example.speech.GroqWhisperModel.of(prefs[Keys.GROQ_WHISPER_MODEL]) != com.example.speech.GroqWhisperModel.DEFAULT
    return com.example.ai.AiModelConfig.decode(prefs[Keys.AI_MODELS], legacyCustom)
      .also(com.example.ai.AiModelCenter::publish)
  }

  private fun mapPreferences(prefs: Preferences): AssistantPreferences {
    val name = prefs[Keys.CONTACT_NAME]
    val phone = prefs[Keys.CONTACT_PHONE]
    val contact =
      if (!phone.isNullOrBlank()) {
        PinnedContact(
          displayName = name?.takeIf { it.isNotBlank() } ?: phone,
          phoneNumber = phone,
        )
      } else {
        null
      }

    val mode =
      prefs[Keys.ACTIVATION_MODE]?.let { raw ->
        runCatching { AssistantActivationMode.valueOf(raw) }.getOrNull()
      } ?: AssistantActivationMode.TAP_CHAT_HOLD_AUDIO

    val orbBehavior =
      prefs[Keys.ORB_HOLD_BEHAVIOR]?.let { raw ->
        runCatching { OrbHoldBehavior.valueOf(raw) }.getOrNull()
      } ?: OrbHoldBehavior.PROGRESSIVE_CHAT_THEN_AUDIO

    val flavor =
      prefs[Keys.WHATSAPP_FLAVOR]?.let { raw ->
        runCatching { WhatsAppFlavor.valueOf(raw) }.getOrNull()
      } ?: WhatsAppFlavor.AUTO

    val voiceMode =
      prefs[Keys.VOICE_RECORDING_MODE]?.let { raw ->
        runCatching { VoiceRecordingMode.valueOf(raw) }.getOrNull()
      } ?: VoiceRecordingMode.AUDIO_FILE_AUTO_SEND

    val volumeTrigger =
      prefs[Keys.VOLUME_KEY_TRIGGER]?.let { raw ->
        runCatching { VolumeKeyTrigger.valueOf(raw) }.getOrNull()
      } ?: VolumeKeyTrigger.DISABLED

    val pillMode =
      prefs[Keys.FLOATING_PILL_MODE]?.let { raw ->
        runCatching { FloatingPillMode.valueOf(raw) }.getOrNull()
      } ?: FloatingPillMode.OFF

    val contextRule =
      ContextRuleConfig(
        nightWindowEnabled = prefs[Keys.NIGHT_WINDOW_ENABLED] ?: false,
        nightStartHour = prefs[Keys.NIGHT_START_HOUR] ?: 21,
        nightEndHour = prefs[Keys.NIGHT_END_HOUR] ?: 7,
      )

    return AssistantPreferences(
      pinnedContact = contact,
      activationMode = mode,
      orbHoldBehavior = orbBehavior,
      preferredFlavor = flavor,
      voiceRecordingMode = voiceMode,
      volumeKeyTrigger = volumeTrigger,
      floatingPillMode = pillMode,
      eyesFreeAudioCues = prefs[Keys.EYES_FREE_CUES] ?: true,
      boomerangReturnEnabled = prefs[Keys.BOOMERANG_RETURN] ?: false,
      hasPromptedMicPermission = prefs[Keys.MIC_PROMPTED_ONCE] ?: false,
      contextRule = contextRule,
      recentLogs = decodeLogs(prefs[Keys.RECENT_LOGS]),
      groqVocabularyEnabled = prefs[Keys.GROQ_VOCABULARY] ?: true,
      groqPinnedContactHintsEnabled = prefs[Keys.GROQ_PINNED_CONTACT_HINTS] ?: false,
      groqWhisperModel = com.example.speech.GroqWhisperModel.of(prefs[Keys.GROQ_WHISPER_MODEL]),
      groqLanguageAuto = prefs[Keys.GROQ_LANGUAGE_AUTO] ?: false,
      transcriptionProvider = com.example.speech.TranscriptionProvider.of(prefs[Keys.TRANSCRIPTION_PROVIDER]),
      aiModels = aiModels(prefs),
      earlyTranscriptionEnabled = prefs[Keys.EARLY_TRANSCRIPTION] ?: true,
      openKeyboardWithAssistant = prefs[Keys.OPEN_KEYBOARD_WITH_ASSISTANT] ?: true,
      localTranscriptionFallbackEnabled = prefs[Keys.LOCAL_TRANSCRIPTION_FALLBACK] ?: true,
      answerSpeech = com.example.speech.AnswerSpeechMode.of(prefs[Keys.ANSWER_SPEECH]),
      followUpListening = com.example.phone.FollowUpMode.of(prefs[Keys.FOLLOW_UP_LISTENING]),
      habitSuggestions = prefs[Keys.HABIT_SUGGESTIONS] ?: true,
      habitSuggestionsMuted = com.example.phone.HabitSuggestions.decodeMuted(prefs[Keys.HABIT_SUGGESTIONS_MUTED]),
      confirmHold = prefs[Keys.CONFIRM_HOLD] ?: true,
    )
  }

  private fun encodeLogs(logs: List<PingActionLog>): String {
    val array = JSONArray()
    logs.forEach { log ->
      val obj =
        JSONObject().apply {
          put("id", log.id)
          put("type", log.type.name)
          put("contactName", log.contactName)
          put("timestampMillis", log.timestampMillis)
          if (log.durationSeconds != null) {
            put("durationSeconds", log.durationSeconds)
          }
          put("statusLabel", log.statusLabel)
        }
      array.put(obj)
    }
    return array.toString()
  }

  private fun decodeLogs(raw: String?): List<PingActionLog> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
          for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val type =
              runCatching { PingActionType.valueOf(obj.getString("type")) }.getOrNull()
                ?: continue
            add(
              PingActionLog(
                id = obj.getString("id"),
                type = type,
                contactName = obj.getString("contactName"),
                timestampMillis = obj.getLong("timestampMillis"),
                durationSeconds =
                  if (obj.has("durationSeconds") && !obj.isNull("durationSeconds")) {
                    obj.getInt("durationSeconds")
                  } else {
                    null
                  },
                statusLabel = obj.optString("statusLabel", ""),
              )
            )
          }
        }
      }
      .getOrDefault(emptyList())
  }

}
