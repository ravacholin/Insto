package com.example.ui

import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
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
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceLatency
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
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

/**
 * «Preguntarle a la pantalla»: the answer card. [text] is the answer (null while [loading] or after a failure that
 * keeps the request for [canRetry]). Never in [toString]: neither the answer nor the request is logged.
 */
data class ScreenAnswerUi(
  val appLabel: String,
  val loading: Boolean = false,
  val text: String? = null,
  val cut: Boolean = false,
  val canRetry: Boolean = false,
  val needsKey: Boolean = false,
  val speaking: Boolean = false,
  /** The answer used the image (Gemini); a missing key then means the Gemini key. */
  val withImage: Boolean = false,
) {
  override fun toString() = "ScreenAnswerUi(loading=$loading, chars=${text?.length ?: 0}, canRetry=$canRetry, needsKey=$needsKey, image=$withImage)"
}

data class FloatingAssistantState(
  val mode: FloatingMode = FloatingMode.IDLE,
  val text: String = "",
  val sourceContext: SharedTextContext? = null,
  val voiceLatency: VoiceLatency? = null,
  val contactName: String = "Instinct",
  val attachment: FloatingAttachment? = null,
  val elapsedMs: Long = 0,
  val amplitude: Float = 0f,
  val error: String? = null,
  val status: String? = null,
  val transcript: String? = null,
  val needsGroqKey: Boolean = false,
  val needsCamera: Boolean = false,
  val needsContacts: Boolean = false,
  val needsCalendarRead: Boolean = false,
  val needsNotifications: Boolean = false,
  val needsClockAccessibility: Boolean = false,
  val geminiConfigured: Boolean = false,
  val geminiEnabled: Boolean = false,
  val contactOptions: List<ContactOption> = emptyList(),
  val needsConfirmation: Boolean = false,
  val needsWhatsAppAccessibility: Boolean = false,
  val appOptions: List<AppOption> = emptyList(),
  val phoneActionCompletion: String? = null,
  val deciding: Boolean = false,
  val queryPreview: Boolean = false,
  val workflowLines: List<String> = emptyList(),
  val workflowCanContinue: Boolean = false,
  val workflowCanRetry: Boolean = false,
  val workflowActive: Boolean = false,
  val accessSettingsAction: String? = null,
  /** Evidence about automatic WhatsApp sending, computed when the panel opens. Null without a contact. */
  val autoSendHealth: com.example.assist.AutoSendHealth.Status? = null,
  /** Instinct's proposals waiting until the request in progress ends; none is shown over a draft or a confirmation. */
  val proposalsWaiting: Int = 0,
  /** What was on screen under the panel (system assistant only). In memory; cleared when the panel closes. */
  val screenContext: com.example.context.ScreenContext? = null,
  /** The system sent no screen: «Usar texto de la pantalla» is off for the default assistant. */
  val screenHint: Boolean = false,
  /** The screen text a pending query would send, shown in its preview before it leaves the phone. */
  val queryOutgoing: String? = null,
  /** The answer about the screen shown in the panel (fase 2), or its loading and retry states. */
  val screenAnswer: ScreenAnswerUi? = null,
  /** First time (or «Preguntar antes de enviar la pantalla»): the screen text waits for consent to go to Groq. */
  val needsScreenConsent: Boolean = false,
  /** The consent asked is the separate one for images (fase 3): the capture would go to Gemini. */
  val screenConsentForImage: Boolean = false,
  /** Cropping the capture to a marked zone, off the main thread. */
  val screenZoneBusy: Boolean = false,
)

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
  /** SMN temperature and rain queries; process-wide in-memory cache and cooldown. */
  private val weather: com.example.phone.weather.WeatherQueries = com.example.phone.weather.SmnWeatherService.shared,
  /** «Resumime esto», «traducilo»: answered in the panel by Groq with the transcription key. */
  private val screenAnswers: com.example.context.ScreenAnswerClient =
    com.example.context.ScreenAnswerClient({ GroqKeyStore(application).readValue() },
      visionKey = { GeminiSettings(application).readKey() },
      base64 = { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }),
) : AndroidViewModel(application) {

  private val repository = AssistantPreferencesRepository(application)
  /** Never read on the main thread through DataStore: the cached value, or a suspension during a cold start. */
  private val preferencesCache = com.example.data.AssistantPreferencesCache.of(application)
  private suspend fun currentPrefs(): AssistantPreferences = preferencesCache.awaitCurrent()

  /**
   * The saved preferences now, for a user action. [uiState] only follows DataStore while the home screen collects
   * it (and starts from defaults), so reading it from the floating panel or right after launch gave stale prefs.
   */
  private fun livePreferences(): AssistantPreferences = preferencesCache.current ?: uiState.value.preferences

  /** The contact the route sends to now (car, headphones…), else the pinned one. */
  private fun liveContact(prefs: AssistantPreferences) =
    ContextRoutingEngine.resolveRoute(getApplication(), prefs).contact ?: prefs.pinnedContact
  private val vocabularyHints = VocabularyHintProvider(application, learnedPhrases)
  private val audioTranscriber = audioTranscriber ?: GroqTranscriber(
    { GroqKeyStore(application).readValue() }, prompt = vocabularyHints::cached,
  )
  private val recorder = VoiceRecorderManager(application)
  private val floatingState = MutableStateFlow(FloatingAssistantState())
  val floatingAssistant: StateFlow<FloatingAssistantState> = floatingState
  private val floatingLevel = MutableStateFlow(0f)
  /** The microphone level while listening, for the waveform only (read in its draw phase). */
  val floatingAmplitude: StateFlow<Float> = floatingLevel
  private var floatingJob: Job? = null
  /** Identity and state of floating requests: a result applies only while its request is current. */
  private val sessions = com.example.session.SessionLifecycle()
  private val floatingGeneration: Long get() = sessions.current
  /** Exactly-once outcome recording and the uncertain-result retry guard. */
  private val executions = com.example.session.ActionExecutionLedger()
  private var cancelClockAutomation: (() -> Unit)? = null
  private var floatingReturnPackage: String? = null
  private var floatingPrefs: AssistantPreferences? = null
  private var floatingContact: com.example.data.PinnedContact? = null
  private var pendingFloatingAudio: RecordedAudio? = null
  private var pendingTranscript: String? = null
  private var transcribingAudio = false
  private var decidingRequest = false
  @Volatile private var floatingPaused = false

  fun resumeFloatingAssistant() { floatingPaused = false }
  private val shortcutEngine = AndroidShortcutEngine.of(application)
  private val phoneParser = shortcutEngine.parser()
  private val shortcutDecisions = GeminiDecisionsClient({ GeminiSettings(application).readKey() })
  private val healthSpeech = com.example.speech.HealthSpeech(application, viewModelScope)
  private val phoneExecutor = PhoneActionExecutor(application, preferredMediaPackage = operationalContext::preferredMediaPackage)
  private val conversation = ConversationSession()
  private val groqInterpreter = com.example.phone.GroqIntentVerifier({ GroqKeyStore(application).readValue() })
  private val geminiCoordinator = GeminiCoordinator(hybridRouter, structuredExtractor,
    verifier = groqInterpreter, fallback = groqFallback ?: groqInterpreter, lookupLearnedPhrase = learnedPhrases::lookup,
    lookupLearnedPattern = learnedPhrases::lookupPattern, operationalContext = operationalContext,
    parseWithShortcuts = phoneParser::parse, resolveShortcutWithDecisions = ::resolveShortcutWithDecisions)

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
  /** A model interpretation executed without confirmation: an example for learned structures once it succeeds. */
  private var patternExample: Pair<InterpretationRequest, PhoneCommand>? = null
  private var learnedCommandConfirmation = false
  private var semanticDraft: DraftPlan? = null
  /** Instinct's proposal shown as the pending confirmation; executes only through [InstinctProposalCenter.claim]. */
  private var activeProposal: ProposalBook.Proposal? = null
  /** The command of a confirmed proposal while it runs: it never feeds the operational context or learning. */
  private var proposalCommand: PhoneCommand? = null
  /** The claimed proposal whose result Instinct hears about ([InstinctProposalCenter.report]). */
  private var runningProposal: ProposalBook.Proposal? = null
  private val waitingProposals = ArrayDeque<ProposalBook.Proposal>()
  private var proposalsAttached = false
  private val proposalListener = object : InstinctProposalCenter.Listener {
    override fun onProposal(proposal: ProposalBook.Proposal) = receiveInstinctProposal(proposal)
    override fun onNotUnderstood() {
      if (proposalBusy()) return // Discreet: a request in progress keeps its own status line.
      floatingState.value = floatingState.value.copy(status = InstinctProposalCenter.NOT_UNDERSTOOD + ". No se ejecutó nada.")
    }
  }
  private data class QueryPreview(val text: String, val generation: Long)
  private var pendingQuery: QueryPreview? = null
  /** The screen promoted to a quoted reference for exactly one request text («resumime esto»). */
  private data class ScreenQuery(val text: String, val reference: SharedTextContext)
  private var screenQuery: ScreenQuery? = null
  /** The invocation whose screen this panel waits for; a delivery from another one is ignored. */
  private var expectedScreenInvocation: String? = null
  /** A screen that arrived during a request applies from the next one on. */
  private var screenMinGeneration = 0L
  /** A request about the screen waiting for consent, a key or a manual retry. In memory only. */
  private data class ScreenAsk(val text: String, val screen: com.example.context.ScreenContext, val spoken: Boolean,
    val withImage: Boolean = false) {
    override fun toString() = "ScreenAsk(chars=${text.length}, spoken=$spoken, image=$withImage)"
  }
  private var pendingScreenAsk: ScreenAsk? = null
  /** The whole screen while a marked zone stands in for it; the zone lasts one request. In memory only. */
  private var screenZoneBase: com.example.context.ScreenContext? = null
  private var screenZoneJob: Job? = null
  /** Up to three previous turns about the same screen, for follow-ups. Cleared with the screen or the panel. */
  private val screenConversation = com.example.context.ScreenConversation()
  private val screenSettings = com.example.context.ScreenContextSettings(application)
  /**
   * «Manos» (Insto mira, fase 4): touching, typing and scrolling in other apps, only at the person's request from this
   * panel, with numbered marks, a highlight and a confirmation. Never reachable from Instinct.
   */
  private val screenHandsController = ScreenHandsController(screenSettings, viewModelScope,
    com.example.assist.ScreenPlanner({ GeminiSettings(application).readKey() },
      base64 = { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }),
    com.example.assist.ScreenActionMetricsStore(application)::record)
  val screenHands: kotlinx.coroutines.flow.StateFlow<HandsUi> = screenHandsController.ui

  /** «Señalar» in the panel. */
  fun startScreenHands() = screenHandsController.show()
  /** «Parar» in the compact bar. */
  fun stopScreenHands() = screenHandsController.stop()
  fun confirmScreenHands(accept: Boolean) = screenHandsController.confirm(accept)

  /**
   * «Mandar a Instinct» by the log (Insto mira, fase 5): one attempt, no outbox, nothing on disk. The payload, the
   * image and the network run on IO; the result comes back by the channels that already exist.
   */
  // [audioDispatcher] is the injected IO dispatcher (Dispatchers.IO in the app, a test dispatcher in tests).
  private val screenForward = com.example.context.ScreenForwardSession(viewModelScope, audioDispatcher,
    config = { com.example.phone.InstinctLogSettings(application).let { log -> log.url()?.let { url -> log.token()?.let { url to it } } } },
    forwarder = com.example.context.ScreenForwarder(),
    reduce = { image, step -> com.example.assist.ScreenBitmaps.encode(image, step.maxSide, step.quality) },
    base64 = { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) },
    skipPreview = screenSettings::forwardSkipPreview,
    wakeEnabled = screenSettings::forwardWake,
    onSent = { draft, wake -> onScreenForwarded(draft, wake) })
  val screenForwardUi: kotlinx.coroutines.flow.StateFlow<com.example.context.ForwardUi> = screenForward.ui
  /** Closes the panel once the screen is in the log and, if asked, Instinct was woken up. */
  private var screenForwardDispatched: (() -> Unit)? = null
  /** Only the latest reading may mark the card as no longer speaking. */
  private var screenSpeech = 0L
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
    workflow.retry(); advanceWorkflow()
  }

  fun cancelFloatingWorkflow() {
    learningPreview = null
    patternExample = null
    // Cancelling ends the operational session: the next order cannot lean on what came before.
    operationalContext.clear()
    val hadWorkflow = activeWorkflow() != null
    dropActiveProposal(); endRunningProposal("la persona canceló el pedido; no se ejecutó."); proposalCommand = null
    sessions.cancel(); floatingJob?.cancel()
    cancelClockAutomation?.invoke(); cancelClockAutomation = null
    workflow.cancel(); conversation.clear(); clarification=null; clarificationRequest=null; semanticDraft = null; pendingQuery = null; approvedQueryText = null
    confirmation = null; cameraCommand = null; contactsCommand = null; notificationsCommand = null; calendarQuery = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsConfirmation = false,
      appOptions = emptyList(), contactOptions = emptyList(), needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false,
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
    runningProposal?.takeIf { InstinctProposalCenter.isRoutine(it.command) }?.let { proposal ->
      runningProposal = null
      val steps = workflow.snapshot?.steps.orEmpty()
      val done = steps.count { it.status == StepStatus.COMPLETED || it.status == StepStatus.HANDED_OFF }
      val name = (proposal.command as PhoneCommand.Platform).argument.orEmpty()
      InstinctProposalCenter.report(getApplication(), proposal.id, com.example.phone.AckEntry(
        if (done == steps.size) com.example.phone.AckKind.OK else com.example.phone.AckKind.ERROR, proposal.order,
        "Instinct ejecutó la rutina $name: $done de ${steps.size} pasos."))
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
  private var calendarQuery: Pair<PhoneCommand.Platform, Long>? = null

  fun onFloatingCalendarPermission(granted: Boolean) {
    val (command, generation) = calendarQuery ?: return
    calendarQuery = null
    if (generation != floatingGeneration) return
    floatingState.value = floatingState.value.copy(needsCalendarRead = false)
    if (granted) queryFloatingCalendar(command)
    else retainDecisionRequest("Sin el permiso de lectura no pude consultar tu calendario.")
  }

  private fun queryFloatingCalendar(command: PhoneCommand.Platform) {
    val app = getApplication<Application>()
    val generation = floatingGeneration
    if (app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      calendarQuery = command to generation
      retainLocalAudio = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsCalendarRead = true,
        status = "Permití el acceso para consultar tu agenda.", error = null)
      return
    }
    if (app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) {
      retainDecisionRequest("Desbloqueá el teléfono para consultar tu calendario.")
      return
    }
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Consultando tu calendario…", error = null)
    viewModelScope.launch {
      val agenda = try {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
          val selection = com.example.phone.CalendarSelection.decode(command)
          com.example.phone.DeviceCalendar(app.contentResolver).agenda(selection)
        }
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (_: Exception) {
        null
      }
      if (generation != floatingGeneration) return@launch
      if (agenda == null) {
        retainDecisionRequest("No pude consultar el calendario. Revisá el permiso y volvé a intentarlo.")
      } else {
        retainLocalAudio = false
        pendingFloatingAudio?.file?.delete()
        pendingFloatingAudio = null
        pendingTranscript = null
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = agenda, error = null)
      }
    }
  }

  /**
   * Same pattern as [queryFloatingCalendar]: the generation guards a stale answer, cancellation propagates and
   * failures keep the request for retrying. Network and parsing run on Dispatchers.IO inside [weather].
   * The answer is text on the floating surface only: no browser, WhatsApp, Instinct or speech.
   */
  private fun queryFloatingWeather(command: PhoneCommand.Platform) {
    val generation = floatingGeneration
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Consultando el SMN…", error = null)
    viewModelScope.launch {
      val reply = try {
        weather.answer(command)
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (_: Exception) {
        null
      }
      if (generation != floatingGeneration) return@launch
      if (reply == null || !reply.answered) {
        retainDecisionRequest(reply?.text ?: "No pude consultar el SMN. Volvé a intentarlo.")
      } else {
        retainLocalAudio = false
        pendingFloatingAudio?.file?.delete()
        pendingFloatingAudio = null
        pendingTranscript = null
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = reply.text, error = null)
      }
    }
  }

  private var appChoiceCommand: PhoneCommand? = null
  private var contactChoiceCommand: PhoneCommand? = null
  private var notificationsCommand: PhoneCommand? = null
  private var retainLocalAudio = false
  private var routedRequestText = ""
  private var retryLocalCommand: Pair<PhoneCommand, Boolean>? = null
  private var retryLocalText: String? = null

  fun consumePhoneActionCompletion(): String? {
    val message = floatingState.value.phoneActionCompletion ?: return null
    floatingState.value = floatingState.value.copy(phoneActionCompletion = null)
    return message
  }

  fun confirmFloatingAction(accept: Boolean, onDispatched: () -> Unit = {}) {
    pendingQuery?.let { query ->
      pendingQuery = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, queryPreview = false, queryOutgoing = null)
      if (!accept || query.generation != floatingGeneration) {
        screenQuery = null
        floatingState.value = floatingState.value.copy(status = "Consulta cancelada.")
        return
      }
      approvedQueryText = query.text
      if (pendingFloatingAudio != null) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY)
        sendFloatingAudio(onDispatched)
      } else {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = query.text)
        sendFloatingText(onDispatched)
      }
      return
    }
    activeProposal?.let { proposal ->
      activeProposal = null
      if (confirmation == proposal.command) {
        confirmation = null
        floatingState.value = floatingState.value.copy(needsConfirmation = false)
        if (accept) executeInstinctProposal(proposal.id)
        else {
          InstinctProposalCenter.discard(getApplication(), proposal.id)
          floatingState.value = floatingState.value.copy(status = "Propuesta de Instinct descartada. No se ejecutó nada.", error = null)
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
      } else cancelFloatingWorkflow()
      return
    }
    val command = confirmation ?: return
    learnedCommandConfirmation = false
    confirmation = null
    floatingState.value = floatingState.value.copy(needsConfirmation = false)
    if (accept) runPhoneCommand(command, confirmed = true, learning = learning)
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
    val number = PhoneNumbers.canonical(option.number) ?: return
    // The chosen number replaces the name; a WhatsApp message still goes through its confirmation.
    runPhoneCommand(if (pending is PhoneCommand.Platform && pending.action == PlatformAction.MESSAGE_SEND)
      pending.copy(argument = number) else PhoneCommand.Dial(option.number))
  }

  private fun runPhoneCommand(command: PhoneCommand, confirmed: Boolean = false, learning: InterpretationRequest? = null) {
    if(command is PhoneCommand.Platform && command.action==PlatformAction.ROUTINE_RUN) {
      try {
        val routines=ConfiguredRoutineStore(java.io.File(getApplication<Application>().noBackupFilesDir,"configured-routines.json")).read()
        val routine=routines.singleOrNull {PhoneCommandParser.normalize(it.name)==PhoneCommandParser.normalize(command.argument!!)}
        if(routine==null) retainDecisionRequest("No encontré esa rutina configurada. Podés consultar tus rutinas o importar plantillas revisadas.")
        else previewWorkflow(routine.commands)
      } catch(_:Exception) {retainDecisionRequest("No se pudo leer la configuración de rutinas. No se ejecutó ningún paso.")}
      return
    }
    val session = floatingGeneration
    // A cancelled or finished request never executes, whatever answer or callback arrives for it.
    if (!sessions.canExecute(session) || !sessions.transition(session, com.example.session.SessionState.EXECUTING)) return
    clarificationRequest = null
    clarification = null
    confirmation = null
    cameraCommand = null
    contactsCommand = null
    notificationsCommand = null
    if (activeWorkflow() != null) try {workflow.beginReplacement(command)} catch (_: Exception) {
      retainDecisionRequest("No se pudo guardar el paso. No se ejecutó la acción."); return
    }
    val ticket = executions.open(session, command)
    val omniremote = InstinctCapabilities.isOmniremote(command)
    if (omniremote || command is PhoneCommand.Platform && command.action == PlatformAction.EXECUTE_APP_SHORTCUT) {
      if (omniremote) retainLocalAudio = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
      viewModelScope.launch {
        val job = coroutineContext[Job]
        val result = withContext(Dispatchers.IO) {
          phoneExecutor.execute(command, confirmed, executionId = if (omniremote) UUID.randomUUID().toString() else null,
            foreground = omniremote, healthSession = session, canLaunch = {
            job?.isActive != false && session == floatingGeneration && !floatingPaused
          })
        }
        if (executions.complete(ticket, result) && session == floatingGeneration)
          applyPhoneActionResult(command, confirmed, result, learning)
      }
      return
    }
    val result = phoneExecutor.execute(command, confirmed, healthSession = session)
    // An automation result arrives later; anything else is final now.
    if (result.stopwatchAutomation == null) executions.complete(ticket, result)
    if (learning != null && result.confirmation == command) learningPreview = learning
    applyPhoneActionResult(command, confirmed, result, learning)
    result.stopwatchAutomation?.let { operation ->
      val generation = floatingGeneration
      floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
      cancelClockAutomation = com.example.assist.PingAutoSendAccessibilityService.requestStopwatch(operation) { completed ->
        // A callback delivered twice records and applies its outcome once.
        if (executions.complete(ticket, completed) && generation == floatingGeneration) {
          cancelClockAutomation = null
          applyPhoneActionResult(command, confirmed, completed, learning)
        }
      }
    }
  }

  private fun applyPhoneActionResult(
    command: PhoneCommand,
    confirmed: Boolean,
    result: com.example.phone.PhoneActionResult,
    learning: InterpretationRequest? = null,
  ) {
    val inWorkflow = activeWorkflow() != null
    if (inWorkflow) try {workflow.accept(result)} catch (_: Exception) {
      workflow.markUncertainInMemory()
      retainDecisionRequest("No se pudo guardar el resultado. Revisá la app antes de continuar; no se repetirá el paso.")
      syncWorkflow(); return
    }
    if (learning != null && result.stopwatchAutomation == null) learnedPhrases.saveConfirmed(learning, command, result)
    patternExample?.let { (request, proposed) ->
      // A pending confirmation keeps the example until the same command is executed.
      if (proposed == command && result.confirmation == null) {
        patternExample = null
        if (!inWorkflow) learnedPhrases.savePatternExample(request, command, result)
      }
    }
    // A proposal from Instinct is not the user's turn: it never becomes a reference for the next order.
    // The steps of a routine Instinct asked for are not the user's turns either.
    val instinctRoutine = runningProposal?.let { InstinctProposalCenter.isRoutine(it.command) } == true
    if (command != proposalCommand && !instinctRoutine) operationalContext.record(command, result)
    else if (!instinctRoutine) runningProposal?.let { proposal ->
      InstinctProposalCenter.report(getApplication(), proposal, result)
      if (com.example.phone.InstinctAck.kindOf(result).final) runningProposal = null
    }
    confirmation = result.confirmation
    if (result.needsCamera) cameraCommand = command
    if (result.needsContacts) contactsCommand = command
    if (result.needsNotifications) notificationsCommand = command
    appChoiceCommand = command.takeIf {result.appOptions.isNotEmpty()}
    contactChoiceCommand = (result.pendingCommand ?: command).takeIf {result.contactOptions.isNotEmpty()}
    retainLocalAudio = result.retainRequest
    retryLocalCommand = if (result.retainRequest) command to confirmed else null
    retryLocalText = if (result.retainRequest) routedRequestText else null
    val nextMode = if (result.retainRequest && pendingFloatingAudio != null) FloatingMode.AUDIO_READY
      else if (result.retainRequest && floatingState.value.text.isNotBlank()) FloatingMode.TYPING else FloatingMode.IDLE
    floatingState.value = floatingState.value.copy(mode = nextMode,
      text = if (result.retainRequest) floatingState.value.text else "",
      error = if (result.outcome == PhoneActionOutcome.REJECTED) result.message else null,
      status = if (result.outcome == PhoneActionOutcome.REJECTED) null else result.message, needsWhatsAppAccessibility = false, needsConfirmation = result.confirmation != null,
      needsClockAccessibility = result.needsClockAccessibility,
      accessSettingsAction = result.accessSettingsAction,
      appOptions = result.appOptions, needsCamera = result.needsCamera, needsGroqKey = false,
      needsContacts = result.needsContacts, needsNotifications = result.needsNotifications, contactOptions = result.contactOptions,
      phoneActionCompletion = result.message.takeIf {
        !inWorkflow && (result.outcome == PhoneActionOutcome.COMPLETED || result.outcome == PhoneActionOutcome.HANDOFF)
      })
    sessions.transition(floatingGeneration, when {
      result.stopwatchAutomation != null -> com.example.session.SessionState.EXECUTING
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
      pendingFloatingAudio?.file?.delete()
      pendingFloatingAudio = null
      pendingTranscript = null
    }
  }

  /** Returns false only when this is a general query for Instinct. */
  private suspend fun routeFloatingRequest(text: String, onDispatched: () -> Unit): Boolean {
    retainLocalAudio = false
    // «Tocá el 3», «escribí "hola" en el 2», «mostrame qué puedo tocar»: the person's words in this panel only.
    if (screenHandsController.handle(text, floatingState.value.screenContext)) {
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null, status = null)
      return true
    }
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
          status = reply, error = null)
        healthSpeech.speak(reply)
      }
      return true
    }
    if (approvedQueryText == text) { approvedQueryText = null; return false }
    pendingQuery?.let {
      if (normalized in listOf("si", "dale", "confirmar", "confirmo", "ok", "no", "cancelar")) {
        confirmFloatingAction(normalized !in listOf("no", "cancelar"), onDispatched); return true
      }
      pendingQuery = null
      floatingState.value = floatingState.value.copy(queryPreview = false, needsConfirmation = false)
    }
    if (workflowLoadError != null) {
      if (normalized in listOf("cancelar", "descartar")) { workflow.clear(); workflowLoadError = null }
      else { retainDecisionRequest(workflowLoadError + " Decí cancelar para descartar el registro dañado."); return true }
    }
    if (normalized in listOf("cancelar", "cancela", "dejalo", "olvidalo") || normalized == "no" &&
      (activeWorkflow() != null || semanticDraft != null || clarification != null || confirmation != null ||
        floatingState.value.contactOptions.isNotEmpty() || floatingState.value.appOptions.isNotEmpty())) {
      cancelFloatingWorkflow(); return true
    }
    val pendingAction = activeWorkflow()?.confirmed == false || semanticDraft != null || clarification != null ||
      confirmation != null || floatingState.value.contactOptions.isNotEmpty() || floatingState.value.appOptions.isNotEmpty()
    // «No lo hagas», «No envíes ese mensaje»: cancels what is pending and never runs or sends it.
    if (RequestSafetyPolicy.cancelsPending(text)) {
      if (pendingAction) cancelFloatingWorkflow()
      else retainDecisionRequest("No hay ninguna acción pendiente. No se ejecutó ni se envió nada.")
      return true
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
      if (pendingAction) cancelFloatingWorkflow()
      return routeFloatingRequest(order, onDispatched)
    }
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
    val native = phoneParser.parse(text)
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
    if (searchQuery == null) RequestSafetyPolicy.rejection(text)?.let { retainDecisionRequest(it); return true }
    // «Resumime esto», «llamá a ese»: only with a screen and words that point at it. Valid for this request only.
    screenQuery = null
    if (searchQuery == null) resolveScreenDeixis(text, local is PhoneRoute.Local, onDispatched)?.let { return it }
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
    dropActiveProposal(); endRunningProposal("la persona hizo otro pedido; no se ejecutó."); proposalCommand = null
    // A new request has one classification gateway. Continuations above retain their selected intent.
    semanticDraft = null; conversation.clear(); clarification = null; clarificationRequest = null
    confirmation=null; cameraCommand=null; contactsCommand=null; notificationsCommand=null; appChoiceCommand=null; contactChoiceCommand=null; calendarQuery=null
    workflow.invalidatePreview(); syncWorkflow()
    floatingState.value = floatingState.value.copy(needsConfirmation=false,appOptions=emptyList(),contactOptions=emptyList(),needsCamera=false,needsContacts=false,needsNotifications=false,needsCalendarRead=false)
    operationalContext.beginTurn(local)
    if (searchQuery != null) {
      openChatGptSearch(searchQuery, onDispatched)
      return true
    }
    routedRequestText = text
    return interpretWithGemini(text,local,null)
  }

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
          pendingFloatingAudio?.file?.delete()
          pendingFloatingAudio = null
          pendingTranscript = null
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
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = null)
    onDispatched()
  }

  private fun openChatGptSearch(query: String, onDispatched: () -> Unit) {
    val url = Uri.parse("https://chatgpt.com/").buildUpon()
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
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = null)
    onDispatched()
  }

  private fun applyResolvedRoute(route: PhoneRoute, text: String): Boolean = when (route) {
    is PhoneRoute.Local -> applyInterpretation(InterpretationResult.Direct(route.command),text)
    is PhoneRoute.Clarify -> applyInterpretation(InterpretationResult.Clarification(route.prompt,route.context),text)
    is PhoneRoute.Unsupported -> { retainDecisionRequest(route.message); true }
    PhoneRoute.Cancel -> { cancelFloatingWorkflow(); true }
    PhoneRoute.Instinct -> false
  }

  private suspend fun interpretWithGemini(text: String, local: PhoneRoute, draft: DraftPlan?): Boolean {
    val generation = floatingGeneration
    sessions.transition(generation, com.example.session.SessionState.INTERPRETING)
    decidingRequest = true
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, deciding = true, error = null)
    return try {
      val request = InterpretationRequest(text, draft, sourceContext = floatingState.value.sourceContext)
      val result = geminiCoordinator.interpret(request, local) { stage ->
        if (generation == floatingGeneration && !floatingPaused) floatingState.value = floatingState.value.copy(status = stage)
      }
      if (generation != floatingGeneration || !kotlinx.coroutines.currentCoroutineContext().isActive || floatingPaused) true
      else {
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
        val handled = applyInterpretation(result, text)
        learnedCommandConfirmation = result is InterpretationResult.Direct && result.learned && confirmation != null
        learningPreview = request.takeIf { canLearn && (confirmation != null ||
          result is InterpretationResult.Plan && activeWorkflow()?.confirmed == false && !previewInvalidatedByEdit) }
        handled
      }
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

  private fun applyInterpretation(result: InterpretationResult, text: String): Boolean {
    when (result) {
      is InterpretationResult.Query -> {
        if (!result.needsConfirmation) return false
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
        pendingQuery = QueryPreview(text, floatingGeneration)
        retainLocalAudio = true
        floatingState.value = floatingState.value.copy(
          mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
          status = "Groq propone enviar esta consulta a Instinct. Confirmá para enviar.",
          needsConfirmation = true, queryPreview = true, error = null)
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
        CapabilityHealthRuntime.current()?.let { health ->
          health.report("ai.router", HealthCode.INTERPRETATION, stage = HealthStage.VALIDATION,
            executionRef = health.localRef(floatingGeneration))
        }
        sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
        retainDecisionRequest(result.message)
      }
      is InterpretationResult.Failure -> {
        CapabilityHealthRuntime.current()?.let { health ->
          health.report("ai.router", HealthCode.INTERPRETATION, stage = HealthStage.INTERPRETATION,
            executionRef = health.localRef(floatingGeneration))
        }
        sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
        retainDecisionRequest(result.message)
      }
    }
    return true
  }

  private fun confirmRepeat(command: PhoneCommand) {
    retryLocalCommand = null; retryLocalText = null
    confirmation = command
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsConfirmation = true, error = null,
      status = "El intento anterior pudo haberse realizado: ${PhoneCommandCodec.summary(command)}. " +
        "Revisalo antes de repetir. Confirmá solo si querés hacerlo de nuevo.")
  }

  /** The floating assistant is visible: Instinct's proposals go to this session instead of a notification. */
  fun attachInstinctProposals() {
    if (proposalsAttached) return
    proposalsAttached = true
    InstinctProposalCenter.attach(proposalListener)
    // The panel opened: a good moment to read the signed mailbox (off the main thread, at most every 20 seconds).
    runCatching { com.example.phone.InstinctMailbox.pollSoon(getApplication()) }
  }

  /** The panel is no longer visible: proposals it could not show go back to notifications while they are valid. */
  fun detachInstinctProposals() {
    if (!proposalsAttached) return
    proposalsAttached = false
    InstinctProposalCenter.detach(proposalListener)
    handBackProposals()
  }

  private fun handBackProposals() {
    val shown = activeProposal?.takeIf { confirmation == it.command }
    if (shown != null) {
      activeProposal = null; confirmation = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, status = null)
    }
    (listOfNotNull(shown) + waitingProposals).forEach { InstinctProposalCenter.handBack(getApplication(), it) }
    waitingProposals.clear()
    floatingState.value = floatingState.value.copy(proposalsWaiting = 0)
  }

  /**
   * A routine Instinct may run, through the assistant's own routine flow: re-resolved now (enabled and unchanged),
   * prepared as a workflow and started at once, since the proposal was already confirmed or allowed to run alone.
   */
  private fun runInstinctRoutine(proposal: ProposalBook.Proposal) {
    val name = (proposal.command as PhoneCommand.Platform).argument.orEmpty()
    val routine = com.example.phone.InstinctRoutineGrants(getApplication()).access().resolve(name)
    if (routine == null) {
      runningProposal = null
      InstinctProposalCenter.report(getApplication(), proposal.id, com.example.phone.AckEntry(com.example.phone.AckKind.ERROR,
        proposal.order, "la rutina ya no está habilitada o cambió; no se ejecutó nada."))
      sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null,
        error = "Instinct pidió la rutina $name, pero ya no está habilitada o cambió. No se ejecutó nada.")
      return
    }
    previewWorkflow(routine.commands)
    if (activeWorkflow()?.confirmed == false) {
      try { workflow.confirm() } catch (_: Exception) { retainDecisionRequest("No se pudo guardar el plan. No se ejecutó ninguna acción."); return }
      advanceWorkflow()
    }
  }

  /** A claimed proposal that ends without running: Instinct hears it once, if it was still waiting. */
  private fun endRunningProposal(reason: String) {
    val proposal = runningProposal ?: return
    runningProposal = null
    val entry = if (InstinctProposalCenter.isRoutine(proposal.command))
      com.example.phone.AckEntry(com.example.phone.AckKind.ERROR, proposal.order, "la rutina se detuvo antes de terminar; los pasos hechos no se repiten.")
      else com.example.phone.AckEntry(com.example.phone.AckKind.DISCARDED, proposal.order, reason)
    InstinctProposalCenter.report(getApplication(), proposal.id, entry)
  }

  /** A shown proposal that the user replaced with another order is discarded: it never runs later. */
  private fun dropActiveProposal() {
    val proposal = activeProposal ?: return
    activeProposal = null
    InstinctProposalCenter.discard(getApplication(), proposal.id)
  }

  /**
   * Busy means a request, draft, choice or confirmation is in progress; a proposal never replaces it. Typed text that
   * was not sent is a draft too.
   */
  private fun proposalBusy(): Boolean {
    val state = floatingState.value
    return activeProposal != null || activeWorkflow() != null || semanticDraft != null || clarification != null ||
      confirmation != null || pendingQuery != null || pendingFloatingAudio != null || decidingRequest || transcribingAudio ||
      cameraCommand != null || contactsCommand != null || notificationsCommand != null || calendarQuery != null ||
      state.text.isNotBlank() || state.attachment != null || state.contactOptions.isNotEmpty() || state.appOptions.isNotEmpty() ||
      state.mode != FloatingMode.IDLE && state.mode != FloatingMode.TYPING
  }

  internal fun receiveInstinctProposal(proposal: ProposalBook.Proposal) {
    if (proposalBusy()) {
      if (waitingProposals.none { it.id == proposal.id }) waitingProposals.addLast(proposal)
      InstinctProposalCenter.report(getApplication(), proposal.id, com.example.phone.AckEntry(com.example.phone.AckKind.WAITING,
        proposal.order, "el asistente estaba ocupado con otro pedido; se ejecuta cuando se libere."))
      floatingState.value = floatingState.value.copy(proposalsWaiting = waitingProposals.size)
      return
    }
    presentProposal(proposal)
  }

  /** Shows the next waiting proposal once nothing is in progress. Expired or discarded ones are skipped. */
  private fun presentWaitingProposal() {
    while (waitingProposals.isNotEmpty() && !proposalBusy()) {
      val next = waitingProposals.removeFirst()
      floatingState.value = floatingState.value.copy(proposalsWaiting = waitingProposals.size)
      if (InstinctProposalCenter.book.isPending(next.id)) { presentProposal(next); return }
    }
  }

  private fun presentProposal(proposal: ProposalBook.Proposal) {
    if (!InstinctProposalCenter.book.isPending(proposal.id)) return
    learningPreview = null; patternExample = null
    InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.OFFERED)
    // Instinct acts on its own: with the panel free, the proposal runs now, like a local order.
    val gate = InstinctProposalCenter.gate(getApplication(), proposal.command, foreground = true, proposal.source)
    if (gate is com.example.phone.InstinctAutonomyGate.Gate.Run) {
      sessions.begin(com.example.session.SessionState.IDLE)
      floatingState.value = floatingState.value.copy(status = "Instinct pidió: ${proposal.summary}.", error = null)
      executeInstinctProposal(proposal.id, auto = true)
      return
    }
    if (gate is com.example.phone.InstinctAutonomyGate.Gate.Refuse) {
      InstinctProposalCenter.refuse(getApplication(), proposal, gate.reason)
      floatingState.value = floatingState.value.copy(status = null,
        error = "Instinct pidió: ${proposal.summary}. No se ejecutó: elegiste que Instinct nunca haga esto.")
      presentWaitingProposal()
      return
    }
    val blocker = InstinctProposalCenter.sentence((gate as com.example.phone.InstinctAutonomyGate.Gate.Wait).reason)
    sessions.begin(com.example.session.SessionState.AWAITING_CONFIRMATION)
    activeProposal = proposal
    confirmation = proposal.command
    InstinctProposalCenter.report(getApplication(), proposal.id,
      com.example.phone.AckEntry(com.example.phone.AckKind.WAITING, proposal.order, gate.reason))
    floatingState.value = floatingState.value.copy(needsConfirmation = true, queryPreview = false, error = null,
      proposalsWaiting = waitingProposals.size,
      status = "Instinct propone: ${proposal.summary}. $blocker Confirmá o decí dale para hacerlo; si no, cancelala.")
  }

  /** «Confirmar» in an Instinct proposal notification. Never replaces a request in progress. */
  fun confirmInstinctProposalFromNotification(id: Long, token: String?) {
    if (proposalBusy()) {
      val proposal = InstinctProposalCenter.book.pending().firstOrNull { it.id == id && it.token == token }
      if (proposal == null) { retainDecisionRequest(unavailableProposal(InstinctProposalCenter.claim(getApplication(), id, token, fromNotification = true))); return }
      receiveInstinctProposal(proposal)
      floatingState.value = floatingState.value.copy(status = "Terminá o cancelá el pedido en curso: la propuesta de Instinct queda en espera.")
      return
    }
    executeInstinctProposal(id, token, fromNotification = true)
  }

  private fun executeInstinctProposal(id: Long, token: String? = null, fromNotification: Boolean = false, auto: Boolean = false) {
    when (val claim = InstinctProposalCenter.claim(getApplication(), id, token, fromNotification, auto)) {
      is ProposalBook.Claim.Granted -> {
        val command = claim.proposal.command
        if (!sessions.canExecute(floatingGeneration)) sessions.begin(com.example.session.SessionState.IDLE)
        proposalCommand = command
        runningProposal = claim.proposal
        routedRequestText = ""
        retryLocalCommand = null; retryLocalText = null
        // An event keeps its current confirmation: the plan preview before writing to the calendar.
        if (command is PhoneCommand.CalendarEvent) {
          sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
          previewWorkflow(listOf(command))
          InstinctProposalCenter.report(getApplication(), claim.proposal.id, com.example.phone.AckEntry(
            com.example.phone.AckKind.WAITING, claim.proposal.order, "el evento espera que la persona lo revise antes de guardarlo."))
        } else if (InstinctProposalCenter.isRoutine(command)) runInstinctRoutine(claim.proposal)
        else runPhoneCommand(command)
      }
      else -> {
        sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, error = unavailableProposal(claim), status = null)
      }
    }
  }

  private fun unavailableProposal(claim: ProposalBook.Claim): String = when (claim) {
    ProposalBook.Claim.Expired -> "La propuesta de Instinct venció. No se ejecutó nada."
    ProposalBook.Claim.Used -> "Esa propuesta ya se ejecutó o se descartó. No se repite."
    ProposalBook.Claim.Changed -> "Cambió la configuración desde que llegó la propuesta. No se ejecutó nada."
    else -> "Esa propuesta ya no está disponible. No se ejecutó nada."
  }

  private fun retainDecisionRequest(message: String) {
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
    runCatching {TemporaryModeManager(getApplication()).reconcile()}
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
    val gemini = com.example.phone.GeminiSettings(getApplication())
    // One Keystore decryption, not two: this runs on the main thread every time the panel opens.
    val configured = gemini.readKey() != null
    floatingState.value = floatingState.value.copy(geminiConfigured = configured, geminiEnabled = configured && gemini.enabledFlag())
  }

  private var floatingPrefsLoad: Job? = null

  private fun applyFloatingPrefs(prefs: AssistantPreferences) {
    vocabularyHints.refresh(viewModelScope, prefs)
    floatingPrefs = prefs
    floatingContact = prefs.pinnedContact
    // Loading routing preferences during a send must not erase the active text/recording state.
    floatingState.value = floatingState.value.copy(contactName = floatingContact?.displayName ?: "Instinct",
      autoSendHealth = floatingContact?.let {
        runCatching { com.example.assist.AutoSendHealthReader.read(getApplication(), prefs.preferredFlavor) }.getOrNull()
      })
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

  private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)
  private fun plural(id: Int, count: Int): String = getApplication<Application>().resources.getQuantityString(id, count, count)

  /** The system assistant opened this panel and may send the screen for [invocationId]. Clears an older screen. */
  fun expectScreenContext(invocationId: String) {
    expectedScreenInvocation = invocationId
    screenQuery = null
    clearScreenZone()
    floatingState.value = floatingState.value.copy(screenContext = null, screenHint = false)
  }

  /**
   * Shows the screen that was under the panel. Unlike [setFloatingContext] it changes nothing else: the microphone,
   * the draft, a plan or a request being interpreted continue as they were. A screen that arrives while a request is
   * interpreted applies only to the next one. Deliveries from another invocation or older than 15 s are ignored.
   */
  fun attachScreenContext(delivery: com.example.context.ScreenContextBridge.Delivery, now: Long = android.os.SystemClock.elapsedRealtime()) {
    if (!com.example.context.ScreenContextBridge.accepts(delivery, expectedScreenInvocation, now)) return
    expectedScreenInvocation = null
    com.example.context.ScreenContextBridge.clear(delivery.invocationId)
    when (val capture = delivery.capture) {
      is com.example.context.ScreenContextBridge.Capture.Read -> {
        val state = floatingState.value
        val busy = decidingRequest || transcribingAudio || state.mode == FloatingMode.SENDING
        screenMinGeneration = if (busy) floatingGeneration + 1 else 0L
        if (state.screenContext != capture.context) forgetScreenAnswers()
        clearScreenZone()
        floatingState.value = floatingState.value.copy(screenContext = capture.context, screenHint = false)
      }
      com.example.context.ScreenContextBridge.Capture.Unavailable ->
        floatingState.value = floatingState.value.copy(screenContext = null, screenHint = true)
      com.example.context.ScreenContextBridge.Capture.Skipped -> Unit
    }
  }

  /** «Quitar»: the screen is forgotten; a query preview that would send it is cancelled. */
  fun removeScreenContext() {
    if (screenForward.ui.value.phase != com.example.context.ForwardUi.Phase.SENDING) cancelScreenForward()
    if (screenQuery != null && pendingQuery?.text == screenQuery?.text) {
      pendingQuery = null; approvedQueryText = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, queryPreview = false)
    }
    screenQuery = null
    forgetScreenAnswers()
    clearScreenZone()
    floatingState.value = floatingState.value.copy(screenContext = null, screenHint = false, queryOutgoing = null)
  }

  /**
   * «Quitar imagen»: the capture is forgotten, the text stays. A screen that had only the image goes whole. The
   * answers about it go too, since they may have used the image.
   */
  fun removeScreenImage() {
    val screen = floatingState.value.screenContext ?: return
    if (screen.image == null || floatingState.value.mode == FloatingMode.SENDING) return
    val base = screenZoneBase ?: screen
    if (base.text.isBlank()) { removeScreenContext(); return }
    forgetScreenAnswers()
    clearScreenZone()
    floatingState.value = floatingState.value.copy(screenContext = base.copy(image = null))
  }

  /**
   * «Marcar zona» → Confirmar: the capture is cropped off the main thread and, when the tree and the capture share
   * coordinates, the text and the chips keep only the lines inside it. Valid for the next request; discardable.
   */
  fun applyScreenZone(zone: com.example.context.ScreenZone) {
    val base = screenZoneBase ?: floatingState.value.screenContext ?: return
    val image = base.image ?: return
    if (floatingState.value.mode == FloatingMode.SENDING) return
    val normalized = com.example.context.ScreenImageMath.normalize(zone, image.width, image.height) ?: run {
      floatingState.value = floatingState.value.copy(error = str(com.example.R.string.zone_too_small)); return
    }
    screenZoneJob?.cancel()
    floatingState.value = floatingState.value.copy(screenZoneBusy = true, error = null)
    screenZoneJob = viewModelScope.launch {
      val cropped = withContext(Dispatchers.Default) {
        runCatching { com.example.assist.ScreenBitmaps.crop(image, normalized) }.getOrNull()
          ?.let { com.example.context.ScreenZones.apply(base, normalized, it) }
      }
      screenZoneJob = null
      // The screen changed or was removed meanwhile: the zone belongs to nothing.
      if ((screenZoneBase ?: floatingState.value.screenContext) !== base) {
        floatingState.value = floatingState.value.copy(screenZoneBusy = false); return@launch
      }
      if (cropped == null) {
        floatingState.value = floatingState.value.copy(screenZoneBusy = false, error = str(com.example.R.string.zone_failed))
        return@launch
      }
      forgetScreenAnswers()
      screenZoneBase = base
      floatingState.value = floatingState.value.copy(screenContext = cropped, screenZoneBusy = false)
    }
  }

  /** «Descartar zona»: back to the whole screen. */
  fun discardScreenZone() {
    val base = screenZoneBase ?: return
    if (floatingState.value.mode == FloatingMode.SENDING) return
    forgetScreenAnswers()
    clearScreenZone()
    floatingState.value = floatingState.value.copy(screenContext = base)
  }

  /** The zone served its one request: the whole screen comes back, without forgetting the answer just shown. */
  private fun endScreenZone() {
    val base = screenZoneBase ?: return
    screenZoneBase = null
    if (floatingState.value.screenContext?.zoned == true) floatingState.value = floatingState.value.copy(screenContext = base)
  }

  private fun clearScreenZone() {
    screenZoneJob?.cancel()
    screenZoneJob = null
    screenZoneBase = null
    if (floatingState.value.screenZoneBusy) floatingState.value = floatingState.value.copy(screenZoneBusy = false)
  }

  fun dismissScreenHint() { floatingState.value = floatingState.value.copy(screenHint = false) }

  /** A chip: the same local path as the spoken request, with its confirmations. */
  fun useScreenEntity(entity: com.example.context.ScreenEntity, onDispatched: () -> Unit) {
    val state = floatingState.value
    if (state.screenContext?.entities?.contains(entity) != true || state.mode == FloatingMode.SENDING) return
    if (entity.kind in COPY_KINDS) { copyScreenValue(entity); return }
    if (activeWorkflow()?.confirmed == true || activeProposal != null) {
      floatingState.value = state.copy(error = str(com.example.R.string.screen_busy)); return
    }
    enterFloatingTextMode() // A tap is a new request: it stops the microphone like focusing the text field.
    learningPreview = null; patternExample = null
    semanticDraft = null; conversation.clear(); clarification = null; clarificationRequest = null
    confirmation = null; cameraCommand = null; contactsCommand = null; notificationsCommand = null
    appChoiceCommand = null; contactChoiceCommand = null; calendarQuery = null; retryLocalCommand = null; retryLocalText = null
    floatingState.value = floatingState.value.copy(needsConfirmation = false, appOptions = emptyList(), contactOptions = emptyList(),
      needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false)
    workflow.invalidatePreview(); syncWorkflow()
    sessions.begin(com.example.session.SessionState.INTERPRETING)
    applyScreenEntity(entity, onDispatched)
  }

  /**
   * Null when the request does not use the screen; otherwise whether it was handled (always true). [localCommand]:
   * the local grammar already understood the words as a command, so a question-shaped follow-up is not one.
   */
  private suspend fun resolveScreenDeixis(text: String, localCommand: Boolean, onDispatched: () -> Unit): Boolean? {
    val state = floatingState.value
    // Text shared or selected explicitly wins over the screen; a pending choice or plan keeps its own replies.
    if (state.sourceContext != null || activeWorkflow() != null || semanticDraft != null || clarification != null ||
      confirmation != null || state.contactOptions.isNotEmpty() || state.appOptions.isNotEmpty()) return null
    val screen = state.screenContext?.takeIf { floatingGeneration >= screenMinGeneration }
    if (screen == null) {
      // «Resumime esto» from the pill or with «Usar texto de la pantalla» off: never sent to Instinct.
      if (!com.example.context.ScreenDeixis.needsScreen(text)) return null
      retainDecisionRequest(str(if (state.screenContext != null) com.example.R.string.screen_arrived_late
        else com.example.R.string.screen_not_visible))
      if (state.screenContext == null) floatingState.value = floatingState.value.copy(screenHint = true)
      return true
    }
    val intent = com.example.context.ScreenDeixis.resolve(text, screen)
      ?: com.example.context.ScreenDeixis.Intent.Query.takeIf {
        !localCommand && screenConversation.hasTurns(screen) && com.example.context.ScreenDeixis.isFollowUp(text)
      } ?: return null
    if (intent == com.example.context.ScreenDeixis.Intent.Forward) {
      forwardScreen(text, screen, onDispatched); return true
    }
    if (intent == com.example.context.ScreenDeixis.Intent.Query) {
      askScreen(text, screen); return true
    }
    val matches = screen.entities.filter { it.kind in com.example.context.ScreenDeixis.kinds(intent) }
    when (matches.size) {
      0 -> retainDecisionRequest(str(when (intent) {
        com.example.context.ScreenDeixis.Intent.Call -> com.example.R.string.screen_none_phone
        com.example.context.ScreenDeixis.Intent.Schedule -> com.example.R.string.screen_none_date
        com.example.context.ScreenDeixis.Intent.Open -> com.example.R.string.screen_none_url
        else -> com.example.R.string.screen_none_copy
      }))
      1 -> applyScreenEntity(matches.single(), onDispatched)
      else -> retainDecisionRequest(plural(when (intent) {
        com.example.context.ScreenDeixis.Intent.Call -> com.example.R.plurals.screen_many_phone
        com.example.context.ScreenDeixis.Intent.Schedule -> com.example.R.plurals.screen_many_date
        com.example.context.ScreenDeixis.Intent.Open -> com.example.R.plurals.screen_many_url
        else -> com.example.R.plurals.screen_many_copy
      }, matches.size))
    }
    return true
  }

  /**
   * «Resumime esto»: answered in the panel, which stays open. The first time (or with «Preguntar antes de enviar la
   * pantalla») the request waits for consent; nothing leaves the phone before it.
   */
  private suspend fun askScreen(text: String, screen: com.example.context.ScreenContext) {
    // The image goes only when the setting and the request call for it (fase 3); otherwise the text alone, to Groq.
    val withImage = screen.image != null &&
      com.example.context.ScreenImagePolicy.shouldSend(screenSettings.imageMode(), text, screen.text)
    val ask = ScreenAsk(text, screen, spoken = pendingFloatingAudio != null, withImage = withImage)
    pendingScreenAsk = ask
    if (if (withImage) screenSettings.needsImageConsentDialog() else screenSettings.needsConsentDialog()) {
      sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
      retainLocalAudio = true
      floatingState.value = floatingState.value.copy(
        mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
        needsScreenConsent = true, screenConsentForImage = withImage,
        status = str(if (withImage) com.example.R.string.screen_image_consent_waiting else com.example.R.string.screen_consent_waiting),
        error = null)
      return
    }
    runScreenAnswer(ask)
  }

  /** The consent dialog: accepting is stored (revocable in Insto mira) and the waiting request goes out. */
  fun respondScreenConsent(accept: Boolean) {
    if (!floatingState.value.needsScreenConsent) return
    floatingState.value = floatingState.value.copy(needsScreenConsent = false, screenConsentForImage = false)
    val ask = pendingScreenAsk ?: return
    if (!accept || floatingState.value.screenContext != ask.screen) {
      pendingScreenAsk = null
      sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
      floatingState.value = floatingState.value.copy(status = str(if (ask.withImage) com.example.R.string.screen_image_consent_declined
        else com.example.R.string.screen_consent_declined), error = null)
      return
    }
    if (ask.withImage) screenSettings.setImageConsent(true) else screenSettings.setGroqConsent(true)
    launchScreenAnswer(ask)
  }

  /** There is a request about the screen kept for a retry (after a failure, a missing key or a pause). */
  fun hasPendingScreenAnswer(): Boolean = pendingScreenAsk != null && !floatingState.value.needsScreenConsent

  /** «Reintentar» on the answer card, or the Groq key was just saved: the same request, once, by hand. */
  fun retryScreenAnswer() {
    val ask = pendingScreenAsk ?: return
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.needsScreenConsent) return
    if (floatingState.value.screenContext != ask.screen) { pendingScreenAsk = null; return }
    floatingPaused = false
    launchScreenAnswer(ask)
  }

  private fun launchScreenAnswer(ask: ScreenAsk) {
    stopFloatingCapture(discard = true)
    sessions.begin(com.example.session.SessionState.INTERPRETING)
    floatingJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { runScreenAnswer(ask) }
  }

  /**
   * Same pattern as [queryFloatingWeather]: the generation guards a late answer, cancellation propagates (closing
   * or pausing the panel cancels the call) and a failure keeps the request for a manual retry. The panel stays open.
   */
  private suspend fun runScreenAnswer(ask: ScreenAsk) {
    val generation = floatingGeneration
    stopScreenSpeech()
    decidingRequest = true
    retainLocalAudio = true
    val loading = when {
      !ask.withImage -> str(com.example.R.string.screen_answer_loading, ask.screen.appLabel)
      ask.screen.text.isBlank() -> str(com.example.R.string.screen_answer_loading_image_only, ask.screen.appLabel)
      else -> str(com.example.R.string.screen_answer_loading_image, ask.screen.appLabel)
    }
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null,
      status = loading, needsGroqKey = false,
      screenAnswer = ScreenAnswerUi(ask.screen.appLabel, loading = true, withImage = ask.withImage))
    val history = screenConversation.turns(ask.screen)
    val outcome: Result<com.example.context.ScreenAnswerPrompt.Answer> = try {
      Result.success(screenAnswers.answer(ask.screen, history, ask.text, withImage = ask.withImage))
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      if (generation == floatingGeneration) decidingRequest = false
      // Paused or edited: the request is kept for a retry; closed: the state is already reset.
      floatingState.value.screenAnswer?.takeIf { it.loading }?.let { card ->
        floatingState.value = floatingState.value.copy(screenAnswer = if (pendingScreenAsk == null) null
          else card.copy(loading = false, canRetry = true))
      }
      throw cancelled
    } catch (failure: com.example.context.ScreenAnswerClient.Failure) {
      Result.failure(failure)
    } catch (_: Exception) {
      Result.failure(com.example.context.ScreenAnswerClient.Failure(com.example.context.ScreenAnswerClient.Kind.INVALID))
    }
    // A late answer of another request (or of a paused panel) is never shown.
    if (generation != floatingGeneration || floatingPaused) return
    decidingRequest = false
    val answer = outcome.getOrNull()
    if (answer == null) {
      val kind = (outcome.exceptionOrNull() as? com.example.context.ScreenAnswerClient.Failure)?.kind
        ?: com.example.context.ScreenAnswerClient.Kind.INVALID
      val needsKey = kind == com.example.context.ScreenAnswerClient.Kind.MISSING_KEY ||
        kind == com.example.context.ScreenAnswerClient.Kind.AUTH
      sessions.transition(generation, com.example.session.SessionState.IDLE)
      retainDecisionRequest(str(screenFailureMessage(kind, ask.withImage)))
      floatingState.value = floatingState.value.copy(needsGroqKey = needsKey && !ask.withImage,
        screenAnswer = ScreenAnswerUi(ask.screen.appLabel, canRetry = true, needsKey = needsKey, withImage = ask.withImage))
      return
    }
    pendingScreenAsk = null
    // A marked zone served this request; follow-ups go back to the whole screen.
    endScreenZone()
    screenConversation.add(ask.screen, com.example.context.ScreenAnswerPrompt.Turn(ask.text, answer.text))
    sessions.transition(generation, com.example.session.SessionState.COMPLETED)
    retainLocalAudio = false
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    val speak = ask.spoken && screenSettings.readAloud()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = null, error = null,
      needsGroqKey = false, screenAnswer = ScreenAnswerUi(ask.screen.appLabel, text = answer.text, cut = answer.cut, speaking = speak,
        withImage = ask.withImage))
    if (speak) {
      val reading = ++screenSpeech
      healthSpeech.speak(answer.text, maxChars = com.example.context.ScreenAnswerPrompt.MAX_ANSWER_CHARS) {
        if (reading == screenSpeech) floatingState.value.screenAnswer?.let { card ->
          floatingState.value = floatingState.value.copy(screenAnswer = card.copy(speaking = false))
        }
      }
    }
  }

  private fun screenFailureMessage(kind: com.example.context.ScreenAnswerClient.Kind, withImage: Boolean): Int = if (withImage) when (kind) {
    com.example.context.ScreenAnswerClient.Kind.MISSING_KEY -> com.example.R.string.screen_answer_no_gemini_key
    com.example.context.ScreenAnswerClient.Kind.AUTH -> com.example.R.string.screen_answer_image_auth
    com.example.context.ScreenAnswerClient.Kind.QUOTA -> com.example.R.string.screen_answer_image_quota
    com.example.context.ScreenAnswerClient.Kind.TIMEOUT -> com.example.R.string.screen_answer_image_timeout
    com.example.context.ScreenAnswerClient.Kind.NETWORK -> com.example.R.string.screen_answer_image_network
    com.example.context.ScreenAnswerClient.Kind.SERVER -> com.example.R.string.screen_answer_image_server
    com.example.context.ScreenAnswerClient.Kind.INVALID -> com.example.R.string.screen_answer_image_invalid
    com.example.context.ScreenAnswerClient.Kind.IMAGE_TOO_LARGE -> com.example.R.string.screen_answer_image_too_large
  } else when (kind) {
    com.example.context.ScreenAnswerClient.Kind.IMAGE_TOO_LARGE -> com.example.R.string.screen_answer_invalid
    com.example.context.ScreenAnswerClient.Kind.MISSING_KEY -> com.example.R.string.screen_answer_no_key
    com.example.context.ScreenAnswerClient.Kind.AUTH -> com.example.R.string.screen_answer_auth
    com.example.context.ScreenAnswerClient.Kind.QUOTA -> com.example.R.string.screen_answer_quota
    com.example.context.ScreenAnswerClient.Kind.TIMEOUT -> com.example.R.string.screen_answer_timeout
    com.example.context.ScreenAnswerClient.Kind.NETWORK -> com.example.R.string.screen_answer_network
    com.example.context.ScreenAnswerClient.Kind.SERVER -> com.example.R.string.screen_answer_server
    com.example.context.ScreenAnswerClient.Kind.INVALID -> com.example.R.string.screen_answer_invalid
  }

  /** «Frenar»: stops reading the answer aloud. */
  fun stopScreenSpeech() {
    screenSpeech++
    healthSpeech.stop()
    floatingState.value.screenAnswer?.takeIf { it.speaking }?.let { card ->
      floatingState.value = floatingState.value.copy(screenAnswer = card.copy(speaking = false))
    }
  }

  /** «Copiar» on the answer card. Insto writes the clipboard; it never reads it. */
  fun copyScreenAnswer() {
    val text = floatingState.value.screenAnswer?.text ?: return
    val clipboard = getApplication<Application>().getSystemService(android.content.ClipboardManager::class.java)
    val copied = runCatching { clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Insto", text)) != null }.getOrDefault(false)
    floatingState.value = floatingState.value.copy(
      status = if (copied) str(com.example.R.string.screen_answer_copied) else null,
      error = if (copied) null else str(com.example.R.string.screen_copy_failed))
  }

  /** «Cerrar» on the answer card: the card goes, the panel and the screen stay (follow-ups still work). */
  fun closeScreenAnswer() {
    stopScreenSpeech()
    if (floatingState.value.screenAnswer?.loading == true) return
    if (floatingState.value.screenAnswer?.canRetry == true) pendingScreenAsk = null
    floatingState.value = floatingState.value.copy(screenAnswer = null)
  }

  /** The screen changed, was removed or the panel closed: answers, follow-ups and a waiting request are forgotten. */
  private fun forgetScreenAnswers() {
    if (floatingState.value.screenAnswer?.loading == true && decidingRequest) {
      pendingScreenAsk = null
      sessions.cancel()
      floatingJob?.cancel()
      floatingJob = null
      decidingRequest = false
      floatingState.value = floatingState.value.copy(
        mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING, status = null)
    }
    pendingScreenAsk = null
    screenConversation.clear()
    stopScreenSpeech()
    floatingState.value = floatingState.value.copy(screenAnswer = null, needsScreenConsent = false, screenConsentForImage = false)
  }

  /**
   * «Mandale esto a Instinct» or «Mandar a Instinct»: by the log when it is configured, with its own preview;
   * otherwise the old WhatsApp path with its preview, plus how to set up the log.
   */
  private suspend fun forwardScreen(text: String, screen: com.example.context.ScreenContext, onDispatched: () -> Unit, spoken: Boolean = true) {
    val app = getApplication<Application>()
    val configured = withContext(audioDispatcher) { com.example.phone.InstinctLogSettings(app).configured() }
    when (com.example.context.ScreenForward.route(configured)) {
      com.example.context.ScreenForward.Route.WHATSAPP -> {
        if (!spoken) prepareScreenForwardRequest()
        previewScreenQuery(text, screen, logHint = true)
      }
      com.example.context.ScreenForward.Route.LOG -> {
        val excluded = screenSettings.excludedPackages()
        val draft = withContext(audioDispatcher) {
          com.example.context.ScreenForward.draft(java.util.UUID.randomUUID().toString(),
            com.example.phone.InstinctLogEvents.iso(System.currentTimeMillis()), text, screen, app.packageName, excluded)
        }
        // A marked zone served this request: only the zone goes; the whole screen comes back afterwards.
        endScreenZone()
        screenForwardDispatched = onDispatched
        if (spoken) {
          sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
          pendingFloatingAudio?.file?.delete()
          pendingFloatingAudio = null; pendingTranscript = null
          floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = "", transcript = null, error = null, status = null)
        } else {
          enterFloatingTextMode()
          floatingState.value = floatingState.value.copy(text = "")
        }
        screenForward.start(draft)
      }
    }
  }

  /** A tap is a new request: like a chip, it stops the microphone and forgets pending choices first. */
  private fun prepareScreenForwardRequest() {
    enterFloatingTextMode()
    sessions.begin(com.example.session.SessionState.INTERPRETING)
  }

  /**
   * The «Mandar a Instinct» button on the «Mirando» card or the answer card. The instruction is what the person typed,
   * or a fixed one when the field is empty.
   */
  fun forwardScreenToInstinct(onDispatched: () -> Unit) {
    val state = floatingState.value
    val screen = state.screenContext ?: return
    if (state.mode == FloatingMode.SENDING || screenForward.ui.value.phase == com.example.context.ForwardUi.Phase.SENDING) return
    val typed = state.text.takeIf { state.mode == FloatingMode.TYPING }?.trim().orEmpty()
    val instruction = typed.ifBlank { com.example.context.ScreenForward.DEFAULT_INSTRUCTION }
    viewModelScope.launch { forwardScreen(instruction, screen, onDispatched, spoken = false) }
  }

  fun setScreenForwardImage(include: Boolean) = screenForward.setIncludeImage(include)
  fun confirmScreenForward() = screenForward.confirm()
  fun retryScreenForward() = screenForward.retry()
  fun cancelScreenForward() { screenForward.cancel(); screenForwardDispatched = null }

  /**
   * The script confirmed the screen. With «Avisarle a Instinct por WhatsApp» on, one short fixed message (id and
   * request, never the screen) goes through the usual WhatsApp send, which also closes the panel.
   */
  private fun onScreenForwarded(draft: com.example.context.ScreenForwardDraft, wake: String?) {
    val close = screenForwardDispatched
    screenForwardDispatched = null
    floatingState.value = floatingState.value.copy(error = null, status = str(com.example.R.string.screen_forward_sent))
    if (wake == null) return
    val contact = floatingContact
    val prefs = floatingPrefs
    if (contact == null || prefs == null) {
      floatingState.value = floatingState.value.copy(error = str(com.example.R.string.screen_forward_wake_no_contact)); return
    }
    val result = WhatsAppDispatcher.sendWhatsAppText(getApplication(), contact.phoneNumber, wake, prefs.preferredFlavor,
      PingAutoSendAccessibilityService.isEnabled(getApplication()), contact.displayName, floatingReturnPackage)
    if (result is DispatchResult.Error) {
      floatingState.value = floatingState.value.copy(error = str(com.example.R.string.screen_forward_wake_failed, draft.shortId, result.message),
        needsWhatsAppAccessibility = result.message.contains("Accesibilidad"))
    } else {
      screenForward.dismiss()
      close?.invoke()
    }
  }

  /** The existing query preview (no log: WhatsApp), with the screen text shown before it leaves the phone. */
  private fun previewScreenQuery(text: String, screen: com.example.context.ScreenContext, logHint: Boolean = false) {
    // The same anti-loop guard as the log: no line of the quoted screen may start with «#insto».
    val reference = com.example.context.ScreenForward.whatsappReference(screen) ?: run {
      retainDecisionRequest(str(com.example.R.string.screen_forward_whatsapp_no_text)); return
    }
    screenQuery = ScreenQuery(text, reference)
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    pendingQuery = QueryPreview(text, floatingGeneration)
    retainLocalAudio = true
    floatingState.value = floatingState.value.copy(
      mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      status = str(com.example.R.string.screen_query_preview, floatingState.value.contactName, screen.appLabel, reference.text.length) +
        (if (logHint) " " + str(com.example.R.string.screen_forward_log_hint) else ""),
      needsConfirmation = true, queryPreview = true, queryOutgoing = reference.text, error = null)
  }

  private fun applyScreenEntity(entity: com.example.context.ScreenEntity, onDispatched: () -> Unit) {
    // A marked zone served this request.
    endScreenZone()
    when (entity.kind) {
      com.example.context.ScreenEntity.Kind.PHONE -> runPhoneCommand(PhoneCommand.Dial(entity.value))
      com.example.context.ScreenEntity.Kind.DATE -> scheduleScreenDate(entity)
      com.example.context.ScreenEntity.Kind.URL -> openScreenUrl(entity, onDispatched)
      else -> copyScreenValue(entity)
    }
  }

  /** An event on that date, through the plan preview: nothing is written before the person confirms. */
  private fun scheduleScreenDate(entity: com.example.context.ScreenEntity) {
    val screen = floatingState.value.screenContext
    val title = (screen?.title?.takeIf { it.isNotBlank() } ?: screen?.appLabel ?: "Evento").take(60)
    val time = entity.time ?: run {
      retainDecisionRequest(str(com.example.R.string.screen_date_needs_time))
      if (pendingFloatingAudio == null) floatingState.value = floatingState.value.copy(text = "Agendá $title el ${entity.value} a las ")
      return
    }
    val requestText = "agendá $title el ${entity.value} a las $time"
    when (val route = CalendarRequestParser { java.util.Calendar.getInstance() }.create(title, entity.value, time, 3600, null)) {
      is PhoneRoute.Local -> applyInterpretation(InterpretationResult.Direct(route.command), requestText)
      is PhoneRoute.Clarify -> retainDecisionRequest(route.prompt)
      is PhoneRoute.Unsupported -> retainDecisionRequest(route.message)
      else -> retainDecisionRequest(str(com.example.R.string.screen_none_date))
    }
  }

  private fun openScreenUrl(entity: com.example.context.ScreenEntity, onDispatched: () -> Unit) {
    val uri = Uri.parse(entity.value)
    if (uri.scheme?.lowercase() !in setOf("http", "https")) { retainDecisionRequest(str(com.example.R.string.screen_none_url)); return }
    try {
      getApplication<Application>().startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: RuntimeException) {
      retainDecisionRequest(str(com.example.R.string.screen_link_unavailable)); return
    }
    sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = null)
    onDispatched()
  }

  /** Writes to the clipboard; Insto never reads it. */
  private fun copyScreenValue(entity: com.example.context.ScreenEntity) {
    val app = getApplication<Application>()
    val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    val clip = android.content.ClipData.newPlainText(entity.kind.name, entity.value)
    if (android.os.Build.VERSION.SDK_INT >= 33 && entity.kind != com.example.context.ScreenEntity.Kind.EMAIL) {
      clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    val copied = clipboard?.let { runCatching { it.setPrimaryClip(clip) }.isSuccess } == true
    if (!copied) { floatingState.value = floatingState.value.copy(error = str(com.example.R.string.screen_copy_failed)); return }
    floatingState.value = floatingState.value.copy(error = null, status = str(when (entity.kind) {
      com.example.context.ScreenEntity.Kind.CBU -> com.example.R.string.screen_copied_cbu
      com.example.context.ScreenEntity.Kind.ALIAS -> com.example.R.string.screen_copied_alias
      else -> com.example.R.string.screen_copied_email
    }))
  }

  fun setFloatingContext(context: SharedTextContext?, error: String? = null) {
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
      error = error, status = null, needsConfirmation = false, contactOptions = emptyList(), appOptions = emptyList(),
      needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false)
  }

  fun startFloatingListening(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.attachment != null) return
    sessions.begin(com.example.session.SessionState.CAPTURING)
    pendingQuery = null; approvedQueryText = null
    floatingState.value = floatingState.value.copy(queryPreview = false)
    stopFloatingCapture(discard = true)
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    // The microphone opens first: the preparation (Keystore, auto-send health, temporary modes) only adjusts the panel
    // and used to delay the first captured frame by its reads.
    val result = floatingCapture.start()
    prepareFloatingAssistant()
    if (result.isFailure) {
      CapabilityHealthRuntime.current()?.report("microphone", HealthCode.MICROPHONE,
        stage = HealthStage.CAPTURE)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE,
        error = "Micrófono no disponible. Podés escribir o volver a intentarlo.")
      return
    }
    floatingState.value = floatingState.value.copy(mode = FloatingMode.LISTENING, text = "", elapsedMs = 0, error = null, needsGroqKey = false, transcript = null, voiceLatency = null, needsWhatsAppAccessibility = false)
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
            floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, amplitude = 0f)
            return@launch
          }
          VoiceSessionPolicy.State.SEND -> {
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

  /** Called on focus, before the keyboard appears, not just after the first character. */
  fun enterFloatingTextMode() {
    if (floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return
    invalidatePreviewForEditing()
    if (pendingQuery != null) {
      pendingQuery = null; approvedQueryText = null
      floatingState.value = floatingState.value.copy(queryPreview = false, needsConfirmation = false)
    }
    sessions.begin(com.example.session.SessionState.CAPTURING)
    floatingJob?.cancel()
    decidingRequest = false
    transcribingAudio = false
    stopFloatingCapture(discard = true)
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, deciding = false, amplitude = 0f, error = null, status = null, needsWhatsAppAccessibility = false)
  }

  fun updateFloatingText(text: String) {
    if (text != floatingState.value.text) invalidatePreviewForEditing()
    if (pendingQuery != null && text != pendingQuery?.text) {
      pendingQuery = null; approvedQueryText = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, queryPreview = false)
    }
    if (floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return
    if (floatingState.value.mode != FloatingMode.TYPING) enterFloatingTextMode()
    floatingState.value = floatingState.value.copy(text = text)
  }

  private fun invalidatePreviewForEditing() {
    if ((learnedCommandConfirmation || learningPreview != null) && activeWorkflow() == null && confirmation != null) {
      confirmation = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false)
    }
    learnedCommandConfirmation = false
    learningPreview = null
    if (activeWorkflow()?.confirmed != false) return
    previewInvalidatedByEdit = true
    runCatching { workflow.invalidatePreview() }.onFailure {
      floatingState.value = floatingState.value.copy(error = "No se pudo guardar la edición. El plan anterior no se ejecutará.")
    }
    syncWorkflow()
    floatingState.value = floatingState.value.copy(needsConfirmation = false)
  }

  fun selectFloatingAttachment(uri: android.net.Uri) {
    enterFloatingTextMode()
    runCatching {
      val resolver = getApplication<Application>().contentResolver
      require(uri.scheme == "content")
      val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
        null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
      } ?: "Adjunto"
      resolver.openAssetFileDescriptor(uri, "r")?.use { } ?: error("Archivo no disponible")
      FloatingAttachment(uri, name, resolver.getType(uri) ?: "application/octet-stream")
    }.onSuccess {
      floatingState.value = floatingState.value.copy(attachment = it, error = null)
    }.onFailure {
      floatingState.value = floatingState.value.copy(error = "No se pudo abrir el archivo. Elegí otro adjunto.")
    }
  }

  fun removeFloatingAttachment() {
    if (floatingState.value.mode != FloatingMode.SENDING)
      floatingState.value = floatingState.value.copy(attachment = null)
  }

  fun sendFloatingAttachment(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.attachment == null) return
    // Synchronous whenever preferences are loaded; during a cold start it waits without blocking.
    viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { sendFloatingAttachmentNow(onDispatched) }
  }

  private suspend fun sendFloatingAttachmentNow(onDispatched: () -> Unit) {
    if (!prepareFloatingAssistantWithPrefs() || floatingState.value.mode == FloatingMode.SENDING) return
    val attachment = floatingState.value.attachment ?: return
    val contact = floatingContact
    val prefs = floatingPrefs
    if (contact == null || prefs == null) {
      floatingState.value = floatingState.value.copy(error = "Configurá el contacto de Instinct para enviar el adjunto.")
      return
    }
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    val result = WhatsAppDispatcher.sendWhatsAppAttachment(getApplication(), contact.phoneNumber,
      attachment.uri, attachment.name, attachment.mimeType, floatingState.value.text,
      prefs.preferredFlavor, contact.displayName, floatingReturnPackage)
    if (result is DispatchResult.Error) {
      floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, error = result.message, needsWhatsAppAccessibility = result.message.contains("Accesibilidad"))
    } else onDispatched()
  }

  private fun stopFloatingCapture(discard: Boolean) {
    check(discard) { "Use asynchronous finalization when retaining audio" }
    floatingJob?.cancel()
    floatingJob = null
    floatingCapture.cancel()
  }

  private suspend fun finishFloatingCapture(): RecordedAudio? {
    var audio: RecordedAudio? = null
    try {
      return withContext(audioDispatcher) { floatingCapture.finish().also { audio = it } }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      audio?.file?.delete()
      throw cancelled
    }
  }

  fun pauseFloatingAssistant(error: String? = null) {
    floatingPaused = true
    // The panel went behind another window: no step runs without it on screen.
    if (screenHandsController.ui.value.active) screenHandsController.stop()
    stopScreenSpeech()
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
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, amplitude = 0f)
    viewModelScope.launch {
      val audio = finishFloatingCapture()
      if (generation != floatingGeneration) { audio?.file?.delete(); return@launch }
      sessions.transition(generation, com.example.session.SessionState.IDLE)
      pendingFloatingAudio = audio
      floatingState.value = floatingState.value.copy(
        mode = if (audio != null) FloatingMode.AUDIO_READY else FloatingMode.IDLE,
        error = error ?: floatingCapture.snapshot.error)
    }
  }

  /**
   * [endOperationalContext] is true when the user closes the assistant. The panel also closes itself after a
   * handoff (the ViewModel is cleared), and then the brief context remains for the next order until it expires.
   */
  fun dismissFloatingAssistant(endOperationalContext: Boolean = true) {
    if (endOperationalContext) operationalContext.clear()
    handBackProposals()
    endRunningProposal("se cerró el asistente antes de confirmarla; no se ejecutó.")
    proposalCommand = null
    learningPreview = null
    patternExample = null
    cancelClockAutomation?.invoke()
    cancelClockAutomation = null
    sessions.cancel()
    transcribingAudio = false
    decidingRequest = false
    stopFloatingCapture(discard = true)
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    notificationsCommand=null
    calendarQuery = null
    semanticDraft = null; pendingQuery = null; approvedQueryText = null
    conversation.clear()
    // Explicit close cancels future steps; effects already handed off are never replayed.
    if (activeWorkflow() != null) workflow.cancel()
    clarification = null
    confirmation = null
    cameraCommand = null
    contactsCommand = null
    screenQuery = null; expectedScreenInvocation = null
    screenHandsController.stop()
    // The request and the screen live only in memory: closing the panel forgets them.
    cancelScreenForward()
    forgetScreenAnswers()
    clearScreenZone()
    com.example.context.ScreenContextBridge.clear()
    floatingState.value = floatingState.value.copy(sourceContext = null, screenContext = null, screenHint = false, queryOutgoing = null, queryPreview = false, needsNotifications = false, workflowActive = false, workflowCanContinue = false, workflowCanRetry = false, deciding = false, needsConfirmation = false, needsCamera = false, appOptions = emptyList(), needsContacts = false, needsCalendarRead = false, contactOptions = emptyList(), phoneActionCompletion = null)
  }

  fun sendFloatingAudio(onDispatched: () -> Unit) {
    if (floatingState.value.mode !in listOf(FloatingMode.RECORDING, FloatingMode.AUDIO_READY)) return
    floatingJob?.cancel()
    floatingJob = null
    val generation = sessions.begin(com.example.session.SessionState.TRANSCRIBING)
    val sendStarted = monotonicClock()
    val previousLatency = floatingState.value.voiceLatency
    val endpoint = floatingCapture.snapshot.speechEndAtMs?.let { (sendStarted - it).coerceAtLeast(0) }
    val latency = if (pendingFloatingAudio != null) previousLatency ?: VoiceLatency() else VoiceLatency(endpointMs = endpoint)
    floatingPaused = false
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = "Interpretando tu audio…", needsGroqKey = false, voiceLatency = latency)
    floatingJob = viewModelScope.launch {
      val reusedAudio = pendingFloatingAudio != null
      val health = CapabilityHealthRuntime.current()
      val executionRef = health?.localRef(generation)
      val finalizationStarted = monotonicClock()
      val audio = pendingFloatingAudio ?: finishFloatingCapture()
      if (generation != floatingGeneration) { audio?.file?.delete(); return@launch }
      if (audio == null) {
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
        sessions.transition(generation, com.example.session.SessionState.IDLE)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY, status = "Audio guardado.")
        return@launch
      }
      transcribingAudio = true
      val reusedTranscript = pendingTranscript != null
      val transcriptionStarted = monotonicClock()
      var offlineDiagnostic = false
      val transcript = try {
        pendingTranscript ?: try {
          audioTranscriber.transcribe(audio.file).also {
            require(it.isNotBlank()) { "La grabación no produjo una transcripción." }
          }
        } catch (failure: Exception) {
          if (failure is kotlinx.coroutines.CancellationException && failure !is kotlinx.coroutines.TimeoutCancellationException) throw failure
          val code = when (failure) {
            is TranscriptionException -> failure.healthCode
            is kotlinx.coroutines.TimeoutCancellationException -> HealthCode.TIMEOUT
            else -> HealthCode.INTERPRETATION
          }
          val local = withContext(audioDispatcher) {
            com.example.speech.HealthSpeechRecognition.recognize(getApplication(), audio.file)
          }
          health?.report("ai.transcription", code, monotonicClock() - transcriptionStarted,
            if (local == null) HealthStage.TRANSCRIPTION else null, executionRef = executionRef)
          if (local == null) throw failure
          offlineDiagnostic = true
          local
        }.also {
          require(it.isNotBlank()) { "La grabación no produjo una transcripción." }
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        if (generation == floatingGeneration) transcribingAudio = false
        if (generation == floatingGeneration) floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY,
          error = "La interpretación se interrumpió. El audio se conserva para reintentar.", status = null)
        return@launch
      } catch (failure: Exception) {
        if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
        transcribingAudio = false
        sessions.transition(generation, com.example.session.SessionState.IDLE)
        val transcriptionError = failure as? TranscriptionException
        floatingState.value = floatingState.value.copy(needsGroqKey = transcriptionError?.needsKey == true)
        val state = floatingState.value
        if (state.sourceContext == null && activeWorkflow() == null && workflowLoadError == null &&
          semanticDraft == null && clarification == null && confirmation == null && pendingQuery == null &&
          retryLocalCommand == null && state.appOptions.isEmpty() && state.contactOptions.isEmpty() &&
          !state.needsCamera && !state.needsContacts && !state.needsNotifications && !state.needsCalendarRead) {
          dispatchFloatingAudio(audio, onDispatched)
        } else {
          retainDecisionRequest(transcriptionError?.message ?: "No se pudo interpretar. El audio se conserva.")
        }
        return@launch
      }
      if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
      transcribingAudio = false
      sessions.transition(generation, com.example.session.SessionState.INTERPRETING)
      if (!reusedTranscript) CapabilityHealthRuntime.current()?.report(
        if (offlineDiagnostic) "voice.vosk_diagnostics" else "ai.transcription",
        HealthCode.VERIFIED, monotonicClock() - transcriptionStarted, HealthStage.TRANSCRIPTION)
      if (!reusedTranscript) updateVoiceLatency(floatingState.value.voiceLatency!!.copy(transcriptionMs = monotonicClock() - transcriptionStarted))
      pendingTranscript = transcript
      floatingState.value = floatingState.value.copy(transcript = transcript)
      val interpretationStarted = monotonicClock()
      val handled = try { routeFloatingRequest(transcript, onDispatched) } finally {
        if (generation == floatingGeneration && isActive && !floatingPaused) {
          updateVoiceLatency(floatingState.value.voiceLatency!!.copy(interpretationMs = monotonicClock() - interpretationStarted))
        }
      }
      if (handled) {
        if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
        if (!retainLocalAudio) {
          audio.file.delete()
          pendingFloatingAudio = null
          pendingTranscript = null
        }
        return@launch
      }
      if (floatingState.value.sourceContext != null || screenQuery?.text == transcript) {
        dispatchFloatingTextQuery(transcript, onDispatched)
        return@launch
      }
      dispatchFloatingAudio(audio, onDispatched)
    }
  }

  private suspend fun dispatchFloatingAudio(audio: RecordedAudio, onDispatched: () -> Unit) {
    if (!prepareFloatingAssistantWithPrefs()) return
    val contact = floatingContact
    val prefs = floatingPrefs
    if (contact == null || prefs == null) {
      retainDecisionRequest("Configurá el contacto de Instinct antes de enviar el audio.")
      return
    }
    if (WhatsAppDispatcher.resolveTargetPackage(getApplication(), prefs.preferredFlavor) == null) {
      retainDecisionRequest("Instalá WhatsApp para enviar. El audio se conserva.")
      return
    }
    floatingState.value = floatingState.value.copy(status = "Enviando el audio original a Instinct…")
    val result = WhatsAppDispatcher.sendWhatsAppAudio(
      getApplication(), contact.phoneNumber, audio.file, prefs.preferredFlavor,
      PingAutoSendAccessibilityService.isEnabled(getApplication()), boomerangReturn = true,
      mimeType = audio.mimeType, recipientName = contact.displayName, returnPackage = floatingReturnPackage)
    if (result is DispatchResult.Error) {
      retainDecisionRequest(result.message)
      floatingState.value = floatingState.value.copy(needsWhatsAppAccessibility = result.message.contains("Accesibilidad"))
    } else {
      sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
      pendingFloatingAudio = null // FileProvider/WhatsApp owns the shared file from here.
      floatingState.value = floatingState.value.copy(needsGroqKey = false)
      onDispatched()
    }
  }

  fun openFloatingInstinct(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING) return
    // Synchronous whenever preferences are loaded; during a cold start it waits without blocking.
    viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      val generation = floatingGeneration
      val prefs = currentPrefs()
      if (generation == floatingGeneration) openFloatingInstinct(prefs, onDispatched)
    }
  }

  private fun openFloatingInstinct(prefs: AssistantPreferences, onDispatched: () -> Unit) {
    val state = floatingState.value
    if (state.mode == FloatingMode.SENDING) return
    val app = getApplication<Application>()
    val contact = prefs.pinnedContact
    if (contact == null) {
      floatingState.value = state.copy(error = "Configurá el contacto de Instinct para abrir WhatsApp.")
      return
    }
    val result = when {
      state.text.isBlank() -> WhatsAppDispatcher.openWhatsAppChat(app, contact.phoneNumber, prefs.preferredFlavor)
      PingAutoSendAccessibilityService.isEnabled(app) && PingAutoSendAccessibilityService.isConnected() ->
        WhatsAppDispatcher.sendWhatsAppText(app, contact.phoneNumber, state.text, prefs.preferredFlavor,
          isAutoSendServiceEnabled = true, recipientName = contact.displayName)
      else -> WhatsAppDispatcher.openWhatsAppTextDraft(app, contact.phoneNumber, state.text, prefs.preferredFlavor)
    }
    if (result is DispatchResult.Error) {
      floatingState.value = state.copy(error = result.message)
      return
    }
    stopFloatingCapture(discard = true)
    pendingFloatingAudio?.file?.delete()
    pendingFloatingAudio = null
    pendingTranscript = null
    floatingState.value = state.copy(mode = FloatingMode.SENDING, error = null)
    onDispatched()
  }

  /**
   * The manual path when automatic sending needs review: opens the Instinct chat with the prepared text or audio and
   * never arms the accessibility service. After an uncertain send it only opens the chat, so nothing is sent twice.
   */
  fun openFloatingInstinctManually(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING) return
    viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      val generation = floatingGeneration
      val prefs = currentPrefs()
      if (generation == floatingGeneration) openFloatingInstinctManually(prefs, onDispatched)
    }
  }

  private fun openFloatingInstinctManually(prefs: AssistantPreferences, onDispatched: () -> Unit) {
    val state = floatingState.value
    if (state.mode == FloatingMode.SENDING) return
    val app = getApplication<Application>()
    val contact = prefs.pinnedContact ?: run {
      floatingState.value = state.copy(error = "Configurá el contacto de Instinct para abrir WhatsApp.")
      return
    }
    val audio = pendingFloatingAudio
    val reviewOnly = state.autoSendHealth?.lastUncertain == true
    val result = when {
      reviewOnly || state.text.isBlank() && audio == null ->
        WhatsAppDispatcher.openWhatsAppChat(app, contact.phoneNumber, prefs.preferredFlavor)
      state.text.isBlank() && audio != null -> WhatsAppDispatcher.sendWhatsAppAudio(app, contact.phoneNumber, audio.file,
        prefs.preferredFlavor, isAutoSendServiceEnabled = false, mimeType = audio.mimeType)
      else -> WhatsAppDispatcher.openWhatsAppTextDraft(app, contact.phoneNumber, state.text, prefs.preferredFlavor)
    }
    if (result is DispatchResult.Error) {
      floatingState.value = state.copy(error = result.message)
      return
    }
    if (reviewOnly) { onDispatched(); return } // The prepared request stays here; the user decides after checking.
    stopFloatingCapture(discard = true)
    if (result is DispatchResult.AudioDispatched) pendingFloatingAudio = null // WhatsApp owns the shared file now.
    pendingTranscript = null
    floatingState.value = state.copy(mode = FloatingMode.SENDING, error = null)
    onDispatched()
  }

  fun sendFloatingText(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.text.isBlank()) return
    stopFloatingCapture(discard = true)
    val text = floatingState.value.text
    val generation = sessions.begin(com.example.session.SessionState.INTERPRETING)
    floatingPaused = false
    floatingJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      if (routeFloatingRequest(text, onDispatched)) return@launch
      if (generation != floatingGeneration || !isActive || floatingPaused) return@launch
      dispatchFloatingTextQuery(text, onDispatched)
    }
  }


  private fun updateVoiceLatency(latency: VoiceLatency) {
    floatingState.value = floatingState.value.copy(voiceLatency = latency)
    if (com.example.BuildConfig.DEBUG) android.util.Log.d("InstoVoiceLatency", latency.summary())
  }

  private suspend fun dispatchFloatingTextQuery(text: String, onDispatched: () -> Unit) {
    if (!prepareFloatingAssistantWithPrefs()) return
    val failureMode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING
    val contact = floatingContact
    val prefs = floatingPrefs
    if (contact == null || prefs == null) {
      floatingState.value = floatingState.value.copy(mode = failureMode,
        error = "Configurá el contacto de Instinct para enviar esta consulta.")
      return
    }
    val payload = floatingState.value.sourceContext?.query(text)
      ?: screenQuery?.takeIf { it.text == text }?.reference?.query(text) ?: text
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = "Enviando a Instinct…")
    val result = WhatsAppDispatcher.sendWhatsAppText(getApplication(), contact.phoneNumber,
      payload, prefs.preferredFlavor, PingAutoSendAccessibilityService.isEnabled(getApplication()), contact.displayName, floatingReturnPackage)
    if (result is DispatchResult.Error) {
      floatingState.value = floatingState.value.copy(mode = failureMode, error = result.message,
        needsWhatsAppAccessibility = result.message.contains("Accesibilidad"))
    } else {
      sessions.transition(floatingGeneration, com.example.session.SessionState.COMPLETED)
      pendingFloatingAudio?.file?.delete()
      pendingFloatingAudio = null; pendingTranscript = null
      screenQuery = null
      onDispatched()
    }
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

  private var amplitudeJob: Job? = null
  private var stopDispatchJob: Job? = null
  private var dynamicSessionJob: Job? = null
  private var holdSessionJob: Job? = null
  private var audioCallback: AudioDeviceCallback? = null

  init {
    // A waiting proposal is shown as soon as the request in progress ends, whatever ended it.
    viewModelScope.launch { floatingState.collect { if (waitingProposals.isNotEmpty()) presentWaitingProposal() } }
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

  fun markMicPermissionPrompted() {
    viewModelScope.launch { repository.markMicPermissionPrompted() }
  }

  fun savePinnedContact(name: String, phone: String) {
    viewModelScope.launch {
      repository.savePinnedContact(name, phone)
      val updated = repository.getCurrentPreferences().pinnedContact
      ShortcutHelper.syncShortcuts(getApplication(), updated)
      PingAssistWidgetProvider.requestUpdate(getApplication(), updated?.displayName)
      bannerState.value = "Pinned ${updated?.displayName ?: phone} as your target contact." to false
    }
  }

  fun saveDrivingContact(name: String, phone: String) {
    viewModelScope.launch {
      repository.saveDrivingContact(name, phone)
      bannerState.value = "Driving contact updated." to false
    }
  }

  fun clearDrivingContact() {
    viewModelScope.launch {
      repository.clearDrivingContact()
      bannerState.value = "Using primary contact while driving." to false
    }
  }

  fun setActivationMode(mode: AssistantActivationMode) {
    viewModelScope.launch { repository.setActivationMode(mode) }
  }

  fun setOrbHoldBehavior(behavior: OrbHoldBehavior) {
    viewModelScope.launch { repository.setOrbHoldBehavior(behavior) }
  }

  fun setPreferredFlavor(flavor: WhatsAppFlavor) {
    viewModelScope.launch { repository.setPreferredFlavor(flavor) }
  }

  fun setVoiceRecordingMode(mode: VoiceRecordingMode) {
    viewModelScope.launch { repository.setVoiceRecordingMode(mode) }
  }

  fun setVolumeKeyTrigger(trigger: VolumeKeyTrigger) {
    viewModelScope.launch { repository.setVolumeKeyTrigger(trigger) }
  }

  fun setFloatingPillMode(mode: FloatingPillMode) {
    viewModelScope.launch { repository.setFloatingPillMode(mode) }
  }

  fun setEyesFreeAudioCues(enabled: Boolean) {
    viewModelScope.launch { repository.setEyesFreeAudioCues(enabled) }
  }

  fun setBoomerangReturn(enabled: Boolean) {
    viewModelScope.launch { repository.setBoomerangReturn(enabled) }
  }

  fun setCarBtAutoVoice(enabled: Boolean) {
    viewModelScope.launch { repository.setCarBtAutoVoice(enabled) }
  }

  fun setNightWindowEnabled(enabled: Boolean) {
    viewModelScope.launch { repository.setNightWindowEnabled(enabled) }
  }

  fun testEyesFreeCue() {
    EyesFreeFeedbackManager.playStartCue(
      getApplication(),
      uiState.value.preferences.eyesFreeAudioCues,
    )
    bannerState.value = "Played start audio & haptic cue." to false
  }

  fun clearLogs() {
    viewModelScope.launch { repository.clearLogs() }
  }

  /**
   * @param freshPrefs pass freshly loaded preferences when calling right after launch, before
   *   [uiState] has had time to emit real data.
   */
  fun openPinnedWhatsAppChat(freshPrefs: AssistantPreferences? = null): Boolean {
    val prefs = freshPrefs ?: livePreferences()
    val contact = liveContact(prefs)
    if (contact == null) {
      bannerState.value = "Select a WhatsApp contact first." to true
      return false
    }

    val result =
      WhatsAppDispatcher.openWhatsAppChat(
        context = getApplication(),
        phoneNumber = contact.phoneNumber,
        preferredFlavor = prefs.preferredFlavor,
      )

    return when (result) {
      is DispatchResult.OpenedChat -> {
        val status =
          if (result.usedFallbackBrowser) "Opened via wa.me link"
          else "Opened ${contact.displayName}"
        logAction(
          type = PingActionType.OPEN_CHAT,
          contactName = contact.displayName,
          durationSeconds = null,
          statusLabel = status,
        )
        bannerState.value = status to false
        true
      }
      is DispatchResult.Error -> {
        EyesFreeFeedbackManager.playErrorCue(getApplication(), prefs.eyesFreeAudioCues)
        bannerState.value = result.message to true
        false
      }
      else -> false
    }
  }

  fun startRecording(lockedHandsFree: Boolean = false): Boolean {
    dynamicSessionJob?.cancel()
    dynamicSessionJob = null
    if (recorder.isRecording) return true
    if (stopDispatchJob?.isActive == true) return false

    val app = getApplication<Application>()
    val prefs = livePreferences()

    val hasMicPermission =
      ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasMicPermission) {
      EyesFreeFeedbackManager.playErrorCue(app, prefs.eyesFreeAudioCues)
      bannerState.value = "Microphone permission is required to record voice notes." to true
      recordingState.value = RecordingUiState.Idle
      return false
    }

    val contact = liveContact(prefs)
    if (contact == null) {
      EyesFreeFeedbackManager.playErrorCue(app, prefs.eyesFreeAudioCues)
      bannerState.value = "Pin a WhatsApp contact before recording." to true
      return false
    }

    val startResult = recorder.startRecording()
    if (startResult.isFailure) {
      EyesFreeFeedbackManager.playErrorCue(app, prefs.eyesFreeAudioCues)
      bannerState.value =
        "Microphone unavailable: ${startResult.exceptionOrNull()?.localizedMessage ?: "Hardware error"}" to
          true
      recordingState.value = RecordingUiState.Idle
      return false
    }

    EyesFreeFeedbackManager.playStartCue(app, prefs.eyesFreeAudioCues)

    launchAmplitudeUpdates(lockedHandsFree)
    return true
  }

  private fun launchAmplitudeUpdates(lockedHandsFree: Boolean) {
    val initialBars = List(24) { 0.14f }
    recordingState.value =
      RecordingUiState.Recording(
        elapsedMs = recorder.elapsedMillis(),
        amplitudes = initialBars,
        isLockedHandsFree = lockedHandsFree,
      )

    amplitudeJob?.cancel()
    amplitudeJob =
      viewModelScope.launch {
        val rolling = initialBars.toMutableList()
        while (isActive && recorder.isRecording) {
          val amp = recorder.sampleNormalizedAmplitude()
          rolling.removeAt(0)
          rolling.add(amp)
          val current = recordingState.value
          val locked = (current as? RecordingUiState.Recording)?.isLockedHandsFree ?: lockedHandsFree
          recordingState.value =
            RecordingUiState.Recording(
              elapsedMs = recorder.elapsedMillis(),
              amplitudes = rolling.toList(),
              isLockedHandsFree = locked,
            )
          delay(65L)
        }
      }
  }

  fun cancelRecording() {
    holdSessionJob?.cancel()
    holdSessionJob = null
    dynamicSessionJob?.cancel()
    dynamicSessionJob = null
    stopDispatchJob?.cancel()
    stopDispatchJob = null
    amplitudeJob?.cancel()
    amplitudeJob = null
    recorder.cancelRecording()
    recordingState.value = RecordingUiState.Idle
    bannerState.value = "Voice recording cancelled." to false
  }

  fun stopAndSendRecording(onComplete: (Boolean) -> Unit = {}) {
    // Detach (don't cancel mid-flight): the hold session itself may be the caller.
    holdSessionJob.also { holdSessionJob = null }?.cancel()
    dynamicSessionJob?.cancel()
    dynamicSessionJob = null
    if (!recorder.isRecording) {
      recordingState.value = RecordingUiState.Idle
      onComplete(false)
      return
    }
    if (stopDispatchJob?.isActive == true) return

    stopDispatchJob =
      viewModelScope.launch {
        val remainingMs = recorder.remainingMinDurationMillis(minDurationMs = 650L)
        recordingState.value = RecordingUiState.Sending
        if (remainingMs > 0L) {
          delay(remainingMs)
        }

        val elapsedSec = ((recorder.elapsedMillis() / 1000L).toInt()).coerceAtLeast(1)
        amplitudeJob?.cancel()
        amplitudeJob = null

        val prefs = livePreferences()
        // MediaRecorder.stop() finalizes the MP4 container: it can block for a while, so not on the main thread.
        val recordedAudio = withContext(Dispatchers.IO) { recorder.stopRecording() }
        if (recordedAudio == null) {
          recordingState.value = RecordingUiState.Idle
          EyesFreeFeedbackManager.playErrorCue(getApplication(), prefs.eyesFreeAudioCues)
          bannerState.value = "Recording failed to save audio." to true
          onComplete(false)
          return@launch
        }

        val contact = liveContact(prefs)
        if (contact == null) {
          recordedAudio.file.delete()
          recordingState.value = RecordingUiState.Idle
          EyesFreeFeedbackManager.playErrorCue(getApplication(), prefs.eyesFreeAudioCues)
          bannerState.value = "No target contact pinned." to true
          onComplete(false)
          return@launch
        }

        val autoSendEnabled = PingAutoSendAccessibilityService.isEnabled(getApplication())

        val dispatchResult =
          WhatsAppDispatcher.sendWhatsAppAudio(
            context = getApplication(),
            phoneNumber = contact.phoneNumber,
            audioFile = recordedAudio.file,
            preferredFlavor = prefs.preferredFlavor,
            isAutoSendServiceEnabled = autoSendEnabled,
            boomerangReturn = prefs.boomerangReturnEnabled,
            mimeType = recordedAudio.mimeType,
          )

        recordingState.value = RecordingUiState.Idle

        val success =
          when (dispatchResult) {
            is DispatchResult.AudioDispatched -> {
              if (!dispatchResult.autoSendArmed) {
                EyesFreeFeedbackManager.playSentCue(getApplication(), prefs.eyesFreeAudioCues)
              }
              val status =
                when {
                  dispatchResult.autoSendArmed -> "Auto-sending ${elapsedSec}s audio"
                  dispatchResult.usedChooserFallback -> "Choose app to send ${elapsedSec}s audio"
                  else -> "Prepared ${elapsedSec}s audio in chat"
                }
              logAction(
                type = PingActionType.AUDIO_SENT,
                contactName = contact.displayName,
                durationSeconds = elapsedSec,
                statusLabel = status,
              )
              bannerState.value = status to false
              true
            }
            is DispatchResult.Error -> {
              EyesFreeFeedbackManager.playErrorCue(getApplication(), prefs.eyesFreeAudioCues)
              bannerState.value = dispatchResult.message to true
              false
            }
            else -> false
          }
        onComplete(success)
      }
  }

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

  companion object {
    /** How long the hotkey must stay down, after the assistant fires, to count as a hold. */
    const val HOLD_GRACE_MS = 350L
    private val COPY_KINDS = setOf(com.example.context.ScreenEntity.Kind.CBU, com.example.context.ScreenEntity.Kind.ALIAS,
      com.example.context.ScreenEntity.Kind.EMAIL)
  }
}
