package com.example.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.core.net.toUri
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.phone.*
import com.example.speech.AudioTranscriber
import com.example.speech.GroqKeyStore
import com.example.speech.GroqTranscriber
import com.example.speech.TranscriptionException
import com.example.speech.VocabularyHintProvider
import com.example.assist.AssistantRoleHelper
import com.example.assist.PingAssistWidgetProvider
import com.example.assist.PingAutoSendAccessibilityService
import com.example.assist.ShortcutHelper
import com.example.audio.EyesFreeFeedbackManager
import com.example.assist.ScreenCapture
import com.example.assist.ScreenshotFiles
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceLatency
import com.example.audio.VoiceLatencyStage
import com.example.audio.VoiceSessionPolicy
import com.example.audio.VoiceRecorderManager
import com.example.context.SharedTextContext
import com.example.context.ContextRoutingEngine
import com.example.context.EffectiveContextRoute
import com.example.data.AssistantActivationMode
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.data.LearnedPhraseStore
import com.example.data.PhraseTeaching
import com.example.data.PhraseVoiceCommand
import com.example.data.PhraseVoiceCommands
import com.example.data.FloatingPillMode
import com.example.data.OrbHoldBehavior
import com.example.data.PingActionLog
import com.example.data.PingActionType
import com.example.data.VoiceRecordingMode
import com.example.data.VolumeKeyTrigger
import com.example.data.WhatsAppFlavor
import com.example.whatsapp.DispatchResult
import com.example.whatsapp.InstalledWhatsAppInfo
import com.example.whatsapp.WhatsAppDispatcher
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface RecordingUiState {
  data object Idle : RecordingUiState

  /** Hotkey is down but not long enough yet to know whether it is a tap or a hold. */
  data object HoldPending : RecordingUiState

  data class ListeningWindow(
    val elapsedMs: Long,
    val windowMs: Long,
    val speechEnergy: Float,
  ) : RecordingUiState

  data class Recording(
    val elapsedMs: Long,
    val amplitudes: List<Float>,
    val isLockedHandsFree: Boolean,
  ) : RecordingUiState

  data object Sending : RecordingUiState
}

data class SystemIntegrationState(
  val isDefaultAssistant: Boolean = false,
  val isAutoSendEnabled: Boolean = false,
  /** Accessibility is on but bound without «canTakeScreenshot»: Android grants it after turning the service off and on. */
  val needsAccessibilityReactivation: Boolean = false,
  val installedWhatsApp: InstalledWhatsAppInfo = InstalledWhatsAppInfo(false, false),
)

data class PingAssistUiState(
  val preferences: AssistantPreferences = AssistantPreferences(),
  val effectiveRoute: EffectiveContextRoute =
    EffectiveContextRoute(
      contact = null,
      activationMode = AssistantActivationMode.TAP_CHAT_HOLD_AUDIO,
      activeContextLabel = null,
      isCarOrBluetoothActive = false,
      connectedAudioDeviceName = null,
    ),
  val recordingState: RecordingUiState = RecordingUiState.Idle,
  val systemState: SystemIntegrationState = SystemIntegrationState(),
  val statusBanner: String? = null,
  val isBannerError: Boolean = false,
)

enum class FloatingMode { IDLE, LISTENING, RECORDING, TYPING, SENDING, AUDIO_READY }

data class FloatingAttachment(val uri: android.net.Uri, val name: String, val mimeType: String)

/** The panel's row for requests kept without Internet ([com.example.phone.PendingRequestStore]); [id] is the oldest. */
data class PendingRequestRow(val id: String, val text: String)

data class FloatingAssistantState(
  val mode: FloatingMode = FloatingMode.IDLE,
  val text: String = "",
  val focusRequest: Long? = null,
  val sourceContext: SharedTextContext? = null,
  val voiceLatency: VoiceLatency? = null,
  val contactName: String = "${com.example.phone.AgentIdentity.current}",
  val attachment: FloatingAttachment? = null,
  val elapsedMs: Long = 0,
  val amplitude: Float = 0f,
  val error: String? = null,
  val status: String? = null,
  val transcript: String? = null,
  /**
   * Gemini Transcribe Live 1's text while the person speaks (final segments and the provisional rest). Display only:
   * never interpreted, sent or run; the single final transcription becomes [transcript].
   */
  val liveTranscript: com.example.speech.LivePartial? = null,
  val needsGroqKey: Boolean = false,
  val needsCamera: Boolean = false,
  val needsContacts: Boolean = false,
  val needsCalendarRead: Boolean = false,
  val needsWeatherLocation: Boolean = false,
  val needsNotifications: Boolean = false,
  val geminiConfigured: Boolean = false,
  val geminiEnabled: Boolean = false,
  val contactOptions: List<ContactOption> = emptyList(),
  val needsConfirmation: Boolean = false,
  /**
   * «Mantener para confirmar» (1.49.0): this confirmation is risky ([com.example.phone.ConfirmHoldPolicy]) and the
   * switch is on, so its button asks to hold. Set with [needsConfirmation] and cleared wherever it is.
   */
  val confirmHold: Boolean = false,
  val needsWhatsAppAccessibility: Boolean = false,
  val appOptions: List<AppOption> = emptyList(),
  val phoneActionCompletion: String? = null,
  val deciding: Boolean = false,
  val queryPreview: Boolean = false,
  /**
   * A voice request the phone did not take as one of its actions: its transcript, while the panel asks whether to
   * send that text to Instinct, send the original audio instead, or edit the text first. Null otherwise.
   */
  val instinctChoice: String? = null,
  /**
   * The [instinctChoice] was shown before Gemini answered and Gemini is still checking whether the request is a
   * phone action. The buttons work meanwhile; the card only says so in a discreet line.
   */
  val instinctChecking: Boolean = false,
  /**
   * Why the request was not taken as a phone action, when an interpretation said so (shown in grey under the
   * [instinctChoice], never as an error). Null when the choice came without a provider's answer.
   */
  val instinctReason: String? = null,
  /**
   * The [instinctChoice] was shown before Gemini answered: the card keeps a slot below its buttons for Gemini's
   * answer, so nothing moves while the person is choosing.
   */
  val instinctEarly: Boolean = false,
  /**
   * Gemini found a phone action for the [instinctChoice] after the card was shown: its summary, offered in the
   * reserved slot. It runs only if touched; the Instinct buttons stay where they were.
   */
  val instinctLocalAction: String? = null,
  /** The [instinctChoice] has the original audio: the panel offers to send it instead of the transcript. */
  val instinctHasAudio: Boolean = false,
  val workflowLines: List<String> = emptyList(),
  val workflowCanContinue: Boolean = false,
  val workflowCanRetry: Boolean = false,
  val workflowActive: Boolean = false,
  val accessSettingsAction: String? = null,
  /** Evidence about automatic WhatsApp sending, computed when the panel opens. Null without a contact. */
  val autoSendHealth: com.example.assist.AutoSendHealth.Status? = null,
  /** Instinct's proposals waiting until the request in progress ends; none is shown over a draft or a confirmation. */
  val proposalsWaiting: Int = 0,
  /** Pedidos en espera (1.43.0): «Tenés 1 pedido sin hacer de las 14:02», with «Hacer ahora» and «Descartar». */
  val pendingRequest: PendingRequestRow? = null,
  val screenshotAvailable: Boolean = false,
  val screenshotSelected: Boolean = false,
  /** A reminder by state waiting for «Guardar» (1.38.0): the confirmation buttons say «Guardar». */
  val reminderPreview: Boolean = false,
  /** That reminder cannot work yet (a permission is missing): only «Cancelar»; the reason is in [error]. */
  val reminderBlocked: Boolean = false,
  /** The panel's single result card for the last action (title by verdict, «Deshacer» while it can). */
  val resultCard: com.example.phone.ActionResultCard? = null,
  /**
   * An answer with data (weather, agenda, health) laid out for the panel. Shown only while [status] still is its
   * [com.example.phone.InfoAnswer.spoken]: any newer status hides it without clearing it everywhere.
   */
  val answer: com.example.phone.InfoAnswer? = null,
  /** The compact list of recent and quick actions, while it is open ([MainViewModel.openRecentActions]). */
  val recent: RecentActions? = null,
  /** «Sugerencias según tus hábitos» (1.39.0): up to 3 chips before the usual ones. */
  val habits: List<com.example.phone.HabitSuggestions.Suggestion> = emptyList(),
  /** «Lo de ayer» with several actions that fit: offered to tap, never chosen alone. */
  val repeatOptions: List<RepeatOption> = emptyList(),
  /**
   * «Desbloquear y seguir»: the attempt the panel asks the system to unlock for ([MainViewModel.claimUnlockRequest]),
   * while a request stopped only by the lock screen waits. Null otherwise.
   */
  val unlockRequest: Long? = null,
  /** Notas y listas (1.40.0): the list or the notes shown, while [status] still is its sentence. */
  val notes: NotesCard? = null,
  /** «Seguir escuchando después de responder» (1.40.0): the microphone reopened by itself for a follow-up. */
  val followUp: Boolean = false,
  /** «¿La próxima vez lo hago sin IA?» (1.40.0) on the result card it belongs to. */
  val learnOffer: LearnOffer? = null,
  /** «Otro Juan» (1.40.0): a remembered contact is being confirmed; the label of the chip to choose again. */
  val contactRechoose: String? = null,
  /** «Abrí los ajustes del clima» (1.40.0): the Ajustes target to open («key», or «?búsqueda»); the panel opens it once. */
  val openSettings: String? = null,
  /** «¿Qué podés hacer?» (1.44.0): the catalog to open («» all of it, or a category's key); the panel opens it once. */
  val openCatalog: String? = null,
  /** La franja «Ahora» (1.44.0): what Insto left running, read when the panel opens and after each change. */
  val now: List<NowStrip.Item> = emptyList(),
  /** Its rows are open (a touch on the line, or «¿qué tengo puesto?»). */
  val nowExpanded: Boolean = false,
  /** Ejemplos con tus datos (1.44.0): the example chips, built from this phone's data ([LiveExamples]). */
  val examples: List<String> = emptyList(),
  /** Insto Context (1.47.0): what Insto understood from what was shown, as chips ([ContextPanel]). */
  val contextChips: List<ContextChip> = emptyList(),
  /** An image shared with «Entender con Insto» is on the panel (only in memory). */
  val contextImage: Boolean = false,
  val contextReading: Boolean = false,
  /** One discreet line: what Insto used, or why it could not read. */
  val contextNote: String? = null,
  /** «Guardá eso como…» (1.48.0): the routine to confirm, step by step ([RoutinePanel]). */
  val routineDraft: RoutineDraft? = null,
  /** 1.68.0: the Dot's answer to the request sent from this panel ([AgentReplyPanel]). */
  val agentReply: AgentReplyCard? = null,
  /** 1.68.0: «<nombre> respondió» while the person was doing something else; it opens [agentReply]. */
  val agentChip: AgentReplyChip? = null,
) {
  val canSelectScreenshot: Boolean
    get() = screenshotAvailable && mode != FloatingMode.SENDING && mode != FloatingMode.AUDIO_READY &&
      attachment == null && sourceContext == null && !contextImage && !needsConfirmation && !workflowActive &&
      appOptions.isEmpty() && contactOptions.isEmpty()
}

/** «Corregí el texto y envialo.»: the line after a touch on the phrase heard (1.44.0). */
internal const val HEARD_EDIT_STATUS = "Corregí el texto y envialo."
internal const val MUSIC_REJECT_STATUS = "Corregí el nombre y envialo. Si lo mandás igual, te muestro otras opciones."

/** One action from the history offered for «lo de ayer»; [id] is its history row, read again when chosen. */
data class RepeatOption(val id: String, val label: String)

/** The pill's status while the local recognizer transcribes (Groq failed or there is no Internet). */
private const val LOCAL_RECOGNITION_STATUS = "Reconocimiento local…"

class MainViewModel @JvmOverloads constructor(
  application: Application,
  private val floatingCapture: FloatingAudioCapture = FloatingVoiceCapture(application),
  private val audioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
  audioTranscriber: AudioTranscriber? = null,
  private val hybridRouter: com.example.phone.HybridPhoneRouter = com.example.phone.HybridPhoneRouter(
    { com.example.phone.GeminiSettings(application).isEnabled() },
    com.example.phone.GeminiDecisionsClient({ com.example.phone.GeminiSettings(application).readKey() })),
  private val structuredExtractor: StructuredCommandExtractor = StructuredCommandClient({ GeminiSettings(application).readKey() }),
  private val monotonicClock: () -> Long = android.os.SystemClock::elapsedRealtime,
  groqFallback: StructuredCommandExtractor? = null,
  private val learnedPhrases: LearnedPhraseStore = LearnedPhraseStore(application),
  /** Process-wide and in memory only: the panel closes after each handoff, the next order may refer to it. */
  private val operationalContext: com.example.phone.OperationalContext = com.example.phone.OperationalContext.shared,
  /** The last panel action that a voice correction can change (1.38.0); process-wide, in memory, 120 s. */
  private val correctable: com.example.phone.CorrectableAction = com.example.phone.CorrectableAction.shared,
  /** SMN temperature and rain queries; process-wide in-memory cache and cooldown. */
  private val weather: com.example.phone.weather.WeatherQueries = com.example.phone.weather.DeviceWeatherQueries.of(application),
  /** Process-wide: the panel's ViewModel is recreated on every opening, Groq's transcription health is not. */
  transcriptionBreaker: com.example.speech.TranscriptionCircuitBreaker = com.example.speech.TranscriptionCircuitBreaker.shared,
  /**
   * Gemini Transcribe 1, the first provider of the chain when it is selected (the default). Null: the real one, unless
   * a test replaced [audioTranscriber], in which case the chain is that transcriber alone, as before Gemini.
   */
  geminiTranscriber: AudioTranscriber? = null,
  /** Process-wide, like Groq's: Gemini Transcribe 1's own circuit. */
  geminiTranscriptionBreaker: com.example.speech.TranscriptionCircuitBreaker = com.example.speech.TranscriptionCircuitBreaker.gemini,
  /**
   * Gemini Transcribe Live 1 for the microphone (docs/TRANSCRIPCION-GEMINI-LIVE.md). Null: the real one, unless a test
   * replaced [audioTranscriber], in which case nothing is streamed (the capture goes on in the conventional mode).
   */
  liveTranscriber: com.example.speech.GeminiLiveTranscriber? = null,
) : AndroidViewModel(application) {

  private val repository = AssistantPreferencesRepository(application)
  /** The preference setters of the main screen; see [SettingsActions]. */
  private val settings = SettingsActions(application, viewModelScope, repository) { message, error -> bannerState.value = message to error }
  /** Never read on the main thread through DataStore: the cached value, or a suspension during a cold start. */
  private val preferencesCache = com.example.data.AssistantPreferencesCache.of(application)
  private suspend fun currentPrefs(): AssistantPreferences = preferencesCache.awaitCurrent()

  /**
   * The saved preferences now, for a user action. [uiState] only follows DataStore while the home screen collects
   * it (and starts from defaults), so reading it from the floating panel or right after launch gave stale prefs.
   */
  private fun livePreferences(): AssistantPreferences = preferencesCache.current ?: uiState.value.preferences

  /**
   * The person the route sends to by WhatsApp now: the driving contact while driving (1.67.0). Null means the agent,
   * on Slack.
   */
  private fun liveContact(prefs: AssistantPreferences) = ContextRoutingEngine.resolveRoute(getApplication(), prefs).contact
  private val vocabularyHints = VocabularyHintProvider(application, learnedPhrases)
  private val remoteTranscriber = audioTranscriber ?: GroqTranscriber(
    { GroqKeyStore(application).readValue() }, prompt = vocabularyHints::cached,
    settings = { livePreferences().let { com.example.speech.GroqTranscriptionSettings.of(it.groqWhisperModel, it.groqLanguageAuto) } },
  )
  /**
   * 1.57.0: la segunda escucha de un pedido de música que quedó sin resolver: el mismo Groq, modelo, idioma y circuito,
   * solo con un prompt musical. Null cuando una prueba reemplazó al transcriptor (no se sube nada de verdad).
   */
  private val musicRehearer: com.example.phone.MusicRehearer? = if (audioTranscriber != null) null else
    com.example.speech.MusicRehearTranscriber(
      { GroqKeyStore(application).readValue() },
      { livePreferences().let { com.example.speech.GroqTranscriptionSettings.of(it.groqWhisperModel, it.groqLanguageAuto) } },
      transcriptionBreaker,
      geminiEnabled = {
        livePreferences().transcriptionProvider.usesGeminiFiles && geminiTranscriptionConfigured()
      },
      geminiKey = { GeminiSettings(application).readKey() },
      geminiSettings = { com.example.speech.GeminiTranscriptionSettings.of(livePreferences().groqLanguageAuto) },
      geminiBreaker = geminiTranscriptionBreaker,
    ).let { groq ->
      com.example.phone.MusicRehearer { file, prompt ->
        val started = monotonicClock()
        val result = groq.transcribe(file, prompt)
        com.example.phone.MusicRehearing(result.text, result.model, monotonicClock() - started, result.failure)
      }
    }
  /** The local recognizer used when Groq fails («Transcripción de respaldo»). A seam for tests. */
  internal var localTranscriber: com.example.speech.LocalTranscriber = com.example.speech.VoskLocalTranscriber(application)
  /** Validated Internet now. A seam for tests. */
  internal var networkAvailable: () -> Boolean = { application.internetValidated() }
  /** Gemini is switched on with a usable key: Gemini Transcribe 1 can be called. A seam for tests. */
  internal var geminiTranscriptionConfigured: () -> Boolean = { GeminiSettings(application).isEnabled() }
  private val groqTranscription = com.example.speech.RemoteTranscriptionProvider(
    com.example.speech.TranscriptionSource.GROQ, remoteTranscriber, transcriptionBreaker,
    keyFingerprint = { GroqKeyStore(application).readValue()?.trim().orEmpty().hashCode() },
  )
  private val geminiTranscription: com.example.speech.RemoteTranscriptionProvider? =
    (geminiTranscriber ?: if (audioTranscriber != null) null else com.example.speech.GeminiTranscriber(
      { GeminiSettings(application).readKey() }, vocabularyHints::cachedTerms,
      { com.example.speech.GeminiTranscriptionSettings.of(livePreferences().groqLanguageAuto) },
    ))?.let { gemini ->
      com.example.speech.RemoteTranscriptionProvider(com.example.speech.TranscriptionSource.GEMINI, gemini,
        geminiTranscriptionBreaker,
        keyFingerprint = { GeminiSettings(application).readKey()?.trim().orEmpty().hashCode() },
        configured = { geminiTranscriptionConfigured() })
    }

  /**
   * The chosen chain (Ajustes → Voz e IA → Transcripción): Gemini Transcribe 1 then Groq Whisper (default), Groq alone,
   * or the phone alone; the local model after the remote ones only when Groq or the network fails, as before. With
   * Groq selected, the switch off or without the model it is exactly [remoteTranscriber]. See
   * docs/TRANSCRIPCION-GEMINI.md and docs/TRANSCRIPCION-RESPALDO.md.
   */
  private val audioTranscriber = com.example.speech.FallbackAudioTranscriber(
    chain = {
      when (livePreferences().transcriptionProvider) {
        // Gemini Live + Transcribe: the recording and every file take Gemini Transcribe 1's chain.
        com.example.speech.TranscriptionProvider.GEMINI_LIVE, com.example.speech.TranscriptionProvider.GEMINI ->
          listOfNotNull(geminiTranscription, groqTranscription)
        com.example.speech.TranscriptionProvider.GROQ -> listOf(groqTranscription)
        com.example.speech.TranscriptionProvider.LOCAL -> emptyList()
      }
    },
    localOnly = { livePreferences().transcriptionProvider == com.example.speech.TranscriptionProvider.LOCAL },
    local = object : com.example.speech.LocalTranscriber {
      override fun isReady() = localTranscriber.isReady()
      // Decoding and recognition are CPU work: off the main thread.
      override suspend fun transcribe(file: java.io.File) = withContext(audioDispatcher) { localTranscriber.transcribe(file) }
    },
    enabled = { livePreferences().localTranscriptionFallbackEnabled },
    online = { networkAvailable() },
    clock = monotonicClock,
    onLocal = {
      // Discreet: the pill's status says which recognizer is listening.
      if (transcribingAudio) floatingState.value = floatingState.value.copy(status = LOCAL_RECOGNITION_STATUS)
    },
    onCircuitOpened = { com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.TRANSCRIPTION_CIRCUIT_OPENED) },
    // Discreet: the pill's status names the engine that took the recording over.
    onNextRemote = { source, _ -> if (transcribingAudio) floatingState.value = floatingState.value.copy(status = transcribingWith(source)) },
  )
  /**
   * Gemini Transcribe Live 1 (docs/TRANSCRIPCION-GEMINI-LIVE.md): same key, vocabulary and languages as Transcribe 1;
   * its own circuit. Used only with «Gemini Live + Transcribe» chosen.
   */
  private val geminiLive: com.example.speech.GeminiLiveTranscriber? = liveTranscriber ?: if (audioTranscriber != null) null else
    com.example.speech.GeminiLiveTranscriber(
      key = { GeminiSettings(application).readKey() }, vocabulary = vocabularyHints::cachedTerms,
      settings = { com.example.speech.GeminiTranscriptionSettings.of(livePreferences().groqLanguageAuto) },
      configured = { geminiTranscriptionConfigured() }, online = { networkAvailable() }, clock = monotonicClock,
    )
  /** The panel's Live session, bound to the capture's generation; independent of this view model. */
  private val liveTranscription = com.example.speech.LiveTranscriptionController(
    { geminiLive?.takeIf { livePreferences().transcriptionProvider.streams } }, monotonicClock)
  /** The last transcription made on the phone, to recognize its text when a retry reuses it. */
  private var lastLocalTranscription: com.example.speech.Transcription? = null
  /** The request in progress came from the local recognizer: confidence rules and metrics apply. */
  private var localRequest: com.example.speech.Transcription? = null
  /** The request in progress came from the local recognizer without Internet: nothing remote is tried. */
  private var offlinePipeline = false
  /** A command waiting for the confirmation that [com.example.speech.LocalTranscriptionPolicy] asked for. */
  private var localCheckCommand: PhoneCommand? = null
  private val recorder = VoiceRecorderManager(application)
  private val voiceLatencyStore by lazy { com.example.audio.VoiceLatencyStore(getApplication()) }
  private val floatingState = MutableStateFlow(FloatingAssistantState())
  val floatingAssistant: StateFlow<FloatingAssistantState> = floatingState
  /** The latencies for the Centro de salud ([PanelLatencies]); the store stays the lazy one above. */
  private val latencies = PanelLatencies({ voiceLatencyStore }, floatingState)
  private val floatingLevel = MutableStateFlow(0f)
  /** The microphone level while listening, for the waveform only (read in its draw phase). */
  val floatingAmplitude: StateFlow<Float> = floatingLevel
  /** The panel's voice and text session: current request, capture and retained audio. See [FloatingSessionController]. */
  /** Whether to speculate (early transcription, interpretation and extractions), from local evidence of their use. */
  private val speculationGate: com.example.phone.SpeculationGate = com.example.phone.AdaptiveSpeculation.of(application)
  private val floatingSession = FloatingSessionController(floatingCapture, audioDispatcher, speculationGate, liveTranscription)
  init {
    // What Live hears while the person speaks: display only, in the pill and in Inicio. Never a command.
    viewModelScope.launch {
      liveTranscription.partial.collect { partial ->
        if (floatingState.value.liveTranscript != partial) floatingState.value = floatingState.value.copy(liveTranscript = partial)
      }
    }
  }
  private var floatingJob: Job? by floatingSession::job
  private val sessions get() = floatingSession.lifecycle
  private val floatingGeneration: Long get() = floatingSession.generation
  /** Exactly-once outcome recording and the uncertain-result retry guard. */
  private val executions = com.example.session.ActionExecutionLedger()
  private val executionScope = com.example.BackgroundScope.scope.let { process ->
    if (audioDispatcher === Dispatchers.IO) process
    else kotlinx.coroutines.CoroutineScope(process.coroutineContext + audioDispatcher)
  }
  /** The result card, its check off the main thread and its «Deshacer» ([PanelActionResults]). */
  private val actionResults = PanelActionResults(application, viewModelScope, generation = { floatingGeneration },
    card = { floatingState.value.resultCard }, show = { floatingState.value = floatingState.value.copy(resultCard = it) },
    io = audioDispatcher, history = executionScope, recordLatency = ::recordAssistantLatency,
    redispatch = { command, reservation -> phoneExecutor.execute(command, reservation = reservation) },
    lastDispatch = { executions.lastState(it) })
  /** Recent actions and quick actions ([RecentActionsController]); running one goes through [runStructured]. */
  private val recentActions = RecentActionsController(application, viewModelScope, audioDispatcher,
    show = { floatingState.value = floatingState.value.copy(recent = it?.copy(blocked = structuredBlock())) })

  init {
    // 1.58.0 ([com.example.audio.VoiceCaptureAudioFocus]): the focus taken by a capture lasts the whole interaction.
    // Back at rest (or with audio kept) the panel lets go; a spoken answer or a follow-up listening within the grace
    // keeps it. Typing instead of speaking gives it back at once.
    viewModelScope.launch {
      floatingState.collect { state ->
        when (state.mode) {
          FloatingMode.IDLE, FloatingMode.AUDIO_READY ->
            com.example.audio.VoiceCaptureAudioFocus.release(com.example.audio.VoiceCaptureAudioFocus.Owner.INTERACTION)
          FloatingMode.TYPING -> com.example.audio.VoiceCaptureAudioFocus.releaseAll()
          else -> Unit
        }
      }
    }
    // The rules the person activated in the Centro de salud (1.40.0), read once off the main thread.
    viewModelScope.launch(audioDispatcher) { runCatching { com.example.phone.ActivatedRules.load(getApplication()) } }
    // The history's buttons follow the same rule [runStructured] applies ([structuredBlock]): never enabled while the
    // view model would refuse the tap, never disabled while it would run it. Cheap: only while the history is open.
    viewModelScope.launch {
      floatingState.collect { state ->
        val recent = state.recent ?: return@collect
        val blocked = structuredBlock()
        if (recent.blocked != blocked) floatingState.value = state.copy(recent = recent.copy(blocked = blocked))
      }
    }
    // Any change to the personal dictionary (a word, a pause, its switch, a restore) rebuilds the Whisper prompt: a
    // paused word must stop going to Groq from the next request, not from the next opening of the panel.
    viewModelScope.launch {
      com.example.speech.CustomVocabularyStore.updates.drop(1).collect {
        vocabularyHints.invalidate()
        floatingPrefs?.let { prefs -> vocabularyHints.refresh(viewModelScope, prefs) }
      }
    }
    // 1.54.0: un catálogo musical recién refrescado cambia los artistas del prompt; 1.57.0: también un alias confirmado.
    viewModelScope.launch {
      kotlinx.coroutines.flow.merge(com.example.phone.MusicCatalogRefresh.changes.drop(1),
        com.example.phone.MusicAliasStore.changes.drop(1)).collect {
        vocabularyHints.invalidate()
        floatingPrefs?.let { prefs -> vocabularyHints.refresh(viewModelScope, prefs) }
      }
    }
  }

  private var floatingReturnPackage: String? = null
  private var floatingPrefs: AssistantPreferences? = null

  /** «Mantener para confirmar» (1.49.0): the switch of Ajustes (on until the preferences are read) and the policy. */
  private fun holdFor(commands: List<PhoneCommand>): Boolean =
    floatingPrefs?.confirmHold != false && com.example.phone.ConfirmHoldPolicy.requiresHold(commands)
  private var pendingFloatingAudio: RecordedAudio? by floatingSession::pendingAudio
  private var pendingTranscript: String? by floatingSession::pendingTranscript
  private var transcribingAudio: Boolean by floatingSession::transcribing
  private var decidingRequest: Boolean by floatingSession::deciding
  private var floatingPaused: Boolean by floatingSession::paused

  fun resumeFloatingAssistant() {
    floatingPaused = false
    agentReplies.resumed()
  }

  /** Tests: the code each remote transcription reports to the Centro de salud (ai.transcription). */
  internal var transcriptionHealthObserver: ((HealthCode) -> Unit)? = null
  private val shortcutEngine = AndroidShortcutEngine.of(application)
  private val phoneParser = shortcutEngine.parser()
  private val routingSettings = com.example.data.AssistantRoutingSettings(application)
  private val shortcutDecisions = GeminiDecisionsClient({ GeminiSettings(application).readKey() })
  /** Answers read aloud (1.39.0, [com.example.speech.AnswerSpeech]); the Centro de salud reads its reply as before. */
  private val answerSpeech = com.example.speech.AnswerSpeech(application, viewModelScope,
    mode = { floatingPrefs?.answerSpeech ?: com.example.speech.AnswerSpeechMode.PRIVATE },
    microphone = { floatingState.value.mode == FloatingMode.LISTENING || floatingState.value.mode == FloatingMode.RECORDING })
  /** What came last was a message, a call, Instinct or a shared text: no follow-up listening after it (1.40.0). */
  private var followUpExcluded = false
  /** The last «dispatched» callback of the panel, for a request said in a follow-up capture. */
  private var followUpDispatched: () -> Unit = {}
  /** «Seguir escuchando después de responder» (1.40.0): [FollowUpListening]. */
  private val followUps: FollowUpListening by lazy {
    FollowUpListening(getApplication(), viewModelScope, floatingState, object : FollowUpListening.Host {
      override fun mode() = floatingPrefs?.followUpListening ?: com.example.phone.FollowUpMode.PRIVATE
      override fun startListening(): Boolean {
        startFloatingListening(followUpDispatched, followUp = true)
        return floatingState.value.mode == FloatingMode.LISTENING
      }
      override fun stopListening() {
        if (floatingState.value.mode != FloatingMode.LISTENING) return
        floatingJob?.cancel()
        stopFloatingCapture(discard = true)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, amplitude = 0f, followUp = false)
      }
      override fun asking() = clarification != null || semanticDraft != null ||
        floatingState.value.contactOptions.isNotEmpty() || notesPanel.waiting
      // 1.68.0: after a send to the agent there is no follow-up, unless the Dot's answer is on screen: then it is a
      // conversation, and what is said goes to its thread.
      override fun excluded() = followUpExcluded && !agentReplies.answerShown()
      override fun panelOpen() = !floatingPaused
    })
  }
  /** 1.68.0: the Dot's answers on the card ([AgentReplyPanel]). */
  private val agentReplies: AgentReplyPanel by lazy {
    AgentReplyPanel(getApplication(), viewModelScope, object : AgentReplyPanel.Host {
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun panelOpen() = !floatingPaused
      override fun speak(text: String, onDone: () -> Unit) =
        answerSpeech.answer(text, com.example.speech.AnswerKind.AGENT, onDone = onDone)
      override fun speaking() = answerSpeech.busy
      override fun afterSpoken() = followUps.afterSpoken()
      override fun busy(): Boolean {
        val s = floatingState.value
        return s.mode == FloatingMode.LISTENING || s.mode == FloatingMode.RECORDING || s.mode == FloatingMode.SENDING ||
          s.mode == FloatingMode.AUDIO_READY || s.needsConfirmation || s.resultCard != null ||
          (s.text.isNotBlank() && s.agentReply?.newTopic == true)
      }
    })
  }
  /** 1.68.0: a capture started with the Dot's answer on the card goes to that conversation's thread. */
  private var voiceThread: String? = null

  /** «<nombre> respondió»: the card shows that answer. */
  fun openAgentChip() { followUps.touched(); agentReplies.openChip() }
  /** «Nuevo tema»: the next request goes outside the Dot's thread. */
  fun toggleAgentNewTopic() { followUps.touched(); agentReplies.toggleNewTopic() }
  /** The card's close: the wait ends; the answer stays in Inicio. */
  fun closeAgentReply() { followUps.touched(); answerSpeech.stop(); agentReplies.closed() }
  /** Chained requests (1.39.0): detection, one confirmation, the run and its «Deshacer» live in [ChainCoordinator]. */
  private val chains: ChainCoordinator by lazy {
    ChainCoordinator(getApplication(), viewModelScope, phoneExecutor, object : ChainCoordinator.Host {
      override val generation: Long get() = floatingGeneration
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun transition(to: com.example.session.SessionState) = sessions.transition(floatingGeneration, to)
      override fun canExecute() = sessions.canExecute(floatingGeneration)
      override suspend fun parsePart(text: String) = learnedPhrases.lookup(InterpretationRequest(text))
        ?.let { PhoneRoute.Local(it) to true } ?: (phoneParser.parse(text) to false)
      override fun refuse(message: String) = endRepeat(message)
      override fun arrival(command: PhoneCommand.Arrival) = info.queryArrival(command)
      override fun confirmHoldEnabled() = floatingPrefs?.confirmHold != false
      override suspend fun demonstrated(name: String): List<PhoneCommand>? = demonstratedSteps(name)
    })
  }
  /** «Guardá eso como…» (1.48.0): [RoutinePanel]. */
  private val routinePanel: RoutinePanel by lazy {
    RoutinePanel(getApplication(), viewModelScope, object : RoutinePanel.Host {
      override val generation: Long get() = floatingGeneration
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun transition(to: com.example.session.SessionState) = sessions.transition(floatingGeneration, to)
      override fun meaning(text: String) = phoneParser.parse(text)
      override suspend fun learned(text: String) = learnedPhrases.lookup(InterpretationRequest(text)) != null
    })
  }
  /** «Hasta que termine la clase» (1.48.0): which event, before the mode runs ([UntilPanel]). */
  private val untilPanel: UntilPanel by lazy {
    UntilPanel(getApplication(), viewModelScope, object : UntilPanel.Host {
      override val generation: Long get() = floatingGeneration
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun run(command: PhoneCommand) = runPhoneCommand(command)
      override fun refuse(message: String) = endRepeat(message)
    })
  }

  /** The steps of a routine saved with «guardá eso como…» (1.48.0); null for any other routine or none. */
  private suspend fun demonstratedSteps(name: String): List<PhoneCommand>? = withContext(Dispatchers.IO) {
    val key = com.example.phone.RoutineDemonstration.key(name)
    com.example.phone.RoutineDemonstration.demonstrated(PanelHistory.routines(getApplication()))
      .firstOrNull { com.example.phone.RoutineDemonstration.key(it.name) == key }?.commands
  }

  fun renameRoutineDraft(name: String) = routinePanel.rename(name)
  fun toggleRoutineDraftStep(index: Int) = routinePanel.toggle(index)
  fun saveRoutineDraft() = routinePanel.save()
  fun cancelRoutineDraft() = routinePanel.cancel()
  /** Notas y listas (1.40.0): [NotesPanel], on the phone only. */
  private val notesPanel: NotesPanel by lazy {
    NotesPanel(getApplication(), viewModelScope, object : NotesPanel.Host {
      override val generation: Long get() = floatingGeneration
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun transition(to: com.example.session.SessionState) = sessions.transition(floatingGeneration, to)
      override fun speak(text: String) { answerSpeech.answer(text, onDone = followUps::afterSpoken) }
      override fun runCommand(command: PhoneCommand) = runPhoneCommand(command)
      override suspend fun runChain(text: String) = chains.tryChain(text)
      override suspend fun parsePart(text: String) = learnedPhrases.lookup(InterpretationRequest(text))
        ?.let { PhoneRoute.Local(it) to true } ?: (phoneParser.parse(text) to false)
      override fun shownList(key: String) = followUps.remember(com.example.phone.FollowUpContext.list(key, System.currentTimeMillis()))
    })
  }
  /** Contactos con apodo y memoria de la elección (1.40.0): [ContactMemoryPanel]. */
  private val contactMemory: ContactMemoryPanel by lazy {
    ContactMemoryPanel(getApplication(), viewModelScope, object : ContactMemoryPanel.Host {
      override val generation: Long get() = floatingGeneration
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun transition(to: com.example.session.SessionState) = sessions.transition(floatingGeneration, to)
      override fun rerun(command: PhoneCommand) = runPhoneCommand(command)
      override fun dropConfirmation() {
        confirmation = null
        confirmationSource = null
        floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
      }
    })
  }
  private fun openSettingsByVoice(text: String): Boolean {
    val android = phoneParser.parse(text) is PhoneRoute.Local
    val target = com.example.ui.SettingsIndex.parseVoice(text, androidSettings = android) ?: return false
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.SETTINGS_BY_VOICE)
    com.example.phone.ActionRepeatMemory.markOther()
    followUpExcluded = true
    val title = target.sectionKey?.let { com.example.ui.SettingsIndex.section(it)?.title }
    sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null,
      status = title?.let { "Abriendo Ajustes: $it." } ?: "Abriendo Ajustes.",
      openSettings = target.sectionKey ?: "?${target.query}")
    return true
  }

  /** The panel opened Ajustes ([FloatingAssistantState.openSettings]). */
  fun consumeSettingsRequest(expected: String): Boolean {
    val state = floatingState.value
    if (state.openSettings != expected) return false
    floatingState.value = state.copy(openSettings = null)
    return true
  }

  fun rechooseContact() { followUps.touched(); contactMemory.rechoose() }
  fun toggleNote(card: NotesCard, item: com.example.phone.NoteItem) { followUps.touched(); notesPanel.toggle(card, item) }
  fun shareNotes(card: NotesCard) { followUps.touched(); notesPanel.askShare(card) }
  fun undoNotes(card: NotesCard) { followUps.touched(); notesPanel.undo(card) }
  /** La franja «Ahora» (1.44.0): [NowPanel]. */
  private val nowPanel: NowPanel by lazy {
    NowPanel(getApplication(), viewModelScope, object : NowPanel.Host {
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun runStructured(command: PhoneCommand) = this@MainViewModel.runStructured(command)
      override fun structuredBlock() = this@MainViewModel.structuredBlock()
      override fun runPending(id: String) = runPendingRequest(id, followUpDispatched)
      override fun discardPending(id: String) = discardPendingRequest(id)
      override fun answered(text: String) {
        sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
        answerSpeech.answer(text, onDone = followUps::afterSpoken)
      }
    })
  }
  /** Errores con arreglo a un toque (1.44.0): [FixPanel]. */
  private var fixDispatched: () -> Unit = {}
  private val fixPanel: FixPanel by lazy {
    FixPanel(getApplication(), monotonicClock, object : FixPanel.Host {
      override val generation: Long get() = floatingGeneration
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun failedRequest(): String? {
        val state = floatingState.value
        return state.text.ifBlank { null } ?: state.transcript?.ifBlank { null } ?: routedRequestText.ifBlank { null }
          ?: FixPanel.AUDIO.takeIf { pendingFloatingAudio != null }
      }
      override fun resend(request: String) {
        if (request == FixPanel.AUDIO) {
          if (pendingFloatingAudio == null) return
          floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY, error = null)
          sendFloatingAudio(fixDispatched)
          return
        }
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = request, error = null)
        sendFloatingText(fixDispatched)
      }
      override fun keepPending() = persistPendingRequest(GeminiCoordinator.OFFLINE_MESSAGE)
      override fun online() = networkAvailable()
    })
  }

  /** The fix under an error was touched (1.44.0). True when the panel must open or ask something for it. */
  fun applyFix(fix: PanelFix, onDispatched: () -> Unit): Boolean {
    followUps.touched()
    fixDispatched = onDispatched
    return fixPanel.tapped(fix)
  }

  /** Back in the panel, or a permission answered: resumes the held request when [met] says its fix is met. */
  fun checkFix(met: (PanelFix) -> Boolean) = fixPanel.check(met)

  /** The error card showed a fix: counted once per error. */
  fun fixShown(error: String?) = fixPanel.shown(error)

  /** Whether «Mandarlo cuando haya conexión» applies to the error on screen. */
  fun fixCanWait(): Boolean = fixPanel.canWait()

  fun toggleNowStrip() { followUps.touched(); nowPanel.toggle() }

  /** A proactive notice's button (1.46.0): the person's tap, run like a card's action. Nothing runs by itself. */
  fun runProactive(command: PhoneCommand) {
    followUps.touched()
    runStructured(command)
  }
  fun runNowItem(item: NowStrip.Item, onDispatched: () -> Unit) {
    followUps.touched()
    followUpDispatched = onDispatched
    nowPanel.act(item)
  }
  fun discardNowItem(item: NowStrip.Item) { followUps.touched(); nowPanel.discard(item) }
  /** The Inicio's strip changed something: the panel reads it again when it opens. */
  internal val nowLoadState get() = nowPanel.loadState
  fun refreshNowStrip() = nowPanel.refresh()

  /** «¿Qué podés hacer?», «ayuda», «¿qué podés hacer con las alarmas?» (1.44.0): the catalog, on the phone. */
  private fun openCatalogByVoice(text: String): Boolean {
    val ask = UserCapabilityCatalog.parseVoice(text) ?: return false
    com.example.phone.ActionRepeatMemory.markOther()
    followUpExcluded = true
    val spoken = UserCapabilityCatalog.spoken(ask)
    sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null,
      status = spoken, openCatalog = ask.categoryKey.orEmpty())
    answerSpeech.answer(spoken)
    return true
  }

  /** The panel opened the catalog ([FloatingAssistantState.openCatalog]). */
  fun consumeCatalogRequest(expected: String): Boolean {
    val state = floatingState.value
    if (state.openCatalog != expected) return false
    floatingState.value = state.copy(openCatalog = null)
    return true
  }

  /**
   * Opened with an example from the catalog or a phrase to finish (1.44.0): the phrase goes in the field, as if typed,
   * and nothing runs until the person sends it.
   */
  fun prefillFloatingText(text: String) = prefillFloatingText(text, requestFocus = false)

  private var nextFocusRequest = 0L

  fun prefillFloatingText(text: String, requestFocus: Boolean) {
    if (text.isBlank()) return
    val mode = floatingState.value.mode
    if (mode == FloatingMode.LISTENING) { floatingJob?.cancel(); stopFloatingCapture(discard = true) }
    else if (mode != FloatingMode.IDLE && mode != FloatingMode.TYPING) return
    enterFloatingTextMode()
    floatingState.value = floatingState.value.copy(text = text, amplitude = 0f, followUp = false,
      focusRequest = if (requestFocus) ++nextFocusRequest else null)
  }

  fun consumeTextFocusRequest(id: Long): Boolean {
    val state = floatingState.value
    if (state.focusRequest != id) return false
    floatingState.value = state.copy(focusRequest = null)
    return true
  }

  /**
   * A card's text back in the field («Otro…», «No era esto»). For a music request (1.54.0) what played was not it: a
   * corrected name is learned as an alias, and the same name again offers the other options.
   */
  private fun prefillRejected(text: String) {
    prefillFloatingText(text)
    val heard = com.example.phone.MusicLearning.heardIn(text) ?: return
    val played = com.example.phone.MusicLearning.reject(heard)
    // 1.57.0: lo que sonó queda como candidato rechazado para ese nombre; los demás alias del nombre siguen valiendo.
    if (played != null) {
      val app = getApplication<Application>()
      viewModelScope.launch(Dispatchers.IO) {
        runCatching {
          if (com.example.phone.MusicRecognitionSettings.read(app).learning)
            com.example.phone.MusicAliasStore(app).reject(heard, played, System.currentTimeMillis())
        }
      }
    }
    if (floatingState.value.mode == FloatingMode.TYPING)
      floatingState.value = floatingState.value.copy(status = MUSIC_REJECT_STATUS, resultCard = null)
  }

  /**
   * Tocar la frase escuchada (1.44.0): the phrase goes back to the field to be corrected. Whatever waited for an answer
   * (a confirmation, options, a draft) is dropped; nothing that already ran is undone. Not while listening, recording
   * or running an action. False when it did nothing.
   */
  fun editHeardPhrase(text: String): Boolean {
    val state = floatingState.value
    if (text.isBlank() || state.mode == FloatingMode.LISTENING || state.mode == FloatingMode.RECORDING) return false
    if (state.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return false
    val waiting = confirmation != null || semanticDraft != null || clarification != null || activeWorkflow()?.confirmed == false ||
      state.contactOptions.isNotEmpty() || state.appOptions.isNotEmpty() || state.repeatOptions.isNotEmpty() ||
      pendingReminder != null || pendingQuery != null
    if (waiting) cancelWorkflowState()
    answerSpeech.stop()
    fixPanel.drop()
    enterFloatingTextMode()
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = text, transcript = null,
      status = HEARD_EDIT_STATUS, error = null, instinctChoice = null, needsConfirmation = false, confirmHold = false, followUp = false)
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.PHRASE_TAP_CORRECTED)
    // 1.54.0: si era un pedido de música, el nombre oído espera el corregido para aprenderlo como alias.
    com.example.phone.MusicLearning.heardIn(text)?.let { com.example.phone.MusicLearning.expect(it) }
    return true
  }

  /** «Recordar cómo se escribe»: the word joins the person's vocabulary, used from the next request. */
  fun rememberWord(word: String) {
    val app = getApplication<Application>()
    viewModelScope.launch {
      val added = withContext(audioDispatcher) { runCatching { com.example.speech.CustomVocabularyStore.of(app).add(word) }.getOrDefault(false) }
      if (added) {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.VOCABULARY_ADDED)
        vocabularyHints.invalidate()
        floatingPrefs?.let { vocabularyHints.refresh(viewModelScope, it) }
      }
      val clean = com.example.speech.CustomVocabularyStore.clean(word) ?: word
      floatingState.value = floatingState.value.copy(status = if (added) "Listo, recuerdo cómo se escribe «$clean»." else "«$clean» ya estaba en tu vocabulario.")
    }
  }

  /** Ejemplos con tus datos (1.44.0): read off the main thread; [shown] are the chips already on screen. */
  fun refreshExamples(learned: List<String>, shown: List<String>) {
    val app = getApplication<Application>()
    viewModelScope.launch {
      val examples = withContext(audioDispatcher) {
        runCatching {
          val timer = NowStripSources.read(app).any { it.kind == NowStrip.Kind.TIMER }
          LiveExamples.build(LiveExamplesSources.read(app, learned, timer),
            exclude = shown + floatingState.value.habits.map { it.label })
        }.getOrDefault(LiveExamples.fallback)
      }
      floatingState.value = floatingState.value.copy(examples = examples)
    }
  }

  /** «¿Cómo viene el día?» (1.39.0): one card built on the phone ([DayBriefingPanel]). */
  private val briefings by lazy {
    DayBriefingPanel(getApplication(), viewModelScope, weather, { floatingGeneration }, { floatingState.value },
      { floatingState.value = it }, { sessions.transition(floatingGeneration, it) })
  }
  /** «¿Cuándo es el próximo feriado?» (1.58.0): one card built on the phone ([HolidayPanel]). */
  private val holidays by lazy {
    HolidayPanel(getApplication(), viewModelScope, { floatingGeneration }, { floatingState.value },
      { floatingState.value = it }, { sessions.transition(floatingGeneration, it) })
  }
  /** «Sugerencias según tus hábitos» (1.39.0): [HabitSuggestionsPanel]. */
  private val habits by lazy {
    HabitSuggestionsPanel(getApplication(), viewModelScope, enabled = { floatingPrefs?.habitSuggestions != false },
      muted = { floatingPrefs?.habitSuggestionsMuted.orEmpty() }, show = { floatingState.value = floatingState.value.copy(habits = it) })
  }
  /** Insto Context (1.47.0): [ContextPanel]. */
  private val contextPanel by lazy {
    ContextPanel(getApplication(), viewModelScope, { floatingState.value }, { floatingState.value = it },
      geminiReady = { GeminiSettings(getApplication()).isEnabled() },
      extractor = com.example.context.ContextExtractionClient({ GeminiSettings(getApplication()).readKey() }))
  }
  internal data class LastInfoAnswer(val answer: com.example.phone.InfoAnswer, val shownAt: Long)
  private val lastInfo = MutableStateFlow<LastInfoAnswer?>(null)
  internal val lastInfoAnswer: StateFlow<LastInfoAnswer?> = lastInfo

  @Suppress("unused") private val answerReader = AnswerReader(viewModelScope, floatingState, answerSpeech,
    speakableCard = { actionResults.speakable(it.id) || chains.owns(it) }, briefing = com.example.phone.DayBriefing::isBriefing,
    onSpoken = { followUps.afterSpoken() },
    onInfoAnswer = { lastInfo.value = LastInfoAnswer(it, System.currentTimeMillis()) })
  private val phoneExecutor = PhoneActionExecutor(application, preferredMediaPackage = operationalContext::preferredMediaPackage)
  private val conversation = ConversationSession()
  private val groqInterpreter = com.example.phone.GroqIntentVerifier({ GroqKeyStore(application).readValue() })
  private val geminiCoordinator = GeminiCoordinator(hybridRouter, structuredExtractor,
    verifier = groqInterpreter, fallback = groqFallback ?: groqInterpreter, lookupLearnedPhrase = learnedPhrases::lookup,
    lookupLearnedPattern = learnedPhrases::lookupPattern, operationalContext = operationalContext,
    parseWithShortcuts = phoneParser::parse, resolveShortcutWithDecisions = ::resolveShortcutWithDecisions,
    online = { !offlinePipeline }, speculationGate = speculationGate, onTerminal = { result, duration -> GeminiDiagnostics.routerResult(result, duration) })
  /** The Instinct choice shown before Gemini answers, with Gemini still interpreting in the background. */
  private val earlyInstinct by lazy { com.example.phone.EarlyInstinctChoice(viewModelScope, speculationGate) }
  /** A voice request routed to the early Instinct choice: its text and local route, until the card is shown. */
  private var earlyInterpretation: Pair<String, PhoneRoute>? = null

  private suspend fun resolveShortcutWithDecisions(text: String): PhoneRoute? {
    val target = ShortcutResolver.explicitTarget(text) ?: return null
    val catalog = shortcutEngine.state.value
    if (catalog.access == ShortcutAccess.DENIED || catalog.access == ShortcutAccess.LOCKED || catalog.access == ShortcutAccess.ERROR)
      return PhoneRoute.Unsupported("Los accesos directos no están disponibles. Revisá el diagnóstico en Configuración → Accesos directos.")
    if (!hybridRouter.isEnabled() || catalog.access != ShortcutAccess.GRANTED) return null
    val candidates = withContext(Dispatchers.Default) { ShortcutResolver.candidates(target, catalog.entries) }
    val input = ShortcutResolver.providerInput(text, candidates) ?: return null
    return try {
      shortcutDecisions.chooseShortcut(input, candidates)?.let { selected ->
        shortcutEngine.state.value.entries.singleOrNull { it.key == selected.key && it.usable && it.revision == selected.revision }
          ?.let { PhoneRoute.Local(it.command()) }
      }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }
  private var learningPreview: InterpretationRequest? = null
  /** «Recordame … cuando …» (1.38.0): the draft, its answer and the list ([ReminderPanel]). */
  private val reminders = ReminderPanel(application, viewModelScope, floatingSession, floatingState)
  /** «Recordame … cuando …» waiting for «Guardar» (1.38.0); in memory only, gone with the request. */
  private val pendingReminder: com.example.phone.UserReminderDraft? get() = reminders.pendingReminder
  /** The voice correction being run (1.38.0): its result card shows the change instead of the plain result. */
  private var pendingCorrection: com.example.phone.ActionCorrection? = null
  private val actionCorrections = com.example.phone.ActionCorrectionParser()
  /** A model interpretation executed without confirmation: an example for learned structures once it succeeds. */
  private var patternExample: Pair<InterpretationRequest, PhoneCommand>? = null
  /** «Lo que resolvió la IA» and the rules on trial: from the interpretation to the execution ([AiOutcomeTracker]). */
  private val aiOutcomes = com.example.phone.AiOutcomeTracker()
  /** Where «Lo que no entendí» and «Lo que resolvió la IA» are kept ([MissedRequestsRecorder]). */
  private val missed = MissedRequestsRecorder(application, viewModelScope, floatingState) { clarification }
  private var learnedCommandConfirmation = false
  private var semanticDraft: DraftPlan? = null
  /** Instinct's proposals in this session (queue, confirmation, claim); see [ProposalCoordinator]. */
  private val proposals = ProposalCoordinator(application, object : ProposalCoordinator.Host {
    override var state: FloatingAssistantState
      get() = floatingState.value
      set(value) { floatingState.value = value }
    override var confirmation: PhoneCommand?
      get() = this@MainViewModel.confirmation
      set(value) { this@MainViewModel.confirmation = value }
    override fun assistantBusy(): Boolean = floatingBusy()
    override fun beginSession(state: com.example.session.SessionState) { sessions.begin(state); clearResultCard() }
    override fun transition(state: com.example.session.SessionState) { sessions.transition(floatingGeneration, state) }
    override fun canExecute(): Boolean = sessions.canExecute(floatingGeneration)
    override fun forgetLearning() { learningPreview = null; patternExample = null }
    override fun prepareProposalRun() { routedRequestText = ""; retryLocalCommand = null; retryLocalText = null }
    override fun previewWorkflow(commands: List<PhoneCommand>) = this@MainViewModel.previewWorkflow(commands)
    override fun runPhoneCommand(command: PhoneCommand) = this@MainViewModel.runPhoneCommand(command)
    override fun startConfirmedWorkflow(commands: List<PhoneCommand>) {
      previewWorkflow(commands)
      if (activeWorkflow()?.confirmed == false) {
        try { workflow.confirm() } catch (_: Exception) { retainDecisionRequest("No se pudo guardar el plan. No se ejecutó ninguna acción."); return }
        advanceWorkflow()
      }
    }
    override fun retainDecisionRequest(message: String) = this@MainViewModel.retainDecisionRequest(message)
    override fun confirmHoldEnabled() = floatingPrefs?.confirmHold != false
  })
  private data class QueryPreview(val text: String, val generation: Long)
  private var pendingQuery: QueryPreview? = null

  private fun beginRequestWithQuery(initial: com.example.session.SessionState): Long {
    val query = pendingQuery
    val current = floatingGeneration
    val generation = sessions.begin(initial)
    pendingQuery = query?.takeIf { it.generation == current }?.copy(generation = generation)
    if (query != null && pendingQuery == null) {
      floatingState.value = floatingState.value.copy(queryPreview = false, needsConfirmation = false, confirmHold = false)
    }
    return generation
  }
  /** The screenshot and the file attachment before they are sent ([ScreenshotAttachments]). */
  private val screenshots = ScreenshotAttachments(application, floatingSession, floatingState) { enterFloatingTextMode() }
  private val screenshotInvocation: String? get() = screenshots.screenshotInvocation
  private var approvedQueryText: String? = null
  private var previewInvalidatedByEdit = false
  private val workflowStore = WorkflowStore(application)
  private var workflowLoadError: String? = null
  private val workflow = WorkflowRunner(runCatching { workflowStore.read() }.getOrElse {
    workflowLoadError = it.message; null
  }, workflowStore::write)
  private fun activeWorkflow() = workflow.snapshot?.takeUnless { it.finished }

  private fun syncWorkflow() {
    val snapshot = workflow.snapshot
    val active = activeWorkflow()
    val step = active?.steps?.getOrNull(active.cursor)
    floatingState.value = floatingState.value.copy(
      workflowLines = snapshot?.steps?.mapIndexed { index, item -> "${index + 1}. ${shortcutEngine.summary(item.command)}${CapabilityRequirements.missing(getApplication(),item.command).takeIf {it.isNotEmpty()}?.joinToString(prefix=" · ",separator=" · ") ?: ""} · ${when(item.status){StepStatus.PENDING->"pendiente";StepStatus.EXECUTING->"en curso";StepStatus.COMPLETED->"completado";StepStatus.HANDED_OFF->"entregado · revisá la app";StepStatus.WAITING_INPUT->"requiere tu respuesta";StepStatus.FAILED->"falló";StepStatus.UNCERTAIN->"resultado incierto · revisá antes de seguir";StepStatus.CANCELLED->"cancelado"}}" } ?: emptyList(),
      workflowActive = active != null,
      needsConfirmation = active?.confirmed == false || confirmation != null,
      confirmHold = if (active?.confirmed == false) holdFor(active.steps.map { it.command }) else holdFor(listOfNotNull(confirmation)),
      workflowCanContinue = step?.status in listOf(StepStatus.HANDED_OFF, StepStatus.UNCERTAIN) || active?.confirmed == true && step?.status == StepStatus.PENDING,
      workflowCanRetry = step?.status in listOf(StepStatus.FAILED, StepStatus.WAITING_INPUT),
    )
  }

  private fun previewWorkflow(commands: List<PhoneCommand>) {
    if (commands.any(WorkflowRunner::isWeatherQuery)) {
      retainDecisionRequest("Las consultas al SMN se hacen de a una, fuera de secuencias. Pedila sola.")
      return
    }
    try {
      if (commands.size > 1) {
        val missing = commands.filterIsInstance<PhoneCommand.OpenApp>().firstOrNull { phoneExecutor.matchingApps(it.name).isEmpty() }
        if (missing != null) {
          retainDecisionRequest("No encontré la aplicación «${missing.name}». Revisá ese paso antes de confirmar el plan.")
          return
        }
      }
      workflow.prepare(commands)
      if (semanticDraft == null && commands.size > 1) semanticDraft = runCatching { DraftPlan.fromCommands(commands) }.getOrNull()
      previewInvalidatedByEdit = false
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
        status = "Revisá los pasos. Podés corregir el pedido o decir dale para ejecutarlo.", phoneActionCompletion = null)
      retainLocalAudio = true
      syncWorkflow()
    } catch (_: Exception) {
      retainDecisionRequest("No se pudo guardar el plan. No se ejecutó ninguna acción.")
    }
  }

  fun continueFloatingWorkflow() {
    val active = activeWorkflow() ?: return
    val step = active.steps[active.cursor]
    if (step.status == StepStatus.UNCERTAIN) workflow.acknowledgeUncertain() else workflow.resumeHandoff()
    if (workflow.snapshot?.finished == true) finishWorkflow() else advanceWorkflow()
  }

  fun retryFloatingWorkflow() {
    if (activeWorkflow() == null) return
    // 1.59.0: a step whose last dispatch is uncertain is never sent again from here.
    if (!workflow.retry { !executions.needsReconfirmation(it) }) { syncWorkflow(); return }
    advanceWorkflow()
  }

  /** The person cancelled (a button, «cancelar», «no lo hagas»). */
  fun cancelFloatingWorkflow() {
    // «Lo que no entendí»: a clarification the person gave up on, or a model's proposal they discarded.
    clarificationRequest?.first?.takeIf { clarification != null || semanticDraft != null }?.let {
      noteMissed(it, com.example.phone.MissedRequests.Ending.CLARIFICATION_CANCELLED, null)
    } ?: learningPreview?.takeIf { confirmation != null || activeWorkflow()?.confirmed == false }?.let { request ->
      noteMissed(request.text, com.example.phone.MissedRequests.Ending.PROPOSAL_DISCARDED, null,
        proposal = confirmation?.let(PhoneCommandCodec::summary) ?: "un pedido de varios pasos")
    }
    cancelWorkflowState()
  }

  /** Ends what is pending without counting it as a cancellation of the person (a failed check, a rectification). */
  private fun cancelWorkflowState() {
    keepAiOutcomes(aiOutcomes.abandon())
    clearScreenshot()
    learningPreview = null
    patternExample = null
    // Cancelling ends the operational session: the next order cannot lean on what came before.
    operationalContext.clear()
    correctable.clear()
    dropReminder()
    chains.drop()
    routinePanel.drop()
    untilPanel.drop()
    dropUnlock()
    val hadWorkflow = activeWorkflow() != null
    proposals.dropActiveProposal(); proposals.endRunningProposal("la persona canceló el pedido; no se ejecutó."); proposals.proposalCommand = null
    sessions.cancel(); floatingJob?.cancel(); cancelEarlyInterpretation()
    cancelWeatherRequest()
    workflow.cancel(); conversation.clear(); clarification=null; clarificationRequest=null; semanticDraft = null; pendingQuery = null; approvedQueryText = null
    confirmation = null; cameraCommand = null; contactsCommand = null; notificationsCommand = null; calendarQuery = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsConfirmation = false, confirmHold = false, instinctChoice = null, instinctChecking = false,
      appOptions = emptyList(), contactOptions = emptyList(), repeatOptions = emptyList(), needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false, needsWeatherLocation = false,
      status = if (hadWorkflow) "Se detuvieron los pasos pendientes. Los ya realizados no se revierten." else "Pedido cancelado.", error = null)
    syncWorkflow()
  }

  private fun advanceWorkflow(learning: InterpretationRequest? = null) {
    try {
      val command = workflow.next()
      syncWorkflow()
      if (command != null) runPhoneCommand(command, learning = learning)
    } catch (_: Exception) { retainDecisionRequest("No se pudo guardar el progreso. Revisá la app antes de continuar.") }
  }

  private fun finishWorkflow() {
    proposals.runningProposal?.takeIf { InstinctProposalCenter.isRoutine(it.command) }?.let { proposal ->
      proposals.runningProposal = null
      val steps = workflow.snapshot?.steps.orEmpty()
      val done = steps.count { it.status == StepStatus.COMPLETED || it.status == StepStatus.HANDED_OFF }
      val name = (proposal.command as PhoneCommand.Platform).argument.orEmpty()
      InstinctProposalCenter.report(getApplication(), proposal.id, com.example.phone.AckEntry(
        if (done == steps.size) com.example.phone.AckKind.OK else com.example.phone.AckKind.ERROR, proposal.order,
        "${com.example.phone.AgentIdentity.current} ejecutó la rutina $name: $done de ${steps.size} pasos."))
    }
    conversation.clear(); semanticDraft = null; clarification = null; clarificationRequest = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
      status = "Secuencia finalizada. Las entregas a otras apps se revisan allí.",
      phoneActionCompletion = "Secuencia finalizada.")
    syncWorkflow()
  }
  private var clarification: String? = null
  private var clarificationRequest: Pair<String,java.util.Calendar>? = null
  private var confirmation: PhoneCommand? = null
  private var cameraCommand: PhoneCommand? = null
  private var contactsCommand: PhoneCommand? = null
  /** The agenda, the SMN and the actions of their cards ([PanelInfoQueries]). */
  private val info = PanelInfoQueries(application, viewModelScope, floatingSession, floatingState, weather, proposals,
    object : PanelInfoQueries.Host {
      override var retainLocalAudio: Boolean
        get() = this@MainViewModel.retainLocalAudio
        set(value) { this@MainViewModel.retainLocalAudio = value }
      override val offlinePipeline: Boolean get() = this@MainViewModel.offlinePipeline
      override fun retainDecisionRequest(message: String) = this@MainViewModel.retainDecisionRequest(message)
      override fun holdForUnlock(message: String, resume: () -> Unit) = this@MainViewModel.holdForUnlock(message, resume = resume)
      override fun needsInternet() = this@MainViewModel.needsInternet()
      override fun recordAnswered(command: PhoneCommand) = this@MainViewModel.recordAnswered(command)
      override fun runStructured(command: PhoneCommand, refreshWeather: Boolean) = this@MainViewModel.runStructured(command, refreshWeather)
      override fun answerReminders(read: (Application) -> String) = this@MainViewModel.answerReminders(read)
      override fun recordLatency(stage: VoiceLatencyStage, millis: Long) = recordAssistantLatency(stage, millis)
      override fun prefill(text: String) = this@MainViewModel.prefillRejected(text)
    })
  private var calendarQuery: Pair<PhoneCommand.Platform, Long>?
    get() = info.calendarQuery
    set(value) { info.calendarQuery = value }

  fun onFloatingCalendarPermission(granted: Boolean) = info.onFloatingCalendarPermission(granted)

  private fun queryFloatingCalendar(command: PhoneCommand.Platform) {
    followUps.remember(com.example.phone.FollowUpContext.agenda(System.currentTimeMillis()))
    info.queryFloatingCalendar(command)
  }

  private fun cancelWeatherRequest() = info.cancelWeatherRequest()

  fun onFloatingWeatherPermission() = info.onFloatingWeatherPermission()

  /** The generation guards late answers. Location permissions are requested only for explicit location controls. */
  private fun queryFloatingWeather(command: PhoneCommand.Platform, refresh: Boolean = false, allowPermissionPrompt: Boolean = true) {
    if (command.action == com.example.phone.PlatformAction.WEATHER_FORECAST || command.action == com.example.phone.PlatformAction.WEATHER_TEMPERATURE ||
      command.action == com.example.phone.PlatformAction.WEATHER_RAIN)
      followUps.remember(com.example.phone.FollowUpContext.weather(command, System.currentTimeMillis()))
    info.queryFloatingWeather(command, refresh, allowPermissionPrompt)
  }

  /** An action of the answer or result card on screen ([PanelInfoQueries.runInfoAction]). */
  fun runInfoAction(action: com.example.phone.InfoAction) = info.runInfoAction(action)

  /**
   * 1.66.0: Insto Main's day touched directly (an event, the next alarm, the weather, a reminder in AHORA). Inicio
   * builds these from data it shows ([com.example.ui.screens.InicioLinks]); they take the same local paths as a card's
   * action (lock, permission and missing-app checks), never while a request is being sent.
   */
  fun runInicioAction(action: com.example.phone.InfoAction) {
    if (floatingAssistant.value.mode == FloatingMode.SENDING) return
    when (action) {
      is com.example.phone.InfoAction.OpenEvent -> info.openCalendarEvent(action)
      is com.example.phone.InfoAction.Run -> runStructured(action.command, action.refreshWeather)
      is com.example.phone.InfoAction.ShowReminders -> answerReminders { com.example.phone.UserReminders.list(it) }
      is com.example.phone.InfoAction.SendDraft, is com.example.phone.InfoAction.Prefill -> Unit
    }
  }

  /**
   * A structured command chosen on a card (or from the history): a new request that goes straight to local execution,
   * never back through audio, transcription, Decisions, extraction or a semantic check. The command's own validation,
   * permissions, confirmations and current-state checks still apply ([runPhoneCommand], and the calendar and SMN
   * queries with their permission and connection checks). Returns false, running nothing, while the panel is busy.
   */
  internal fun runStructured(command: PhoneCommand, refreshWeather: Boolean = false): Boolean {
    if (!beginStructured()) return false
    traceText = null; traceResolver = com.example.phone.ActionTrace.Resolver.REPEAT
    runBegun(command, refreshWeather)
    return true
  }

  private fun runBegun(command: PhoneCommand, refreshWeather: Boolean = false) {
    when {
      command is PhoneCommand.Platform && command.action == PlatformAction.CALENDAR_QUERY -> queryFloatingCalendar(command)
      command is PhoneCommand.Platform && WorkflowRunner.isWeatherQuery(command) -> queryFloatingWeather(command, refreshWeather)
      command is PhoneCommand.Route -> info.queryRoute(command)
      command is PhoneCommand.Arrival -> runArrival(command)
      else -> runPhoneCommand(command)
    }
  }

  /**
   * 1.62.0: «Avisale a X que llego» and what a result teaches, out of [applyPhoneActionResult] ([ActionResultFlow]).
   */
  private val resultFlow: ActionResultFlow by lazy {
    ActionResultFlow(getApplication(), viewModelScope, object : ActionResultFlow.Host {
      override fun reviewArrival(command: PhoneCommand.Arrival) = info.queryArrival(command)
      override fun retainDecisionRequest(message: String) = this@MainViewModel.retainDecisionRequest(message)
      override fun runPhoneCommand(command: PhoneCommand, confirmed: Boolean) = this@MainViewModel.runPhoneCommand(command, confirmed)
      override fun runStructured(command: PhoneCommand) { this@MainViewModel.runStructured(command) }
      override fun runChain(steps: List<PhoneCommand>) { if (beginStructured()) chains.runSteps(steps) }
      override val localRequest: Boolean get() = this@MainViewModel.localRequest != null
      override fun saveConfirmed(learning: InterpretationRequest, command: PhoneCommand, result: com.example.phone.PhoneActionResult) =
        learnedPhrases.saveConfirmed(learning, command, result)
      override fun aiExecuted(command: PhoneCommand, result: com.example.phone.PhoneActionResult) {
        aiOutcomes.executed(command, result).also { keepAiOutcomes(it); aiLearn.consider(it) }
      }
    })
  }

  /** «Avisale a X que llego» (1.46.0): a card to review or, with its message, sent ([ActionResultFlow.arrival]). */
  private fun runArrival(command: PhoneCommand.Arrival) = resultFlow.arrival(command)

  /** A repeat or a quick action read from disk and not started yet: a second tap meanwhile runs nothing. */
  private var structuredStarting = false

  /**
   * Why a structured command (a repeat, a quick action, a card's action) cannot start now, or null when it can. The
   * one rule shared by [runStructured] and the history's buttons ([RecentActions.blocked]), so a button is never
   * enabled for a tap the view model refuses. Nothing pending is ever dropped to make room.
   */
  internal fun structuredBlock(): String? = structuredReadiness(floatingState.value).reason()

  private fun structuredBusy(): String? = structuredReadiness(floatingState.value).copy(starting = false).reason()

  internal data class StructuredReadiness(
    val starting: Boolean, val listening: Boolean, val sending: Boolean, val proposal: Boolean,
    val confirmation: Boolean, val audio: Boolean, val draft: Boolean, val busy: Boolean,
  ) {
    fun reason(): String? = when {
      starting -> "Ya estoy ejecutando una acción del historial."
      listening -> "Estoy escuchando. Terminá o descartá la grabación primero."
      sending -> "Hay un pedido en curso. Esperá a que termine."
      proposal -> "Hay una propuesta de ${com.example.phone.AgentIdentity.current} esperando tu respuesta."
      confirmation -> "Hay un pedido esperando tu confirmación. Respondelo o cancelalo primero."
      audio -> "Hay un audio guardado. Envialo o descartalo primero."
      draft -> "Hay un borrador en el panel. Envialo o borralo primero."
      busy -> "Hay un pedido en curso. Terminalo o cancelalo primero."
      else -> null
    }
  }

  /** 1.63.0: Bitácora follows the inputs to the same rule while the transcript and meter change. */
  internal fun structuredReadiness(state: FloatingAssistantState) = StructuredReadiness(
    starting = structuredStarting,
    listening = state.mode == FloatingMode.LISTENING || state.mode == FloatingMode.RECORDING,
    sending = state.mode == FloatingMode.SENDING || transcribingAudio || decidingRequest,
    proposal = proposals.activeProposal != null,
    confirmation = activeWorkflow() != null || confirmation != null || pendingQuery != null || semanticDraft != null ||
      clarification != null || state.needsConfirmation || state.repeatOptions.isNotEmpty(),
    audio = pendingFloatingAudio != null || state.mode == FloatingMode.AUDIO_READY,
    draft = state.text.isNotBlank() || state.attachment != null || state.screenshotSelected,
    busy = floatingBusy(state),
  )

  /** A new request for a structured command: nothing pending is lost (false while the panel is busy). */
  private fun beginStructured(): Boolean {
    if (structuredBusy() != null) return false
    dropUnlock()
    cancelEarlyInterpretation()
    sessions.begin(com.example.session.SessionState.INTERPRETING)
    clearResultCard()
    floatingPaused = false
    localRequest = null; offlinePipeline = false
    routedRequestText = ""
    floatingState.value = floatingState.value.copy(answer = null, error = null, status = null, instinctChoice = null,
      instinctChecking = false, instinctEarly = false, instinctLocalAction = null, needsConfirmation = false, confirmHold = false, transcript = null,
      recent = null)
    return true
  }

  /**
   * A recorded command with an absolute date or time: shown as a plan to confirm, the same review as any plan, so a
   * repeat never duplicates an event or an alarm silently.
   */
  private fun reviewStructured(command: PhoneCommand, note: String = "Revisá la fecha y la hora antes de confirmar"): Boolean {
    if (!beginStructured()) return false
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    // The command's own confirmation, not a one-step plan: confirmed, it runs as the panel's action (with its card and
    // its row in the history), after its date and time are validated again ([confirmFloatingAction]).
    confirmation = command
    reviewedReplay = command
    repeatParent = null
    floatingState.value = floatingState.value.copy(needsConfirmation = true, confirmHold = holdFor(listOf(command)), mode = FloatingMode.IDLE,
      status = "$note: ${runCatching { shortcutEngine.summary(command) }.getOrDefault(PanelHistoryPolicy.name(command))}.")
    return true
  }

  /** A repeat waiting for «Confirmar»: validated again when confirmed (time passes while it is on screen). */
  private var reviewedReplay: PhoneCommand? = null
  /** «Otra vez» waiting for «Confirmar»: the command and the history row the new execution is linked to. */
  private var repeatParent: Pair<PhoneCommand, String>? = null
  private var confirmationSource: Pair<Long, suspend () -> Boolean>? = null
  private var checkingConfirmation: Long? = null

  /** The history's taps ([HistoryActions]); a run starts here, through [runStructured]. */
  private val history = HistoryActions(application, viewModelScope, audioDispatcher, floatingSession, floatingState,
    recentActions, actionResults, proposals, object : HistoryActions.Host {
      override fun structuredBlock() = this@MainViewModel.structuredBlock()
      override var structuredStarting: Boolean
        get() = this@MainViewModel.structuredStarting
        set(value) { this@MainViewModel.structuredStarting = value }
      override var confirmationSource: Pair<Long, suspend () -> Boolean>?
        get() = this@MainViewModel.confirmationSource
        set(value) { this@MainViewModel.confirmationSource = value }
      override fun runStructured(command: PhoneCommand) = this@MainViewModel.runStructured(command)
      override fun reviewStructured(command: PhoneCommand, note: String) = this@MainViewModel.reviewStructured(command, note)
      override fun beginStructured() = this@MainViewModel.beginStructured()
      override fun previewWorkflow(commands: List<PhoneCommand>) = this@MainViewModel.previewWorkflow(commands)
    })

  /** Recent actions and quick actions, from the panel's discreet button. */
  fun openRecentActions() = history.openRecentActions()

  internal val inicioHistory get() = recentActions.home
  internal fun inicioHistoryVisible(owner: String, visible: Boolean) = recentActions.homeVisible(owner, visible)
  internal fun refreshInicioHistory() = recentActions.refreshHome()
  internal fun pinInicioRoutine(id: String) = recentActions.pinRoutine(id)
  internal fun pinInicioScene(id: String) = recentActions.pinScene(id)

  /** From the home screen («Acciones recientes»): the history, silently ([HistoryActions.openRecentActionsFromHome]). */
  fun openRecentActionsFromHome() = history.openRecentActionsFromHome()
  fun closeRecentActions() = history.closeRecentActions()
  fun pinRecentAction(id: String) = history.pinRecentAction(id)
  fun unpinQuickAction(id: String) = history.unpinQuickAction(id)
  fun clearRecentActions() = history.clearRecentActions()

  /** Repeats history entry [id] from its structured command ([HistoryActions.repeatRecentAction]). */
  fun repeatRecentAction(id: String) = history.repeatRecentAction(id)

  /** «Revisar» an entry whose result is unknown ([HistoryActions.checkRecentAction]). */
  fun checkRecentAction(id: String) = history.checkRecentAction(id)

  /** «Editar y ejecutar» ([HistoryActions.editRecentAction]). */
  fun editRecentAction(id: String, values: Map<String, String>) = history.editRecentAction(id, values)

  /** Deletes the runs [ids] of one entry or one group of repeats from the history. */
  fun deleteRecentActions(ids: List<String>) = history.deleteRecentActions(ids)

  /** A quick action: one command runs like a repeat; several are the routine's plan, confirmed as always. */
  fun runQuickAction(id: String) = history.runQuickAction(id)

  /** A finished SMN or agenda answer goes to the history too: read-only, repeatable as it was asked. */
  private fun recordAnswered(command: PhoneCommand) = history.recordAnswered(command)

  private var appChoiceCommand: PhoneCommand? = null
  private var contactChoiceCommand: PhoneCommand? = null
  private var notificationsCommand: PhoneCommand? = null
  private var retainLocalAudio = false
  /**
   * A background action is running for the current request: its result, not the route that dispatched it, decides
   * whether the recording stays («Enviar audio», retry) or goes ([applyPhoneActionResult]).
   */
  private var audioAwaitsAction = false
  private var routedRequestText = ""
  private var retryLocalCommand: Pair<PhoneCommand, Boolean>? = null
  private var retryLocalText: String? = null

  fun consumePhoneActionCompletion(): String? {
    val message = floatingState.value.phoneActionCompletion ?: return null
    floatingState.value = floatingState.value.copy(phoneActionCompletion = null)
    return message
  }

  fun confirmFloatingAction(accept: Boolean, onDispatched: () -> Unit = {}) {
    pendingReminder?.let { draft -> resolveReminder(draft, accept); return }
    if (chains.resolve(accept)) return
    if (notesPanel.resolveClear(accept)) return
    if (routinePanel.resolveDelete(accept)) return
    val current = floatingGeneration
    if (checkingConfirmation == current) return
    val source = confirmationSource?.takeIf { it.first == current }?.second
    confirmationSource = null
    if (!accept || source == null) {
      applyFloatingConfirmation(accept, onDispatched)
      return
    }
    checkingConfirmation = current
    viewModelScope.launch {
      val valid = try { source() } finally {
        if (checkingConfirmation == current) checkingConfirmation = null
      }
      if (current != floatingGeneration || floatingPaused) return@launch
      if (valid) applyFloatingConfirmation(true, onDispatched)
      else {
        if (activeWorkflow()?.confirmed == false) cancelWorkflowState()
        confirmation = null
        reviewedReplay = null
        floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
        if (current == floatingGeneration) sessions.transition(current, com.example.session.SessionState.CANCELLED)
        retainDecisionRequest("La acción original ya no está disponible. Volvé a elegirla.")
      }
    }
  }

  private fun applyFloatingConfirmation(accept: Boolean, onDispatched: () -> Unit) {
    clearScreenshot()
    pendingQuery?.let { query ->
      pendingQuery = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false, queryPreview = false)
      if (!accept || query.generation != floatingGeneration) {
        sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
        floatingState.value = floatingState.value.copy(
          mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY
            else if (floatingState.value.text.isNotBlank()) FloatingMode.TYPING else FloatingMode.IDLE,
          status = "Consulta cancelada.")
        return
      }
      sessions.transition(query.generation, com.example.session.SessionState.EXECUTING)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, text = query.text,
        status = "Enviando a ${com.example.phone.AgentIdentity.current}…")
      floatingJob = viewModelScope.launch {
        dispatchFloatingTextQuery(query.text, onDispatched)
      }
      return
    }
    proposals.activeProposal?.let { proposal ->
      proposals.activeProposal = null
      if (confirmation == proposal.command) {
        confirmation = null
        floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
        if (accept) proposals.executeInstinctProposal(proposal.id)
        else {
          InstinctProposalCenter.discard(getApplication(), proposal.id)
          floatingState.value = floatingState.value.copy(status = "Propuesta de ${com.example.phone.AgentIdentity.current} descartada. No se ejecutó nada.", error = null)
          sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
        }
        return
      }
      InstinctProposalCenter.discard(getApplication(), proposal.id)
    }
    val learning = learningPreview
    learningPreview = null
    if (activeWorkflow()?.confirmed == false) {
      if (previewInvalidatedByEdit) { retainDecisionRequest("El pedido cambió. Enviá la corrección y revisá el nuevo plan antes de confirmar."); return }
      semanticDraft = null
      if (accept) {
        workflow.confirm()
        advanceWorkflow(learning)
      } else {
        learning?.let { noteMissed(it.text, com.example.phone.MissedRequests.Ending.PROPOSAL_DISCARDED, null, proposal = "un pedido de varios pasos") }
        cancelFloatingWorkflow()
      }
      return
    }
    val command = confirmation ?: return
    learnedCommandConfirmation = false
    confirmation = null
    val parent = repeatParent?.takeIf { it.first == command }?.second
    repeatParent = null
    if (accept && command == reviewedReplay) {
      reviewedReplay = null
      // Validated again now, not only when the history loaded: its date and time may have passed meanwhile.
      val replay = PanelHistoryPolicy.replay(command, System.currentTimeMillis())
      if (replay is PanelHistoryPolicy.Replay.Stale) {
        floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false, status = null, error = replay.reason)
        sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
        return
      }
      // «Otra vez»: a new execution, linked in the history to the one it repeats (that row is not rewritten).
      if (parent != null) PanelHistory.linkNext(command, parent)
    } else if (command == reviewedReplay) reviewedReplay = null
    // The confirmation of a local transcription checks the text only: the command's own confirmations still follow.
    val localCheck = localCheckCommand == command
    localCheckCommand = null
    floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
    if (!accept && learning != null)
      noteMissed(learning.text, com.example.phone.MissedRequests.Ending.PROPOSAL_DISCARDED, null, proposal = PhoneCommandCodec.summary(command))
    // A repeated agenda query is answered on the panel, as from the history ([runBegun]).
    if (accept && parent != null && command is PhoneCommand.Platform && command.action == PlatformAction.CALENDAR_QUERY)
      queryFloatingCalendar(command)
    else if (accept) runPhoneCommand(command, confirmed = !localCheck, learning = learning)
    else if (activeWorkflow() != null) cancelFloatingWorkflow()
    else floatingState.value = floatingState.value.copy(status = "Pedido cancelado.")
  }

  fun chooseFloatingApp(option: AppOption) {
    if (option !in floatingState.value.appOptions || floatingState.value.mode == FloatingMode.SENDING) return
    floatingState.value = floatingState.value.copy(appOptions = emptyList())
    val media = appChoiceCommand as? PhoneCommand.Media
    val settings = (appChoiceCommand as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.APP_SETTINGS }
    appChoiceCommand = null
    runPhoneCommand(media?.copy(packageName = option.packageName) ?: settings?.copy(argument=option.packageName) ?: PhoneCommand.OpenApp(option.packageName))
  }

  private val surfacePermissions = SurfacePermissionRequests()

  internal fun claimMicrophonePermission(owner: String): String? =
    surfacePermissions.claim(SurfacePermission.MICROPHONE, owner, floatingGeneration)

  internal fun consumeMicrophonePermission(owner: String, token: String): Boolean =
    surfacePermissions.consume(SurfacePermission.MICROPHONE, owner, token, floatingGeneration)

  internal fun claimSurfacePermission(kind: SurfacePermission, owner: String): String? =
    if (kind.pending(floatingState.value)) surfacePermissions.claim(kind, owner, floatingGeneration) else null

  internal fun completeSurfacePermission(kind: SurfacePermission, owner: String, token: String, granted: Boolean) {
    if (surfacePermissions.consume(kind, owner, token, floatingGeneration) && kind.pending(floatingState.value)) {
      resolveSurfacePermission(kind, granted)
    }
  }

  internal fun abandonSurfacePermissions(owner: String) {
    surfacePermissions.abandon(owner, floatingGeneration).forEach {
      if (it.pending(floatingState.value)) resolveSurfacePermission(it, false)
    }
  }

  internal fun surfaceDialogOpen(): Boolean = surfacePermissions.hasPrompt(floatingGeneration) ||
    floatingState.value.unlockRequest != null

  private fun resolveSurfacePermission(kind: SurfacePermission, granted: Boolean) {
    when (kind) {
      SurfacePermission.MICROPHONE -> Unit
      SurfacePermission.CAMERA -> onFloatingCameraPermission(granted)
      SurfacePermission.NOTIFICATIONS -> onFloatingNotificationsPermission(granted)
      SurfacePermission.CONTACTS -> onFloatingContactsPermission(granted)
      SurfacePermission.CALENDAR -> onFloatingCalendarPermission(granted)
      SurfacePermission.WEATHER -> onFloatingWeatherPermission()
    }
  }

  fun onFloatingCameraPermission(granted: Boolean) {
    val command = cameraCommand ?: return
    cameraCommand = null
    floatingState.value = floatingState.value.copy(needsCamera = false)
    if (granted) runPhoneCommand(command)
    else floatingState.value = floatingState.value.copy(error = "No se habilitó la cámara. El pedido se conserva; la linterna no se cambió.", status = null)
  }

  fun onFloatingNotificationsPermission(granted: Boolean) {
    val command=notificationsCommand?:return
    notificationsCommand=null
    floatingState.value=floatingState.value.copy(needsNotifications=false)
    if(granted)runPhoneCommand(command)
    else floatingState.value=floatingState.value.copy(error="Sin notificaciones no se aplicó el modo temporal. Podés habilitarlas en Ajustes y reintentar.")
  }

  fun onFloatingContactsPermission(granted: Boolean) {
    val command = contactsCommand ?: return
    contactsCommand = null
    floatingState.value = floatingState.value.copy(needsContacts = false)
    if (granted) runPhoneCommand(command)
    else floatingState.value = floatingState.value.copy(error = "No se habilitaron los contactos. El pedido se conserva; podés indicar el número.", status = null)
  }

  fun chooseFloatingContact(option: ContactOption) {
    if (option !in floatingState.value.contactOptions || floatingState.value.mode == FloatingMode.SENDING) return
    floatingState.value = floatingState.value.copy(contactOptions = emptyList())
    val pending = contactChoiceCommand
    contactChoiceCommand = null
    if (contactMemory.chosen(option, pending)) return
    val number = PhoneNumbers.canonical(option.number) ?: return
    // The chosen number replaces the name; a WhatsApp message still goes through its confirmation.
    runPhoneCommand(if (pending is PhoneCommand.Platform && pending.action == PlatformAction.MESSAGE_SEND)
      pending.copy(argument = number) else PhoneCommand.Dial(option.number))
  }

  /**
   * 1.57.0: un pedido de música hablado presta su audio original a la resolución de Spotify, que puede escucharlo una
   * segunda vez si el nombre no se resolvió ([com.example.phone.MusicAudio]). Un enlace duro (o una copia) en la caché
   * privada, atado a este pedido y esta sesión; cualquier otro pedido lo retira. Un pedido escrito no presta nada.
   */
  private fun lendMusicAudio(session: Long, command: PhoneCommand) {
    val music = command as? PhoneCommand.MusicSearch
    val audio = pendingFloatingAudio?.file
    val rehearer = musicRehearer
    val app = getApplication<Application>()
    if (music == null || audio == null || rehearer == null || !com.example.phone.MusicRecognitionSettings.read(app).rehear) {
      com.example.phone.MusicAudio.revoke()
      return
    }
    com.example.phone.MusicAudio.offer(session, music, audio, java.io.File(app.cacheDir, "music-rehear"), rehearer) { from, to ->
      runCatching { android.system.Os.link(from.absolutePath, to.absolutePath); true }.getOrDefault(false)
    }
  }

  /** «¿Por qué?» (1.63.0): the request's text and who resolved it, for the history row the next action writes. */
  private var traceText: String? = null
  private var traceResolver = com.example.phone.ActionTrace.Resolver.PHONE

  private fun runPhoneCommand(command: PhoneCommand, confirmed: Boolean = false, learning: InterpretationRequest? = null) {
    com.example.phone.ActionTrace.hint(traceText, if (learning != null) com.example.phone.ActionTrace.Resolver.AI else traceResolver)
    // «Hasta que termine la clase» (1.48.0): the event is chosen first (chips when two fit).
    if (untilPanel.intercept(command)) return
    if (command is PhoneCommand.Platform && WorkflowRunner.isWeatherQuery(command)) {
      queryFloatingWeather(command)
      return
    }
    if (command is PhoneCommand.Route) {
      info.queryRoute(command)
      return
    }
    if (command is PhoneCommand.Arrival) {
      runArrival(command)
      return
    }
    if (command is PhoneCommand.Platform && command.action == PlatformAction.ROUTINE_RUN) {
      val generation = floatingGeneration
      val app = getApplication<Application>()
      val name = PhoneCommandParser.normalize(command.argument.orEmpty())
      floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
      viewModelScope.launch {
        val loaded = withContext(Dispatchers.IO) {
          runCatching { PanelHistory.routines(app).read().singleOrNull { PhoneCommandParser.normalize(it.name) == name } }
        }
        if (generation != floatingGeneration || floatingPaused) return@launch
        val routine = loaded.getOrElse {
          retainDecisionRequest("No se pudo leer la configuración de rutinas. No se ejecutó ningún paso.")
          return@launch
        }
        // 1.48.0: a routine saved with «guardá eso como…» runs like a chained request (its card and «Deshacer»).
        if (routine?.origin == com.example.phone.RoutineOrigin.USER_DEMONSTRATED) chains.runSteps(routine.commands)
        else if (routine != null) previewWorkflow(routine.commands)
        else retainDecisionRequest("No encontré esa rutina configurada. Podés consultar tus rutinas o importar plantillas revisadas.")
      }
      return
    }
    val session = floatingGeneration
    // A cancelled or finished request never executes, whatever answer or callback arrives for it.
    if (!sessions.canExecute(session)) return
    val ticket = executions.admit(session, command) ?: return
    lendMusicAudio(session, command)
    if (!sessions.transition(session, com.example.session.SessionState.EXECUTING)) {
      executions.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
      return
    }
    clarificationRequest = null
    clarification = null
    confirmation = null
    cameraCommand = null
    contactsCommand = null
    notificationsCommand = null
    if (activeWorkflow() != null) try {workflow.beginReplacement(command)} catch (_: Exception) {
      executions.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
      retainDecisionRequest("No se pudo guardar el paso. No se ejecutó la acción."); return
    }
    val writeAhead = activeWorkflow() == null && proposals.proposalCommand == null && PanelHistory.needsWriteAhead(command)
    val omniremote = InstinctCapabilities.isOmniremote(command)
    if (writeAhead || omniremote || command is PhoneCommand.Platform && command.action == PlatformAction.EXECUTE_APP_SHORTCUT) {
      // The result arrives after the route returns: the recording waits for it instead of being deleted now.
      retainLocalAudio = true
      audioAwaitsAction = true
      dispatchBackgroundAction(ticket, confirmed, learning, writeAhead, omniremote)
      return
    }
    val reservation = ActionResources.acquire(command)
    if (reservation == null) {
      val busy = ActionResources.busy()
      executions.complete(ticket, busy)
      applyPhoneActionResult(command, confirmed, busy, learning)
      return
    }
    val result = try {
      actionResults.probe(command)
      val started = monotonicClock()
      phoneExecutor.execute(command, confirmed, healthSession = session, reservation = reservation,
        temporaryEdit = temporaryEditFor(command), timerEdit = timerEditFor(command)).also {
        recordAssistantLatency(VoiceLatencyStage.DISPATCH, monotonicClock() - started)
      }
    } catch (error: Throwable) {
      reservation.close()
      throw error
    }
    if (activeWorkflow() != null && OutcomeSettling.timeoutMillis(command, result) > 0) {
      settleWorkflowStep(ticket, result, reservation, confirmed, learning)
      return
    }
    executions.complete(ticket, result)
    if (learning != null && result.confirmation == command) learningPreview = learning
    try {
      applyPhoneActionResult(command, confirmed, result, learning, reservation)
    } catch (error: Throwable) {
      reservation.close()
      throw error
    }
  }

  private fun settleWorkflowStep(ticket: com.example.session.ActionExecutionLedger.Ticket, result: PhoneActionResult,
    reservation: ActionResources.Reservation, confirmed: Boolean, learning: InterpretationRequest?) {
    val command = ticket.command
    val verifier = AndroidActionOutcomeVerifier(getApplication())
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
    val running = executionScope.async {
      reservation.use {
        val began = monotonicClock()
        val observation = verifier.settle(command, null, result, verifier.reread(command, null, result))
        recordAssistantLatency(VoiceLatencyStage.VERIFY, monotonicClock() - began)
        val spotify = com.example.phone.PlaybackDispatch.of(result.executionData)?.mechanism ==
          com.example.phone.PlaybackMechanism.SPOTIFY_API
        when (observation.verdict) {
          OutcomeVerdict.VERIFIED -> result.copy(message = if (spotify) observation.detail else result.message,
            outcome = PhoneActionOutcome.COMPLETED, verifiedLocally = true)
          OutcomeVerdict.NOT_ACHIEVED -> result.copy(message = observation.detail, outcome = PhoneActionOutcome.REJECTED)
          OutcomeVerdict.INDETERMINATE -> result.copy(message = observation.detail, outcome = PhoneActionOutcome.UNCERTAIN)
          OutcomeVerdict.NOT_OBSERVABLE -> if (spotify) result.copy(message = observation.detail, outcome = PhoneActionOutcome.UNCERTAIN) else result
        }
      }
    }
    running.invokeOnCompletion { reservation.close() }
    viewModelScope.launch {
      val checked = running.await()
      if (executions.complete(ticket, checked) && ticket.session == floatingGeneration)
        applyPhoneActionResult(command, confirmed, checked, learning)
    }
  }

  private fun dispatchBackgroundAction(ticket: com.example.session.ActionExecutionLedger.Ticket, confirmed: Boolean,
    learning: InterpretationRequest?, writeAhead: Boolean, omniremote: Boolean) {
    val app = getApplication<Application>()
    val command = ticket.command
    val journalTicket = if (activeWorkflow() == null && proposals.proposalCommand == null) PanelHistory.ticket(command) else null
    val session = ticket.session
    fun current() = session == floatingGeneration && !floatingPaused
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
    val temporaryEdit = temporaryEditFor(command)
    val timerEdit = timerEditFor(command)
    val running = executionScope.async {
      if (!current()) return@async null
      val reserved = ActionResources.acquire(command) ?: return@async ActionResources.busy()
      reserved.use {
        if (writeAhead && (journalTicket == null || !PanelHistory.begin(app, journalTicket))) {
          return@async PhoneActionResult("No se pudo guardar la ejecución. La acción sigue pendiente.", outcome = PhoneActionOutcome.REJECTED)
        }
        if (!current()) {
          if (writeAhead && journalTicket != null) PanelHistory.finishDispatch(app, journalTicket, null)
          return@async null
        }
        val started = monotonicClock()
        val id = journalTicket?.id ?: if (omniremote) UUID.randomUUID().toString() else null
        val result = phoneExecutor.execute(command, confirmed, executionId = id, foreground = omniremote,
          healthSession = session, reservation = reserved, canLaunch = ::current, temporaryEdit = temporaryEdit,
          timerEdit = timerEdit)
        recordAssistantLatency(VoiceLatencyStage.DISPATCH, monotonicClock() - started)
        if (journalTicket != null) {
          if (writeAhead) PanelHistory.finishDispatch(app, journalTicket, result)
          else if (result.outcome != PhoneActionOutcome.NEEDS_INPUT)
            PanelHistory.record(app, journalTicket, ActionOutcomeRules.judge(command, null, null, result))
        }
        result
      }
    }
    viewModelScope.launch {
      val result = running.await()
      if (result == null) {
        executions.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
        if (session == floatingGeneration) {
          audioAwaitsAction = false
          retainDecisionRequest("La acción quedó pendiente. Podés reintentar.")
        }
        return@launch
      }
      if (executions.complete(ticket, result) && session == floatingGeneration) {
        if (learning != null && result.confirmation == command) learningPreview = learning
        applyPhoneActionResult(command, confirmed, result, learning, recordedBeforeDispatch = journalTicket != null)
      }
    }
  }

  /** A new request: the last result card (and its «Deshacer») goes. */
  private fun clearResultCard() {
    actionResults.forget()
    chains.forget()
    if (floatingState.value.resultCard != null) floatingState.value = floatingState.value.copy(resultCard = null)
    dropFinishedWorkflow()
  }

  /** A finished (or cancelled) plan only describes the request that produced it: it never outlives it. */
  private fun dropFinishedWorkflow() {
    if (workflow.snapshot?.finished != true) return
    runCatching { workflow.clear() }
    syncWorkflow()
  }

  /** «Deshacer» on the result card: once, within its window, through the journal and the same verifier. */
  fun undoFloatingResult() { if (!chains.undo()) actionResults.undo() }

  /**
   * A habit chip: never run by itself. An action is shown to confirm, as a reviewed repeat; «¿Cómo viene el día?» is
   * a read and is answered.
   */
  fun chooseHabit(suggestion: com.example.phone.HabitSuggestions.Suggestion) {
    if (suggestion !in floatingState.value.habits) return
    // Ambient (1.47.0): checked again off the main thread; a chip whose moment passed goes and nothing runs.
    viewModelScope.launch {
      if (!habits.stillValid(suggestion)) {
        habits.stale(suggestion.key)
        floatingState.value = floatingState.value.copy(status = "Esa sugerencia ya no aplica.", error = null)
        return@launch
      }
      if (suggestion in floatingState.value.habits) runHabit(suggestion)
    }
  }

  private fun runHabit(suggestion: com.example.phone.HabitSuggestions.Suggestion) {
    val command = suggestion.command
    if (suggestion.kind == com.example.phone.HabitSuggestions.Kind.PROACTIVE && command != null) {
      // A suggested scene (1.46.0): the chip is the person's tap; it runs as if said, with its card and «Deshacer».
      if (structuredBusy() != null) return
      val app = getApplication<Application>()
      viewModelScope.launch(Dispatchers.IO) { runCatching { com.example.phone.ProactiveScheduler.accepted(app) } }
      habits.mute(suggestion.key)
      runStructured(command)
      return
    }
    val started = if (command == null) {
      if (structuredBusy() != null) false else { briefings.answer(com.example.phone.BriefingDay.TODAY); true }
    } else reviewStructured(command, "Sugerencia según tus hábitos")
    if (started) habits.used(suggestion.key)
  }

  /** «Ahora no» (1.47.0): hidden for some hours; dismissed again and again, Ambient stops suggesting it. */
  fun snoozeHabit(suggestion: com.example.phone.HabitSuggestions.Suggestion) {
    if (suggestion.kind == com.example.phone.HabitSuggestions.Kind.PROACTIVE) { muteHabit(suggestion); return }
    habits.snooze(suggestion.key)
  }

  /** «No sugerir esto»: kept on the phone (and in backups, only its key). */
  fun muteHabit(suggestion: com.example.phone.HabitSuggestions.Suggestion) {
    habits.mute(suggestion.key)
    if (suggestion.kind == com.example.phone.HabitSuggestions.Kind.PROACTIVE) {
      val app = getApplication<Application>()
      val scene = (suggestion.command as? PhoneCommand.Scene)?.name ?: return
      viewModelScope.launch(Dispatchers.IO) { runCatching { com.example.phone.ProactiveScheduler.dismissed(app, scene) } }
      return
    }
    viewModelScope.launch { runCatching { repository.muteHabitSuggestion(suggestion.key) } }
  }

  /** «¿La próxima vez lo hago sin IA?» (1.40.0). */
  private val aiLearn by lazy {
    AiLearnOffers(getApplication(), viewModelScope, learnedPhrases, object : AiLearnOffers.Host {
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun excluded() = floatingState.value.sourceContext != null || chains.owns(floatingState.value.resultCard)
    })
  }

  init {
    // Declared after [aiLearn] so its delegate exists when the first state arrives.
    viewModelScope.launch { floatingState.collect { aiLearn.observe(it) } }
  }

  fun learnFromAi() { aiLearn.accept() }
  fun neverLearnFromAi() { aiLearn.never() }

  /** A touch on the answer or result card cuts the reading aloud, and a follow-up listening (1.40.0). */
  fun stopAnswerSpeech() { answerSpeech.stop(); followUps.touched() }

  private fun applyPhoneActionResult(
    command: PhoneCommand,
    confirmed: Boolean,
    result: com.example.phone.PhoneActionResult,
    learning: InterpretationRequest? = null,
    reservation: ActionResources.Reservation? = null,
    recordedBeforeDispatch: Boolean = false,
  ) {
    resultFlow.arrivalResult(command, result)
    val inWorkflow = activeWorkflow() != null
    if (inWorkflow) reservation?.close()
    if (inWorkflow) try {workflow.accept(result)} catch (_: Exception) {
      com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ASSURANCE_PERSISTENCE_FAILED)
      workflow.markUncertainInMemory()
      retainDecisionRequest("No se pudo guardar el resultado. Revisá la app antes de continuar; no se repetirá el paso.")
      syncWorkflow(); return
    }
    resultFlow.learn(command, result, learning)
    // A message, a call, a file: no follow-up listening after it (1.40.0). A choice still pending is a question.
    if (result.confirmation == null && result.outcome != PhoneActionOutcome.NEEDS_INPUT)
      followUpExcluded = !com.example.speech.AnswerSpeechContent.speakable(command)
    patternExample?.let { (request, proposed) ->
      // A pending confirmation keeps the example until the same command is executed.
      if (proposed == command && result.confirmation == null) {
        patternExample = null
        if (!inWorkflow) learnedPhrases.savePatternExample(request, command, result)
      }
    }
    // A proposal from Instinct is not the user's turn: it never becomes a reference for the next order.
    // The steps of a routine Instinct asked for are not the user's turns either.
    val instinctRoutine = proposals.runningProposal?.let { InstinctProposalCenter.isRoutine(it.command) } == true
    val observedProposal = proposals.runningProposal?.takeIf {
      !inWorkflow && !instinctRoutine && command == proposals.proposalCommand &&
        OutcomeSettling.timeoutMillis(command, result) > 0
    }
    if (observedProposal != null) proposals.runningProposal = null
    else if (command != proposals.proposalCommand && !instinctRoutine) operationalContext.record(command, result)
    else if (!instinctRoutine) proposals.runningProposal?.let { proposal ->
      InstinctProposalCenter.report(getApplication(), proposal, result)
      if (InstinctAck.kindOf(result).final) proposals.runningProposal = null
    }
    val correction = pendingCorrection?.takeIf { it.command == command }
    if (result.confirmation == null) pendingCorrection = null
    confirmation = result.confirmation
    if (result.needsCamera) cameraCommand = command
    if (result.needsContacts) contactsCommand = command
    if (result.needsNotifications) notificationsCommand = command
    appChoiceCommand = command.takeIf {result.appOptions.isNotEmpty()}
    contactChoiceCommand = (result.pendingCommand ?: command).takeIf {result.contactOptions.isNotEmpty()}
    retainLocalAudio = result.retainRequest
    // A background action's recording was kept until now: a result that does not keep the request lets it go.
    if (audioAwaitsAction) {
      audioAwaitsAction = false
      if (!result.retainRequest) floatingSession.discardPending()
    }
    retryLocalCommand = if (result.retainRequest) command to confirmed else null
    retryLocalText = if (result.retainRequest) routedRequestText else null
    val nextMode = if (result.retainRequest && pendingFloatingAudio != null) FloatingMode.AUDIO_READY
      else if (result.retainRequest && floatingState.value.text.isNotBlank()) FloatingMode.TYPING else FloatingMode.IDLE
    floatingState.value = floatingState.value.copy(mode = nextMode,
      text = if (result.retainRequest) floatingState.value.text else "",
      error = if (result.outcome == PhoneActionOutcome.REJECTED) result.message else null,
      status = if (result.outcome == PhoneActionOutcome.REJECTED) null else result.message, needsWhatsAppAccessibility = false, needsConfirmation = result.confirmation != null,
      confirmHold = holdFor(listOfNotNull(result.confirmation)),
      accessSettingsAction = result.accessSettingsAction,
      appOptions = result.appOptions, needsCamera = result.needsCamera, needsGroqKey = false,
      needsContacts = result.needsContacts, needsNotifications = result.needsNotifications, contactOptions = result.contactOptions,
      // Spotify Web API has no foreground handoff. Keep its result card and recovery actions until dismissed.
      phoneActionCompletion = result.message.takeIf {
        !inWorkflow && (result.outcome == PhoneActionOutcome.COMPLETED || result.outcome == PhoneActionOutcome.HANDOFF) &&
          com.example.phone.PlaybackDispatch.of(result.executionData)?.mechanism != com.example.phone.PlaybackMechanism.SPOTIFY_API
      },
      resultCard = if (inWorkflow) null else notesPanel.decorate(actionResults.cardFor(command, result,
        // Instinct's proposals are in the journal already: the panel's history keeps the person's own actions.
        record = !recordedBeforeDispatch && command != proposals.proposalCommand, reservation = reservation,
        afterVerification = observedProposal?.let { proposal ->
          val app = getApplication<Application>()
          val report: (Observation) -> Unit = { observation -> InstinctProposalCenter.report(app, proposal, result, observation) }
          report
        } ?: missedMusic(command, routedRequestText), correction = correction)))
    if (!inWorkflow) contactMemory.offered(result.rechoose, if (result.rechoose != null) result.pendingCommand ?: command else null)
    // «Otra vez» never repeats a message, a call, a step of a plan nor anything of Instinct's: what came last is noted.
    if (result.confirmation == null && result.outcome != PhoneActionOutcome.NEEDS_INPUT && (inWorkflow || instinctRoutine ||
        command == proposals.proposalCommand || !com.example.phone.ActionRepeatPolicy.repeatable(command)))
      com.example.phone.ActionRepeatMemory.markOther()
    // 1.54.0: una corrección de nombre de música espera solo al próximo pedido de música; cualquier otro la descarta.
    if (command !is PhoneCommand.MusicSearch) com.example.phone.MusicLearning.clear()
    if (!inWorkflow && command != proposals.proposalCommand && !instinctRoutine && result.confirmation == null &&
      com.example.phone.ActionCorrectionPolicy.correctable(command, result.outcome))
      correctable.remember(command, PanelHistory.lastIssued?.takeIf { it.command == command }?.id, result.modeLease?.id,
        result.timerId)
    // Stopped only by the lock screen: the same interpreted command runs again once unlocked, with the same checks.
    val heldForUnlock = !inWorkflow && command != proposals.proposalCommand && !instinctRoutine &&
      com.example.phone.UnlockThenResume.lockedOnly(result)
    sessions.transition(floatingGeneration, when {
      inWorkflow && workflow.snapshot?.finished != true -> com.example.session.SessionState.AWAITING_CONFIRMATION
      result.confirmation != null -> com.example.session.SessionState.AWAITING_CONFIRMATION
      result.outcome == PhoneActionOutcome.NEEDS_INPUT || result.needsCamera || result.needsContacts ||
        result.needsNotifications || result.appOptions.isNotEmpty() || result.contactOptions.isNotEmpty() -> com.example.session.SessionState.AWAITING_CLARIFICATION
      result.outcome == PhoneActionOutcome.REJECTED -> com.example.session.SessionState.FAILED
      else -> com.example.session.SessionState.COMPLETED
    })
    if (inWorkflow) {
      syncWorkflow()
      if (workflow.snapshot?.finished == true) finishWorkflow()
      else if (result.outcome == PhoneActionOutcome.COMPLETED) advanceWorkflow()
    }
    if (!result.retainRequest && !inWorkflow) {
      floatingSession.discardPending()
    }
    if (heldForUnlock) holdForUnlock(result.message) { runPhoneCommand(command, confirmed) }
  }

  /** «Desbloquear y seguir»: the request held while the system unlocks ([UnlockController]). */
  private val unlock = UnlockController(viewModelScope, monotonicClock, floatingSession, floatingState)

  private fun holdForUnlock(message: String, cancelled: () -> Unit = {}, resume: () -> Unit) =
    unlock.holdForUnlock(message, cancelled, resume)

  /** Called by the panel before it asks the system: true once per attempt, even across a recreation. */
  fun claimUnlockRequest(operation: Long): Boolean = unlock.claimUnlockRequest(operation)

  /** The system's answer ([UnlockController.onUnlockResult]). */
  fun onUnlockResult(operation: Long, unlocked: Boolean) = unlock.onUnlockResult(operation, unlocked)

  /** «Cancelar» while the panel waits for the unlock. */
  fun cancelUnlock() = unlock.cancelUnlock()

  /** Another request or a closed panel: nothing held runs later. */
  private fun dropUnlock() = unlock.dropUnlock()

  /** Returns false only when this is a general query for Instinct. */
  private suspend fun routeFloatingRequest(text: String, onDispatched: () -> Unit, voice: Boolean = false): Boolean {
    // «¿Por qué?» (1.63.0): a new request, resolved on the phone until an AI provider is asked.
    traceText = text; traceResolver = com.example.phone.ActionTrace.Resolver.PHONE
    retainLocalAudio = false
    audioAwaitsAction = false
    earlyInterpretation = null
    answerSpeech.stop()
    val normalized = PhoneCommandParser.normalize(text)
    val diagnostic = CapabilityHealthCommand.of(
      (LocalIntentRegistry.default.matchPhrase(PhoneCommandParser.canonicalRequest(normalized)) as? PhoneRoute.Local)?.command)
    if (diagnostic != null) {
      val generation = floatingGeneration
      if (!sessions.transition(generation, com.example.session.SessionState.EXECUTING)) return true
      decidingRequest = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Consultando la salud de Insto…")
      val health = CapabilityHealthRuntime.current()
      val reply = try {
        withContext(Dispatchers.IO) { health?.answer(diagnostic) }
      } finally {
        if (generation == floatingGeneration) decidingRequest = false
      }
        ?: "El Centro de salud todavía se está preparando."
      if (generation == floatingGeneration && !floatingPaused) {
        sessions.transition(generation, com.example.session.SessionState.COMPLETED)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null,
          status = reply, answer = com.example.phone.InfoAnswer.text("Centro de salud", reply), error = null)
        answerSpeech.diagnostic(reply)
      }
      return true
    }
    if (approvedQueryText == text) { approvedQueryText = null; return false }
    pendingQuery?.let {
      if (normalized in listOf("si", "dale", "confirmar", "confirmo", "ok", "no", "cancelar")) {
        if (voice) floatingSession.discardPending() // This recording is the answer, not the query.
        confirmFloatingAction(normalized !in listOf("no", "cancelar"), onDispatched); return true
      }
      pendingQuery = null
      floatingState.value = floatingState.value.copy(queryPreview = false, needsConfirmation = false, confirmHold = false)
    }
    pendingReminder?.let { draft ->
      if (normalized in listOf("si", "dale", "guardar", "guarda", "guardalo", "confirmar", "confirmo", "ok")) { resolveReminder(draft, true); return true }
      if (normalized in listOf("no", "cancelar", "cancela", "dejalo")) { resolveReminder(draft, false); return true }
      dropReminder()
    }
    if (chains.answer(normalized)) return true
    if (notesPanel.answer(text, normalized)) return true
    if (workflowLoadError != null) {
      if (normalized in listOf("cancelar", "descartar")) { workflow.clear(); workflowLoadError = null }
      else { retainDecisionRequest(workflowLoadError + " Decí cancelar para descartar el registro dañado."); return true }
    }
    if (normalized in listOf("cancelar", "cancela", "dejalo", "olvidalo") || normalized == "no" &&
      (activeWorkflow() != null || semanticDraft != null || clarification != null || confirmation != null ||
        floatingState.value.contactOptions.isNotEmpty() || floatingState.value.appOptions.isNotEmpty() ||
        floatingState.value.repeatOptions.isNotEmpty())) {
      cancelFloatingWorkflow(); return true
    }
    val pendingAction = activeWorkflow()?.confirmed == false || semanticDraft != null || clarification != null ||
      confirmation != null || floatingState.value.contactOptions.isNotEmpty() || floatingState.value.appOptions.isNotEmpty() ||
      floatingState.value.repeatOptions.isNotEmpty()
    // «No lo hagas», «No envíes ese mensaje»: cancels what is pending and never runs or sends it.
    if (RequestSafetyPolicy.cancelsPending(text)) {
      if (pendingAction) cancelFloatingWorkflow()
      else retainDecisionRequest("No hay ninguna acción pendiente. No se ejecutó ni se envió nada.")
      return true
    }
    // «No, mejor a las 7:30» (1.38.0): a local correction of the last panel action, without a new action nor a model.
    // Anything that is not clearly one ends the correctable action and follows the usual circuit.
    val lastAction = if (pendingAction || activeWorkflow() != null) null else correctable.current()
    val voiceCorrection = lastAction?.let { actionCorrections.parse(text, it.command, correctable.elapsed() ?: 0) }
    correctable.newRequest(isCorrection = voiceCorrection != null)
    if (voiceCorrection != null && lastAction != null)
      return runCorrection(voiceCorrection.copy(leaseId = lastAction.leaseId, timerId = lastAction.timerId), lastAction.historyId, text)
    // «Otra vez», «lo mismo que ayer»: only the whole phrase, read locally (never Gemini); always shown to confirm.
    if (!pendingAction && activeWorkflow() == null && floatingState.value.sourceContext == null) {
      com.example.phone.ActionRepeatParser.parse(text)?.let { request -> offerRepeat(request); return true }
    }
    // «Recordame sacar la ropa cuando desbloquee el teléfono» (1.38.0): local, never sent to a model with its text.
    // Not for shared text, nor over a pending action.
    followUpExcluded = floatingState.value.sourceContext != null
    if (!pendingAction && activeWorkflow() == null && floatingState.value.sourceContext == null) {
      // «¿Y mañana?» after the weather or the agenda (1.40.0): with a context of the last 2 minutes, in memory only.
      when (val next = followUps.resolve(text)) {
        is com.example.phone.FollowUp.Weather -> { runPhoneCommand(next.command); return true }
        is com.example.phone.FollowUp.Request -> return routeFloatingRequest(next.text, onDispatched, voice)
        null -> Unit
      }
      // «Guardá eso como modo cine», «borrá la rutina modo cine» (1.48.0): the whole phrase, on the phone.
      if (routinePanel.handle(text)) return true
      // «¿Qué podés hacer?» and «¿qué tengo puesto?» (1.44.0): the whole phrase only, on the phone.
      if (openCatalogByVoice(text)) return true
      if (NowStrip.parseVoice(text)) { nowPanel.answer(); return true }
      // «¿Cómo viene el día?» (1.39.0): the whole phrase only; «¿qué tengo hoy?» stays the agenda query.
      com.example.phone.DayBriefingParser.parse(text)?.let { briefings.answer(it); return true }
      // Feriados (1.58.0): the whole phrase only, answered from the cached list of ArgentinaDatos.
      com.example.phone.HolidayQuestion.parse(text)?.let { holidays.answer(it); return true }
      // Notas y listas (1.40.0): on the phone only, never a model, Instinct, the log nor the mailbox.
      // «Abrí los ajustes del clima», «configurá los lugares» (1.40.0): Insto's own Ajustes, on the phone.
      if (openSettingsByVoice(text)) return true
      if (contactMemory.handle(text)) return true
      if (notesPanel.tryChain(text) || notesPanel.handle(text)) return true
      when (val reminder = com.example.phone.UserReminderParser.parse(text)) {
        null -> Unit
        is com.example.phone.UserReminderRequest.Create -> { offerReminder(reminder.draft); return true }
        is com.example.phone.UserReminderRequest.Unclear -> { retainDecisionRequest(reminder.message); return true }
        is com.example.phone.UserReminderRequest.Refused -> {
          GeminiDiagnostics.routerResult(InterpretationResult.Rejected(reminder.message, reminder.reason))
          retainDecisionRequest(reminder.message); return true
        }
        com.example.phone.UserReminderRequest.List -> { answerReminders { com.example.phone.UserReminders.list(it) }; return true }
        is com.example.phone.UserReminderRequest.Delete -> { answerReminders { com.example.phone.UserReminders.delete(it, reminder.query) }; return true }
      }
      // «Poné una alarma a las 7 y activá No molestar» (1.39.0): every part local, or today's path unchanged.
      if (chains.tryChain(text)) return true
    }
    // «No, prendé la linterna»: the «no» answers what came before; the affirmative order is routed again from the
    // start, through the same safety rules, confirmations and final semantic check as any other order.
    RequestSafetyPolicy.rectification(text)?.let { rectification ->
      if (activeWorkflow()?.confirmed == true) {
        retainDecisionRequest("Hay una secuencia en curso. Continuá o cancelala antes de iniciar otra acción."); return true
      }
      // Pending references only: the plan awaiting confirmation (or its draft, which survives a typed edit).
      val context = listOfNotNull(confirmation) + (activeWorkflow()?.steps?.map { it.command } ?: emptyList()) +
        (semanticDraft?.steps?.mapNotNull { runCatching { it.complete(java.util.Calendar.getInstance()) }.getOrNull() } ?: emptyList()) +
        listOfNotNull(PhoneCommand.Volume(VolumeOp.SET).takeIf { clarification == "volume" })
      val order = if (!rectification.anaphoric) rectification.order
        else RequestSafetyPolicy.resolveAnaphora(rectification.order, context) ?: run {
          retainDecisionRequest("¿Qué querés cambiar? Decí la orden completa, por ejemplo «poné el volumen al 30»."); return true
        }
      if (pendingAction) cancelWorkflowState()
      // Not the transcript itself: the usual path, with Gemini before any Instinct choice.
      return routeFloatingRequest(order, onDispatched)
    }
    // «No abras Spotify, abrí YouTube», «Llamá a Juan, no a Pedro»: only the order goes on, through the same path as
    // any other. The prohibited clause is not in the text any later stage reads, so nothing can run it.
    RequestSafetyPolicy.withoutProhibitions(text)?.let { order -> return routeFloatingRequest(order, onDispatched, voice) }
    val active = activeWorkflow()
    when (val phraseCommand = PhraseVoiceCommands.parse(text, phoneParser)) {
      PhraseVoiceCommand.ForgetLast -> { forgetLastLearnedPhrase(); return true }
      PhraseVoiceCommand.Show -> { openLearnedPhrases(onDispatched); return true }
      is PhraseVoiceCommand.Teach, is PhraseVoiceCommand.CorrectLast -> {
        if (active != null || confirmation != null || semanticDraft != null) {
          retainDecisionRequest("Terminá o cancelá el pedido en curso antes de enseñarme una frase.")
        } else manageLearnedPhrase(phraseCommand)
        return true
      }
      null -> Unit
    }
    if (active != null) {
      if (!active.confirmed && normalized in listOf("si", "dale", "ejecutar", "confirmar", "confirmo", "ok")) { confirmFloatingAction(true); return true }
      if (active.confirmed && normalized in listOf("continua", "continuar", "listo", "ya esta", "verificado", "omiti ese paso")) { continueFloatingWorkflow(); return true }
      if (normalized in listOf("reintenta", "reintentar", "intenta de nuevo")) { retryFloatingWorkflow(); return true }
    }
    if (confirmation != null && normalized in listOf("si", "si confirmo", "confirmo", "dale", "acepto", "no")) {
      confirmFloatingAction(normalized != "no"); return true
    }
    val weatherAlias = routingSettings.weather(text)
    val native = weatherAlias?.let { PhoneRoute.Local(it) } ?: com.example.phone.timedStage(com.example.phone.InterpretationStage.LOCAL) { phoneParser.parse(text) }
    val remoteOrder = if (native is PhoneRoute.Local) null else OmniremoteCommands.parse(text)
    val local = if (remoteOrder == null) native else {
      val generation = floatingGeneration
      val mode = floatingState.value.mode
      decidingRequest = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, deciding = true)
      val route = try {
        withContext(Dispatchers.IO) { OmniremoteCommands.resolve(getApplication(), remoteOrder) }
      } finally {
        if (generation == floatingGeneration && !floatingPaused) {
          decidingRequest = false
          floatingState.value = floatingState.value.copy(mode = mode, deciding = false)
        }
      }
      if (generation != floatingGeneration || floatingPaused) return true
      route ?: native
    }
    val searchQuery = phoneParser.chatGptSearchQuery(text, local)
    val fresh = searchQuery != null || local is PhoneRoute.Local || RequestSafetyPolicy.isQuestion(text) || text.trimStart().startsWith("¿") ||
      Regex("^(?:que|como|por que|donde|cual|instinct|explica|conta|ayuda|necesito|quiero|abri|busca|pone|agenda|llama)\\b").containsMatchIn(normalized)
    val contacts = floatingState.value.contactOptions
    if (contacts.isNotEmpty()) {
      val index = PhoneCommandParser.choiceIndex(normalized)
      val selected = index?.let(contacts::getOrNull) ?: contacts.singleOrNull {
        PhoneCommandParser.normalize(it.name) == normalized || PhoneNumbers.canonical(text)?.let { n -> n == PhoneNumbers.canonical(it.number) } == true
      }
      if (selected != null) { chooseFloatingContact(selected); return true }
      if (index != null || !fresh) { retainDecisionRequest("Elegí una de las opciones disponibles o decí cancelar."); return true }
    }
    val repeats = floatingState.value.repeatOptions
    if (repeats.isNotEmpty()) {
      val index = PhoneCommandParser.choiceIndex(normalized)
      val selected = index?.let(repeats::getOrNull)
      if (selected != null) { loadRepeatOption(selected); return true }
      if (index != null || !fresh) { retainDecisionRequest("Elegí una de las opciones disponibles o decí cancelar."); return true }
    }
    val options = floatingState.value.appOptions
    if (options.isNotEmpty()) {
      val index = PhoneCommandParser.choiceIndex(normalized)
      val selected = index?.let(options::getOrNull) ?: options.singleOrNull { PhoneCommandParser.normalize(it.label) == normalized }
      if (selected != null) { chooseFloatingApp(selected); return true }
      if (index != null || !fresh) { retainDecisionRequest("Elegí una de las opciones disponibles o decí cancelar."); return true }
    }
    if (confirmation != null && !fresh) { retainDecisionRequest("Confirmá el pedido o decí cancelar."); return true }
    if (active?.confirmed == true) { retainDecisionRequest("Hay una secuencia en curso. Continuá o cancelala antes de iniciar otra acción."); return true }
    val retry = retryLocalCommand
    if (retry != null && retryLocalText == text) {
      // The previous attempt may have happened: repeating it needs a new, explicit confirmation.
      if (executions.needsReconfirmation(retry.first)) confirmRepeat(retry.first) else runPhoneCommand(retry.first, retry.second)
      return true
    }
    retryLocalCommand = null; retryLocalText = null
    if (searchQuery == null) RequestSafetyPolicy.refusal(text)?.let {
      GeminiDiagnostics.routerResult(it.asResult())
      retainDecisionRequest(it.message)
      return true
    }
    val correction = Regex("^(?:mejor|cambia|cambiale|que dure|durante|a las?|de la|el segundo|la segunda|el primero|la primera)\\b").containsMatchIn(normalized)
    if (searchQuery == null && semanticDraft != null && (local !is PhoneRoute.Local || correction)) {
      workflow.invalidatePreview(); syncWorkflow()
      val result = try { semanticDraft!!.reply(text, java.util.Calendar.getInstance()) } catch (_: Exception) {
        retainDecisionRequest("Ese dato no es válido. Conservé el pedido; corregilo antes de confirmar."); return true
      }
      if (result is InterpretationResult.Incomplete && result.draft.selectedStepId != null && hybridRouter.isEnabled()) {
        semanticDraft = result.draft; return interpretWithGemini(text, PhoneRoute.Instinct, semanticDraft)
      }
      if (result != null) return applyInterpretation(result,text)
      if (!hybridRouter.isEnabled()) { retainDecisionRequest(semanticDraft!!.prompt()); return true }
      return interpretWithGemini(text,PhoneRoute.Instinct,semanticDraft)
    }
    val context = clarification
    if (context?.startsWith(ShortcutResolver.CONTEXT) == true) {
      ShortcutResolver.reply(context, text, shortcutEngine.state.value.entries)?.let { return applyResolvedRoute(it, text) }
    }
    if (context?.startsWith(ShortcutResolver.CONTEXT) == true && !fresh) {
      if (context == ShortcutResolver.CONTEXT) {
        val retry = "ejecutá el acceso directo $text"
        return interpretWithGemini(retry, phoneParser.parse(retry), null)
      }
      retainDecisionRequest("Indicá el número o el nombre de una de las opciones, o decí cancelar.")
      return true
    }
    if (context != null && !fresh && com.example.phone.RouteParser.isClarification(context)) {
      val reply = phoneParser.parseReply(context, text)
      if (reply != PhoneRoute.Instinct) return applyResolvedRoute(reply, text)
    }
    if (context != null && !fresh || context == "intent:calendar" && correction) {
      if (context == "intent:calendar" || !context!!.startsWith("intent:")) {
        when (val reply = conversation.accept(text, allowSemantic=hybridRouter.isEnabled())) {
          is ConversationResult.Plan -> { previewWorkflow(reply.commands); return true }
          is ConversationResult.Prompt -> {
            workflow.invalidatePreview(); syncWorkflow(); retainLocalAudio = true
            floatingState.value = floatingState.value.copy(mode=FloatingMode.IDLE,text="",status=reply.message,error=null); return true
          }
          is ConversationResult.Semantic -> { semanticDraft=reply.draft; return interpretWithGemini(text,PhoneRoute.Instinct,reply.draft) }
          ConversationResult.Pass -> Unit
        }
      } else {
        val reply = if (context!!.startsWith("intent:")) hybridRouter.reply(context,text,clarificationRequest)
          else phoneParser.parseReply(context,text).takeUnless { it == PhoneRoute.Instinct }
        if (reply != null) return applyResolvedRoute(reply,text)
      }
    }
    learningPreview = null
    patternExample = null
    proposals.dropActiveProposal(); proposals.endRunningProposal("la persona hizo otro pedido; no se ejecutó."); proposals.proposalCommand = null
    // A new request has one classification gateway. Continuations above retain their selected intent.
    semanticDraft = null; conversation.clear(); clarification = null; clarificationRequest = null
    confirmation=null; cameraCommand=null; contactsCommand=null; notificationsCommand=null; appChoiceCommand=null; contactChoiceCommand=null; calendarQuery=null
    workflow.invalidatePreview(); syncWorkflow()
    routinePanel.drop(); untilPanel.drop()
    floatingState.value = floatingState.value.copy(needsConfirmation=false, confirmHold = false,appOptions=emptyList(),contactOptions=emptyList(),repeatOptions=emptyList(),needsCamera=false,needsContacts=false,needsNotifications=false,needsCalendarRead=false,needsWeatherLocation=false)
    operationalContext.beginTurn(local)
    // Insto Context (1.47.0): only a request with a reference marker («ahí», «ese número») or the answer to its
    // question is read here, in memory; anything else keeps its path. An explicit value never reaches it.
    if (searchQuery == null && weatherAlias == null) {
      contextPanel.choose(text)?.let { return applyContextResolution(it, text) }
      contextPanel.resolve(text)?.let { return applyContextResolution(it, text) }
      if (local !is PhoneRoute.Local && contextPanel.imageInView()) {
        retainDecisionRequest("Con una imagen puedo llevarte a una dirección, agendar un evento, guardar un contacto o abrir un enlace que aparezca en ella.")
        return true
      }
    }
    if (searchQuery != null) {
      openChatGptSearch(searchQuery, onDispatched)
      return true
    }
    routedRequestText = text
    if (weatherAlias != null) {
      queryFloatingWeather(weatherAlias)
      return true
    }
    // A new voice request the phone did not recognize: the Instinct choice shows now and Gemini goes on in the
    // background (startEarlyInterpretation). Learned phrases, refusals and context readings keep the usual path.
    if (voice && local == PhoneRoute.Instinct && !offlinePipeline && hybridRouter.isEnabled() &&
      floatingState.value.sourceContext == null && geminiCoordinator.offersInstinctEarly(InterpretationRequest(text), local)) {
      earlyInterpretation = text to local
      return false
    }
    return interpretWithGemini(text,local,null)
  }

  /**
   * Runs a voice correction as a new execution of the corrected command, through the same confirmations, permissions,
   * reservations and checks as any panel action. The history links it to the original row, which is not rewritten.
   */
  /**
   * A voice correction of the temporary mode (1.38.1) runs on the mode's own lease, with the same confirmation; it is
   * never executed as a second mode (which the manager refuses while one is active).
   */
  private fun temporaryEditFor(command: PhoneCommand): com.example.phone.TemporaryModeEdit? =
    pendingCorrection?.takeIf { it.command == command }?.temporaryEdit()

  /** 1.54.0: a voice correction of an Insto timer replaces the timer the corrected action started. */
  private fun timerEditFor(command: PhoneCommand): com.example.phone.TimerEdit? =
    pendingCorrection?.takeIf { it.command == command }?.timerEdit()

  private fun runCorrection(correction: com.example.phone.ActionCorrection, historyId: String?, text: String): Boolean {
    learningPreview = null
    patternExample = null
    proposals.dropActiveProposal(); proposals.endRunningProposal("la persona hizo otro pedido; no se ejecutó."); proposals.proposalCommand = null
    semanticDraft = null; conversation.clear(); clarification = null; clarificationRequest = null
    retryLocalCommand = null; retryLocalText = null
    operationalContext.beginTurn(PhoneRoute.Local(correction.command))
    routedRequestText = text
    pendingCorrection = correction
    // «No, mejor Radiohead»: lo que se había oído se guarda como alias de lo que encuentre el pedido corregido.
    (correction.previous as? PhoneCommand.MusicSearch)?.let {
      com.example.phone.MusicLearning.expect(com.example.phone.MusicNameResolver.heardName(it))
    }
    PanelHistory.linkNext(correction.command, historyId)
    GeminiDiagnostics.routerResult(InterpretationResult.Direct(correction.command))
    return applyInterpretation(InterpretationResult.Direct(correction.command), text, alreadyRecorded = true)
  }

  /**
   * «Otra vez» / «lo de ayer»: the action is read from the history off the main thread ([ActionRepeatPolicy]) and
   * always shown first («Repetir: … · Confirmar / Cancelar»), never run by itself; several that fit are offered to tap.
   */
  private fun offerRepeat(request: com.example.phone.RepeatRequest) {
    val generation = floatingGeneration
    val app = getApplication<Application>()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    viewModelScope.launch {
      val now = System.currentTimeMillis()
      val selection = withContext(Dispatchers.IO) {
        runCatching {
          com.example.phone.ActionRepeatPolicy.select(request, PanelHistory.recent(app), now, java.util.TimeZone.getDefault(),
            com.example.phone.ActionRepeatMemory.otherAt)
        }.getOrNull()
      }
      if (generation != floatingGeneration || floatingPaused) return@launch
      when (selection) {
        null -> endRepeat("No pude leer el historial.")
        com.example.phone.ActionRepeatPolicy.Selection.Nothing -> endRepeat(com.example.phone.ActionRepeatPolicy.NOTHING)
        com.example.phone.ActionRepeatPolicy.Selection.Refused -> endRepeat(com.example.phone.ActionRepeatPolicy.REFUSED)
        is com.example.phone.ActionRepeatPolicy.Selection.One -> confirmRepeat(selection.entry)
        is com.example.phone.ActionRepeatPolicy.Selection.Chain -> chains.offerRepeat(selection.entries)
        is com.example.phone.ActionRepeatPolicy.Selection.Choices -> {
          val zone = java.util.TimeZone.getDefault()
          sessions.transition(generation, com.example.session.SessionState.AWAITING_CLARIFICATION)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
            status = "¿Cuál repito?", repeatOptions = selection.entries.map {
              RepeatOption(it.id, "${it.summary} · ${RecentActionsText.clock(it.at, zone)}")
            })
        }
      }
    }
  }

  private fun endRepeat(message: String) {
    sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = null, error = message,
      repeatOptions = emptyList())
  }

  private fun confirmRepeat(entry: PanelHistory.Entry) {
    val command = entry.command
    val replay = PanelHistoryPolicy.replay(command, System.currentTimeMillis())
    if (replay is PanelHistoryPolicy.Replay.Stale) { endRepeat(replay.reason); return }
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    confirmation = command
    reviewedReplay = command
    repeatParent = command to entry.id
    val app = getApplication<Application>()
    val stillCurrent: suspend () -> Boolean = { withContext(Dispatchers.IO) { runCatching { PanelHistory.entry(app, entry.id)?.command == command }.getOrDefault(false) } }
    confirmationSource = floatingGeneration to stillCurrent
    floatingState.value = floatingState.value.copy(needsConfirmation = true, confirmHold = holdFor(listOf(command)),
      mode = FloatingMode.IDLE, text = "", error = null,
      repeatOptions = emptyList(), status = com.example.phone.ActionRepeatPolicy.prompt(
        runCatching { shortcutEngine.summary(command) }.getOrDefault(PanelHistoryPolicy.name(command))))
  }

  /** A tap on one of the actions offered for «lo de ayer»: read again from the history, then shown to confirm. */
  fun chooseRepeatOption(option: RepeatOption) {
    if (floatingState.value.mode == FloatingMode.SENDING) return
    loadRepeatOption(option)
  }

  private fun loadRepeatOption(option: RepeatOption) {
    if (option !in floatingState.value.repeatOptions) return
    // 1.48.0: the chips of «hasta que termine…» choose the event.
    if (untilPanel.choose(option)) return
    val generation = floatingGeneration
    val app = getApplication<Application>()
    floatingState.value = floatingState.value.copy(repeatOptions = emptyList(), mode = FloatingMode.SENDING)
    viewModelScope.launch {
      val entry = withContext(Dispatchers.IO) { runCatching { PanelHistory.entry(app, option.id) }.getOrNull() }
      if (generation != floatingGeneration || floatingPaused) return@launch
      if (entry == null || !com.example.phone.ActionRepeatPolicy.finished(entry) ||
        !com.example.phone.ActionRepeatPolicy.repeatable(entry.command)) endRepeat("Esa acción ya no está en el historial.")
      else confirmRepeat(entry)
    }
  }

  /** Shows the reminder to confirm ([ReminderPanel.offerReminder]). */
  private fun offerReminder(asked: com.example.phone.UserReminderDraft) = reminders.offerReminder(asked)

  /** «Guardar» or «Cancelar» on a reminder. Saved off the main thread; nothing is saved without «Guardar». */
  private fun resolveReminder(draft: com.example.phone.UserReminderDraft, accept: Boolean) = reminders.resolveReminder(draft, accept)

  private fun dropReminder() = reminders.dropReminder()

  /** «¿Qué recordatorios tengo?», «borrá el recordatorio de la ropa»: answered on the panel, read off the main thread. */
  private fun answerReminders(read: (Application) -> String) = reminders.answerReminders(read)

  private suspend fun forgetLastLearnedPhrase() = phraseManagement("No pude borrar la frase. Volvé a intentarlo.") { isCurrent ->
    if (learnedPhrases.forgetLast(isCurrent)) PhraseReply.Done("Olvidé la última frase aprendida que usaste.")
    else PhraseReply.Retain("Todavía no usaste ni aprendiste ninguna frase.")
  }

  /** Teaches or corrects a phrase. The action must be a request the local parser understands. */
  private suspend fun manageLearnedPhrase(order: PhraseVoiceCommand) =
    phraseManagement("No pude guardar la frase. Volvé a intentarlo.") { isCurrent ->
      val target = when (order) {
        is PhraseVoiceCommand.Teach -> order.target
        is PhraseVoiceCommand.CorrectLast -> order.target
        else -> return@phraseManagement PhraseReply.Retain("No entendí qué frase querés cambiar.")
      }
      val resolved = when (val check = PhraseTeaching.resolveTarget(target, phoneParser)) {
        is PhraseTeaching.Target.Invalid -> return@phraseManagement PhraseReply.Retain(check.message)
        is PhraseTeaching.Target.Valid -> check
      }
      val state = learnedPhrases.uiSettings.first()
      val disabled = if (state.enabled) "" else " Activá «Aprender y usar frases» en IA → Frases aprendidas para usarla."
      when (order) {
        is PhraseVoiceCommand.Teach -> {
          val phrase = PhraseTeaching.checkPhrase(order.phrase, resolved.command, state.entries.map { it.phrase }, parser = phoneParser)
          if (phrase is PhraseTeaching.Phrase.Invalid) return@phraseManagement PhraseReply.Retain(phrase.message)
          phrase as PhraseTeaching.Phrase.Valid
          if (!isCurrent() || !learnedPhrases.teach(phrase.key, resolved.command, target, display = order.phrase))
            return@phraseManagement PhraseReply.Retain("No pude guardar la frase. Volvé a intentarlo.")
          PhraseReply.Done("Aprendí «${order.phrase}»: ${resolved.summary}." +
            (if (phrase.replaces) " Reemplacé la acción anterior." else "") +
            " Si no es así, decí «olvidá esta frase»." + disabled)
        }
        else -> {
          val phrase = learnedPhrases.correctLast(resolved.command, target, isCurrent)
            ?: return@phraseManagement PhraseReply.Retain("Todavía no usaste ninguna frase aprendida para corregir.")
          PhraseReply.Done("Corregí «$phrase»: ahora ${resolved.summary}." + disabled)
        }
      }
    }

  private sealed interface PhraseReply {
    data class Done(val status: String) : PhraseReply
    data class Retain(val message: String) : PhraseReply
  }

  private suspend fun phraseManagement(failure: String, action: suspend (isCurrent: () -> Boolean) -> PhraseReply) {
    val generation = floatingGeneration
    val job = kotlinx.coroutines.currentCoroutineContext()[Job]
    val isCurrent = { job?.isActive != false && generation == floatingGeneration }
    decidingRequest = true
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, deciding = true)
    try {
      val reply = action(isCurrent)
      if (generation == floatingGeneration && !floatingPaused) when (reply) {
        is PhraseReply.Done -> {
          floatingSession.discardPending()
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = reply.status, error = null)
        }
        is PhraseReply.Retain -> retainDecisionRequest(reply.message)
      }
    } catch (_: java.io.IOException) {
      if (generation == floatingGeneration && !floatingPaused) retainDecisionRequest(failure)
    } finally {
      if (generation == floatingGeneration) {
        decidingRequest = false
        floatingState.value = floatingState.value.copy(deciding = false)
      }
    }
  }

  private fun openLearnedPhrases(onDispatched: () -> Unit) {
    val intent = Intent(getApplication(), com.example.speech.GroqSettingsActivity::class.java)
      .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_PROVIDER, com.example.speech.GroqSettingsActivity.SECTION_PHRASES)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      getApplication<Application>().startActivity(intent)
    } catch (_: RuntimeException) {
      retainDecisionRequest("No pude abrir las frases aprendidas. Están en IA → Frases aprendidas.")
      return
    }
    finishHandoff(onDispatched)
  }

  /**
   * Another app took the request (ChatGPT, the learned phrases): it is finished here, as an Instinct send is. It used
   * to stay in SENDING, and the pill showed «Ejecutando» forever whenever the session outlived the panel.
   */
  private fun finishHandoff(onDispatched: () -> Unit) {
    floatingSession.discardPending()
    sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
    finishInstinctDispatch(onDispatched)
  }

  private fun openChatGptSearch(query: String, onDispatched: () -> Unit) {
    if (offlinePipeline) { needsInternet(); return }
    val url = "https://chatgpt.com/".toUri().buildUpon()
      .appendQueryParameter("q", query)
      .appendQueryParameter("hints", "search")
      .build()
    val intent = Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      getApplication<Application>().startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      retainDecisionRequest("No se encontró una app para abrir ChatGPT. El pedido se conserva.")
      return
    } catch (_: SecurityException) {
      retainDecisionRequest("No se pudo abrir ChatGPT. El pedido se conserva.")
      return
    }
    finishHandoff(onDispatched)
  }

  private fun applyResolvedRoute(route: PhoneRoute, text: String): Boolean = when (route) {
    is PhoneRoute.Local -> applyInterpretation(InterpretationResult.Direct(route.command),text)
    is PhoneRoute.Clarify -> applyInterpretation(InterpretationResult.Clarification(route.prompt,route.context),text)
    is PhoneRoute.Unsupported -> {
      noteMissed(text, com.example.phone.MissedRequests.Ending.UNSUPPORTED, route.reason)
      retainDecisionRequest(route.message); true
    }
    PhoneRoute.Cancel -> { cancelFloatingWorkflow(); true }
    PhoneRoute.Instinct -> false
  }

  private suspend fun interpretWithGemini(text: String, local: PhoneRoute, draft: DraftPlan?): Boolean {
    traceResolver = com.example.phone.ActionTrace.Resolver.AI
    val generation = floatingGeneration
    sessions.transition(generation, com.example.session.SessionState.INTERPRETING)
    decidingRequest = true
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, deciding = true, error = null)
    return try {
      val request = InterpretationRequest(text, draft, sourceContext = floatingState.value.sourceContext)
      val result = interpretTracked(request, local) { stage ->
        if (generation == floatingGeneration && !floatingPaused) floatingState.value = floatingState.value.copy(status = stage)
      }
      if (generation != floatingGeneration || !kotlinx.coroutines.currentCoroutineContext().isActive || floatingPaused) true
      else applyGeminiResult(request, local, text, result)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      if (generation == floatingGeneration) retainDecisionRequest("Interpretación cancelada. El pedido se conserva.")
      true
    } finally {
      if (generation == floatingGeneration) {
        decidingRequest = false
        floatingState.value = floatingState.value.copy(deciding = false)
      }
    }
  }

  /** What follows an interpretation of the current request: learning, then [applyInterpretation]. */
  private fun applyGeminiResult(request: InterpretationRequest, local: PhoneRoute, text: String, result: InterpretationResult): Boolean {
    val proposed = when (result) {
      is InterpretationResult.Plan -> result.commands.singleOrNull()
      is InterpretationResult.Direct -> result.command.takeIf { !result.learned && !result.contextual && local !is PhoneRoute.Local }
      else -> null
    }
    val canLearn = proposed != null && LearnedPhraseStore.allows(proposed) &&
      LearnedPhraseStore.key(request) != null
    if (result is InterpretationResult.Direct && result.learned) {
      result.pattern?.let(learnedPhrases::savePatternUse) ?: learnedPhrases.saveUse(request, result.command)
    }
    patternExample = (result as? InterpretationResult.Direct)?.takeIf {
      !it.learned && !it.contextual && local !is PhoneRoute.Local && com.example.phone.PhrasePatterns.actionFor(it.command) != null
    }?.let { request to it.command }
    val handled = applyInterpretation(result, text, alreadyRecorded = true)
    learnedCommandConfirmation = result is InterpretationResult.Direct && result.learned && confirmation != null
    learningPreview = request.takeIf { canLearn && (confirmation != null ||
      result is InterpretationResult.Plan && activeWorkflow()?.confirmed == false && !previewInvalidatedByEdit) }
    return handled
  }

  private fun applyInterpretation(result: InterpretationResult, text: String, alreadyRecorded: Boolean = false): Boolean {
    if (!alreadyRecorded) GeminiDiagnostics.routerResult(result)
    when (result) {
      is InterpretationResult.Query -> {
        if (!result.needsConfirmation) return false
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
        pendingQuery = QueryPreview(text, floatingGeneration)
        retainLocalAudio = true
        floatingState.value = floatingState.value.copy(
          mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
          status = "Groq propone enviar esta consulta a ${com.example.phone.AgentIdentity.current}. Confirmá para enviar.",
          needsConfirmation = true, confirmHold = false, queryPreview = true, error = null)
      }
      is InterpretationResult.Direct -> {
        semanticDraft = null; conversation.clear(); clarification = null; clarificationRequest = null
        routedRequestText = text
        if (result.command is PhoneCommand.CalendarEvent) {
          conversation.accept(text)
          clarification = "intent:calendar"; clarificationRequest = text to java.util.Calendar.getInstance()
          previewWorkflow(listOf(result.command))
        } else if (result.command is PhoneCommand.Platform && result.command.action == PlatformAction.CALENDAR_QUERY) {
          queryFloatingCalendar(result.command)
        } else if (result.command is PhoneCommand.Platform && WorkflowRunner.isWeatherQuery(result.command)) {
          queryFloatingWeather(result.command)
        } else if (localRequest?.let { com.example.speech.LocalTranscriptionPolicy.decide(result.command, it.confidence) } ==
          com.example.speech.LocalTranscriptionPolicy.Decision.CONFIRM) {
          confirmLocalTranscription(result.command)
        } else runPhoneCommand(result.command)
      }
      is InterpretationResult.Clarification -> {
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CLARIFICATION)
        clarification = result.context
        // A learned structure or a contextual reading clarifies the request the local grammar understood.
        val source = result.source ?: text
        if (clarificationRequest == null) clarificationRequest = source to java.util.Calendar.getInstance()
        conversation.accept(source)
        retainLocalAudio = true
        floatingState.value = floatingState.value.copy(mode=FloatingMode.IDLE,text="",status=result.prompt,error=null)
      }
      is InterpretationResult.Plan -> {
        clarification = null; conversation.clear()
        val weatherQuery = result.commands.singleOrNull() as? PhoneCommand.Platform
        if (weatherQuery != null && WorkflowRunner.isWeatherQuery(weatherQuery)) {
          semanticDraft = null; routedRequestText = text
          queryFloatingWeather(weatherQuery); return true
        }
        semanticDraft = result.draft ?: runCatching { DraftPlan.fromCommands(result.commands) }.getOrNull()
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
        previewWorkflow(result.commands)
        if (result.fallback) floatingState.value = floatingState.value.copy(status = "Revisá el pedido interpretado con Groq y confirmá.")
      }
      is InterpretationResult.Incomplete -> {
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CLARIFICATION)
        semanticDraft = result.draft; conversation.clear(); clarification = null
        workflow.invalidatePreview(); syncWorkflow()
        retainLocalAudio = true
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
          status = result.prompt)
      }
      is InterpretationResult.Rejected -> {
        noteMissed(text, com.example.phone.MissedRequests.Ending.REJECTED, result.reason)
        if (offersInstinctAfter(result.reason, result.message, text)) offerInstinctChoice(text, reason = result.message)
        else {
          sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
          retainDecisionRequest(result.message)
        }
      }
      is InterpretationResult.Failure -> {
        if (offersInstinctAfter(null, result.message, text)) offerInstinctChoice(text, reason = result.message)
        else {
          sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
          retainDecisionRequest(result.message)
        }
      }
    }
    return true
  }

  /**
   * A command whose text came from the local recognizer, sensitive or with uncertain parameters: the recognized
   * text is shown and nothing runs until it is confirmed. The audio stays to retry or edit; after the confirmation
   * the command's own confirmations (a message, a temporary mode) still apply.
   */
  private fun confirmLocalTranscription(command: PhoneCommand) {
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LOCAL_CONFIRMATION)
    localCheckCommand = command
    confirmation = command
    retainLocalAudio = true
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    val heard = localRequest?.text?.let { " Entendí «$it»." } ?: ""
    floatingState.value = floatingState.value.copy(
      mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      needsConfirmation = true, confirmHold = holdFor(listOf(command)), error = null,
      status = "Reconocimiento local, sin Groq.$heard ${PhoneCommandCodec.summary(command)}. " +
        "Confirmá si es correcto, o editá o reintentá el pedido.")
  }

  private fun confirmRepeat(command: PhoneCommand) {
    retryLocalCommand = null; retryLocalText = null
    confirmation = command
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsConfirmation = true,
      confirmHold = holdFor(listOf(command)), error = null,
      status = "El intento anterior pudo haberse realizado: ${PhoneCommandCodec.summary(command)}. " +
        "Revisalo antes de repetir. Confirmá solo si querés hacerlo de nuevo.")
  }

  /** The floating assistant is visible: Instinct's proposals go to this session instead of a notification. */
  fun attachInstinctProposals() = proposals.attachInstinctProposals()

  /** The panel is no longer visible: proposals it could not show go back to notifications while they are valid. */
  fun detachInstinctProposals() = proposals.detachInstinctProposals()

  /**
   * The assistant's own work in progress (a request, draft, choice or confirmation); with a shown proposal, this is
   * what keeps the next one waiting. Typed text that was not sent is a draft too.
   */
  private fun floatingBusy(state: FloatingAssistantState = floatingState.value): Boolean {
    return activeWorkflow() != null || semanticDraft != null || clarification != null ||
      confirmation != null || pendingQuery != null || pendingFloatingAudio != null || decidingRequest || transcribingAudio ||
      cameraCommand != null || contactsCommand != null || notificationsCommand != null || calendarQuery != null ||
      state.text.isNotBlank() || state.attachment != null || state.screenshotSelected || state.contactOptions.isNotEmpty() || state.appOptions.isNotEmpty() ||
      state.mode != FloatingMode.IDLE && state.mode != FloatingMode.TYPING
  }

  internal fun receiveInstinctProposal(proposal: ProposalBook.Proposal) = proposals.receiveInstinctProposal(proposal)

  /** «Confirmar» in an Instinct proposal notification. Never replaces a request in progress. */
  /**
   * «Confirmar» on an Instinct proposal's notification. Locked, with an action that needs the screen: the panel asks to
   * unlock first and then follows the proposal's usual flow, with its confirmation. Cancelled, the proposal goes back
   * to its notification. Its autonomy and what Instinct may do locked do not change.
   */
  fun confirmInstinctProposalFromNotification(id: Long, token: String?) {
    val app = getApplication<Application>()
    val proposal = InstinctProposalCenter.book.pending().firstOrNull { it.id == id && it.token == token }
    if (proposal != null && app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true &&
      !com.example.phone.LockScreenPolicy.runsLocked(proposal.command)) {
      sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
      holdForUnlock("Desbloqueá el teléfono para revisar la propuesta de ${com.example.phone.AgentIdentity.current}.",
        cancelled = { InstinctProposalCenter.handBack(app, proposal) }) {
        proposals.confirmInstinctProposalFromNotification(id, token)
      }
      return
    }
    proposals.confirmInstinctProposalFromNotification(id, token)
  }

  /** «Lo que no entendí» ([MissedRequestsRecorder.noteMissed]). */
  /**
   * 1.54.0: un pedido de música que Spotify no encontró va a «Lo que no entendí» (si está activado), para enseñar el
   * nombre correcto desde ahí ([com.example.phone.MusicAliasStore]).
   */
  private fun missedMusic(command: PhoneCommand, text: String?): ((Observation) -> Unit)? {
    if (command !is PhoneCommand.MusicSearch || text.isNullOrBlank()) return null
    return { observation ->
      if (com.example.phone.SpotifyProblem.of(observation.detail) == com.example.phone.SpotifyProblem.NOT_FOUND)
        noteMissed(text, com.example.phone.MissedRequests.Ending.UNSUPPORTED, RejectionReason.UNAVAILABLE)
    }
  }

  private fun noteMissed(text: String, ending: com.example.phone.MissedRequests.Ending, reason: RejectionReason?, proposal: String? = null) =
    missed.noteMissed(text, ending, reason, proposal)

  /**
   * Every interpretation of a panel request: counted for the Centro de salud (needed the model or not, numbers only)
   * and followed to its execution ([AiOutcomeTracker]). A rule on trial is computed once the model answers, in the same
   * context and with the same cheap matching [GeminiCoordinator] already runs for active rules ([LocalRules.active]):
   * it never changes the route, and no wait on another thread decides when the panel shows the result.
   */
  private suspend fun interpretTracked(request: InterpretationRequest, local: PhoneRoute, stage: (String) -> Unit = {}): InterpretationResult {
    val timings = kotlinx.coroutines.currentCoroutineContext()[InterpretationTimings] ?: InterpretationTimings()
    val began = monotonicClock()
    val result = withContext(timings) { geminiCoordinator.interpret(request, local, stage) }
    val latency = monotonicClock() - began
    val aiStage = com.example.phone.AiStage.of(timings.snapshot().keys)
    LocalCounters.add(LocalCounters.Key.REQUESTS_INTERPRETED)
    if (aiStage != null) LocalCounters.add(LocalCounters.Key.REQUESTS_NEEDED_AI)
    val proposal = if (local !is PhoneRoute.Local && request.draft == null && request.sourceContext == null)
      runCatching { com.example.phone.LocalRules.propose(request, com.example.phone.ActivatedRules.effective()) }.getOrNull()
    else null
    keepAiOutcomes(aiOutcomes.interpreted(request, result, aiStage, latency, proposal, missedOrigin()))
    return result
  }

  /** Where the current request came from, for what «Lo que no entendí» and «Lo que resolvió la IA» may keep. */
  private fun missedOrigin(): com.example.phone.MissedRequests.Origin = missed.missedOrigin()

  private fun keepAiOutcomes(events: List<com.example.phone.AiOutcomeTracker.Event>) = missed.keepAiOutcomes(events)

  /** The person sent [text] to Instinct: it was not a request Insto failed, and it is never kept. */
  private fun forgetMissed(text: String) = missed.forgetMissed(text)

  private fun retainDecisionRequest(message: String) {
    // 1.43.0: a request kept only because Internet is missing also survives the panel and the process.
    if (message == GeminiCoordinator.OFFLINE_MESSAGE || message == TranscriptionException.OFFLINE_MESSAGE) persistPendingRequest(message)
    retainLocalAudio = true
    floatingState.value = floatingState.value.copy(
      mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      error = message, status = null)
  }

  /** After a restore: preferences and phrases refresh through their flows; derived caches are rebuilt. Nothing runs. */
  fun onConfigurationImported() {
    vocabularyHints.invalidate()
  }

  fun prepareFloatingAssistant() {
    // Reads a file under a lock and may reschedule an alarm: never on the main thread. Nothing in the panel waits on it.
    val app = getApplication<Application>()
    com.example.BackgroundScope.scope.launch { runCatching { TemporaryModeManager(app).reconcile() } }
    // The torch reports its state a moment after its callback is registered: known before any order.
    com.example.BackgroundScope.scope.launch { runCatching { com.example.phone.TorchState.prime(app) } }
    floatingReturnPackage = com.example.assist.AutoSendCoordinator.lastKnownForegroundPackage
    val cached = preferencesCache.current
    if (cached != null) applyFloatingPrefs(cached)
    else if (floatingPrefsLoad?.isActive != true) {
      // Cold start: the panel shows "Instinct" until the first value arrives; nothing waits on the main thread.
      floatingPrefsLoad = viewModelScope.launch { applyFloatingPrefs(currentPrefs()) }
    }
    if (activeWorkflow() != null) {
      syncWorkflow()
      floatingState.value = floatingState.value.copy(status = "Hay una secuencia pendiente. Revisá los pasos antes de continuar.")
    }
    workflowLoadError?.let {floatingState.value = floatingState.value.copy(error = it)}
    refreshPendingRequests()
    nowPanel.refresh()
    val gemini = com.example.phone.GeminiSettings(getApplication())
    // From the process cache computed at start (no Keystore decryption on the main thread); before that, one read.
    val configured = gemini.hasUsableKey()
    floatingState.value = floatingState.value.copy(geminiConfigured = configured, geminiEnabled = configured && gemini.enabledFlag())
  }

  private var floatingPrefsLoad: Job? = null

  private fun applyFloatingPrefs(prefs: AssistantPreferences) {
    vocabularyHints.refresh(viewModelScope, prefs)
    floatingPrefs = prefs
    habits.refresh()
    contextPanel.warm()
    // Loading routing preferences during a send must not erase the active text/recording state. Since 1.67.0 the
    // panel's agent is the Dot on Slack (its name after the move); WhatsApp's auto-send health is not the agent's.
    floatingState.value = floatingState.value.copy(contactName = com.example.phone.AgentIdentity.name(getApplication()),
      autoSendHealth = null)
  }

  /**
   * [prepareFloatingAssistant] for code that reads [floatingPrefs] right after it. With the cache loaded this never
   * suspends, so the request runs exactly as before; during a cold start it waits for the first value inside the
   * request's own coroutine, so cancelling the request also cancels the wait.
   */
  private suspend fun prepareFloatingAssistantWithPrefs(): Boolean {
    val generation = floatingGeneration
    prepareFloatingAssistant()
    if (preferencesCache.current == null) applyFloatingPrefs(currentPrefs())
    return generation == floatingGeneration
  }

  fun attachScreenshot(invocation: String?) = screenshots.attachScreenshot(invocation)

  fun refreshScreenshot() = screenshots.refreshScreenshot()

  fun toggleScreenshot() = screenshots.toggleScreenshot()

  fun clearScreenshot() = screenshots.clearScreenshot()

  fun setFloatingContext(context: SharedTextContext?, error: String? = null) {
    if (floatingState.value.screenshotSelected) clearScreenshot()
    prepareFloatingAssistant()
    if (activeWorkflow()?.confirmed == true || floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) {
      floatingState.value = floatingState.value.copy(error = "Terminá o cancelá el pedido actual antes de cambiar el contexto.")
      return
    }
    enterFloatingTextMode() // Invalidates generations, pending queries, audio and unconfirmed plans.
    semanticDraft = null; conversation.clear(); clarification = null; clarificationRequest = null
    confirmation = null; retryLocalCommand = null; retryLocalText = null
    cameraCommand = null; contactsCommand = null; notificationsCommand = null; appChoiceCommand = null; contactChoiceCommand = null
    floatingState.value = floatingState.value.copy(sourceContext = context, attachment = if (context != null || error != null) null else floatingState.value.attachment,
      text = if (context != null) "" else floatingState.value.text,
      error = error, status = null, needsConfirmation = false, confirmHold = false, contactOptions = emptyList(), appOptions = emptyList(), repeatOptions = emptyList(),
      needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false)
    // Insto Context (1.47.0) reads it alongside; removed, what it showed is no longer in view.
    if (floatingState.value.sourceContext === context) { if (context != null) contextPanel.receiveText(context) else contextPanel.clear() }
  }

  /** «Entender con Insto» with an image (1.47.0): checked and reduced already; Context reads it if allowed. */
  fun setFloatingImage(read: com.example.context.SharedContentIntents.Read) {
    when (read) {
      is com.example.context.SharedContentIntents.Read.Image -> {
        if (!contextPanel.enabled()) {
          setFloatingContext(null, "Activá Context en Ajustes › Voz e IA para que entienda imágenes.")
          return
        }
        setFloatingContext(null)
        if (floatingState.value.error != null) return
        contextPanel.receiveImage(read.image)
      }
      is com.example.context.SharedContentIntents.Read.Refused -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.CONTEXT_REJECTED)
        setFloatingContext(null, read.message)
      }
      is com.example.context.SharedContentIntents.Read.Text -> setFloatingContext(read.context)
    }
  }

  fun tapContextChip(chip: ContextChip) {
    if (chip.action != ContextChip.Action.READ_AI) structuredBusy()?.let {
      floatingState.value = floatingState.value.copy(status = it); return
    }
    val resolution = contextPanel.tap(chip) ?: return
    applyContextResolution(resolution, chip.label)
  }

  fun keepContextChip(chip: ContextChip) = contextPanel.keep(chip)
  fun discardContextChip(chip: ContextChip) = contextPanel.discard(chip)
  fun correctContextChip(chip: ContextChip, value: String) = contextPanel.correct(chip, value)

  /**
   * A reference resolved by Context goes through the usual review: a command is a plan to confirm; a contact or a
   * link opens its own app to complete; a question waits for a choice; nothing to point to is said, never guessed.
   */
  private fun applyContextResolution(resolution: com.example.context.ReferenceResolver.Resolution, text: String): Boolean = when (resolution) {
    is com.example.context.ReferenceResolver.Resolution.Command -> {
      contextPanel.used(resolution.entity, resolution.command)
      applyInterpretation(InterpretationResult.Plan(listOf(resolution.command)), text)
      true
    }
    is com.example.context.ReferenceResolver.Resolution.Handoff -> {
      val message = contextPanel.handoff(resolution)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = message, error = null)
      true
    }
    is com.example.context.ReferenceResolver.Resolution.Ambiguous -> {
      contextPanel.ask(resolution)
      retainLocalAudio = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = resolution.prompt, error = null)
      true
    }
    is com.example.context.ReferenceResolver.Resolution.Missing -> {
      contextPanel.unresolved()
      retainDecisionRequest(resolution.message)
      true
    }
  }

  fun startFloatingListening(onDispatched: () -> Unit) = startFloatingListening(onDispatched, followUp = false)

  /**
   * [followUp] (1.40.0): reopened by itself after an answer or a question ([FollowUpListening]). It waits
   * [com.example.phone.FollowUpPolicy.LISTEN_MILLIS] for a voice and keeps the card on screen; the silence wait of a
   * recording that started is the usual one.
   */
  private fun startFloatingListening(onDispatched: () -> Unit, followUp: Boolean) {
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.attachment != null) return
    followUpDispatched = onDispatched
    if (!followUp) followUps.manual()
    com.example.phone.MusicAudio.revoke()
    floatingCapture.setInitialListen(if (followUp) com.example.phone.FollowUpPolicy.LISTEN_MILLIS else null)
    dropUnlock()
    cancelEarlyInterpretation()
    val requested = monotonicClock()
    answerSpeech.stop()
    // 1.68.0: said under the Dot's answer (by the follow-up or the microphone), it goes to its thread.
    voiceThread = agentReplies.threadTarget()
    if (voiceThread == null) agentReplies.closed()
    val captureGeneration = beginRequestWithQuery(com.example.session.SessionState.CAPTURING)
    if (!followUp) clearResultCard()
    approvedQueryText = null
    floatingSession.discardCapture()
    // «Transcripción anticipada»: off with a screenshot (its transcript becomes the text) and while the setting is
    // unknown (cold start), so it never costs a request the user turned off.
    // The adaptive policy decides per capture whether the pauses are transcribed ahead ([SpeculativeOp.EARLY_TRANSCRIPTION]).
    // Gemini Transcribe Live 1: the connection starts now, off this thread, so the microphone opens without waiting;
    // the capture hands it the same PCM frames it records. Not with a screenshot (its transcript becomes the text).
    val liveTap = if (floatingState.value.screenshotSelected) null else liveTranscription.begin(viewModelScope, captureGeneration)
    floatingCapture.setPcmTap(liveTap)
    // With Live streaming, the speculative transcription by file stays off: it would only upload the same audio twice.
    val early = liveTap == null && !floatingState.value.screenshotSelected &&
      (preferencesCache.current ?: floatingPrefs)?.earlyTranscriptionEnabled == true &&
      speculationGate.allow(com.example.phone.SpeculativeOp.EARLY_TRANSCRIPTION)
    floatingCapture.setSpeculationListener(if (early) speculationListener(captureGeneration) else null)
    // The microphone opens first: the preparation (Keystore, auto-send health, temporary modes) only adjusts the panel
    // and used to delay the first captured frame by its reads.
    val result = floatingCapture.start()
    if (result.isSuccess) recordAssistantLatency(VoiceLatencyStage.MIC_READY, monotonicClock() - requested)
    if (!floatingState.value.screenshotSelected) prepareFloatingAssistant()
    if (result.isFailure) {
      liveTranscription.cancel()
      CapabilityHealthRuntime.current()?.report("microphone", HealthCode.MICROPHONE,
        stage = HealthStage.CAPTURE)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE,
        error = "Micrófono no disponible. Podés escribir o volver a intentarlo.")
      return
    }
    if (!followUp) actionResults.forget()
    // Listening was asked for: the history closes (it is opened again from its button).
    recentActions.close()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.LISTENING, text = "", elapsedMs = 0, error = null, status = null, needsGroqKey = false, transcript = null, voiceLatency = null, needsWhatsAppAccessibility = false,
      resultCard = if (followUp) floatingState.value.resultCard else null, followUp = followUp)
    floatingJob = viewModelScope.launch {
      while (isActive) {
        val sample = floatingCapture.snapshot
        if (sample.error != null) {
          pauseFloatingAssistant(sample.error)
          return@launch
        }
        when (sample.state) {
          VoiceSessionPolicy.State.IDLE -> {
            stopFloatingCapture(discard = true)
            if (followUp) followUps.ended()
            floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, amplitude = 0f, followUp = false)
            return@launch
          }
          VoiceSessionPolicy.State.SEND -> {
            if (followUp) followUps.heard()
            floatingState.value = floatingState.value.copy(followUp = false)
            sendFloatingAudio(onDispatched)
            return@launch
          }
          else -> {
            // The level changes every frame and only the waveform draws it; the panel's state changes only with the
            // mode or the second it shows, instead of copying the whole state 25 times a second.
            floatingLevel.value = sample.amplitude
            val mode = if (sample.state == VoiceSessionPolicy.State.RECORDING) FloatingMode.RECORDING else FloatingMode.LISTENING
            val current = floatingState.value
            if (current.mode != mode || current.elapsedMs / 1000 != sample.elapsedMs / 1000)
              floatingState.value = current.copy(mode = mode, elapsedMs = sample.elapsedMs, amplitude = sample.amplitude)
          }
        }
        delay(40)
      }
    }
  }

  /**
   * Speculative copies of the capture of [generation] (from the capture's threads): each starts a transcription
   * with [audioTranscriber], tied to that capture; any other state deletes the copy.
   */
  private fun speculationListener(generation: Long) = object : com.example.audio.SpeculationListener {
    override fun onSpeculation(file: java.io.File, lastSpeechMs: Long) {
      viewModelScope.launch {
        val mode = floatingState.value.mode
        if (generation != floatingGeneration || floatingPaused ||
          mode != FloatingMode.LISTENING && mode != FloatingMode.RECORDING) { file.delete(); return@launch }
        floatingSession.speculate(viewModelScope, generation, file, lastSpeechMs) { audioTranscriber.transcribeSpeculation(it) }
      }
    }
    override fun onSpeculationInvalidated(lastSpeechMs: Long) {
      viewModelScope.launch { floatingSession.invalidateSpeculation(lastSpeechMs) }
    }
  }

  /** Called on focus, before the keyboard appears, not just after the first character. */
  fun enterFloatingTextMode() {
    followUps.touched()
    if (floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return
    invalidatePreviewForEditing()
    if (pendingQuery != null) {
      pendingQuery = null; approvedQueryText = null
      floatingState.value = floatingState.value.copy(queryPreview = false, needsConfirmation = false, confirmHold = false)
    }
    sessions.begin(com.example.session.SessionState.CAPTURING)
    clearResultCard()
    floatingJob?.cancel()
    cancelEarlyInterpretation()
    decidingRequest = false
    transcribingAudio = false
    floatingSession.discardCapture()
    com.example.audio.VoiceCaptureAudioFocus.releaseAll()
    actionResults.forget()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, deciding = false, amplitude = 0f, error = null, status = null, needsWhatsAppAccessibility = false, resultCard = null, instinctChoice = null, instinctChecking = false)
  }

  fun updateFloatingText(text: String) {
    if (text != floatingState.value.text) invalidatePreviewForEditing()
    if (pendingQuery != null && text != pendingQuery?.text) {
      pendingQuery = null; approvedQueryText = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false, queryPreview = false)
    }
    if (floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return
    if (floatingState.value.mode != FloatingMode.TYPING) enterFloatingTextMode()
    floatingState.value = floatingState.value.copy(text = text)
  }

  private fun invalidatePreviewForEditing() {
    if ((learnedCommandConfirmation || learningPreview != null) && activeWorkflow() == null && confirmation != null) {
      confirmation = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
    }
    learnedCommandConfirmation = false
    learningPreview = null
    if (activeWorkflow()?.confirmed != false) return
    previewInvalidatedByEdit = true
    runCatching { workflow.invalidatePreview() }.onFailure {
      floatingState.value = floatingState.value.copy(error = "No se pudo guardar la edición. El plan anterior no se ejecutará.")
    }
    syncWorkflow()
    floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
  }

  fun selectFloatingAttachment(uri: android.net.Uri) = screenshots.selectFloatingAttachment(uri)

  fun removeFloatingAttachment() = screenshots.removeFloatingAttachment()

  fun sendFloatingAttachment(onDispatched: () -> Unit) {
    val state = floatingState.value
    if (state.mode == FloatingMode.SENDING) return
    val screenshot = if (state.screenshotSelected) {
      if (state.text.isBlank() || state.mode != FloatingMode.TYPING) return
      ScreenCapture.image(screenshotInvocation) ?: return clearScreenshot()
    } else null
    if (screenshot == null && state.attachment == null) return
    if (screenshot == null) clearScreenshot()
    // Lock before any suspension, so a second tap cannot start another share.
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    floatingJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      val app = getApplication<Application>()
      var cleanup: (() -> Unit)? = null
      fun failed(message: String) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, error = message,
          needsWhatsAppAccessibility = message.contains("Accesibilidad"))
      }
      try {
        val prefs = if (screenshot != null) currentPrefs() else {
          if (!prepareFloatingAssistantWithPrefs()) return@launch
          floatingPrefs
        }
        if (prefs == null) return@launch
        val attachment = state.attachment ?: withContext(audioDispatcher) {
          runCatching {
            val file = screenshot?.writeJpeg(app) ?: return@runCatching null
            try {
              val uri = ScreenshotFiles.uri(app, file)
              cleanup = ScreenshotFiles.cleanup(app, file, uri)
              FloatingAttachment(uri, file.name, "image/jpeg")
            } catch (failure: Exception) {
              file.delete()
              throw failure
            }
          }.getOrNull()
        }
        if (screenshot != null && (ScreenCapture.image(screenshotInvocation) !== screenshot || !ScreenCapture.unlocked(app))) {
          clearScreenshot()
          return@launch
        }
        if (attachment == null) {
          failed(app.getString(com.example.R.string.screenshot_prepare_failed))
          return@launch
        }
        com.example.phone.ActionRepeatMemory.markOther()
        // The bytes go to a file of the outbox first (a picked document may live behind a content URI).
        val local = withContext(audioDispatcher) { runCatching { AttachmentFiles.copy(app, attachment.uri, attachment.name) }.getOrNull() }
        if (local == null) {
          failed(app.getString(com.example.R.string.screenshot_prepare_failed))
          return@launch
        }
        try {
          if (instinctChat.deliverFile(FloatingMode.TYPING, local, attachment.name, attachment.mimeType, state.text.takeIf { it.isNotBlank() })) {
            finishInstinctDispatch(onDispatched)
          }
        } finally {
          local.delete()
        }
      } finally {
        cleanup?.invoke()
      }
    }
  }

  private fun stopFloatingCapture(discard: Boolean) = floatingSession.stopCapture(discard)

  private suspend fun finishFloatingCapture(): RecordedAudio? = floatingSession.finishCapture()

  fun pauseFloatingAssistant(error: String? = null) {
    floatingPaused = true
    // 1.68.0: locked or left: the live wait for the Dot ends; its answer is collected later anyway.
    agentReplies.paused()
    floatingSession.discardSpeculation()
    if (transcribingAudio || decidingRequest) {
      // The request is kept for a retry; its late answer must not apply.
      sessions.cancel()
      floatingJob?.cancel()
      floatingJob = null
      transcribingAudio = false
      decidingRequest = false
      floatingState.value = floatingState.value.copy(
        mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
        deciding = false, status = "Pedido guardado. Podés reintentar cuando vuelvas.")
      return
    }
    if (floatingState.value.mode != FloatingMode.LISTENING && floatingState.value.mode != FloatingMode.RECORDING) return
    floatingJob?.cancel()
    floatingJob = null
    val generation = sessions.begin(com.example.session.SessionState.CAPTURING)
    clearResultCard()
    // The previous request's line (an order's result, say) is not this capture's: it never shows under «Transcribiendo».
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, amplitude = 0f, status = null, transcript = null)
    viewModelScope.launch {
      // Bounded: a recorder that never finishes must not leave the panel busy forever. The recorder's own call
      // blocks, so the wait is what ends; a recording handed over after it is deleted.
      val abandoned = java.util.concurrent.atomic.AtomicBoolean(false)
      val finishing = async {
        val recorded = try { finishFloatingCapture() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
        if (abandoned.get()) { recorded?.file?.delete(); null } else recorded
      }
      val audio = withTimeoutOrNull(PAUSE_FINISH_TIMEOUT_MS) { finishing.await() }
      if (audio == null) abandoned.set(true)
      if (generation != floatingGeneration) {
        audio?.file?.delete()
        // Closed or cancelled meanwhile: the busy state this pause set must not outlive it. A newer request that is
        // working keeps the panel (its session is no longer idle).
        if (floatingState.value.mode == FloatingMode.SENDING && !transcribingAudio && !decidingRequest &&
          sessions.state == com.example.session.SessionState.IDLE) floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE)
        return@launch
      }
      sessions.transition(generation, com.example.session.SessionState.IDLE)
      pendingFloatingAudio = audio
      floatingState.value = floatingState.value.copy(
        mode = if (audio != null) FloatingMode.AUDIO_READY else FloatingMode.IDLE,
        error = error ?: floatingCapture.snapshot.error)
    }
  }

  /**
   * «Cancelar» while the panel works (transcribing, interpreting, waiting for an order's answer): the panel stops
   * waiting at once. Late answers of the cancelled request never apply ([sessions] moves on). An order already sent
   * (Omniremote, say) is not undone: it may still take effect, and the panel says so.
   */
  fun cancelBusyRequest() {
    val state = floatingState.value
    if (state.mode != FloatingMode.SENDING) return
    val dispatched = audioAwaitsAction
    // An order already sent is never offered again from its audio: «Reintentar» could send it twice.
    if (dispatched) floatingSession.discardPending()
    val audio = pendingFloatingAudio
    // A Live final still on its way never applies.
    liveTranscription.cancel()
    transcribingAudio = false
    decidingRequest = false
    audioAwaitsAction = false
    cancelWorkflowState()
    floatingState.value = floatingState.value.copy(
      mode = if (audio != null) FloatingMode.AUDIO_READY else FloatingMode.IDLE,
      deciding = false, amplitude = 0f, transcript = null, resultCard = null, error = null,
      status = when {
        dispatched -> "Dejé de esperar. La orden ya enviada puede aplicarse igual."
        audio != null -> "Pedido cancelado. El audio se conserva para reintentar."
        else -> "Pedido cancelado."
      })
  }

  /**
   * [endOperationalContext] is true when the user closes the assistant. The panel also closes itself after a
   * handoff (the ViewModel is cleared), and then the brief context remains for the next order until it expires.
   */
  fun dismissFloatingAssistant(endOperationalContext: Boolean = true) {
    if (endOperationalContext) {
      operationalContext.clear()
      correctable.clear()
      // The person closed the assistant: the local model's short keep-alive ends now (a ringing alarm keeps its own).
      com.example.speech.LocalSpeechModel.trim()
    }
    localRequest = null; offlinePipeline = false; localCheckCommand = null
    // A kept request stays stored for later; the next request on screen is a new one (1.43.0).
    persistedPendingId = null
    dropUnlock()
    cancelEarlyInterpretation()
    proposals.handBackProposals()
    proposals.endRunningProposal("se cerró el asistente antes de confirmarla; no se ejecutó.")
    proposals.proposalCommand = null
    cancelWeatherRequest()
    learningPreview = null
    patternExample = null
    sessions.cancel()
    transcribingAudio = false
    decidingRequest = false
    floatingSession.discardCapture()
    notificationsCommand=null
    calendarQuery = null
    semanticDraft = null; pendingQuery = null; approvedQueryText = null
    conversation.clear()
    // Explicit close cancels future steps; effects already handed off are never replayed.
    if (activeWorkflow() != null) workflow.cancel()
    dropFinishedWorkflow()
    clarification = null
    confirmation = null
    cameraCommand = null
    contactsCommand = null
    clearScreenshot()
    dropReminder()
    chains.drop()
    chains.forget()
    notesPanel.forget()
    contactMemory.forget()
    fixPanel.drop()
    nowPanel.forget()
    followUps.dismissed()
    answerSpeech.stop()
    agentReplies.closed()
    voiceThread = null
    com.example.audio.VoiceCaptureAudioFocus.releaseAll()
    contextPanel.detach()
    floatingState.value = floatingState.value.copy(contextChips = emptyList(), contextImage = false, contextReading = false, contextNote = null)
    // Everything in flight was just cancelled: a busy panel would otherwise reopen stuck, with nothing left to end it.
    if (floatingState.value.mode == FloatingMode.SENDING) floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, amplitude = 0f)
    floatingState.value = floatingState.value.copy(sourceContext = null, queryPreview = false, instinctChoice = null, instinctChecking = false, needsNotifications = false, workflowActive = false, workflowCanContinue = false, workflowCanRetry = false, deciding = false, needsConfirmation = false, confirmHold = false, needsCamera = false, appOptions = emptyList(), repeatOptions = emptyList(), needsContacts = false, needsCalendarRead = false, needsWeatherLocation = false, contactOptions = emptyList(), phoneActionCompletion = null, resultCard = null)
    actionResults.forget()
  }

  /** A close in Inicio ends the request and leaves the composer ready for the next one. */
  internal fun dismissHomeRequest() {
    dismissFloatingAssistant(endOperationalContext = false)
    val state = floatingState.value
    floatingState.value = state.copy(
      mode = if (state.text.isNotBlank() || state.attachment != null) FloatingMode.TYPING else FloatingMode.IDLE,
      status = null, error = null, answer = null, transcript = null, amplitude = 0f,
    )
  }

  fun sendFloatingAudio(onDispatched: () -> Unit) {
    if (floatingState.value.mode !in listOf(FloatingMode.RECORDING, FloatingMode.AUDIO_READY)) return
    dropUnlock()
    cancelEarlyInterpretation()
    val attachingScreenshot = floatingState.value.screenshotSelected
    if (!attachingScreenshot) clearScreenshot()
    floatingJob?.cancel()
    floatingJob = null
    // The capture's audio focus stays while the request is interpreted and answered (released at rest).
    com.example.audio.VoiceCaptureAudioFocus.extend(com.example.audio.VoiceCaptureAudioFocus.Owner.INTERACTION)
    // A speculation of this capture may replace the final upload; a retry of retained audio, or a voice request for
    // a screenshot, never uses one.
    val speculation = if (pendingFloatingAudio == null && !attachingScreenshot) floatingSession.takeSpeculation(floatingGeneration)
      else { floatingSession.discardSpeculation(); null }
    // The Live session of this capture, taken once: its single final transcription is the only one used.
    val live = if (pendingFloatingAudio == null && !attachingScreenshot) liveTranscription.take(floatingGeneration) else null
    // Cut with the button while the capture still heard voice (background noise keeps it open): what Live showed is
    // what the person meant, so it is used rather than sending the recording to Transcribe 1.
    val manualCut = live != null && floatingCapture.snapshot.state == VoiceSessionPolicy.State.RECORDING
    // A kept request done again with Internet: its stored copy is no longer needed (1.43.0).
    if (pendingFloatingAudio != null) resolvePersistedPending()
    val generation = beginRequestWithQuery(com.example.session.SessionState.TRANSCRIBING)
    clearResultCard()
    val sendStarted = monotonicClock()
    val previousLatency = floatingState.value.voiceLatency
    val endpoint = floatingCapture.snapshot.speechEndAtMs?.let { (sendStarted - it).coerceAtLeast(0) }
    val latency = if (pendingFloatingAudio != null) previousLatency ?: VoiceLatency() else VoiceLatency(endpointMs = endpoint)
    floatingPaused = false
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = if (attachingScreenshot) "Transcribiendo…" else "Interpretando tu audio…", needsGroqKey = false, voiceLatency = latency, instinctChoice = null, instinctChecking = false)
    floatingJob = viewModelScope.launch {
      val reusedAudio = pendingFloatingAudio != null
      val health = CapabilityHealthRuntime.current()
      val executionRef = health?.localRef(generation)
      val finalizationStarted = monotonicClock()
      val audio = pendingFloatingAudio ?: finishFloatingCapture()
      val finalLastSpeechMs = floatingCapture.snapshot.lastSpeechMs
      if (generation != floatingGeneration) {
        audio?.file?.delete(); speculation?.let(floatingSession::dropSpeculation); live?.let(liveTranscription::drop); return@launch
      }
      if (audio == null) {
        speculation?.let(floatingSession::dropSpeculation)
        live?.let(liveTranscription::drop)
        health?.report("microphone", HealthCode.MICROPHONE,
          stage = HealthStage.CAPTURE, executionRef = executionRef)
        sessions.transition(generation, com.example.session.SessionState.FAILED)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE,
          error = floatingCapture.snapshot.error ?: "No se pudo finalizar el audio. Activá el micrófono para volver a grabar.")
        return@launch
      }
      pendingFloatingAudio = audio
      if (!reusedAudio) CapabilityHealthRuntime.current()?.report("microphone",
        HealthCode.VERIFIED, monotonicClock() - finalizationStarted, HealthStage.CAPTURE)
      if (!reusedAudio) updateVoiceLatency(latency.copy(finalizationMs = monotonicClock() - finalizationStarted))
      if (floatingPaused) {
        speculation?.let(floatingSession::dropSpeculation)
        live?.let(liveTranscription::drop)
        sessions.transition(generation, com.example.session.SessionState.IDLE)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY, status = "Audio guardado.")
        return@launch
      }
      transcribingAudio = true
      val reusedTranscript = pendingTranscript != null
      // From the cut on: with a speculation this is only what is still left to wait, so the gain shows in latency.
      val transcriptionStarted = monotonicClock()
      offlinePipeline = false
      localRequest = null
      val fallbackActive = audioTranscriber.active()
      var result: com.example.speech.Transcription? = null
      // The recording whose transcription is used: the early copy when its answer replaces the final upload.
      var transcribedFile = audio.file
      val transcript = try {
        pendingTranscript ?: speculation?.let { taken ->
          floatingSession.awaitSpeculation(taken, finalLastSpeechMs)?.also { transcribedFile = taken.file }
        } ?: try {
          // Live first: its final transcription, or the reason the recording goes to the chain instead.
          var fallback: com.example.speech.LiveResult.Fallback? = null
          val heard = live?.let { taken ->
            when (val outcome = awaitLiveFinal(taken, audio, latency.endpointMs, sendStarted, manualCut)) {
              is com.example.speech.LiveResult.Text -> com.example.speech.Transcription(outcome.text,
                com.example.speech.TranscriptionSource.GEMINI_LIVE, remoteMillis = outcome.millis)
              // Live worked and heard nothing: doubtful, like an empty Transcribe 1 answer; nobody else is asked.
              is com.example.speech.LiveResult.Doubtful -> throw TranscriptionException.doubtful().also {
                it.provider = com.example.speech.TranscriptionSource.GEMINI_LIVE
              }
              com.example.speech.LiveResult.Cancelled -> throw kotlinx.coroutines.CancellationException("Live cancelado")
              is com.example.speech.LiveResult.Fallback -> { fallback = outcome; null }
            }
          }
          (heard ?: audioTranscriber.transcribeDetailed(audio.file, fallback?.spentMillis ?: 0,
            fallback?.skip.orEmpty(), listOfNotNull(fallback?.attempt))).also {
            require(it.text.isNotBlank()) { "La grabación no produjo una transcripción." }
            result = it
            // A provider failed and the next one (or the phone) took over: each failure still counts for its own
            // check in the Centro de salud (Gemini Transcribe 1 or Groq).
            reportTranscriptionAttempts(it.attempts, executionRef)
            com.example.speech.TranscriptionDiagnostics.safely {
              chain(it.source.takeIf { source -> source != com.example.speech.TranscriptionSource.LOCAL }, it.remoteMillis, it.attempts)
            }
          }.text
        } catch (failure: Exception) {
          if (failure is kotlinx.coroutines.CancellationException && failure !is kotlinx.coroutines.TimeoutCancellationException) throw failure
          val transcriptionFailure = failure as? TranscriptionException
          transcriptionFailure?.let { error ->
            reportTranscriptionAttempts(error.attempts, executionRef)
            com.example.speech.TranscriptionDiagnostics.safely {
              chain(null, null, error.attempts + listOfNotNull(error.provider?.takeIf { !error.doubtful }?.let { source ->
                com.example.speech.RemoteAttempt(source, failure = error) }))
            }
          }
          val failedProvider = transcriptionFailure?.provider ?: com.example.speech.TranscriptionSource.GROQ
          // Low confidence (Part B, TranscriptionConfidence): the provider answered well, so the health records success
          // and no other recognizer runs; the audio is kept below and never sent on its own.
          if (failure is TranscriptionException && failure.doubtful) {
            transcriptionHealthObserver?.invoke(HealthCode.VERIFIED)
            health?.report(com.example.speech.TranscriptionHealth.id(failedProvider), HealthCode.VERIFIED,
              monotonicClock() - transcriptionStarted, HealthStage.TRANSCRIPTION, executionRef = executionRef)
            com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.TRANSCRIPTION_DOUBTFUL)
            throw failure
          }
          val code = when (failure) {
            is TranscriptionException -> failure.healthCode
            is kotlinx.coroutines.TimeoutCancellationException -> HealthCode.TIMEOUT
            else -> HealthCode.INTERPRETATION
          }
          // Every provider skipped (no network, open circuits, local not installed): no provider failure to report.
          if ((failure as? TranscriptionException)?.remoteSkipped != true) {
            transcriptionHealthObserver?.invoke(code)
            health?.report(com.example.speech.TranscriptionHealth.id(failedProvider), code, monotonicClock() - transcriptionStarted,
              HealthStage.TRANSCRIPTION, executionRef = executionRef)
          }
          (failure as? TranscriptionException)?.localFailure?.let { local -> reportLocalFailure(local, executionRef) }
          throw failure
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        liveTranscription.clearPartial()
        if (generation == floatingGeneration) transcribingAudio = false
        if (generation == floatingGeneration) floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY,
          error = "La interpretación se interrumpió. El audio se conserva para reintentar.", status = null)
        return@launch
      } catch (failure: Exception) {
        liveTranscription.clearPartial()
        if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
        transcribingAudio = false
        sessions.transition(generation, com.example.session.SessionState.IDLE)
        val transcriptionError = failure as? TranscriptionException
        floatingState.value = floatingState.value.copy(needsGroqKey = transcriptionError?.needsKey == true)
        val state = floatingState.value
        if (transcriptionError?.doubtful == true) {
          // Noise or an invented text must not become a turn of the agent: the audio waits for a retry or a discard.
          retainDecisionRequest(doubtfulTranscriptionMessage(state))
        } else if (fallbackActive && !networkAvailable()) {
          // Without Internet WhatsApp could only queue the audio: it stays here, with what went wrong on the phone.
          retainDecisionRequest(transcriptionError?.localFailure?.message ?: TranscriptionException.OFFLINE_MESSAGE)
        } else if (!attachingScreenshot && state.sourceContext == null && activeWorkflow() == null && workflowLoadError == null &&
          semanticDraft == null && clarification == null && confirmation == null && pendingQuery == null &&
          retryLocalCommand == null && state.appOptions.isEmpty() && state.contactOptions.isEmpty() &&
          !state.needsCamera && !state.needsContacts && !state.needsNotifications && !state.needsCalendarRead) {
          dispatchFloatingAudio(audio, onDispatched)
        } else {
          retainDecisionRequest(transcriptionError?.message ?: "No se pudo interpretar. El audio se conserva.")
        }
        return@launch
      }
      liveTranscription.clearPartial()
      if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
      transcribingAudio = false
      // A retry of a local transcript is still a local request (same text, same confidence).
      val local = result?.takeIf { it.source == com.example.speech.TranscriptionSource.LOCAL }
        ?: lastLocalTranscription?.takeIf { reusedTranscript && it.text == transcript }
      if (local != null) {
        lastLocalTranscription = local
        localRequest = local
        offlinePipeline = !networkAvailable()
      }
      if (!reusedTranscript && local == null) transcriptionHealthObserver?.invoke(HealthCode.VERIFIED)
      // The remote provider that wrote the text: the chain's answer, or for an early transcription the one recorded
      // as having accepted that copy (Groq when unknown, as before Gemini).
      val remoteSource = result?.source?.takeIf { local == null }
        ?: com.example.speech.TranscriptionDiagnostics.sourceOf(transcribedFile) ?: com.example.speech.TranscriptionSource.GROQ
      if (!reusedTranscript) CapabilityHealthRuntime.current()?.report(
        if (local != null) AndroidHealthChecks.LOCAL_TRANSCRIPTION else com.example.speech.TranscriptionHealth.id(remoteSource),
        HealthCode.VERIFIED, local?.localMillis ?: (monotonicClock() - transcriptionStarted), HealthStage.TRANSCRIPTION)
      if (!reusedTranscript && result == null && local == null) com.example.speech.TranscriptionDiagnostics.safely {
        chain(remoteSource, monotonicClock() - transcriptionStarted, emptyList())
      }
      if (!reusedTranscript && local != null) {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.TRANSCRIPTION_LOCAL)
        local.fallbackReason?.let { com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.fallback(it)) }
      }
      if (!reusedTranscript) updateVoiceLatency(floatingState.value.voiceLatency!!.copy(transcriptionMs = monotonicClock() - transcriptionStarted))
      // «Calidad y latencia»: which recognizer wrote the text used (Groq Turbo, Groq Large V3 or Vosk). Count only.
      if (!reusedTranscript) com.example.speech.TranscriptionDiagnostics.safely { used(transcribedFile, local = local != null) }
      if (attachingScreenshot) {
        audio.file.delete()
        pendingFloatingAudio = null
        pendingTranscript = null
        if (ScreenCapture.image(screenshotInvocation) == null) clearScreenshot()
        else {
          sessions.transition(generation, com.example.session.SessionState.IDLE)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = transcript,
            transcript = null, status = null, amplitude = 0f)
        }
        return@launch
      }
      sessions.transition(generation, com.example.session.SessionState.INTERPRETING)
      pendingTranscript = transcript
      floatingState.value = floatingState.value.copy(transcript = transcript)
      voiceThread?.let { thread ->
        voiceThread = null
        floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Enviando a ${com.example.phone.AgentIdentity.current}…")
        dispatchFloatingTextQuery(transcript, onDispatched, thread)
        if (floatingState.value.error == null) {
          audio.file.delete()
          pendingFloatingAudio = null
          pendingTranscript = null
        }
        return@launch
      }
      if (routingSettings.goesToInstinct(transcript)) {
        dispatchFloatingAudio(audio, onDispatched)
        return@launch
      }
      val interpretationStarted = monotonicClock()
      val timings = com.example.phone.InterpretationTimings()
      val handled = try { withContext(timings) { routeFloatingRequest(transcript, onDispatched, voice = true) } } finally {
        if (generation == floatingGeneration && isActive && !floatingPaused) {
          updateVoiceLatency(floatingState.value.voiceLatency!!.copy(interpretationMs = monotonicClock() - interpretationStarted))
          if (!reusedAudio && !reusedTranscript) recordVoiceLatency(floatingState.value.voiceLatency!!, timings, local, remoteSource)
        }
      }
      if (handled && local != null) com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LOCAL_RESOLVED)
      if (handled) {
        if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
        if (!retainLocalAudio) {
          audio.file.delete()
          pendingFloatingAudio = null
          pendingTranscript = null
        }
        return@launch
      }
      if (floatingState.value.sourceContext != null) {
        dispatchFloatingTextQuery(transcript, onDispatched)
        return@launch
      }
      // Not one of the phone's actions: ask whether the transcript is right before anything reaches Instinct.
      // Routed early, Gemini has not answered yet: the choice shows now and Gemini goes on in the background.
      val early = earlyInterpretation?.takeIf { it.first == transcript }
      earlyInterpretation = null
      // Always interpreted: no performance policy decides whether a request can be a phone action
      // ([com.example.phone.SpeculativeOp.EARLY_INTERPRETATION] is measured, never reduced).
      offerInstinctChoice(transcript, checking = early != null)
      if (early != null && floatingState.value.instinctChoice == transcript) startEarlyInterpretation(early.first, early.second)
    }
  }

  /**
   * Asks whether [transcript] goes to Instinct (the text, or the original audio when there is one) or is edited
   * first. With [reason], an interpretation already said it is not a phone action: the reason shows in grey.
   */
  private fun offerInstinctChoice(transcript: String, checking: Boolean = false, reason: String? = null) {
    if (offlinePipeline) { needsInternet(); return }
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    val hasAudio = pendingFloatingAudio != null
    // The audio stays for «Enviar audio» even when the interpretation handled the request.
    retainLocalAudio = true
    floatingState.value = floatingState.value.copy(mode = if (hasAudio) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      instinctChoice = transcript, transcript = if (hasAudio) transcript else null, error = null,
      needsConfirmation = false, confirmHold = false, queryPreview = false, instinctChecking = checking, instinctEarly = checking,
      instinctLocalAction = null, instinctReason = reason, instinctHasAudio = hasAudio,
      status = com.example.phone.AgentIdentity.name(getApplication()).let { agent ->
        when {
          reason != null -> if (hasAudio) unrecognizedAudioStatus(agent) else unrecognizedTextStatus(agent)
          checking -> "¿Envío a $agent este texto o el audio original?"
          else -> choiceStatus(agent)
        }
      })
  }

  /**
   * A new request that an interpretation rejected or could not interpret: instead of only an error, the panel asks
   * whether to send it to Instinct or edit it. Refusals (a hypothesis, a condition), a cancellation, a request that
   * only prohibits, a pending request and a missing connection keep their message: Instinct is not the answer to those.
   */
  private fun offersInstinctAfter(reason: RejectionReason?, message: String, text: String): Boolean {
    if (reason in RejectionReason.FINAL) return false
    if (offlinePipeline || message == GeminiCoordinator.OFFLINE_MESSAGE || text.isBlank()) return false
    val state = floatingState.value
    return activeWorkflow() == null && semanticDraft == null && clarification == null && confirmation == null &&
      workflowLoadError == null && state.appOptions.isEmpty() && state.contactOptions.isEmpty() &&
      RequestSafetyPolicy.refusal(text) == null && !RequestSafetyPolicy.cancelsPending(text)
  }

  /**
   * Gemini's interpretation of a request whose Instinct choice is already on screen. Its answer only matters if it
   * comes before a button: a phone action is offered in the slot the card reserved below its buttons (never run by
   * itself, never moving the buttons); anything else leaves the card as it is. See [com.example.phone.EarlyInstinctChoice].
   */
  private fun startEarlyInterpretation(text: String, local: PhoneRoute) {
    val request = InterpretationRequest(text)
    earlyOffer = null
    earlyInstinct.start(floatingGeneration,
      interpret = { interpretTracked(request, local) },
      isCurrent = { generation ->
        generation == floatingGeneration && !floatingPaused && floatingState.value.instinctChoice == text &&
          floatingState.value.mode != FloatingMode.SENDING
      },
      deliver = { outcome ->
        floatingState.value = floatingState.value.copy(instinctChecking = false)
        when (outcome) {
          // The slot below the buttons now says it is not a phone action; the status stays, so nothing moves.
          com.example.phone.EarlyInstinctChoice.Outcome.Keep -> Unit
          is com.example.phone.EarlyInstinctChoice.Outcome.Offer -> {
            earlyOffer = EarlyOffer(request, local, text)
            floatingState.value = floatingState.value.copy(instinctLocalAction =
              outcome.plan.commands.joinToString(" · ") { shortcutEngine.summary(it) })
          }
        }
      })
  }

  /** What [runInstinctLocalAction] needs to apply the offered plan like any interpretation of [text]. */
  private class EarlyOffer(val request: InterpretationRequest, val local: PhoneRoute, val text: String)
  private var earlyOffer: EarlyOffer? = null

  /**
   * The person touched the phone action offered on the Instinct choice. The touch is the plan's confirmation, the same
   * path as «Confirmar»: each command still asks its own confirmations, permissions and checks. Accepted once; after it,
   * no Instinct button or late answer for this card counts.
   */
  fun runInstinctLocalAction() {
    val state = floatingState.value
    val text = state.instinctChoice ?: return
    if (state.mode == FloatingMode.SENDING) return
    val offer = earlyOffer?.takeIf { it.text == text } ?: return
    val plan = earlyInstinct.takeOffer(floatingGeneration) ?: return
    earlyOffer = null
    earlyInterpretation = null
    floatingState.value = state.copy(instinctChoice = null, instinctChecking = false, instinctEarly = false,
      instinctLocalAction = null, status = null)
    retainLocalAudio = false
    applyGeminiResult(offer.request, offer.local, text, plan)
    if (activeWorkflow()?.confirmed == false && floatingState.value.needsConfirmation) confirmFloatingAction(true)
    // As after any interpretation that handled the request: the audio goes unless the result keeps it.
    if (!retainLocalAudio) {
      pendingFloatingAudio?.file?.delete()
      pendingFloatingAudio = null
      pendingTranscript = null
    }
  }

  /** Closing the panel, editing or a new request: Gemini's answer for the shown card is no longer wanted. */
  private fun cancelEarlyInterpretation() {
    earlyInterpretation = null
    earlyOffer = null
    earlyInstinct.cancel()
    if (floatingState.value.instinctChecking || floatingState.value.instinctLocalAction != null)
      floatingState.value = floatingState.value.copy(instinctChecking = false, instinctLocalAction = null)
  }

  enum class InstinctChoice { TEXT, AUDIO, EDIT }

  /** The answer to [offerInstinctChoice]: send the transcript, send the original audio, or edit the text first. */
  fun chooseInstinctSend(choice: InstinctChoice, onDispatched: () -> Unit) {
    val state = floatingState.value
    val text = state.instinctChoice ?: return
    if (state.mode == FloatingMode.SENDING) return
    // A touch before Gemini answers: its interpretation is cancelled and the choice goes on as before.
    earlyInstinct.chosen(sent = choice != InstinctChoice.EDIT)
    if (choice != InstinctChoice.EDIT) { forgetMissed(text); com.example.phone.ActionRepeatMemory.markOther() }
    earlyInterpretation = null
    earlyOffer = null
    floatingState.value = state.copy(instinctChoice = null, instinctChecking = false, instinctEarly = false,
      instinctLocalAction = null, status = null)
    when (choice) {
      InstinctChoice.EDIT -> {
        pendingFloatingAudio?.file?.delete()
        pendingFloatingAudio = null; pendingTranscript = null
        sessions.begin(com.example.session.SessionState.CAPTURING)
        // Sent unchanged, the text goes straight to Instinct; edited, it is interpreted again.
        approvedQueryText = text
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = text, transcript = null,
          status = "Corregí el texto y envialo.")
      }
      InstinctChoice.TEXT -> {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Enviando a ${com.example.phone.AgentIdentity.current}…")
        floatingJob = viewModelScope.launch {
          dispatchFloatingTextQuery(text, onDispatched)
          // A failed send keeps the choice on screen with its error, to retry with the text or the audio.
          if (floatingState.value.error != null) floatingState.value = floatingState.value.copy(instinctChoice = text)
        }
      }
      InstinctChoice.AUDIO -> {
        val audio = pendingFloatingAudio ?: run {
          floatingState.value = floatingState.value.copy(instinctChoice = text, instinctHasAudio = false, error = "El audio ya no está disponible. Enviá el texto.")
          return
        }
        floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
        floatingJob = viewModelScope.launch {
          pendingTranscript = null
          dispatchFloatingAudio(audio, onDispatched)
          if (floatingState.value.error != null) floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY, instinctChoice = text)
        }
      }
    }
  }

  /**
   * A local transcription without Internet that the phone cannot resolve: nothing is sent (WhatsApp would only queue
   * it) and the audio stays for a retry once there is a connection.
   */
  // Pedidos en espera (1.43.0). Never run by themselves: only «Hacer ahora» runs one, through the usual pipeline.

  internal var pendingRequestStore: (Application) -> com.example.phone.PendingRequestStore =
    { com.example.phone.PendingRequestStore.of(it) }
  /** Pedidos en espera (1.43.0): [PendingRequestsPanel]. */
  private val pendingRequests: PendingRequestsPanel by lazy {
    PendingRequestsPanel(getApplication(), viewModelScope, audioDispatcher, object : PendingRequestsPanel.Host {
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override var pendingAudio: RecordedAudio?
        get() = pendingFloatingAudio
        set(value) { pendingFloatingAudio = value }
      override var pendingTranscript: String?
        get() = this@MainViewModel.pendingTranscript
        set(value) { this@MainViewModel.pendingTranscript = value }
      override fun store() = pendingRequestStore(getApplication())
      override fun online() = networkAvailable()
      override fun busy() = transcribingAudio || decidingRequest || confirmation != null || activeWorkflow() != null
      override fun refreshNow() = nowPanel.refresh()
      override fun sendAudio(onDispatched: () -> Unit) = sendFloatingAudio(onDispatched)
      override fun sendText(onDispatched: () -> Unit) = sendFloatingText(onDispatched)
    })
  }
  private var persistedPendingId: String?
    get() = pendingRequests.persistedId
    set(value) { pendingRequests.persistedId = value }

  private fun persistPendingRequest(reason: String) = pendingRequests.persist(reason)

  /** The kept request is being done again with Internet in the panel: its stored copy goes. */
  private fun resolvePersistedPending() = pendingRequests.resolvePersisted()

  /** The row in the panel, without the request already on screen. Also makes sure the network is watched. */
  private fun refreshPendingRequests() = pendingRequests.refresh()

  /** «Hacer ahora»: a tap of the person. The request runs again as if said now: transcription, then the router. */
  fun runPendingRequest(id: String, onDispatched: () -> Unit) = pendingRequests.run(id, onDispatched)

  /** «Descartar»: the request and its audio are deleted; nothing runs. */
  fun discardPendingRequest(id: String) = pendingRequests.discard(id)

  private fun needsInternet() {
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LOCAL_NEEDS_INTERNET)
    sessions.transition(floatingGeneration, com.example.session.SessionState.IDLE)
    retainDecisionRequest(GeminiCoordinator.OFFLINE_MESSAGE)
  }

  /** What the local recognizer could not do, for the Centro de salud and the counters. No audio, no text. */
  /** Each remote provider that failed before another recognizer answered, on its own Centro de salud check. */
  private fun reportTranscriptionAttempts(attempts: List<com.example.speech.RemoteAttempt>, executionRef: String?) {
    for (attempt in attempts) {
      val failure = attempt.failure ?: continue
      transcriptionHealthObserver?.invoke(failure.healthCode)
      CapabilityHealthRuntime.current()?.report(com.example.speech.TranscriptionHealth.id(attempt.source), failure.healthCode,
        attempt.millis, null, executionRef = executionRef)
    }
  }

  private fun reportLocalFailure(failure: com.example.speech.LocalTranscriptionException, executionRef: String?) {
    val code = when (failure.kind) {
      com.example.speech.LocalTranscriptionException.Kind.NOT_INSTALLED -> HealthCode.MODEL_FILES
      com.example.speech.LocalTranscriptionException.Kind.MODEL_LOAD -> HealthCode.MODEL_LOAD
      com.example.speech.LocalTranscriptionException.Kind.TIMEOUT -> HealthCode.TIMEOUT
      else -> HealthCode.NO_RESULT
    }
    com.example.phone.LocalCounters.add(if (failure.kind == com.example.speech.LocalTranscriptionException.Kind.TOO_LONG)
      com.example.phone.LocalCounters.Key.LOCAL_TOO_LONG
      else com.example.phone.LocalCounters.Key.LOCAL_FAILED)
    CapabilityHealthRuntime.current()?.report(AndroidHealthChecks.LOCAL_TRANSCRIPTION, code, stage = HealthStage.TRANSCRIPTION,
      executionRef = executionRef)
  }

  /**
   * The panel offers «Abrir el chat y enviar a mano» only while the auto-send health is not ready (and not after an
   * uncertain send, when it only opens the chat): the message names it only when that button is on screen.
   */
  private fun doubtfulTranscriptionMessage(state: FloatingAssistantState): String {
    val health = state.autoSendHealth
    val manualSend = health != null && !state.screenshotSelected &&
      !health.state.usable && !health.lastUncertain
    return if (manualSend) "No te entendí bien. Probá de nuevo o enviá el audio a mano."
    else TranscriptionException.DOUBTFUL_MESSAGE
  }

  /** The original audio to the agent: uploaded to the Slack DM as .m4a, with «Audio de Insto» as its message. */
  private suspend fun dispatchFloatingAudio(audio: RecordedAudio, onDispatched: () -> Unit) {
    if (offlinePipeline) { needsInternet(); return }
    if (!prepareFloatingAssistantWithPrefs()) return
    com.example.phone.ActionRepeatMemory.markOther()
    val name = "audio-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + ".m4a"
    val sent = instinctChat.deliverFile(FloatingMode.AUDIO_READY, audio.file, name, audio.mimeType.ifBlank { "audio/mp4" }, AUDIO_COMMENT)
    if (!sent) {
      retainDecisionRequest(floatingState.value.error ?: com.example.phone.AgentDelivery.NOT_CONFIGURED)
      return
    }
    sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
    // The outbox keeps its own copy: the recording can go.
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    finishInstinctDispatch(onDispatched)
  }

  /** The panel's Instinct buttons: [InstinctChatPanel]. */
  private val instinctChat: InstinctChatPanel by lazy {
    InstinctChatPanel(getApplication(), viewModelScope, object : InstinctChatPanel.Host {
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override var pendingAudio: RecordedAudio?
        get() = pendingFloatingAudio
        set(value) { pendingFloatingAudio = value }
      override var pendingTranscript: String?
        get() = this@MainViewModel.pendingTranscript
        set(value) { this@MainViewModel.pendingTranscript = value }
      override val generation: Long get() = floatingGeneration
      override fun clearScreenshot() = this@MainViewModel.clearScreenshot()
      override fun discardCapture() = floatingSession.discardCapture()
      override fun stopCapture() = stopFloatingCapture(discard = true)
      override fun dropSentRequest() = dropSentFloatingRequest()
      override fun refreshNow() = nowPanel.refresh()
      override fun agentRequestSent(outboxId: String?, text: String, onDispatched: () -> Unit) {
        if (outboxId == null || floatingPaused) { onDispatched(); return }
        val session = floatingGeneration
        viewModelScope.launch { awaitAgentReply(outboxId, text, session, null) }
      }
    })
  }

  fun openFloatingInstinct(onDispatched: () -> Unit) = instinctChat.open(onDispatched)

  /** «Abrir y enviar a mano»: the agent's Slack DM with the prepared text on the clipboard ([InstinctChatPanel]). */
  fun openFloatingInstinctManually(onDispatched: () -> Unit) = instinctChat.openManually(onDispatched)

  /** The transcript was sent as text: its retained audio is no longer needed. */
  private fun dropSentFloatingRequest() {
    // Sent to the agent: no follow-up listening after it (1.40.0).
    followUpExcluded = true
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
  }

  fun sendFloatingText(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.text.isBlank() ||
      floatingState.value.screenshotSelected) return
    clearScreenshot()
    stopFloatingCapture(discard = true)
    dropUnlock()
    cancelEarlyInterpretation()
    val text = floatingState.value.text
    // 1.68.0: under the Dot's answer the field answers in its thread (unless «Nuevo tema»); anything else ends the wait.
    val thread = agentReplies.threadTarget()
    if (thread == null) agentReplies.closed()
    resolvePersistedPending()
    val generation = beginRequestWithQuery(com.example.session.SessionState.INTERPRETING)
    clearResultCard()
    floatingPaused = false
    // Typed text is the person's own: no local-transcription rules, the usual remote interpretation.
    localRequest = null; offlinePipeline = false
    floatingJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      if (thread != null) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = "Enviando a ${com.example.phone.AgentIdentity.current}…")
        dispatchFloatingTextQuery(text, onDispatched, thread)
        return@launch
      }
      if (routingSettings.goesToInstinct(text)) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = "Enviando a ${com.example.phone.AgentIdentity.current}…")
        dispatchFloatingTextQuery(text, onDispatched)
        return@launch
      }
      val timings = InterpretationTimings()
      val began = monotonicClock()
      val handled = withContext(timings) { routeFloatingRequest(text, onDispatched) }
      voiceLatencyStore.record(mapOf(VoiceLatencyStage.INTERPRETATION to monotonicClock() - began,
        VoiceLatencyStage.EXTERNAL_CALLS to timings.callCount().toLong()))
      if (handled) return@launch
      if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
      dispatchFloatingTextQuery(text, onDispatched)
    }
  }


  internal fun recordAssistantLatency(stage: VoiceLatencyStage, millis: Long) = latencies.recordAssistantLatency(stage, millis)

  /** Centro de salud: one complete voice request, by stage ([PanelLatencies.recordVoiceLatency]). */
  private fun recordVoiceLatency(
    latency: VoiceLatency, timings: com.example.phone.InterpretationTimings, local: com.example.speech.Transcription? = null,
    source: com.example.speech.TranscriptionSource? = null,
  ) = latencies.recordVoiceLatency(latency, timings, local, source)

  /**
   * Waits for the single final transcription of the Live session [taken] (at most the finalization limit, inside the
   * chain's global budget), records its latencies and, when Live fails, says discreetly which engine takes the
   * recording. Never blocks the main thread: the wait suspends.
   */
  private suspend fun awaitLiveFinal(
    taken: com.example.speech.LiveTranscriptionController.Taken, audio: RecordedAudio, endpointMs: Long?, sendStarted: Long,
    manualCut: Boolean,
  ): com.example.speech.LiveResult {
    val limit = com.example.speech.TranscriptionFallbackPolicy.liveFinalizationMillis(taken.session.audioMillis, audio.file.length())
    val outcome = liveTranscription.finish(taken, limit, manualCut) { endpointMs?.let { it + monotonicClock() - sendStarted } }
    val timings = when (outcome) {
      is com.example.speech.LiveResult.Text -> outcome.timings
      is com.example.speech.LiveResult.Doubtful -> outcome.timings
      is com.example.speech.LiveResult.Fallback -> outcome.timings
      com.example.speech.LiveResult.Cancelled -> null
    }
    val speechToFinal = if (outcome is com.example.speech.LiveResult.Text || outcome is com.example.speech.LiveResult.Doubtful)
      endpointMs?.let { it + monotonicClock() - sendStarted } else null
    if (timings != null) floatingState.value.voiceLatency?.let {
      updateVoiceLatency(it.copy(liveConnectMs = timings.connectMillis, liveFirstPartialMs = timings.firstPartialMillis,
        liveFinalMs = speechToFinal))
    }
    if (outcome is com.example.speech.LiveResult.Text) com.example.speech.TranscriptionDiagnostics.safely {
      acceptedBy(audio.file, com.example.speech.TranscriptionDiagnostics.Source.GEMINI_LIVE)
    }
    if (outcome is com.example.speech.LiveResult.Fallback && outcome.attempt.failure != null && transcribingAudio) {
      val next = if (com.example.speech.TranscriptionSource.GEMINI in outcome.skip || !geminiTranscriptionConfigured())
        com.example.speech.TranscriptionSource.GROQ else com.example.speech.TranscriptionSource.GEMINI
      floatingState.value = floatingState.value.copy(status = transcribingWith(next))
    }
    return outcome
  }

  /** The discreet line of a fallback: which engine transcribes the recording now. */
  private fun transcribingWith(source: com.example.speech.TranscriptionSource) = "Transcribiendo con ${source.label}…"

  private fun updateVoiceLatency(latency: VoiceLatency) = latencies.updateVoiceLatency(latency)

  /**
   * To the agent. 1.68.0: a request of the person's own text (not something shared from another app) opens a wait for
   * the Dot's answer and the panel stays, with «Esperando a <nombre>…»; with [thread] it answers in that conversation.
   */
  private suspend fun dispatchFloatingTextQuery(text: String, onDispatched: () -> Unit, thread: String? = null) {
    if (offlinePipeline) { needsInternet(); return }
    if (!prepareFloatingAssistantWithPrefs()) return
    val failureMode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING
    val shared = floatingState.value.sourceContext
    val payload = shared?.query(text) ?: text
    com.example.phone.ActionRepeatMemory.markOther()
    val session = floatingGeneration
    var outboxId: String? = null
    val threadTs = thread?.let { withContext(Dispatchers.IO) { agentReplies.threadTs(it) } }
    if (instinctChat.deliver(failureMode) {
        val request = com.example.phone.AgentTransport.current.sendRequest(getApplication(), payload, threadTs)
        outboxId = request.outboxId
        request.delivery
      }) {
      sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
      val id = outboxId
      if (shared == null && id != null && !floatingPaused) awaitAgentReply(id, text, session, thread.takeIf { threadTs != null })
      else finishInstinctDispatch(onDispatched)
    }
  }

  /** The panel stays with the wait for the Dot's answer: the field is empty again, the card says «Esperando…». */
  private suspend fun awaitAgentReply(outboxId: String, text: String, session: Long, thread: String?) {
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", attachment = null, needsGroqKey = false,
      needsWhatsAppAccessibility = false, status = null, error = null, answer = null, transcript = null, instinctChoice = null)
    agentReplies.opened(outboxId, text, session, thread)
  }

  private fun finishInstinctDispatch(onDispatched: () -> Unit) {
    // The same request can finish after a pill/Inicio handoff, with its original window's callback.
    floatingState.value = floatingState.value.copy(text = "", attachment = null, needsGroqKey = false,
      needsWhatsAppAccessibility = false)
    dismissHomeRequest()
    onDispatched()
  }



  private val recordingState = MutableStateFlow<RecordingUiState>(RecordingUiState.Idle)
  /**
   * The orb's recording state on its own: it changes every 65 ms while recording (elapsed time, amplitudes), and as
   * part of [uiState] it rebuilt and recomposed the whole home screen at that rate. Only the orb reads it.
   */
  val recordingUi: StateFlow<RecordingUiState> = recordingState
  private val systemState = MutableStateFlow(readSystemState(application))
  private val contextRefreshTick = MutableStateFlow(0L)
  private val bannerState = MutableStateFlow<Pair<String?, Boolean>>(null to false)

  /** The home screen's recording ([MainRecording]); its jobs are still cancelled in [onCleared]. */
  private val mainRecording = MainRecording(application, viewModelScope, recorder, recordingState, bannerState,
    livePreferences = { livePreferences() }, liveContact = { liveContact(it) },
    log = { type, contactName, durationSeconds, statusLabel -> logAction(type, contactName, durationSeconds, statusLabel) },
    transcribe = { file -> this.audioTranscriber.transcribe(file) })
  private var amplitudeJob: Job? by mainRecording::amplitudeJob
  private var stopDispatchJob: Job? by mainRecording::stopDispatchJob
  private var dynamicSessionJob: Job? by mainRecording::dynamicSessionJob
  private var holdSessionJob: Job? by mainRecording::holdSessionJob
  private var audioCallback: AudioDeviceCallback? = null

  init {
    // A waiting proposal is shown as soon as the request in progress ends, whatever ended it.
    viewModelScope.launch { floatingState.collect { if (proposals.waitingProposals.isNotEmpty()) proposals.presentWaitingProposal() } }
    val audioManager = application.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    val callback =
      object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
          contextRefreshTick.value = System.currentTimeMillis()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
          contextRefreshTick.value = System.currentTimeMillis()
        }
      }
    audioCallback = callback
    audioManager?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
  }

  /**
   * Preferences with their route. The route asks AudioManager and UiModeManager, so it is resolved only when the
   * preferences or the context change (not on every recording tick) and off the main thread, with the parsing.
   */
  private val routedPreferences =
    combine(repository.preferencesFlow, contextRefreshTick) { prefs, _ ->
        prefs to ContextRoutingEngine.resolveRoute(getApplication(), prefs)
      }
      .flowOn(Dispatchers.Default)

  val uiState: StateFlow<PingAssistUiState> =
    combine(
        routedPreferences,
        systemState,
        bannerState,
      ) { (prefs, route), sys, banner ->
        PingAssistUiState(
          preferences = prefs,
          effectiveRoute = route,
          systemState = sys,
          statusBanner = banner.first,
          isBannerError = banner.second,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PingAssistUiState(systemState = systemState.value),
      )

  fun refreshSystemStatus() {
    systemState.value = readSystemState(getApplication())
    contextRefreshTick.value = System.currentTimeMillis()
  }

  fun clearBanner() {
    bannerState.value = null to false
  }

  fun showInfoBanner(message: String) {
    bannerState.value = message to false
  }

  fun showErrorBanner(message: String) {
    bannerState.value = message to true
  }

  fun markMicPermissionPrompted() = settings.markMicPermissionPrompted()
  fun savePinnedContact(name: String, phone: String) = settings.savePinnedContact(name, phone)
  fun saveDrivingContact(name: String, phone: String) = settings.saveDrivingContact(name, phone)
  fun clearDrivingContact() = settings.clearDrivingContact()
  fun setActivationMode(mode: AssistantActivationMode) = settings.setActivationMode(mode)
  fun setOrbHoldBehavior(behavior: OrbHoldBehavior) = settings.setOrbHoldBehavior(behavior)
  fun setPreferredFlavor(flavor: WhatsAppFlavor) = settings.setPreferredFlavor(flavor)
  fun setVoiceRecordingMode(mode: VoiceRecordingMode) = settings.setVoiceRecordingMode(mode)
  fun setVolumeKeyTrigger(trigger: VolumeKeyTrigger) = settings.setVolumeKeyTrigger(trigger)
  fun setFloatingPillMode(mode: FloatingPillMode) = settings.setFloatingPillMode(mode)
  fun setEyesFreeAudioCues(enabled: Boolean) = settings.setEyesFreeAudioCues(enabled)
  fun setBoomerangReturn(enabled: Boolean) = settings.setBoomerangReturn(enabled)
  fun setCarBtAutoVoice(enabled: Boolean) = settings.setCarBtAutoVoice(enabled)
  fun setNightWindowEnabled(enabled: Boolean) = settings.setNightWindowEnabled(enabled)

  fun testEyesFreeCue() = settings.testEyesFreeCue(uiState.value.preferences.eyesFreeAudioCues)

  fun clearLogs() = settings.clearLogs()

  /**
   * «Abrir el chat»: the driving contact's WhatsApp while driving, otherwise the agent's Slack DM (1.67.0).
   * @param freshPrefs pass freshly loaded preferences when calling right after launch, before
   *   [uiState] has had time to emit real data.
   */
  fun openAgentChat(freshPrefs: AssistantPreferences? = null): Boolean {
    val prefs = freshPrefs ?: livePreferences()
    // While driving with a driving contact, the shortcut stays that person's WhatsApp chat (unchanged).
    liveContact(prefs)?.let { contact ->
      val result = WhatsAppDispatcher.openWhatsAppChat(getApplication(), contact.phoneNumber, prefs.preferredFlavor)
      if (result is DispatchResult.Error) {
        EyesFreeFeedbackManager.playErrorCue(getApplication(), prefs.eyesFreeAudioCues)
        bannerState.value = result.message to true
        return false
      }
      logAction(PingActionType.OPEN_CHAT, contact.displayName, null, "Chat abierto")
      return true
    }
    val agent = com.example.phone.AgentIdentity.name(getApplication())
    if (!com.example.phone.AgentTransport.current.openChat(getApplication())) {
      bannerState.value = com.example.phone.AgentDelivery.NOT_CONFIGURED to true
      return false
    }
    logAction(PingActionType.OPEN_CHAT, agent, null, "Chat de Slack abierto")
    return true
  }

  fun startRecording(lockedHandsFree: Boolean = false): Boolean = mainRecording.startRecording(lockedHandsFree)

  fun cancelRecording() = mainRecording.cancelRecording()

  fun stopAndSendRecording(onComplete: (Boolean) -> Unit = {}) = mainRecording.stopAndSendRecording(onComplete)

  private fun logAction(
    type: PingActionType,
    contactName: String,
    durationSeconds: Int?,
    statusLabel: String,
  ) {
    viewModelScope.launch {
      repository.appendActionLog(
        PingActionLog(
          id = UUID.randomUUID().toString(),
          type = type,
          contactName = contactName,
          timestampMillis = System.currentTimeMillis(),
          durationSeconds = durationSeconds,
          statusLabel = statusLabel,
        )
      )
    }
  }

  private fun readSystemState(context: Context): SystemIntegrationState {
    return SystemIntegrationState(
      isDefaultAssistant = AssistantRoleHelper.isDefaultAssistant(context),
      isAutoSendEnabled = PingAutoSendAccessibilityService.isEnabled(context),
      needsAccessibilityReactivation = PingAutoSendAccessibilityService.needsReactivationForImages(),
      installedWhatsApp = WhatsAppDispatcher.detectInstalledFlavors(context),
    )
  }

  override fun onCleared() {
    val audioManager =
      getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    audioCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
    holdSessionJob?.cancel()
    dynamicSessionJob?.cancel()
    stopDispatchJob?.cancel()
    amplitudeJob?.cancel()
    recorder.release()
    dismissFloatingAssistant(endOperationalContext = false)
    detachInstinctProposals()
    super.onCleared()
  }

  init { live.add(this) }

  companion object {
    /** How long a pause waits for the recorder to hand over the audio before the panel stops being busy. */
    private const val PAUSE_FINISH_TIMEOUT_MS = 5_000L
    /** The sent message's card stays on screen this long before the chained steps start. */
    /** How long the hotkey must stay down, after the assistant fires, to count as a hold. */
    const val HOLD_GRACE_MS = 350L
    /** The agent choice once the phone, and Gemini if it was asked, found no action of their own. */
    private fun choiceStatus(agent: String) = "No es una orden del teléfono. ¿Envío a $agent este texto o el audio original?"
    private fun unrecognizedTextStatus(agent: String) = "No lo reconocí como orden del teléfono. ¿Lo envío a $agent o lo editás?"
    private fun unrecognizedAudioStatus(agent: String) =
      "No lo reconocí como orden del teléfono. ¿Envío a $agent la transcripción o el audio, o la editás?"
    /** The message of an original audio uploaded to the agent. */
    private const val AUDIO_COMMENT = "Audio de Insto"

    /**
     * The view models still alive, weakly held. Tests stop their coroutines before restoring Dispatchers.Main
     * (testsupport/TestMain.kt): one resuming from Dispatchers.IO while Main is swapped fails the test at random.
     */
    internal val live: MutableSet<MainViewModel> =
      java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap()))
  }
}
