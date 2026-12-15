package com.example.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.phone.*
import com.example.ui.RequestRoutingCoordinator.Outcome
import com.example.speech.AudioTranscriber
import com.example.speech.TranscriptionException
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceLatencyStage
import com.example.context.SharedTextContext
import com.example.data.AssistantActivationMode
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.data.LearnedPhraseStore
import com.example.data.PhraseVoiceCommand
import com.example.data.PhraseVoiceCommands
import com.example.data.FloatingPillMode
import com.example.data.OrbHoldBehavior
import com.example.data.VoiceRecordingMode
import com.example.data.VolumeKeyTrigger
import com.example.data.WhatsAppFlavor
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/** «Corregí el texto y envialo.»: the line after a touch on the phrase heard (1.44.0). */
internal const val HEARD_EDIT_STATUS = "Corregí el texto y envialo."
internal const val MUSIC_REJECT_STATUS = "Corregí el nombre y envialo. Si lo mandás igual, te muestro otras opciones."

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
  /** Never read on the main thread through DataStore: the cached value, or a suspension during a cold start. */
  private val preferencesCache = com.example.data.AssistantPreferencesCache.of(application)

  /**
   * The saved preferences now, for a user action. [uiState] only follows DataStore while the home screen collects
   * it (and starts from defaults), so reading it from the floating panel or right after launch gave stale prefs.
   */
  private fun livePreferences(): AssistantPreferences = preferencesCache.current ?: uiState.value.preferences

  private val transcription = PanelTranscription(application, audioDispatcher, audioTranscriber, geminiTranscriber,
    liveTranscriber, transcriptionBreaker, geminiTranscriptionBreaker, learnedPhrases, ::livePreferences, monotonicClock) { status ->
    if (transcribingAudio) floatingState.value = floatingState.value.copy(status = status)
  }
  internal var localTranscriber by transcription::localTranscriber
  internal var networkAvailable by transcription::networkAvailable
  internal var geminiTranscriptionConfigured by transcription::geminiTranscriptionConfigured
  private val vocabularyHints get() = transcription.vocabularyHints
  private val liveTranscription get() = transcription.live

  /** The request in progress came from the local recognizer: confidence rules and metrics apply. */
  private var localRequest: com.example.speech.Transcription? = null
  /** The request in progress came from the local recognizer without Internet: nothing remote is tried. */
  private var offlinePipeline = false
  /** A command waiting for the confirmation that [com.example.speech.LocalTranscriptionPolicy] asked for. */
  private var localCheckCommand: PhoneCommand? = null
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
  private val dictationController = transcription.dictation(viewModelScope, floatingCapture, monotonicClock)
  val dictation: StateFlow<com.example.speech.DictationController.State> = dictationController.state
  fun toggleDictation() = dictationDelivery.toggle(::discardFloatingCapture, answerSpeech::stop)

  /** 1.86.0: an order from the pill's pencil waiting for Insto Main ([DictationHandoff]). */
  val dictationHandoff: StateFlow<DictationHandoff.Order?> get() = dictationDelivery.handoff.pending
  fun receiveDictationHandoff(order: DictationHandoff.Order) = dictationDelivery.handoff.arrive(order)
  fun consumeDictationHandoff(microphoneAllowed: Boolean) =
    dictationDelivery.consumeHandoff(microphoneAllowed, ::discardFloatingCapture, answerSpeech::stop)
  fun dictationPermissionResult(granted: Boolean) =
    dictationDelivery.afterPermission(granted, ::discardFloatingCapture, answerSpeech::stop)
  fun dictationHandoffFailed() = dictationDelivery.handoffFailed()

  /** «Cerrar» or «Descartar» on the dictation: its text goes. */
  fun closeDictation() { dictationDelivery.clear(); dictationController.close() }

  /** «Editar», saved: the finished dictation's text as the person left it. */
  fun editDictation(text: String) = dictationController.edit(text)

  /** «IA»: the finished dictation reworked following [instruction] (Gemini, then Groq). */
  fun rewriteDictation(instruction: String) = dictationController.rewrite(instruction)

  /** «Deshacer»: the dictation's text before the last edit or «IA». */
  fun undoDictation() = dictationController.undo()

  private val dictationDelivery = PanelDictationDelivery(application, viewModelScope, floatingSession, floatingState,
    dictationController, { phoneParser.parse(it) }, { notesPanel.saveNote(it) }, { instinctChat.deliverText(FloatingMode.IDLE, it) },
    { runPhoneCommand(it) }, homeRecording = { home.recordingUi.value.let { it !is RecordingUiState.Idle && it !is RecordingUiState.Sending } })

  fun chooseDictationDestination(destination: com.example.speech.DictationController.Destination) {
    if (destination != com.example.speech.DictationController.Destination.COPY &&
      destination != com.example.speech.DictationController.Destination.SEND && !beginStructured()) {
      floatingState.value = floatingState.value.copy(error = structuredBlock() ?: "Terminá lo que está en curso primero.", status = null)
      return
    }
    dictationDelivery.choose(destination)
  }

  /** A voice request from the end of its capture to its transcript ([VoiceRequestProcessor]); the router stays here. */
  private val voiceRequests = VoiceRequestProcessor(floatingSession, liveTranscription, transcription.files, latencies,
    floatingState, monotonicClock, { geminiTranscriptionConfigured() }, { transcriptionHealthObserver })
  private var floatingJob: Job? by floatingSession::job
  private val sessions get() = floatingSession.lifecycle
  private val floatingGeneration: Long get() = floatingSession.generation
  private val executionScope = com.example.BackgroundScope.scope.let { process ->
    if (audioDispatcher === Dispatchers.IO) process
    else kotlinx.coroutines.CoroutineScope(process.coroutineContext + audioDispatcher)
  }
  private val executionLedger = com.example.session.ActionExecutionLedger()
  private val actionExecution by lazy {
    ActionExecutionCoordinator(application, viewModelScope, executionScope, executionLedger, execute = { call ->
      val request = call.request
      phoneExecutor.execute(request.command, request.confirmed, executionId = call.executionId,
        foreground = call.foreground, healthSession = request.session, reservation = call.reservation,
        canLaunch = call.canLaunch, temporaryEdit = request.temporaryEdit, timerEdit = request.timerEdit)
    }, readBeforeDispatch = actionResults::probe, clock = monotonicClock, recordLatency = ::recordAssistantLatency)
  }
  /** The result card, its check off the main thread and its «Deshacer» ([PanelActionResults]). */
  private val actionResults = PanelActionResults(application, viewModelScope, generation = { floatingGeneration },
    card = { floatingState.value.resultCard }, show = { floatingState.value = floatingState.value.copy(resultCard = it) },
    io = audioDispatcher, history = executionScope, recordLatency = ::recordAssistantLatency,
    redispatch = { command, reservation -> phoneExecutor.execute(command, reservation = reservation) },
    lastDispatch = executionLedger::lastState, trace = { traceFor() })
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

  private val floatingPrefs: AssistantPreferences? get() = setup.preferences

  /** «Mantener para confirmar» (1.49.0): the switch of Ajustes (on until the preferences are read) and the policy. */
  private fun holdFor(commands: List<PhoneCommand>): Boolean =
    floatingPrefs?.confirmHold != false && com.example.phone.ConfirmHoldPolicy.requiresHold(commands)
  private var pendingFloatingAudio: RecordedAudio? by floatingSession::pendingAudio
  private var pendingTranscript: String? by floatingSession::pendingTranscript
  private var transcribingAudio: Boolean by floatingSession::transcribing
  private var decidingRequest: Boolean by floatingSession::deciding
  private var floatingPaused: Boolean by floatingSession::paused

  fun resumeFloatingAssistant() { floatingPaused = false }

  /** Tests: the code each remote transcription reports to the Centro de salud (ai.transcription). */
  internal var transcriptionHealthObserver: ((HealthCode) -> Unit)? = null
  private val shortcutEngine = AndroidShortcutEngine.of(application)
  private val phoneParser = shortcutEngine.parser()
  /**
   * 1.72.0: Live's final text read by the local parser while the person is still in the trailing silence
   * ([com.example.phone.LocalPreinterpretation]). Valid for the same shortcuts, routines and minute the parser reads.
   */
  private val preinterpretation = com.example.phone.LocalPreinterpretation(phoneParser::parse,
    validity = { Triple(shortcutEngine.state.value.entries, com.example.phone.RoutineVoice.names, System.currentTimeMillis() / 60_000) })
  private val capturePanel = PanelCapture(viewModelScope, floatingSession, liveTranscription, preinterpretation,
    floatingState, floatingLevel, speculationGate, transcription.files, monotonicClock, ::recordAssistantLatency)
  private val routingSettings = com.example.data.AssistantRoutingSettings(application)
  private val requestRouting = RequestRoutingCoordinator(phoneParser, preinterpretation, routingSettings::weather, correctable)
  private val continuation = RequestContinuation(phoneParser, hybridRouter, { shortcutEngine.state.value.entries })
  /** Replacements taught from «Lo que no entendí»: the whole phrase said becomes the person's own text. */
  private val phraseRewrites = com.example.data.PhraseRewriteStore(application)
  private fun rewritten(text: String): String = runCatching { phraseRewrites.rewrite(text) }.getOrNull() ?: text
  /** Answers read aloud (1.39.0, [com.example.speech.AnswerSpeech]); the Centro de salud reads its reply as before. */
  private val answerSpeech = com.example.speech.AnswerSpeech(application, viewModelScope,
    mode = { floatingPrefs?.answerSpeech ?: com.example.speech.AnswerSpeechMode.PRIVATE },
    microphone = { floatingState.value.mode == FloatingMode.LISTENING || floatingState.value.mode == FloatingMode.RECORDING })
  /** What came last was a message, a call, Instinct or a shared text: no follow-up listening after it (1.40.0). */
  private var followUpExcluded = false
  private val panelLocal = PanelLocalAnswers(floatingSession, floatingState, phoneParser, answerSpeech) {
    followUpExcluded = true
  }
  private val panelPhrases = PanelPhraseRequests(application, learnedPhrases, phoneParser, floatingSession, floatingState,
    ::retainDecisionRequest)
  private val spokenRepeat = SpokenActionRepeat(application, viewModelScope, floatingSession, floatingState)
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
        floatingSession.stopCapture()
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, amplitude = 0f, followUp = false)
      }
      override fun asking() = continuation.clarification != null || continuation.draft != null ||
        floatingState.value.contactOptions.isNotEmpty() || notesPanel.waiting
      override fun excluded() = followUpExcluded
      override fun panelOpen() = !floatingPaused
    })
  }
  private val chains: ChainCoordinator by lazy {
    ChainCoordinator(application, viewModelScope, phoneExecutor, floatingSession, floatingState,
      ::parseLocalPart, ::endRepeat, { info.queryArrival(it) }, ::demonstratedSteps, { floatingPrefs?.confirmHold != false }, { traceFor() })
  }
  private val routinePanel by lazy {
    RoutinePanel(application, viewModelScope, floatingSession, floatingState, phoneParser::parse,
      learned = { learnedPhrases.lookup(InterpretationRequest(it)) != null })
  }
  private val untilPanel by lazy {
    UntilPanel(application, viewModelScope, floatingSession, floatingState, { runPhoneCommand(it) }, ::endRepeat)
  }

  private suspend fun parseLocalPart(text: String): Pair<PhoneRoute, Boolean> =
    learnedPhrases.lookup(InterpretationRequest(text))
      ?.let { PhoneRoute.Local(it) to true } ?: (phoneParser.parse(text) to false)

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
  private val notesPanel: NotesPanel by lazy {
    NotesPanel(application, viewModelScope, floatingSession, floatingState,
      { answerSpeech.answer(it, onDone = followUps::afterSpoken) }, { runPhoneCommand(it) }, { chains.tryChain(it) },
      ::parseLocalPart, { followUps.remember(FollowUpContext.list(it, System.currentTimeMillis())) })
  }
  private val contactMemory: ContactMemoryPanel by lazy {
    ContactMemoryPanel(application, viewModelScope, floatingSession, floatingState, { runPhoneCommand(it) }) {
      confirmation = null
      confirmations.source = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
    }
  }
  fun consumeSettingsRequest(expected: String) = panelLocal.consumeSettings(expected)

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
      override fun keepPending() = pendingRequests.persist(GeminiCoordinator.OFFLINE_MESSAGE)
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

  fun consumeCatalogRequest(expected: String) = panelLocal.consumeCatalog(expected)

  private val composer by lazy {
    PanelComposer(application, viewModelScope, audioDispatcher, floatingSession, floatingState, ::enterFloatingTextMode)
  }
  fun prefillFloatingText(text: String) = composer.prefill(text)
  fun prefillFloatingText(text: String, requestFocus: Boolean) = composer.prefill(text, requestFocus)
  fun consumeTextFocusRequest(id: Long) = composer.consumeFocus(id)
  private fun prefillRejected(text: String) = composer.prefillRejected(text)

  fun editHeardPhrase(text: String): Boolean {
    val state = floatingState.value
    if (text.isBlank() || state.mode == FloatingMode.LISTENING || state.mode == FloatingMode.RECORDING) return false
    if (state.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return false
    val waiting = confirmation != null || continuation.draft != null || continuation.clarification != null || activeWorkflow()?.confirmed == false ||
      state.contactOptions.isNotEmpty() || state.appOptions.isNotEmpty() || state.repeatOptions.isNotEmpty() ||
      pendingReminder != null || destinationChoice.pending != null
    if (waiting) cancelWorkflowState()
    answerSpeech.stop()
    fixPanel.drop()
    enterFloatingTextMode()
    composer.showCorrection(text)
    return true
  }

  fun rememberWord(word: String) = transcription.remember(word, viewModelScope) { status ->
    floatingState.value = floatingState.value.copy(status = status)
  }

  fun refreshExamples(learned: List<String>, shown: List<String>) = composer.refreshExamples(learned, shown, nowPanel.loadState.value)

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
  private val habits: HabitSuggestionsPanel by lazy {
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
  private val missed = MissedRequestsRecorder(application, viewModelScope, floatingState) { continuation.clarification }
  private val interpreter = PanelInterpreter(application, hybridRouter, structuredExtractor, groqFallback,
    learnedPhrases, operationalContext, phoneParser, shortcutEngine, { !offlinePipeline }, speculationGate, monotonicClock,
    { missed.missedOrigin() }, { missed.keepAiOutcomes(it) })
  /** The destination card of a request that is not a phone action (1.83.0, [PanelDestinationChoice]). */
  private val destinationChoice by lazy { PanelDestinationChoice(application, floatingSession, floatingState) }

  /** «Recordame … cuando …» (1.38.0): the draft, its answer and the list ([ReminderPanel]). */
  private val reminders = ReminderPanel(application, viewModelScope, floatingSession, floatingState)
  /** «Recordame … cuando …» waiting for «Guardar» (1.38.0); in memory only, gone with the request. */
  private val pendingReminder: com.example.phone.UserReminderDraft? get() = reminders.pendingReminder
  /** The voice correction being run (1.38.0): its result card shows the change instead of the plain result. */
  private var pendingCorrection: com.example.phone.ActionCorrection? = null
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
    override fun forgetLearning() { interpreter.clearLearning() }
    override fun prepareProposalRun() { routedRequestText = ""; retryLocalCommand = null; retryLocalText = null }
    override fun previewWorkflow(commands: List<PhoneCommand>) = this@MainViewModel.previewWorkflow(commands)
    override fun runPhoneCommand(command: PhoneCommand) = this@MainViewModel.runPhoneCommand(command)
    override fun startConfirmedWorkflow(commands: List<PhoneCommand>) {
      previewWorkflow(commands)
      if (activeWorkflow()?.confirmed == false) {
        if (!plans.confirm()) { retainDecisionRequest("No se pudo guardar el plan. No se ejecutó ninguna acción."); return }
        advanceWorkflow()
      }
    }
    override fun retainDecisionRequest(message: String) = this@MainViewModel.retainDecisionRequest(message)
    override fun confirmHoldEnabled() = floatingPrefs?.confirmHold != false
  })
  private val confirmations = PanelConfirmations(viewModelScope, floatingSession, floatingState)

  private fun beginRequestWithQuery(initial: com.example.session.SessionState): Long {
    val previous = floatingGeneration
    // A spoken answer to the destination card is a new capture: the card's request moves with it (1.83.0).
    return confirmations.begin(initial).also { prompts.carryChoices(previous); destinationChoice.carry(previous, it) }
  }
  /** The screenshot and the file attachment before they are sent ([ScreenshotAttachments]). */
  private val screenshots = ScreenshotAttachments(application, floatingSession, floatingState) { enterFloatingTextMode() }
  private val plans by lazy {
    PanelWorkflows(application, floatingState, shortcutEngine::summary, { phoneExecutor.matchingApps(it).isNotEmpty() })
  }
  private val workflow get() = plans.runner
  private val workflowLoadError get() = plans.loadError
  private fun activeWorkflow() = plans.active()
  private fun syncWorkflow() = plans.render(confirmation, ::holdFor)
  private fun previewWorkflow(commands: List<PhoneCommand>) {
    val failure = plans.prepare(commands)
    if (failure != null) { retainDecisionRequest(failure); return }
    continuation.seedPlan(commands)
    retainLocalAudio = true
    syncWorkflow()
  }

  fun continueFloatingWorkflow() = followWorkflow(plans.continueCurrent())

  fun retryFloatingWorkflow() = followWorkflow(plans.retry { !executionLedger.needsReconfirmation(it) })

  private fun followWorkflow(next: PanelWorkflows.Progress) {
    when (next) {
      PanelWorkflows.Progress.None -> Unit
      PanelWorkflows.Progress.Advance -> advanceWorkflow()
      PanelWorkflows.Progress.Finished -> finishWorkflow()
      PanelWorkflows.Progress.Pending -> syncWorkflow()
      is PanelWorkflows.Progress.Refused -> retainDecisionRequest(next.message)
    }
  }

  /** The person cancelled (a button, «cancelar», «no lo hagas»). */
  fun cancelFloatingWorkflow() {
    // «Lo que no entendí»: a clarification the person gave up on, or a model's proposal they discarded.
    continuation.request?.first?.takeIf { continuation.clarification != null || continuation.draft != null }?.let {
      noteMissed(it, com.example.phone.MissedRequests.Ending.CLARIFICATION_CANCELLED, null)
    } ?: interpreter.preview?.takeIf { confirmation != null || activeWorkflow()?.confirmed == false }?.let { request ->
      noteMissed(request.text, com.example.phone.MissedRequests.Ending.PROPOSAL_DISCARDED, null,
        proposal = confirmation?.let(PhoneCommandCodec::summary) ?: "un pedido de varios pasos")
    }
    cancelWorkflowState()
  }

  /** Ends what is pending without counting it as a cancellation of the person (a failed check, a rectification). */
  private fun cancelWorkflowState() {
    dictationDelivery.clear()
    interpreter.abandoned()
    clearScreenshot()
    interpreter.clearLearning()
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
    floatingSession.interrupt(discardAudio = false)
    dropDestinationCard(PanelDestinationChoice.Drop.CANCELLED)
    cancelWeatherRequest()
    val saved = cancelWorkflowPlan()
    continuation.clear(); confirmations.clear()
    confirmation = null; prompts.cameraCommand = null; prompts.contactsCommand = null; prompts.notificationsCommand = null; calendarQuery = null
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsConfirmation = false, confirmHold = false, instinctChoice = null,
      appOptions = emptyList(), contactOptions = emptyList(), repeatOptions = emptyList(), needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false, needsWeatherLocation = false,
      status = if (hadWorkflow) "Se detuvieron los pasos pendientes. Los ya realizados no se revierten." else "Pedido cancelado.",
      error = if (saved) null else "No se pudo guardar la cancelación. Revisá la secuencia antes de retomarla.")
    syncWorkflow()
  }

  private fun cancelWorkflowPlan() = plans.cancel()

  private fun advanceWorkflow(learning: InterpretationRequest? = null) {
    val command = try {
      workflow.next()
    } catch (_: Exception) {
      retainDecisionRequest("No se pudo guardar el progreso. Revisá la app antes de continuar.")
      return
    }
    syncWorkflow()
    if (command != null) runPhoneCommand(command, learning = learning)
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
    continuation.clear()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
      status = "Secuencia finalizada. Las entregas a otras apps se revisan allí.",
      phoneActionCompletion = "Secuencia finalizada.")
    syncWorkflow()
  }
  private var confirmation: PhoneCommand? = null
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
    traceRequest = com.example.phone.ActionTrace.request(null, com.example.phone.ActionTrace.Resolver.REPEAT, floatingGeneration)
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
   * 1.62.0: «Avisale a X que llego» and what a result teaches, out of [showActionResult] ([ActionResultFlow]).
   */
  private val resultFlow: ActionResultFlow by lazy {
    ActionResultFlow(getApplication(), viewModelScope, proposals, operationalContext, correctable, object : ActionResultFlow.Host {
      override fun reviewArrival(command: PhoneCommand.Arrival) = info.queryArrival(command)
      override fun retainDecisionRequest(message: String) = this@MainViewModel.retainDecisionRequest(message)
      override fun runPhoneCommand(command: PhoneCommand, confirmed: Boolean) = this@MainViewModel.runPhoneCommand(command, confirmed)
      override fun runStructured(command: PhoneCommand) { this@MainViewModel.runStructured(command) }
      override fun runChain(steps: List<PhoneCommand>) { if (beginStructured()) chains.runSteps(steps) }
      override val localRequest: Boolean get() = this@MainViewModel.localRequest != null
      override fun saveConfirmed(learning: InterpretationRequest, command: PhoneCommand, result: com.example.phone.PhoneActionResult) =
        learnedPhrases.saveConfirmed(learning, command, result)
      override fun aiExecuted(command: PhoneCommand, result: com.example.phone.PhoneActionResult) {
        aiLearn.consider(interpreter.executed(command, result))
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
    confirmation = activeWorkflow() != null || confirmation != null || destinationChoice.pending != null || continuation.draft != null ||
      continuation.clarification != null || state.needsConfirmation || state.repeatOptions.isNotEmpty(),
    audio = pendingFloatingAudio != null || state.mode == FloatingMode.AUDIO_READY,
    draft = state.text.isNotBlank() || state.attachment != null || state.screenshotSelected,
    busy = floatingBusy(state),
  )

  /** A new request for a structured command: nothing pending is lost (false while the panel is busy). */
  private fun beginStructured(): Boolean {
    if (structuredBusy() != null) return false
    dropUnlock()
    dropDestinationCard()
    sessions.begin(com.example.session.SessionState.INTERPRETING)
    clearResultCard()
    floatingPaused = false
    localRequest = null; offlinePipeline = false
    routedRequestText = ""
    floatingState.value = floatingState.value.copy(answer = null, error = null, status = null, instinctChoice = null,
      needsConfirmation = false, confirmHold = false, transcript = null,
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
    confirmations.review(command)
    floatingState.value = floatingState.value.copy(needsConfirmation = true, confirmHold = holdFor(listOf(command)), mode = FloatingMode.IDLE,
      status = "$note: ${runCatching { shortcutEngine.summary(command) }.getOrDefault(PanelHistoryPolicy.name(command))}.")
    return true
  }

  /** The history's taps ([HistoryActions]); a run starts here, through [runStructured]. */
  private val history = HistoryActions(application, viewModelScope, audioDispatcher, floatingSession, floatingState,
    recentActions, actionResults, proposals, object : HistoryActions.Host {
      override fun structuredBlock() = this@MainViewModel.structuredBlock()
      override var structuredStarting: Boolean
        get() = this@MainViewModel.structuredStarting
        set(value) { this@MainViewModel.structuredStarting = value }
      override var confirmationSource: Pair<Long, suspend () -> Boolean>?
        get() = confirmations.source
        set(value) { confirmations.source = value }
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

  private var retainLocalAudio = false
  /**
   * A background action is running for the current request: its result, not the route that dispatched it, decides
   * whether the recording stays («Enviar audio», retry) or goes ([showActionResult]).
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
    if (dictationDelivery.rejectsConfirmation(accept, confirmation)) {
      confirmation = null
      confirmations.clearReview()
      return
    }
    if (chains.resolve(accept)) return
    if (notesPanel.resolveClear(accept)) return
    if (routinePanel.resolveDelete(accept)) return
    confirmations.verify(accept, apply = { applyFloatingConfirmation(it, onDispatched) }) {
      if (activeWorkflow()?.confirmed == false) cancelWorkflowState()
      confirmation = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
      retainDecisionRequest("La acción original ya no está disponible. Volvé a elegirla.")
    }
  }

  private fun applyFloatingConfirmation(accept: Boolean, onDispatched: () -> Unit) {
    clearScreenshot()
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
    val learning = interpreter.preview
    interpreter.preview = null
    if (activeWorkflow()?.confirmed == false) {
      if (plans.invalidated) { retainDecisionRequest("El pedido cambió. Enviá la corrección y revisá el nuevo plan antes de confirmar."); return }
      continuation.draft = null
      if (accept) {
        if (!plans.confirm()) { retainDecisionRequest("No se pudo guardar el plan. No se ejecutó ninguna acción."); return }
        advanceWorkflow(learning)
      } else {
        learning?.let { noteMissed(it.text, com.example.phone.MissedRequests.Ending.PROPOSAL_DISCARDED, null, proposal = "un pedido de varios pasos") }
        cancelFloatingWorkflow()
      }
      return
    }
    val command = confirmation ?: return
    interpreter.learnedConfirmation = false
    confirmation = null
    val replay = confirmations.takeReplay(command, accept)
    if (replay is PanelConfirmations.Replay.Stale) return
    val parent = (replay as? PanelConfirmations.Replay.Ready)?.parent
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

  private val prompts by lazy {
    PanelActionPrompts(floatingSession, floatingState, { runPhoneCommand(it) }, { info.onFloatingCalendarPermission(it) },
      { info.onFloatingWeatherPermission() }, { option, pending -> contactMemory.chosen(option, pending) })
  }

  fun chooseFloatingApp(option: AppOption) = prompts.chooseFloatingApp(option)
  internal fun claimMicrophonePermission(owner: String) = prompts.claimMicrophonePermission(owner)
  internal fun consumeMicrophonePermission(owner: String, token: String) = prompts.consumeMicrophonePermission(owner, token)
  internal fun claimSurfacePermission(kind: SurfacePermission, owner: String) = prompts.claimSurfacePermission(kind, owner)
  internal fun completeSurfacePermission(kind: SurfacePermission, owner: String, token: String, granted: Boolean) = prompts.completeSurfacePermission(kind, owner, token, granted)
  internal fun abandonSurfacePermissions(owner: String) = prompts.abandonSurfacePermissions(owner)
  internal fun surfaceDialogOpen() = prompts.surfaceDialogOpen()
  fun onFloatingCameraPermission(granted: Boolean) = prompts.onFloatingCameraPermission(granted)
  fun onFloatingNotificationsPermission(granted: Boolean) = prompts.onFloatingNotificationsPermission(granted)
  fun onFloatingContactsPermission(granted: Boolean) = prompts.onFloatingContactsPermission(granted)
  fun chooseFloatingContact(option: ContactOption) = prompts.chooseFloatingContact(option)

  /**
   * 1.57.0: un pedido de música hablado presta su audio original a la resolución de Spotify, que puede escucharlo una
   * segunda vez si el nombre no se resolvió ([com.example.phone.MusicAudio]). Un enlace duro (o una copia) en la caché
   * privada, atado a este pedido y esta sesión; cualquier otro pedido lo retira. Un pedido escrito no presta nada.
   */
  private fun lendMusicAudio(session: Long, command: PhoneCommand) {
    val music = command as? PhoneCommand.MusicSearch
    val audio = pendingFloatingAudio?.file
    val rehearer = transcription.musicRehearer
    val app = getApplication<Application>()
    if (music == null || audio == null || rehearer == null || !com.example.phone.MusicRecognitionSettings.read(app).rehear) {
      com.example.phone.MusicAudio.revoke()
      return
    }
    com.example.phone.MusicAudio.offer(session, music, audio, java.io.File(app.cacheDir, "music-rehear"), rehearer) { from, to ->
      runCatching { android.system.Os.link(from.absolutePath, to.absolutePath); true }.getOrDefault(false)
    }
  }

  /**
   * «¿Por qué?» (1.63.0): the request's text and who resolved it. 1.71.0: one [com.example.phone.ActionTrace.Request]
   * per request, with its own id and session; the history's tickets get it explicitly, only for that same session.
   */
  @Volatile private var traceRequest: com.example.phone.ActionTrace.Request? = null

  /** The current session's request trace, for a ticket of [session]; null for any other session. */
  private fun traceFor(session: Long = floatingGeneration): com.example.phone.ActionTrace.Trace? = traceRequest?.forSession(session)

  private fun runPhoneCommand(command: PhoneCommand, confirmed: Boolean = false, learning: InterpretationRequest? = null) {
    // A command reached without a request of this session (a card, a choice) is its own request, resolved on the phone.
    val request = traceRequest?.takeIf { it.session == floatingGeneration }
      ?: com.example.phone.ActionTrace.request(null, com.example.phone.ActionTrace.Resolver.PHONE, floatingGeneration)
    traceRequest = if (learning != null) request.resolvedBy(com.example.phone.ActionTrace.Resolver.AI) else request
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
      routinePanel.runConfigured(command.argument.orEmpty(), { chains.runSteps(it) }, ::previewWorkflow, ::retainDecisionRequest)
      return
    }
    val session = floatingGeneration
    if (!sessions.canExecute(session)) return
    val active = activeWorkflow()
    val dispatch = ActionExecutionCoordinator.Request(session, command, confirmed, workflow.takeIf { active != null },
      recordHistory = active == null && proposals.proposalCommand == null, trace = traceFor(session),
      temporaryEdit = temporaryEditFor(command), timerEdit = timerEditFor(command))
    actionExecution.run(dispatch, onAdmitted = {
      lendMusicAudio(session, command)
      beginAction(session)
    }, isCurrent = { sessions.isCurrent(session) }, canLaunch = { sessions.isCurrent(session) && !floatingPaused }) { update ->
      when (update) {
        is ActionExecutionCoordinator.Update.Waiting -> {
          if (update.keepAudio) {
            retainLocalAudio = true
            audioAwaitsAction = true
          }
          floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
        }
        is ActionExecutionCoordinator.Update.Pending -> {
          audioAwaitsAction = false
          retainDecisionRequest(update.reason)
          if (update.refreshWorkflow) syncWorkflow()
        }
        is ActionExecutionCoordinator.Update.Completed -> showActionResult(command, confirmed, learning, update)
      }
    }
  }

  private fun beginAction(session: Long): Boolean {
    if (!sessions.transition(session, com.example.session.SessionState.EXECUTING)) return false
    continuation.request = null
    continuation.clarification = null
    confirmation = null
    prompts.cameraCommand = null
    prompts.contactsCommand = null
    prompts.notificationsCommand = null
    return true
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
    if (plans.discardFinished()) syncWorkflow()
  }

  /** «Deshacer» on the result card: once, within its window, through the journal and the same verifier. */
  fun undoFloatingResult() { if (!chains.undo()) actionResults.undo() }

  fun chooseHabit(suggestion: HabitSuggestions.Suggestion) =
    habits.choose(suggestion, floatingState, { structuredBusy() == null }, { runStructured(it) },
      { reviewStructured(it, "Sugerencia según tus hábitos") }, { briefings.answer(BriefingDay.TODAY) })

  fun snoozeHabit(suggestion: HabitSuggestions.Suggestion) = habits.snoozeSuggestion(suggestion, repository::muteHabitSuggestion)
  fun muteHabit(suggestion: HabitSuggestions.Suggestion) = habits.muteSuggestion(suggestion, repository::muteHabitSuggestion)

  /** «¿La próxima vez lo hago sin IA?» (1.40.0). */
  private val aiLearn by lazy {
    AiLearnOffers(application, viewModelScope, learnedPhrases, floatingState) {
      floatingState.value.sourceContext != null || chains.owns(floatingState.value.resultCard)
    }
  }

  init {
    // Declared after [aiLearn] so its delegate exists when the first state arrives.
    viewModelScope.launch { floatingState.collect { aiLearn.observe(it) } }
  }

  fun learnFromAi() { aiLearn.accept() }
  fun neverLearnFromAi() { aiLearn.never() }

  /** A touch on the answer or result card cuts the reading aloud, and a follow-up listening (1.40.0). */
  fun stopAnswerSpeech() { answerSpeech.stop(); followUps.touched() }

  private fun showActionResult(command: PhoneCommand, confirmed: Boolean, learning: InterpretationRequest?,
    completion: ActionExecutionCoordinator.Update.Completed) {
    val result = completion.result
    val inWorkflow = completion.inWorkflow
    if (learning != null && result.confirmation == command) interpreter.preview = learning
    resultFlow.arrivalResult(command, result)
    resultFlow.learn(command, result, learning)
    // A message, a call, a file: no follow-up listening after it (1.40.0). A choice still pending is a question.
    if (result.confirmation == null && result.outcome != PhoneActionOutcome.NEEDS_INPUT)
      followUpExcluded = !com.example.speech.AnswerSpeechContent.speakable(command)
    interpreter.recordPattern(command, result, inWorkflow)
    val attribution = resultFlow.attribute(command, result, inWorkflow)
    val correction = pendingCorrection?.takeIf { it.command == command }
    if (result.confirmation == null) pendingCorrection = null
    confirmation = result.confirmation
    if (result.needsCamera) prompts.cameraCommand = command
    if (result.needsContacts) prompts.contactsCommand = command
    if (result.needsNotifications) prompts.notificationsCommand = command
    prompts.appChoiceCommand = command.takeIf {result.appOptions.isNotEmpty()}
    prompts.contactChoiceCommand = (result.pendingCommand ?: command).takeIf {result.contactOptions.isNotEmpty()}
    retainLocalAudio = result.retainRequest
    // A background action's recording was kept until now: a result that does not keep the request lets it go.
    if (audioAwaitsAction) {
      audioAwaitsAction = false
      if (!result.retainRequest) floatingSession.discardPending()
    }
    retryLocalCommand = if (result.retainRequest) command to confirmed else null
    retryLocalText = if (result.retainRequest) routedRequestText else null
    val card = if (inWorkflow) null else actionResults.present(command, result,
      record = completion.history == null && !attribution.fromAgent,
      reservation = completion.reservation,
      afterVerification = attribution.reportVerified ?: missedMusic(command, routedRequestText),
      correction = correction)
    prompts.showResult(result, inWorkflow, notesPanel.decorate(card?.card), holdFor(listOfNotNull(result.confirmation)))
    if (!inWorkflow) contactMemory.offered(result.rechoose, if (result.rechoose != null) result.pendingCommand ?: command else null)
    resultFlow.remember(command, result, inWorkflow, attribution, completion.history?.id ?: card?.historyId)
    sessions.transition(floatingGeneration, completion.sessionState)
    if (inWorkflow) syncWorkflow()
    when (completion.workflowProgress) {
      ActionExecutionCoordinator.WorkflowProgress.FINISHED -> finishWorkflow()
      ActionExecutionCoordinator.WorkflowProgress.ADVANCE -> advanceWorkflow()
      else -> Unit
    }
    if (!result.retainRequest && !inWorkflow) floatingSession.discardPending()
    if (!inWorkflow && !attribution.fromAgent && !attribution.agentRoutine && UnlockThenResume.lockedOnly(result)) {
      holdForUnlock(result.message) { runPhoneCommand(command, confirmed) }
    }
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

  /**
   * Presents the resolved turn or returns an explicit handoff to its caller. The one place where a panel turn, typed or
   * spoken, ends: whatever its exit, the last correctable action ends unless the turn corrected it
   * ([RequestRoutingCoordinator.closingTurn]).
   */
  private suspend fun routeFloatingRequest(text: String, onDispatched: () -> Unit, voice: Boolean = false): Outcome {
    // 1.85.0: the quick selector's destination is read once, here, and travels with this turn: changing it while the
    // request is interpreted or delivered never moves this one.
    val chosen = floatingState.value.chosenDestination
    val outcome = requestRouting.closingTurn { scope -> routeTurn(text, onDispatched, voice, scope, chosen) }
    // Chosen for Insto: what is not a phone action never leaves for ChatGPT or the agent by itself.
    if (chosen == com.example.phone.ChosenDestination.INSTO && outcome is Outcome.External) {
      com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_MANUAL_INSTO_REFUSED)
      retainDecisionRequest(com.example.phone.ChosenDestination.INSTO_ONLY)
      return Outcome.Handled
    }
    return outcome
  }

  /** The quick selector (1.85.0): where the next request goes, for this session only. */
  fun chooseDestination(chosen: com.example.phone.ChosenDestination) {
    floatingState.value = floatingState.value.copy(chosenDestination = chosen)
  }

  private suspend fun routeTurn(text: String, onDispatched: () -> Unit, voice: Boolean,
    scope: RequestRoutingCoordinator.TurnScope,
    // No default: every re-entry of the turn (a follow-up, a rectification) keeps the destination chosen for it.
    chosen: com.example.phone.ChosenDestination): Outcome {
    // «¿Por qué?» (1.63.0): a new request, resolved on the phone until an AI provider is asked.
    traceRequest = com.example.phone.ActionTrace.request(text, com.example.phone.ActionTrace.Resolver.PHONE, floatingGeneration)
    retainLocalAudio = false
    audioAwaitsAction = false
    answerSpeech.stop()
    if (floatingState.value.destinationLabel != null) floatingState.value = floatingState.value.copy(destinationLabel = null)
    val turn = RequestRoutingCoordinator.Turn(text)
    val normalized = turn.normalized
    turn.diagnostic()?.let { panelLocal.diagnostic(it); return Outcome.Handled }
    // «Mandáselo al Dot», «preguntale a ChatGPT», «es una orden del teléfono», «no, dejalo» (1.83.0): the answer to
    // the destination card, bound to its request. Anything else is a new request and the card goes away below.
    if (destinationChoice.pending != null) DestinationCues.reply(text)?.let { reply ->
      // «No al Dot» only forbids: the card and its audio stay for another choice.
      if (voice && reply != DestinationCues.Reply.NOT_DOT && reply != DestinationCues.Reply.NOT_CHATGPT) floatingSession.discardPending()
      answerDestinationCard(reply, onDispatched)
      return Outcome.Handled
    }
    // «Decile también que…», «¿ya respondió?», «eso era para ChatGPT» (1.84.0): about the latest routed request, on
    // the phone and never over what is pending.
    // A destination chosen with the selector makes the words a request for it, not a follow-up about the last one.
    if (destinationChoice.pending == null && !routingPending().hasAction && chosen.destination == null)
      routeFollowUp(text, onDispatched, chosen)?.let { return it }
    dropDestinationCard()
    pendingReminder?.let { draft ->
      turn.reminderReply()?.let { accept -> resolveReminder(draft, accept); return Outcome.Handled }
      dropReminder()
    }
    if (chains.answer(normalized)) return Outcome.Handled
    if (notesPanel.answer(text, normalized)) return Outcome.Handled
    if (dictationDelivery.handle(text, turn.normalized)) return Outcome.Handled
    if (workflowLoadError != null) {
      if (normalized in listOf("cancelar", "descartar") && plans.discardUnreadable()) Unit
      else { retainDecisionRequest(workflowLoadError + " Decí cancelar para descartar el registro dañado."); return Outcome.Handled }
    }
    val pending = routingPending()
    when (val review = requestRouting.review(turn, pending)) {
      RequestRoutingCoordinator.Review.Cancel -> { cancelFloatingWorkflow(); return Outcome.Handled }
      is RequestRoutingCoordinator.Review.Retain -> { retainDecisionRequest(review.message); return Outcome.Handled }
      is RequestRoutingCoordinator.Review.Refused -> { refuseRoute(review.refusal); return Outcome.Handled }
      null -> Unit
    }
    // 1.85.0: a destination chosen with the selector is an explicit address of the whole request: no classification,
    // the same safety checks, and never over a confirmation, a draft, options or a plan that wait.
    requestRouting.chosenDestination(turn, pending, chosen)?.let { choice ->
      when (choice) {
        is RequestRoutingCoordinator.Chosen.Refused -> refuseRoute(choice.refusal)
        is RequestRoutingCoordinator.Chosen.Route -> {
          dropDestinationCard()
          com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_MANUAL)
          return Outcome.External(choice.result, choice.text)
        }
      }
      return Outcome.Handled
    }
    val sharedContext = floatingState.value.sourceContext != null
    // 1.86.0 (precedence 4): an exact correction the person saved for these words skips the panel's own capabilities
    // below (math, catalogue, notes, reminders, briefings, weather, searches); the coordinator applies it. Read on
    // the phone, never a provider; never over something pending, a plan or shared text (the same rule as the extras).
    // Looked up once: the interpretation below applies this same answer (ResolvedCorrection).
    val resolvedCorrection = if (requestRouting.permitsLocalExtras(pending, sharedContext)) interpreter.correctionFor(text) else null
    val taught = resolvedCorrection?.correction != null
    if (!taught && !pending.hasAction && panelLocal.math(text)) return Outcome.Handled
    requestRouting.correction(turn, pending)?.let { scope.corrected = true; return runCorrection(it.edit, it.historyId, text) }
    requestRouting.repeat(turn, pending, sharedContext)?.let {
      spokenRepeat.offer(it, ::confirmRepeat) { entries -> chains.offerRepeat(entries) }
      return Outcome.Handled
    }
    followUpExcluded = sharedContext
    if (!taught && requestRouting.permitsLocalExtras(pending, sharedContext)) {
      // «¿Y mañana?» after the weather or the agenda (1.40.0): with a context of the last 2 minutes, in memory only.
      when (val next = followUps.resolve(text)) {
        is com.example.phone.FollowUp.Weather -> { runPhoneCommand(next.command); return Outcome.Handled }
        // The same turn: the destination chosen with the selector holds for the rewritten words too.
        is com.example.phone.FollowUp.Request -> return routeTurn(next.text, onDispatched, voice, scope, chosen)
        null -> Unit
      }
      // «Respondele a Juan que sí» (1.79.0): only with its setting on; off, today's WhatsApp send reads it.
      when (dictationDelivery.reply(text)) {
        PanelDictationDelivery.Reply.PASS -> Unit
        PanelDictationDelivery.Reply.HANDLED -> return Outcome.Handled
        PanelDictationDelivery.Reply.RECORDING -> { retainLocalAudio = false; return Outcome.Handled }
      }
      // «Guardá eso como modo cine», «borrá la rutina modo cine» (1.48.0): the whole phrase, on the phone.
      if (routinePanel.handle(text)) return Outcome.Handled
      // «¿Qué podés hacer?» and «¿qué tengo puesto?» (1.44.0): the whole phrase only, on the phone.
      if (panelLocal.catalog(text)) return Outcome.Handled
      if (NowStrip.parseVoice(text)) { nowPanel.answer(); return Outcome.Handled }
      // «¿Cómo viene el día?» (1.39.0): the whole phrase only; «¿qué tengo hoy?» stays the agenda query.
      com.example.phone.DayBriefingParser.parse(text)?.let { briefings.answer(it); return Outcome.Handled }
      // Feriados (1.58.0): the whole phrase only, answered from the cached list of ArgentinaDatos.
      com.example.phone.HolidayQuestion.parse(text)?.let { holidays.answer(it); return Outcome.Handled }
      // Notas y listas (1.40.0): on the phone only, never a model, Instinct, the log nor the mailbox.
      // «Abrí los ajustes del clima», «configurá los lugares» (1.40.0): Insto's own Ajustes, on the phone.
      if (panelLocal.settings(text)) return Outcome.Handled
      if (contactMemory.handle(text)) return Outcome.Handled
      if (notesPanel.tryChain(text) || notesPanel.handle(text)) return Outcome.Handled
      when (val reminder = com.example.phone.UserReminderParser.parse(text)) {
        null -> Unit
        is com.example.phone.UserReminderRequest.Create -> { offerReminder(reminder.draft); return Outcome.Handled }
        is com.example.phone.UserReminderRequest.Unclear -> { retainDecisionRequest(reminder.message); return Outcome.Handled }
        is com.example.phone.UserReminderRequest.Refused -> {
          GeminiDiagnostics.routerResult(InterpretationResult.Rejected(reminder.message, reminder.reason))
          retainDecisionRequest(reminder.message); return Outcome.Handled
        }
        com.example.phone.UserReminderRequest.List -> { answerReminders { com.example.phone.UserReminders.list(it) }; return Outcome.Handled }
        is com.example.phone.UserReminderRequest.Delete -> { answerReminders { com.example.phone.UserReminders.delete(it, reminder.query) }; return Outcome.Handled }
      }
      // «Poné una alarma a las 7 y activá No molestar» (1.39.0): every part local, or today's path unchanged.
      if (chains.tryChain(text)) return Outcome.Handled
    }
    when (val rectification = requestRouting.rectification(turn, pending) {
      continuation.rectificationContext(confirmation, activeWorkflow()?.steps.orEmpty().map { it.command })
    }) {
      is RequestRoutingCoordinator.Rectification.Reroute -> {
        if (rectification.cancelPending) cancelWorkflowState()
        return routeTurn(rectification.order, onDispatched, voice && rectification.keepVoice, scope, chosen)
      }
      is RequestRoutingCoordinator.Rectification.Retain -> { retainDecisionRequest(rectification.message); return Outcome.Handled }
      null -> Unit
    }
    val active = activeWorkflow()
    PhraseVoiceCommands.parse(text, phoneParser)?.let { phrase ->
      if ((phrase is PhraseVoiceCommand.Teach || phrase is PhraseVoiceCommand.CorrectLast) &&
        (active != null || confirmation != null || continuation.draft != null)) {
        retainDecisionRequest("Terminá o cancelá el pedido en curso antes de enseñarme una frase.")
      } else panelPhrases.handle(phrase) { finishHandoff(onDispatched) }
      return Outcome.Handled
    }
    when (turn.workflowReply(active)) {
      RequestRoutingCoordinator.WorkflowReply.CONFIRM -> { confirmFloatingAction(true); return Outcome.Handled }
      RequestRoutingCoordinator.WorkflowReply.CONTINUE -> { continueFloatingWorkflow(); return Outcome.Handled }
      RequestRoutingCoordinator.WorkflowReply.RETRY -> { retryFloatingWorkflow(); return Outcome.Handled }
      null -> Unit
    }
    if (confirmation != null) turn.actionReply()?.let { confirmFloatingAction(it); return Outcome.Handled }
    // An explicit destination (precedence 3): before the phone's own reading, never over what is pending.
    requestRouting.explicitDestination(turn, routingPending(active))?.let { explicit ->
      RequestSafetyPolicy.refusal(explicit.body)?.let { refuseRoute(it); return Outcome.Handled }
      dropDestinationCard()
      return Outcome.External(InterpretationResult.External.recognized(explicit.destination, DestinationBasis.EXPLICIT), explicit.body)
    }
    val reading = requestRouting.readLocal(turn, voice)
    val remoteOrder = reading.remote
    val local = if (remoteOrder == null) reading.route else {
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
      if (generation != floatingGeneration || floatingPaused) return Outcome.Handled
      route ?: reading.route
    }
    val candidate = requestRouting.classify(turn, local)
    when (val selection = requestRouting.select(candidate, routingPending(active))) {
      is RequestRoutingCoordinator.Selection.Contact -> { chooseFloatingContact(selection.option); return Outcome.Handled }
      is RequestRoutingCoordinator.Selection.Repeat -> { loadRepeatOption(selection.option); return Outcome.Handled }
      is RequestRoutingCoordinator.Selection.App -> { chooseFloatingApp(selection.option); return Outcome.Handled }
      is RequestRoutingCoordinator.Selection.Retain -> { retainDecisionRequest(selection.message); return Outcome.Handled }
      null -> Unit
    }
    val retry = retryLocalCommand
    if (retry != null && retryLocalText == text) {
      // The previous attempt may have happened: repeating it needs a new, explicit confirmation.
      if (executionLedger.needsReconfirmation(retry.first)) confirmRepeat(retry.first) else runPhoneCommand(retry.first, retry.second)
      return Outcome.Handled
    }
    retryLocalCommand = null; retryLocalText = null
    if (candidate.search == null) RequestSafetyPolicy.refusal(text)?.let { refuseRoute(it); return Outcome.Handled }
    if (continuation.editsDraft(candidate)) {
      workflow.invalidatePreview()
      syncWorkflow()
      return renderContinuation(continuation.replyToDraft(text), text)
    }
    continuation.reply(candidate)?.let { return renderContinuation(it, text) }
    interpreter.clearLearning()
    proposals.dropActiveProposal(); proposals.endRunningProposal("la persona hizo otro pedido; no se ejecutó."); proposals.proposalCommand = null
    // A new request has one classification gateway. Continuations above retain their selected intent.
    continuation.clear()
    // A new, independent request: «lo anterior» no longer refers to the last routed one (RoutedRequests).
    routedRequests.endContext()
    dropDestinationCard()
    confirmations.clearReview()
    confirmation = null
    prompts.clear()
    calendarQuery = null
    workflow.invalidatePreview(); syncWorkflow()
    routinePanel.drop(); untilPanel.drop()
    floatingState.value = floatingState.value.copy(needsConfirmation=false, confirmHold = false,appOptions=emptyList(),contactOptions=emptyList(),repeatOptions=emptyList(),needsCamera=false,needsContacts=false,needsNotifications=false,needsCalendarRead=false,needsWeatherLocation=false)
    operationalContext.beginTurn(local)
    when (val next = if (taught) RequestRoutingCoordinator.Next.Interpret
      else requestRouting.next(candidate, reading.weather, chosen) { request, resolvedLocally -> contextPanel.route(request, resolvedLocally) }) {
      is RequestRoutingCoordinator.Next.Search -> {
        openChatGptSearch(next.query, onDispatched)
        return Outcome.Handled
      }
      // ChatGPT's web search opens ChatGPT: never for a request chosen for Insto.
      is RequestRoutingCoordinator.Next.Leaves -> return Outcome.External(next.result, text)
      is RequestRoutingCoordinator.Next.Weather -> {
        routedRequestText = text
        queryFloatingWeather(next.command)
        return Outcome.Handled
      }
      is RequestRoutingCoordinator.Next.Context -> {
        when (val reference = next.request) {
          is ContextPanel.Request.Resolved -> applyContextResolution(reference.resolution, text)
          ContextPanel.Request.ImageNeedsReference -> retainDecisionRequest(
            "Con una imagen puedo llevarte a una dirección, agendar un evento, guardar un contacto o abrir un enlace que aparezca en ella.")
        }
        return Outcome.Handled
      }
      RequestRoutingCoordinator.Next.Interpret -> routedRequestText = text
    }
    // 1.83.0: no destination is suggested before it is resolved; the transcript and «Interpretando…» show meanwhile.
    if (voice) floatingState.value = floatingState.value.copy(status = DestinationStatus.INTERPRETING)
    return interpretWithGemini(text, local, null, resolvedCorrection)
  }

  private fun routingPending(active: WorkflowSnapshot? = activeWorkflow()): RequestRoutingCoordinator.Pending {
    val state = floatingState.value
    return RequestRoutingCoordinator.Pending(active, continuation.draft != null, continuation.clarification != null,
      confirmation, RequestRoutingCoordinator.Options(state.contactOptions, state.repeatOptions, state.appOptions))
  }

  private fun refuseRoute(refusal: RequestSafetyPolicy.Refusal) {
    GeminiDiagnostics.routerResult(refusal.asResult())
    retainDecisionRequest(refusal.message)
  }

  private suspend fun renderContinuation(reply: RequestContinuation.Reply, text: String): Outcome = when (reply) {
    is RequestContinuation.Reply.Retain -> { retainDecisionRequest(reply.message); Outcome.Handled }
    is RequestContinuation.Reply.Interpret -> applyInterpretation(reply.result, text)
    is RequestContinuation.Reply.Resolve -> applyResolvedRoute(reply.route, text)
    is RequestContinuation.Reply.Plan -> { previewWorkflow(reply.commands); Outcome.Handled }
    is RequestContinuation.Reply.Prompt -> {
      workflow.invalidatePreview()
      syncWorkflow()
      retainLocalAudio = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = reply.message, error = null)
      Outcome.Handled
    }
    is RequestContinuation.Reply.Model -> interpretWithGemini(reply.text, reply.local, reply.draft)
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

  private fun runCorrection(correction: com.example.phone.ActionCorrection, historyId: String?, text: String): Outcome {
    interpreter.clearLearning()
    proposals.dropActiveProposal(); proposals.endRunningProposal("la persona hizo otro pedido; no se ejecutó."); proposals.proposalCommand = null
    continuation.clear()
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

  private fun endRepeat(message: String) = spokenRepeat.end(message)

  private fun confirmRepeat(entry: PanelHistory.Entry) {
    val command = entry.command
    val replay = PanelHistoryPolicy.replay(command, System.currentTimeMillis())
    if (replay is PanelHistoryPolicy.Replay.Stale) { endRepeat(replay.reason); return }
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    confirmation = command
    confirmations.review(command, entry.id)
    val app = getApplication<Application>()
    val stillCurrent: suspend () -> Boolean = { withContext(Dispatchers.IO) { runCatching { PanelHistory.entry(app, entry.id)?.command == command }.getOrDefault(false) } }
    confirmations.source = floatingGeneration to stillCurrent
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
    spokenRepeat.load(option, ::confirmRepeat)
  }

  /** Shows the reminder to confirm ([ReminderPanel.offerReminder]). */
  private fun offerReminder(asked: com.example.phone.UserReminderDraft) = reminders.offerReminder(asked)

  /** «Guardar» or «Cancelar» on a reminder. Saved off the main thread; nothing is saved without «Guardar». */
  private fun resolveReminder(draft: com.example.phone.UserReminderDraft, accept: Boolean) = reminders.resolveReminder(draft, accept)

  private fun dropReminder() = reminders.dropReminder()

  /** «¿Qué recordatorios tengo?», «borrá el recordatorio de la ropa»: answered on the panel, read off the main thread. */
  private fun answerReminders(read: (Application) -> String) = reminders.answerReminders(read)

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
    val intent = com.example.assist.ChatGptDelivery.searchIntent(query)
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

  private fun applyResolvedRoute(route: PhoneRoute, text: String): Outcome = when (route) {
    is PhoneRoute.Local -> applyInterpretation(InterpretationResult.Direct(route.command),text)
    is PhoneRoute.Clarify -> applyInterpretation(InterpretationResult.Clarification(route.prompt,route.context),text)
    is PhoneRoute.Unsupported -> {
      noteMissed(text, com.example.phone.MissedRequests.Ending.UNSUPPORTED, route.reason)
      retainDecisionRequest(route.message); Outcome.Handled
    }
    PhoneRoute.Cancel -> { cancelFloatingWorkflow(); Outcome.Handled }
    PhoneRoute.Instinct -> Outcome.External(InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS), text)
  }

  private suspend fun interpretWithGemini(text: String, local: PhoneRoute, draft: DraftPlan?,
    resolved: com.example.phone.ResolvedCorrection? = null): Outcome {
    traceRequest = traceRequest?.takeIf { it.session == floatingGeneration }?.resolvedBy(com.example.phone.ActionTrace.Resolver.AI)
    return when (val reading = interpreter.forSession(floatingSession, floatingState, text, local, draft, resolved)) {
      is PanelInterpreter.Reading.Decision -> applyGeminiResult(reading.request, local, text, reading.result)
      PanelInterpreter.Reading.Interrupted -> {
        retainDecisionRequest("Interpretación cancelada. El pedido se conserva.")
        Outcome.Handled
      }
      PanelInterpreter.Reading.Stale -> Outcome.Handled
    }
  }

  /** What follows an interpretation of the current request: learning, then [applyInterpretation]. */
  private fun applyGeminiResult(request: InterpretationRequest, local: PhoneRoute, text: String, result: InterpretationResult): Outcome {
    val learning = interpreter.prepareLearning(request, local, result)
    val routing = applyInterpretation(result, text, alreadyRecorded = true)
    interpreter.learnedConfirmation = result is InterpretationResult.Direct && result.learned && confirmation != null
    interpreter.preview = learning.takeIf { confirmation != null ||
      result is InterpretationResult.Plan && activeWorkflow()?.confirmed == false && !plans.invalidated }
    return routing
  }

  private fun applyInterpretation(result: InterpretationResult, text: String, alreadyRecorded: Boolean = false): Outcome {
    if (!alreadyRecorded) GeminiDiagnostics.routerResult(result)
    when (result) {
      is InterpretationResult.External -> return Outcome.External(result, text)
      is InterpretationResult.Direct -> {
        showDestination(null, local = true)
        continuation.clear()
        routedRequestText = text
        if (result.command is PhoneCommand.CalendarEvent) {
          continuation.seedCalendar(text)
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
        continuation.clarify(result, text)
        retainLocalAudio = true
        floatingState.value = floatingState.value.copy(mode=FloatingMode.IDLE,text="",status=result.prompt,error=null)
      }
      is InterpretationResult.Plan -> {
        continuation.plan(result)
        val weatherQuery = result.commands.singleOrNull() as? PhoneCommand.Platform
        if (weatherQuery != null && WorkflowRunner.isWeatherQuery(weatherQuery)) {
          continuation.draft = null; routedRequestText = text
          queryFloatingWeather(weatherQuery); return Outcome.Handled
        }
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
        previewWorkflow(result.commands)
        if (result.fallback) floatingState.value = floatingState.value.copy(status = "Revisá el pedido interpretado con Groq y confirmá.")
      }
      is InterpretationResult.Incomplete -> {
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CLARIFICATION)
        continuation.incomplete(result)
        workflow.invalidatePreview(); syncWorkflow()
        retainLocalAudio = true
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
          status = result.prompt)
      }
      is InterpretationResult.Rejected -> {
        noteMissed(text, MissedRequests.Ending.REJECTED, result.reason)
        retainOrOfferAgent(text, result.message, result.reason)
      }
      is InterpretationResult.Failure -> retainOrOfferAgent(text, result.message)
    }
    return Outcome.Handled
  }

  private fun retainOrOfferAgent(text: String, message: String, reason: RejectionReason? = null) {
    if (requestRouting.allowsAgentOffer(text, reason, message, offlinePipeline, routingPending(), workflowLoadError != null)) {
      offerDestinations(text, InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS), reason = message)
    } else {
      sessions.transition(floatingGeneration, com.example.session.SessionState.FAILED)
      retainDecisionRequest(message)
    }
  }

  private fun confirmLocalTranscription(command: PhoneCommand) {
    localCheckCommand = command
    confirmation = command
    retainLocalAudio = true
    confirmations.reviewTranscription(command, localRequest?.text, holdFor(listOf(command)))
  }

  private fun confirmRepeat(command: PhoneCommand) {
    retryLocalCommand = null
    retryLocalText = null
    confirmation = command
    confirmations.reviewUncertain(command, holdFor(listOf(command)))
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
    return activeWorkflow() != null || continuation.draft != null || continuation.clarification != null ||
      confirmation != null || destinationChoice.pending != null || pendingFloatingAudio != null || decidingRequest || transcribingAudio ||
      prompts.cameraCommand != null || prompts.contactsCommand != null || prompts.notificationsCommand != null || calendarQuery != null ||
      state.text.isNotBlank() || state.attachment != null || state.screenshotSelected || state.contactOptions.isNotEmpty() || state.appOptions.isNotEmpty() ||
      state.mode != FloatingMode.IDLE && state.mode != FloatingMode.TYPING
  }

  internal fun receiveInstinctProposal(proposal: ProposalBook.Proposal) = proposals.receiveInstinctProposal(proposal)

  fun confirmInstinctProposalFromNotification(id: Long, token: String?) =
    proposals.reviewNotification(id, token, unlock)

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

  /** The person sent [text] to Instinct: it was not a request Insto failed, and it is never kept. */
  private fun forgetMissed(text: String) = missed.forgetMissed(text)

  private fun retainDecisionRequest(message: String) {
    // 1.43.0: a request kept only because Internet is missing also survives the panel and the process.
    if (message == GeminiCoordinator.OFFLINE_MESSAGE || message == TranscriptionException.OFFLINE_MESSAGE) pendingRequests.persist(message)
    retainLocalAudio = true
    floatingState.value = floatingState.value.copy(
      mode = if (pendingFloatingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      error = message, status = null)
  }

  /** After a restore: preferences and phrases refresh through their flows; derived caches are rebuilt. Nothing runs. */
  fun onConfigurationImported() {
    vocabularyHints.invalidate()
  }

  private val setup: PanelSetup by lazy {
    PanelSetup(application, viewModelScope, floatingSession, floatingState, preferencesCache, vocabularyHints,
      { habits.refresh(); contextPanel.warm() }, {
        renderStoredPlan()
        pendingRequests.refresh()
        nowPanel.refresh()
      })
  }

  fun prepareFloatingAssistant() = setup.prepare()
  private suspend fun prepareFloatingAssistantWithPrefs() = setup.await()
  private fun renderStoredPlan() {
    if (activeWorkflow() != null) {
      syncWorkflow()
      floatingState.value = floatingState.value.copy(status = "Hay una secuencia pendiente. Revisá los pasos antes de continuar.")
    }
    workflowLoadError?.let { floatingState.value = floatingState.value.copy(error = it) }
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
    continuation.clear()
    confirmations.clear()
    confirmation = null; retryLocalCommand = null; retryLocalText = null
    prompts.clear()
    floatingState.value = floatingState.value.copy(sourceContext = context, attachment = if (context != null || error != null) null else floatingState.value.attachment,
      text = if (context != null) "" else floatingState.value.text,
      error = error, status = null, needsConfirmation = false, confirmHold = false, contactOptions = emptyList(), appOptions = emptyList(), repeatOptions = emptyList(),
      needsCamera = false, needsContacts = false, needsNotifications = false, needsCalendarRead = false)
    // Insto Context (1.47.0) reads it alongside; removed, what it showed is no longer in view.
    if (floatingState.value.sourceContext === context) { if (context != null) contextPanel.receiveText(context) else contextPanel.clear() }
  }

  fun setFloatingImage(read: com.example.context.SharedContentIntents.Read) =
    contextPanel.attachShared(read, ::setFloatingContext)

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

  private fun applyContextResolution(resolution: com.example.context.ReferenceResolver.Resolution, text: String) {
    contextPanel.present(resolution, { command -> applyInterpretation(InterpretationResult.Plan(listOf(command)), text) },
      { retainLocalAudio = true }, ::retainDecisionRequest)
  }

  fun startFloatingListening(onDispatched: () -> Unit) = startFloatingListening(onDispatched, followUp = false)

  /**
   * [followUp] (1.40.0): reopened by itself after an answer or a question ([FollowUpListening]). It waits
   * [com.example.phone.FollowUpPolicy.LISTEN_MILLIS] for a voice and keeps the card on screen; the silence wait of a
   * recording that started is the usual one.
   */
  private fun startFloatingListening(onDispatched: () -> Unit, followUp: Boolean) {
    val state = floatingState.value
    if (state.mode == FloatingMode.SENDING || state.attachment != null || dictationController.active) return
    followUpDispatched = onDispatched
    if (!followUp) followUps.manual()
    dropUnlock()
    // The destination card stays for a spoken or typed answer; the next turn drops it otherwise (routeTurn).
    answerSpeech.stop()
    val generation = beginRequestWithQuery(com.example.session.SessionState.CAPTURING)
    if (!followUp) clearResultCard()
    capturePanel.start(generation, followUp, (preferencesCache.current ?: floatingPrefs)?.earlyTranscriptionEnabled == true,
      prepare = ::prepareFloatingAssistant, opened = {
        if (!followUp) actionResults.forget()
        recentActions.close()
      }) { event ->
      when (event) {
        is PanelCapture.Event.Failed -> pauseFloatingAssistant(event.message)
        PanelCapture.Event.FollowUpEnded -> followUps.ended()
        PanelCapture.Event.Ready -> {
          if (followUp) followUps.heard()
          sendFloatingAudio(onDispatched)
        }
      }
    }
  }

  /** Called on focus, before the keyboard appears, not just after the first character. */
  fun enterFloatingTextMode() {
    followUps.touched()
    if (floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return
    invalidatePreviewForEditing()
    beginRequestWithQuery(com.example.session.SessionState.CAPTURING)
    clearResultCard()
    // The destination card stays for a spoken or typed answer; the next turn drops it otherwise (routeTurn).
    floatingSession.discardCapture()
    com.example.audio.VoiceCaptureAudioFocus.releaseAll()
    actionResults.forget()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, deciding = false, amplitude = 0f, error = null, status = null, needsWhatsAppAccessibility = false, resultCard = null, instinctChoice = null)
  }

  fun updateFloatingText(text: String) {
    if (text != floatingState.value.text) invalidatePreviewForEditing()
    if (floatingState.value.mode == FloatingMode.SENDING && !decidingRequest && !transcribingAudio) return
    if (floatingState.value.mode != FloatingMode.TYPING) enterFloatingTextMode()
    floatingState.value = floatingState.value.copy(text = text)
  }

  private fun invalidatePreviewForEditing() {
    if ((interpreter.learnedConfirmation || interpreter.preview != null) && activeWorkflow() == null && confirmation != null) {
      confirmation = null
      floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
    }
    interpreter.learnedConfirmation = false
    interpreter.preview = null
    if (activeWorkflow()?.confirmed != false) return
    plans.invalidateEdited()
    syncWorkflow()
    floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
  }

  fun selectFloatingAttachment(uri: android.net.Uri) = screenshots.selectFloatingAttachment(uri)

  fun removeFloatingAttachment() = screenshots.removeFloatingAttachment()

  fun sendFloatingAttachment(onDispatched: () -> Unit) =
    screenshots.send(viewModelScope, audioDispatcher, ::prepareFloatingAssistantWithPrefs, instinctChat) {
      finishInstinctDispatch(onDispatched)
    }

  /**
   * «Ampliar» towards Inicio: whatever the panel's microphone was capturing in the pill (a listening, a recording) is
   * discarded, never transcribed nor sent, and Inicio opens quiet: recording again takes the microphone. A request
   * already transcribing or deciding, a typed text, a card or kept audio go on as they are. 1.86.0: a dictation is
   * not the panel's capture: it belongs to Insto Main's transcriber, which goes on with it as it is.
   */
  fun discardCaptureForExpand() = discardFloatingCapture()

  private fun discardFloatingCapture() = capturePanel.discardActive {
    followUpExcluded = true
    followUps.ended()
  }

  fun pauseFloatingAssistant(error: String? = null) {
    dictationController.stop()
    capturePanel.pause(error, stopInterpretation = ::dropDestinationCard, beforeRetaining = {
      clearResultCard()
      followUps.ended()
      followUpExcluded = true
    })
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
    audioAwaitsAction = false
    cancelWorkflowState()
    val audioToRetry = pendingFloatingAudio != null
    floatingLevel.value = 0f
    floatingState.value = floatingState.value.withoutVoiceCapture().copy(
      mode = if (audioToRetry) FloatingMode.AUDIO_READY else FloatingMode.IDLE,
      deciding = false, resultCard = null, error = null,
      status = when {
        dispatched -> "Dejé de esperar. La orden ya enviada puede aplicarse igual."
        audioToRetry -> "Pedido cancelado. El audio se conserva para reintentar."
        else -> "Pedido cancelado."
      })
  }

  fun discardFloatingAudio() = capturePanel.discardRetained(::dropDestinationCard)

  /**
   * [endOperationalContext] is true when the user closes the assistant. The panel also closes itself after a
   * handoff (the ViewModel is cleared), and then the brief context remains for the next order until it expires.
   */
  fun dismissFloatingAssistant(endOperationalContext: Boolean = true) {
    val previousMode = floatingState.value.mode
    // 1.86.0: the dictation is Insto Main's: closing the assistant ends one still listening (never a microphone left
    // open), and a finished text waits there to be read.
    if (dictationController.active) closeDictation() else dictationDelivery.clear()
    if (endOperationalContext) {
      operationalContext.clear()
      correctable.clear()
      // The person closed the assistant: the local model's short keep-alive ends now (a ringing alarm keeps its own).
      com.example.speech.LocalSpeechModel.trim()
    }
    localRequest = null; offlinePipeline = false; localCheckCommand = null
    // A kept request stays stored for later; the next request on screen is a new one (1.43.0).
    pendingRequests.persistedId = null
    dropUnlock()
    dropDestinationCard(PanelDestinationChoice.Drop.CLOSED)
    proposals.handBackProposals()
    proposals.endRunningProposal("se cerró el asistente antes de confirmarla; no se ejecutó.")
    proposals.proposalCommand = null
    cancelWeatherRequest()
    interpreter.clearLearning()
    floatingSession.interrupt(discardAudio = true)
    audioAwaitsAction = false
    prompts.clear()
    calendarQuery = null
    continuation.clear(); confirmations.clear()
    // Explicit close cancels future steps; effects already handed off are never replayed.
    if (activeWorkflow() != null) cancelWorkflowPlan()
    dropFinishedWorkflow()
    confirmation = null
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
    com.example.audio.VoiceCaptureAudioFocus.releaseAll()
    contextPanel.detach()
    floatingLevel.value = 0f
    floatingState.value = floatingState.value.afterClose(previousMode)
    actionResults.forget()
  }

  /** A close in Inicio ends the request and leaves the composer ready for the next one. */
  internal fun dismissHomeRequest() {
    dismissFloatingAssistant(endOperationalContext = false)
    floatingState.value = floatingState.value.copy(status = null, error = null, answer = null)
  }

  fun sendFloatingAudio(onDispatched: () -> Unit) {
    if (floatingState.value.mode !in listOf(FloatingMode.RECORDING, FloatingMode.AUDIO_READY)) return
    dropUnlock()
    // The destination card stays for a spoken or typed answer; the next turn drops it otherwise (routeTurn).
    val attachingScreenshot = floatingState.value.screenshotSelected
    if (!attachingScreenshot) clearScreenshot()
    if (pendingFloatingAudio != null) pendingRequests.resolvePersisted()
    voiceRequests.submit(viewModelScope, attachingScreenshot, begin = {
      beginRequestWithQuery(com.example.session.SessionState.TRANSCRIBING).also { clearResultCard() }
    }, resetRecognition = {
      offlinePipeline = false
      localRequest = null
    }) { generation, outcome, ready ->
      when (outcome) {
        is VoiceRequestProcessor.Outcome.Failed ->
          retainOrSendFailedVoice(outcome, ready.audio, attachingScreenshot, onDispatched)
        is VoiceRequestProcessor.Outcome.Text -> {
          localRequest = outcome.local
          offlinePipeline = outcome.local != null && !networkAvailable()
          if (attachingScreenshot) {
            floatingSession.release(ready.audio)
            if (!screenshots.hasScreenshot()) clearScreenshot()
            else {
              sessions.transition(generation, com.example.session.SessionState.IDLE)
              floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = outcome.text,
                transcript = null, status = null, amplitude = 0f)
            }
          } else routeVoiceTranscript(generation, outcome, ready, onDispatched)
        }
        else -> Unit
      }
    }
  }

  /**
   * A transcription that failed or was doubtful ([VoiceRequestProcessor.Outcome.Failed]): noise or an invented text is
   * kept, as is a request without Internet or one the panel is still asking about; otherwise the original audio goes
   * to the agent.
   */
  private suspend fun retainOrSendFailedVoice(
    outcome: VoiceRequestProcessor.Outcome.Failed, audio: RecordedAudio, attachingScreenshot: Boolean, onDispatched: () -> Unit,
  ) {
    val transcriptionError = outcome.transcriptionError
    floatingState.value = floatingState.value.copy(needsGroqKey = transcriptionError?.needsKey == true)
    val state = floatingState.value
    if (transcriptionError?.doubtful == true) {
      // Noise or an invented text must not become a turn of the agent: the audio waits for a retry or a discard.
      retainDecisionRequest(doubtfulTranscriptionMessage(state))
    } else if (outcome.fallbackActive && !networkAvailable()) {
      // Without Internet WhatsApp could only queue the audio: it stays here, with what went wrong on the phone.
      retainDecisionRequest(transcriptionError?.localFailure?.message ?: TranscriptionException.OFFLINE_MESSAGE)
    } else if (!attachingScreenshot && state.sourceContext == null && activeWorkflow() == null && workflowLoadError == null &&
      continuation.draft == null && continuation.clarification == null && confirmation == null && destinationChoice.pending == null &&
      retryLocalCommand == null && state.appOptions.isEmpty() && state.contactOptions.isEmpty() &&
      !state.needsCamera && !state.needsContacts && !state.needsNotifications && !state.needsCalendarRead) {
      dispatchFloatingAudio(audio, onDispatched)
    } else {
      retainDecisionRequest(transcriptionError?.message ?: "No se pudo interpretar. El audio se conserva.")
    }
  }

  private val deliveryInput by lazy {
    PanelDeliveryInput(floatingSession, floatingState, routingSettings, latencies, monotonicClock)
  }

  private suspend fun routeVoiceTranscript(
    generation: Long, outcome: VoiceRequestProcessor.Outcome.Text, ready: VoiceRequestProcessor.Finished.Ready,
    onDispatched: () -> Unit,
  ) {
    val transcript = rewritten(outcome.text)
    val delivery = deliveryInput.route(PanelDeliveryInput.Source.Voice(transcript, outcome, ready), generation) { text, voice ->
      routeFloatingRequest(text, onDispatched, voice)
    }
    if (delivery == PanelDeliveryInput.Next.Handled && !retainLocalAudio && sessions.isCurrent(generation) &&
      currentCoroutineContext().isActive && !floatingPaused) floatingSession.release(ready.audio)
    finishRouting(delivery, onDispatched)
  }

  private suspend fun finishRouting(delivery: PanelDeliveryInput.Next, onDispatched: () -> Unit) {
    when (delivery) {
      is PanelDeliveryInput.Next.Send -> dispatchToAgent(delivery.request, onDispatched)
      is PanelDeliveryInput.Next.External -> routeExternal(delivery.text, delivery.result, onDispatched)
      PanelDeliveryInput.Next.Prohibited -> retainDecisionRequest(RequestSafetyPolicy.PROHIBITED)
      PanelDeliveryInput.Next.Handled, PanelDeliveryInput.Next.Stale -> Unit
    }
  }

  /** ChatGPT, the agent or the destination card (docs/ENRUTAMIENTO-SEMANTICO.md): [ExternalDelivery] decides. */
  private suspend fun routeExternal(text: String, result: InterpretationResult.External, onDispatched: () -> Unit) {
    ExternalDelivery.record(result)
    if (offlinePipeline) { needsInternet(); return }
    val decision = ExternalDelivery.decide(result, ExternalDelivery.Context(
      allowsAuto = routingSettings::allowsAuto,
      chatGptInstalled = { com.example.assist.ChatGptTextDispatcher.available(getApplication()) },
      localTranscription = localRequest != null,
      dictation = dictationController.active,
    ))
    when (decision) {
      is ExternalDelivery.Decision.Deliver -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_AUTO)
        val route = noteRoute(text, decision.destination, result.basis, com.example.phone.RouteState.QUEUED)
        deliverExternal(text, decision.destination, onDispatched, route, retain = { error ->
          offerDestinations(text, result, error = error, route = route)
        })
      }
      is ExternalDelivery.Decision.Ask -> offerDestinations(text, result, reason = decision.reason)
    }
  }

  private fun offerDestinations(text: String, result: InterpretationResult.External, reason: String? = null, error: String? = null,
    route: com.example.phone.RouteRef? = null) {
    if (offlinePipeline) { needsInternet(); return }
    retainLocalAudio = true
    val remember = routingSettings.destinationPreferences.offer(text)
    // Back to the card only while the request did not leave: a delivery that may have arrived is never reopened as one.
    val id = route?.takeIf { routedRequests.update(it.id, com.example.phone.RouteState.ASKING, attempt = it.attempt) }?.id
      ?: noteRoute(text, result.destination.takeIf { result.mode != com.example.phone.DeliveryMode.CHOOSE }, result.basis,
        com.example.phone.RouteState.ASKING).id
    destinationChoice.show(text, result, reason ?: result.failure?.message, remember, id)
    showDestination(null)
    error?.let { floatingState.value = floatingState.value.copy(error = it) }
  }

  /**
   * The activity's record of [text] going to [destination] ([com.example.phone.RoutedRequests]): the whole request
   * (1.85.0, never cut), whether a shared text went with it, and the request it edits when the person edited one on the
   * destination card in this session. Returns its reference (first attempt).
   */
  private fun noteRoute(text: String, destination: Destination?, basis: DestinationBasis, state: com.example.phone.RouteState,
    parentId: String? = null): com.example.phone.RouteRef {
    val id = java.util.UUID.randomUUID().toString()
    val agent = com.example.phone.AgentIdentity.name(getApplication())
    val edited = editedRoute?.takeIf { it.first == floatingGeneration }?.second
    editedRoute = null
    routedRequests.record(com.example.phone.RoutedRequest.of(id, text, destination, basis, System.currentTimeMillis(), state,
      why = com.example.phone.RoutedRequest.why(basis, destination, agent), parentId = parentId ?: edited,
      sharedContext = floatingState.value.sourceContext != null))
    return com.example.phone.RouteRef(id)
  }

  /** The request edited from the destination card, by the session that edits it: the next record continues it. */
  private var editedRoute: Pair<Long, String>? = null

  private val routedRequests: com.example.phone.RoutedRequests get() = com.example.phone.RoutedRequests.of(getApplication())

  /** The discreet destination line of the pill (LOCAL, CHATGPT or the agent's name); null clears it. */
  private fun showDestination(destination: Destination?, local: Boolean = false) {
    val label = when {
      local -> DestinationStatus.LOCAL
      destination == Destination.CHATGPT -> DestinationStatus.CHATGPT
      destination == Destination.DOT -> com.example.phone.AgentIdentity.name(getApplication()).uppercase()
      else -> null
    }
    floatingState.value = floatingState.value.copy(destinationLabel = label)
  }

  /**
   * The destination card goes away without a choice (1.85.0): its record ends with why ([PanelDestinationChoice.Drop]),
   * so a dismissed card never stays «pendiente» in the activity. A request that already left is not touched.
   */
  private fun dropDestinationCard(why: PanelDestinationChoice.Drop = PanelDestinationChoice.Drop.REPLACED) {
    val dropped = destinationChoice.cancel() ?: return
    dropped.routeId?.let { routedRequests.update(it, com.example.phone.RouteState.CANCELLED, failure = why.note) }
  }

  /** Sends [text] to [destination] by the existing channels: the ChatGPT app, or the agent's outbox by Slack. */
  private suspend fun deliverExternal(text: String, destination: Destination, onDispatched: () -> Unit,
    route: com.example.phone.RouteRef?, retain: (String) -> Unit) {
    forgetMissed(text)
    ActionRepeatMemory.markOther()
    showDestination(destination)
    when (destination) {
      Destination.CHATGPT -> openChatGptQuery(text, onDispatched, route, retain)
      Destination.DOT -> {
        val generation = floatingGeneration
        val delivery = toAgent(route) { dispatchToAgent(InstinctChatPanel.Request.Text(text), onDispatched) }
        route?.let { noteAgentDelivery(it, delivery) }
        if (sessions.isCurrent(generation) && currentCoroutineContext().isActive) floatingState.value.error?.let(retain)
      }
    }
  }

  /**
   * Runs one send to the agent for [route] (1.85.0): the outbox's id reaches the record as soon as the send is stored,
   * from the transport's background scope ([com.example.phone.OutboxAcceptance]), so a pill that closed or a session
   * that moved on still leaves the activity linked to the agent's follow-up. Only this attempt is touched.
   */
  private suspend fun <T> toAgent(route: com.example.phone.RouteRef?, send: suspend () -> T): T {
    route ?: return send()
    val log = routedRequests
    return withContext(com.example.phone.OutboxAcceptance { id ->
      log.update(route.id, com.example.phone.RouteState.QUEUED, dotRequestId = id, attempt = route.attempt)
    }) { send() }
  }

  /**
   * What the outbox said about a routed request's send, from the result returned to the code that sent it (never a
   * shared «last delivery»): its id links the activity to the agent's follow-up. Null: nothing left the phone.
   */
  private fun noteAgentDelivery(route: com.example.phone.RouteRef, delivery: com.example.phone.AgentDelivery?) {
    val id = route.id
    val attempt = route.attempt
    when (delivery) {
      is com.example.phone.AgentDelivery.Sent -> routedRequests.update(id, com.example.phone.RouteState.DELIVERED,
        dotRequestId = delivery.requestId, attempt = attempt)
      is com.example.phone.AgentDelivery.Queued -> routedRequests.update(id, com.example.phone.RouteState.QUEUED,
        dotRequestId = delivery.requestId, attempt = attempt)
      is com.example.phone.AgentDelivery.Failed -> routedRequests.update(id, com.example.phone.RouteState.FAILED,
        failure = delivery.reason, attempt = attempt)
      is com.example.phone.AgentDelivery.NotConfigured -> routedRequests.update(id, com.example.phone.RouteState.FAILED,
        failure = com.example.phone.AgentDelivery.NOT_CONFIGURED, attempt = attempt)
      null -> routedRequests.update(id, com.example.phone.RouteState.FAILED, failure = "No salió del teléfono.", attempt = attempt)
    }
  }

  /**
   * The ChatGPT app with the whole query ([com.example.assist.ChatGptTextDispatcher]). «Abierta» is never «enviada»:
   * the accessibility handoff reports whether the send was verified. A failure keeps the request for another choice.
   */
  private fun openChatGptQuery(text: String, onDispatched: () -> Unit, route: com.example.phone.RouteRef?, retain: (String) -> Unit) {
    if (offlinePipeline) { needsInternet(); return }
    val query = floatingState.value.sourceContext?.query(text) ?: text
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = DestinationStatus.OPENING_CHATGPT)
    val app = getApplication<Application>()
    // Its own setting since 1.84.0 (ChatGptSettings), inherited from the screenshot's until the person sets it.
    val autoSend = com.example.assist.ChatGptSettings(app).autoSendText()
    val began = System.nanoTime()
    val opened = com.example.assist.ChatGptTextDispatcher.open(app, query, autoSend, route?.id, route?.attempt ?: 0)
    GeminiDiagnostics.observe("route.chatgpt_open", if (opened is com.example.assist.ChatGptTextDispatcher.Result.Opened)
      com.example.phone.HealthCode.HANDOFF else com.example.phone.HealthCode.LIMITED, (System.nanoTime() - began) / 1_000_000L)
    when (opened) {
      is com.example.assist.ChatGptTextDispatcher.Result.Opened -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.CHATGPT_OPENED)
        route?.let { routedRequests.update(it.id, com.example.phone.RouteState.OPENED, attempt = it.attempt) }
        if (!opened.handoff) android.widget.Toast.makeText(app, if (autoSend) DestinationStatus.CHATGPT_HANDOFF
          else DestinationStatus.CHATGPT_PREPARED, android.widget.Toast.LENGTH_SHORT).show()
        finishHandoff(onDispatched)
      }
      com.example.assist.ChatGptTextDispatcher.Result.NotInstalled -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.CHATGPT_FAILED)
        route?.let { routedRequests.update(it.id, com.example.phone.RouteState.FAILED, failure = DestinationStatus.CHATGPT_MISSING, attempt = it.attempt) }
        retain(DestinationStatus.CHATGPT_MISSING)
      }
      com.example.assist.ChatGptTextDispatcher.Result.Failed -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.CHATGPT_FAILED)
        route?.let { routedRequests.update(it.id, com.example.phone.RouteState.FAILED, failure = DestinationStatus.CHATGPT_FAILED, attempt = it.attempt) }
        retain(DestinationStatus.CHATGPT_FAILED)
      }
    }
  }

  /**
   * «Decile también que revise las pruebas», «¿ya respondió?», «eso era para ChatGPT», «la próxima vez mandalo al
   * Dot» (1.84.0, docs/ENRUTAMIENTO-SEMANTICO.md «Continuidad» and «Correcciones»): decided by
   * [com.example.phone.RouteFollowUpPolicy] over the phone's record of the latest routed request. Null when the turn is
   * not one: it goes on as a new request. Nothing is resent silently and nothing is added to a provider's input.
   */
  private suspend fun routeFollowUp(text: String, onDispatched: () -> Unit,
    chosen: com.example.phone.ChosenDestination = com.example.phone.ChosenDestination.AUTO): Outcome? {
    val app = getApplication<Application>()
    val agent = com.example.phone.AgentIdentity.name(app)
    val followUp = com.example.phone.RouteFollowUp.parse(text, agent) ?: return null
    val context = routedRequests.context()?.let { com.example.phone.RouteActivity.effective(app, it) }
    val latest = routedRequests.latest()?.let { com.example.phone.RouteActivity.effective(app, it) }
    // A bare destination with nothing routed before is not a correction: the turn goes on (it may be a new request).
    if (latest == null && (followUp is com.example.phone.RouteFollowUp.Continue)) return null
    val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
    val action = com.example.phone.RouteFollowUpPolicy.decide(followUp, context?.entry, latest?.entry, context?.thread, agent) {
      format.format(java.util.Date(it))
    }
    traceRequest = null
    // Chosen for Insto (1.85.0): a follow-up may answer on the phone, never send anything out.
    if (chosen == com.example.phone.ChosenDestination.INSTO && (action is com.example.phone.RouteFollowUpPolicy.Action.Deliver ||
        action is com.example.phone.RouteFollowUpPolicy.Action.ContinueInThread || action is com.example.phone.RouteFollowUpPolicy.Action.Confirm)) {
      retainDecisionRequest(com.example.phone.ChosenDestination.INSTO_ONLY)
      return Outcome.Handled
    }
    when (action) {
      com.example.phone.RouteFollowUpPolicy.Action.Pass -> return null
      is com.example.phone.RouteFollowUpPolicy.Action.Answer -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_FOLLOW_UP_ANSWERED)
        panelLocal.routed(action.message)
      }
      // 1.85.0 (docs/APRENDIZAJE.md): saved through the learning coordinator, so it is checked against what was
      // already taught and can be seen, edited and revoked in «Lo aprendido». Nothing is resent.
      is com.example.phone.RouteFollowUpPolicy.Action.Learn -> {
        val coordinator = RoutingLearningAccess.coordinator(app, learnedPhrases)
        val target = com.example.phone.LearningTarget.of(action.destination)
        val scope = if (action.pattern) com.example.data.RoutingLearningCoordinator.Scope.STRUCTURE
          else com.example.data.RoutingLearningCoordinator.Scope.EXACT
        val message = withContext(Dispatchers.IO) {
          var outcome = coordinator.save(com.example.data.RoutingLearningCoordinator.Draft(action.text, target, scope = scope))
          // A request with no general shape is kept as the exact phrase, saying so.
          if (action.pattern && outcome is com.example.data.RoutingLearningCoordinator.Outcome.Failed &&
            coordinator.preview(com.example.data.RoutingLearningCoordinator.Draft(action.text, target, scope = scope))
              is com.example.data.RoutingLearningCoordinator.Preview.Invalid) {
            outcome = coordinator.save(com.example.data.RoutingLearningCoordinator.Draft(action.text, target))
            if (outcome is com.example.data.RoutingLearningCoordinator.Outcome.Saved)
              return@withContext "Ese pedido no tiene una forma general que pueda guardar sin sus datos; guardé el pedido exacto. " +
                outcome.message
          }
          when (outcome) {
            is com.example.data.RoutingLearningCoordinator.Outcome.Saved -> {
              com.example.phone.LocalCounters.add(if (action.pattern) com.example.phone.LocalCounters.Key.ROUTE_PATTERN_SAVED
                else com.example.phone.LocalCounters.Key.ROUTE_LEARNED_SAVED)
              outcome.message
            }
            is com.example.data.RoutingLearningCoordinator.Outcome.Failed -> outcome.message
          }
        }
        panelLocal.routed(message)
      }
      com.example.phone.RouteFollowUpPolicy.Action.Reinterpret -> correctInterpretation(onDispatched)
      // 1.85.0: only the start of the request is left; it opens for the person to complete, nothing is sent.
      is com.example.phone.RouteFollowUpPolicy.Action.Rewrite -> {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = action.preview, transcript = null,
          error = null, status = action.message)
      }
      is com.example.phone.RouteFollowUpPolicy.Action.Confirm -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_DUPLICATE_AVOIDED)
        offerDestinations(action.text, InterpretationResult.External(action.destination, com.example.phone.DeliveryMode.CONFIRM,
          DestinationBasis.NONE), reason = action.reason)
      }
      is com.example.phone.RouteFollowUpPolicy.Action.Deliver -> {
        com.example.phone.LocalCounters.add(if (followUp is com.example.phone.RouteFollowUp.Continue)
          com.example.phone.LocalCounters.Key.ROUTE_CONTINUED else com.example.phone.LocalCounters.Key.ROUTE_POST_CORRECTION)
        if (followUp is com.example.phone.RouteFollowUp.Redirect && !followUp.repeat) {
          routingSettings.destinationPreferences.noteCorrection(action.text, action.destination)
          context?.entry?.destination?.takeIf { it != action.destination }?.let { missed.noteMisrouted(action.text, it) }
        }
        val route = noteRoute(action.text, action.destination, DestinationBasis.EXPLICIT, com.example.phone.RouteState.QUEUED,
          parentId = action.parentId)
        clearResultCard()
        deliverExternal(action.text, action.destination, onDispatched, route) { error ->
          offerDestinations(action.text, InterpretationResult.External.recognized(action.destination, DestinationBasis.EXPLICIT),
            error = error, route = route)
        }
        action.note?.let { note -> android.widget.Toast.makeText(app, note, android.widget.Toast.LENGTH_LONG).show() }
      }
      is com.example.phone.RouteFollowUpPolicy.Action.ContinueInThread -> {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_CONTINUED)
        val route = noteRoute(action.text, Destination.DOT, DestinationBasis.EXPLICIT, com.example.phone.RouteState.QUEUED,
          parentId = action.parentId)
        showDestination(Destination.DOT)
        clearResultCard()
        val handoff = toAgent(route) { instinctChat.deliverInThread(action.text, action.threadTs) }
        noteAgentDelivery(route, handoff.delivery)
        if (handoff.left) {
          ActionRepeatMemory.markOther()
          finishHandoff(onDispatched)
        }
      }
    }
    return Outcome.Handled
  }

  /**
   * A long press on the pill's destination tag (1.84.0): why the request went there, its state and how to correct it.
   * Read from the phone's own record; nothing is sent.
   */
  fun explainRoute() {
    val label = floatingState.value.destinationLabel ?: return
    if (label == DestinationStatus.LOCAL) {
      panelLocal.routed("Se resolvió en el teléfono: es una orden que Insto ejecuta sin mandarla a ChatGPT ni al agente.")
      return
    }
    val app = getApplication<Application>()
    val agent = com.example.phone.AgentIdentity.name(app)
    val latest = routedRequests.latest()?.let { com.example.phone.RouteActivity.effective(app, it).entry }
    val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
    val action = com.example.phone.RouteFollowUpPolicy.decide(com.example.phone.RouteFollowUp.Explain, latest, latest, null, agent) {
      format.format(java.util.Date(it))
    }
    (action as? com.example.phone.RouteFollowUpPolicy.Action.Answer)?.let { panelLocal.routed(it.message) }
  }

  /**
   * «Corregir interpretación» (1.85.0, docs/APRENDIZAJE.md): opens the learning editor with the latest request Insto
   * interpreted, from the pill's tag menu or by voice. Nothing runs or is resent; cancelling keeps the case for later.
   */
  fun correctInterpretation(onDispatched: () -> Unit = {}) {
    val app = getApplication<Application>()
    viewModelScope.launch {
      val latest = withContext(Dispatchers.IO) { RoutingLearningAccess.latest(app) }
      if (latest == null) {
        panelLocal.routed("No hay un pedido reciente para corregir. Podés enseñar uno desde Aprendizaje, en Insto Main.")
        return@launch
      }
      val intent = RoutingLearningAccess.intent(app, latest, com.example.phone.AgentIdentity.name(app))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
      runCatching { app.startActivity(intent) }
        .onSuccess { finishHandoff(onDispatched) }
        .onFailure { panelLocal.routed("No pude abrir el editor. Corregilo desde Aprendizaje, en Insto Main.") }
    }
  }

  /**
   * «Corregir interpretación» on a log entry (1.85.0): the learning editor with the words that asked for that action,
   * when the phone kept them ([com.example.phone.ActionTrace]). Nothing runs again.
   */
  fun correctRecentAction(id: String) {
    val app = getApplication<Application>()
    viewModelScope.launch {
      val found = withContext(Dispatchers.IO) {
        val heard = runCatching { com.example.phone.ActionTrace.read(app, id)?.heard }.getOrNull()
        val summary = runCatching { com.example.phone.PanelHistory.recent(app, 50).firstOrNull { it.id == id }?.summary }.getOrNull()
        heard?.takeIf { it.isNotBlank() }?.let { it to summary }
      }
      if (found == null) {
        android.widget.Toast.makeText(app, "No guardé las palabras de ese pedido. Enseñalo desde Aprendizaje.",
          android.widget.Toast.LENGTH_LONG).show()
        return@launch
      }
      runCatching {
        app.startActivity(RoutingLearningAccess.intent(app, found.first, found.second, com.example.phone.LearningTarget.INSTO,
          review = true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
      }
    }
  }

  /** «Mandáselo al Dot», «preguntale a ChatGPT», «es una orden del teléfono», «no, dejalo», «mejor te explico». */
  private fun answerDestinationCard(reply: DestinationCues.Reply, onDispatched: () -> Unit) {
    val choice = when (reply) {
      DestinationCues.Reply.CHATGPT -> InstinctChoice.CHATGPT
      DestinationCues.Reply.DOT -> InstinctChoice.TEXT
      DestinationCues.Reply.CANCEL -> InstinctChoice.CANCEL
      DestinationCues.Reply.EDIT, DestinationCues.Reply.PHONE -> InstinctChoice.EDIT
      // A prohibition never chooses: nothing goes there and the card stays for another destination.
      DestinationCues.Reply.NOT_CHATGPT, DestinationCues.Reply.NOT_DOT -> {
        val name = if (reply == DestinationCues.Reply.NOT_CHATGPT) "ChatGPT" else com.example.phone.AgentIdentity.name(getApplication())
        floatingState.value = floatingState.value.copy(error = null, status = "No se envía a $name. Elegí otro destino o cancelá.")
        return
      }
    }
    chooseInstinctSend(choice, onDispatched, spoken = true,
      prompt = if (reply == DestinationCues.Reply.PHONE) PHONE_ORDER_PROMPT else null)
  }

  /**
   * The destination card's buttons. TEXT and AUDIO go to the agent; CHATGPT to the ChatGPT app; EDIT reopens the text
   * (to reword it or say it as a phone order: it is interpreted again); CANCEL drops it; REMEMBER saves the offered
   * destination, with the person's authorization, and delivers there.
   */
  enum class InstinctChoice { TEXT, AUDIO, EDIT, CHATGPT, CANCEL, REMEMBER, PHONE }

  fun chooseInstinctSend(choice: InstinctChoice, onDispatched: () -> Unit) =
    if (choice == InstinctChoice.PHONE) chooseInstinctSend(InstinctChoice.EDIT, onDispatched, false, PHONE_ORDER_PROMPT)
    else chooseInstinctSend(choice, onDispatched, false, null)

  private fun chooseInstinctSend(choice: InstinctChoice, onDispatched: () -> Unit, spoken: Boolean, prompt: String?) {
    val card = destinationChoice.take(spoken) ?: return
    val text = card.text
    when (choice) {
      InstinctChoice.EDIT -> {
        // 1.85.0: the card's request ends as edited; the edited one, once it leaves, continues it (noteRoute).
        card.routeId?.let { routedRequests.update(it, com.example.phone.RouteState.CANCELLED, failure = EDITED_NOTE) }
        floatingSession.discardPending()
        sessions.begin(com.example.session.SessionState.CAPTURING)
        editedRoute = card.routeId?.let { floatingGeneration to it }
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = text, transcript = null,
          status = prompt ?: "Corregí el pedido y envialo.")
        return
      }
      InstinctChoice.CANCEL -> {
        card.routeId?.let { routedRequests.update(it, com.example.phone.RouteState.CANCELLED, failure = "Lo cancelaste en la tarjeta: no se envió nada.") }
        floatingSession.discardPending()
        sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, transcript = null, error = null,
          status = "Pedido cancelado. No se envió nada.")
        return
      }
      else -> Unit
    }
    val destination = when (choice) {
      InstinctChoice.CHATGPT -> Destination.CHATGPT
      InstinctChoice.REMEMBER -> card.remember ?: return
      else -> Destination.DOT
    }
    ExternalDelivery.chosen(card, destination)
    // The record follows the person's choice: the destination and why (a correction is the person's own decision), as
    // a new attempt (1.85.0): a late report of an earlier attempt never moves this one.
    val route = card.routeId?.let { id ->
      routedRequests.get(id)?.let { previous ->
        val basis = if (previous.destination == destination) previous.basis else DestinationBasis.NONE
        routedRequests.reattempt(id, destination, basis,
          com.example.phone.RoutedRequest.why(basis, destination, com.example.phone.AgentIdentity.name(getApplication())))
          ?.let { com.example.phone.RouteRef(id, it) }
      }
    } ?: noteRoute(text, destination, DestinationBasis.NONE, com.example.phone.RouteState.QUEUED)
    if (choice == InstinctChoice.REMEMBER) {
      if (routingSettings.destinationPreferences.remember(text, destination, System.currentTimeMillis()))
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ROUTE_LEARNED_SAVED)
    } else if (card.suggested != destination) {
      routingSettings.destinationPreferences.noteCorrection(text, destination)
      // 1.85.0: the person corrected where it went; the case waits in «Aprendizaje» to be taught on purpose.
      card.suggested?.let { missed.noteMisrouted(text, it) }
    }
    val generation = floatingGeneration
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
    floatingJob = viewModelScope.launch {
      if (choice == InstinctChoice.AUDIO) {
        val recording = pendingFloatingAudio
        if (recording == null) { destinationChoice.missingAudio(card); return@launch }
        pendingTranscript = null
        forgetMissed(text)
        ActionRepeatMemory.markOther()
        val delivery = toAgent(route) { dispatchToAgent(InstinctChatPanel.Request.Audio(recording), onDispatched) }
        noteAgentDelivery(route, delivery)
        if (sessions.isCurrent(generation) && isActive) floatingState.value.error?.let { destinationChoice.retain(card, it) }
        return@launch
      }
      deliverExternal(text, destination, onDispatched, route) { error ->
        if (sessions.isCurrent(generation)) destinationChoice.retain(card, error)
      }
    }
  }

  internal var pendingRequestStore: (Application) -> com.example.phone.PendingRequestStore =
    { com.example.phone.PendingRequestStore.of(it) }
  private val pendingRequests by lazy {
    PendingRequestsPanel(application, viewModelScope, audioDispatcher, floatingSession, floatingState,
      { pendingRequestStore(application) }, { networkAvailable() },
      { transcribingAudio || decidingRequest || confirmation != null || activeWorkflow() != null },
      { nowPanel.refresh() }, ::sendFloatingAudio, ::sendFloatingText)
  }

  fun runPendingRequest(id: String, onDispatched: () -> Unit) = pendingRequests.run(id, onDispatched)
  fun discardPendingRequest(id: String) = pendingRequests.discard(id)

  private fun needsInternet() {
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LOCAL_NEEDS_INTERNET)
    sessions.transition(floatingGeneration, com.example.session.SessionState.IDLE)
    retainDecisionRequest(GeminiCoordinator.OFFLINE_MESSAGE)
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

  private suspend fun dispatchFloatingAudio(audio: RecordedAudio, onDispatched: () -> Unit) =
    dispatchToAgent(InstinctChatPanel.Request.Audio(audio), onDispatched)

  /** One send to the agent; returns how it ended (null: nothing was attempted), for that request's own record. */
  private suspend fun dispatchToAgent(request: InstinctChatPanel.Request, onDispatched: () -> Unit): com.example.phone.AgentDelivery? {
    if (offlinePipeline) { needsInternet(); return null }
    if (request is InstinctChatPanel.Request.Text && request.recording != null)
      floatingState.value = floatingState.value.copy(status = AgentSendStatus.of(com.example.phone.AgentIdentity.name(getApplication())))
    return instinctChat.submit(request, ::prepareFloatingAssistantWithPrefs, ::retainDecisionRequest) {
      if (request is InstinctChatPanel.Request.Text && request.recording != null) followUpExcluded = true
      finishInstinctDispatch(onDispatched)
    }
  }

  /** The panel's Instinct buttons: [InstinctChatPanel]. */
  private val instinctChat: InstinctChatPanel by lazy {
    InstinctChatPanel(getApplication(), viewModelScope, floatingSession, object : InstinctChatPanel.Host {
      override var state: FloatingAssistantState
        get() = floatingState.value
        set(value) { floatingState.value = value }
      override fun clearScreenshot() = this@MainViewModel.clearScreenshot()
      override fun finishDispatch(onDispatched: () -> Unit) {
        followUpExcluded = true
        finishInstinctDispatch(onDispatched)
      }
      override fun refreshNow() = nowPanel.refresh()
    })
  }

  fun openFloatingInstinct(onDispatched: () -> Unit) = instinctChat.open(onDispatched)

  /** «Abrir y enviar a mano»: the agent's Slack DM with the prepared text on the clipboard ([InstinctChatPanel]). */
  fun openFloatingInstinctManually(onDispatched: () -> Unit) = instinctChat.openManually(onDispatched)

  fun sendFloatingText(onDispatched: () -> Unit) {
    if (floatingState.value.mode == FloatingMode.SENDING || floatingState.value.text.isBlank() ||
      floatingState.value.screenshotSelected) return
    clearScreenshot()
    floatingSession.stopCapture()
    dropUnlock()
    // The destination card stays for a spoken or typed answer; the next turn drops it otherwise (routeTurn).
    val text = rewritten(floatingState.value.text)
    pendingRequests.resolvePersisted()
    val generation = beginRequestWithQuery(com.example.session.SessionState.INTERPRETING)
    clearResultCard()
    floatingPaused = false
    // Typed text is the person's own: no local-transcription rules, the usual remote interpretation.
    localRequest = null; offlinePipeline = false
    floatingJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      val delivery = deliveryInput.route(PanelDeliveryInput.Source.Text(text), generation) { turn, voice ->
        routeFloatingRequest(turn, onDispatched, voice)
      }
      finishRouting(delivery, onDispatched)
    }
  }

  internal fun recordAssistantLatency(stage: VoiceLatencyStage, millis: Long) = latencies.recordAssistantLatency(stage, millis)

  private fun finishInstinctDispatch(onDispatched: () -> Unit) {
    // The same request can finish after a pill/Inicio handoff, with its original window's callback.
    floatingState.value = floatingState.value.copy(text = "", attachment = null, needsGroqKey = false,
      needsWhatsAppAccessibility = false)
    dismissHomeRequest()
    onDispatched()
  }



  init {
    // A waiting proposal is shown as soon as the request in progress ends, whatever ended it.
    viewModelScope.launch { floatingState.collect { if (proposals.waitingProposals.isNotEmpty()) proposals.presentWaitingProposal() } }
  }

  private val home = HomePanel(application, viewModelScope, repository, ::livePreferences, transcription.files::transcribe)
  private val settings get() = home.settings
  val recordingUi: StateFlow<RecordingUiState> get() = home.recordingUi
  val uiState: StateFlow<PingAssistUiState> get() = home.uiState
  fun refreshSystemStatus() = home.refreshSystemStatus()
  fun clearBanner() = home.clearBanner()
  fun showInfoBanner(message: String) = home.showInfoBanner(message)
  fun showErrorBanner(message: String) = home.showErrorBanner(message)

  fun markMicPermissionPrompted() = settings.markMicPermissionPrompted()
  fun savePinnedContact(name: String, phone: String) = settings.savePinnedContact(name, phone)
  fun setActivationMode(mode: AssistantActivationMode) = settings.setActivationMode(mode)
  fun setOrbHoldBehavior(behavior: OrbHoldBehavior) = settings.setOrbHoldBehavior(behavior)
  fun setPreferredFlavor(flavor: WhatsAppFlavor) = settings.setPreferredFlavor(flavor)
  fun setVoiceRecordingMode(mode: VoiceRecordingMode) = settings.setVoiceRecordingMode(mode)
  fun setVolumeKeyTrigger(trigger: VolumeKeyTrigger) = settings.setVolumeKeyTrigger(trigger)
  fun setFloatingPillMode(mode: FloatingPillMode) = settings.setFloatingPillMode(mode)
  fun setEyesFreeAudioCues(enabled: Boolean) = settings.setEyesFreeAudioCues(enabled)
  fun setBoomerangReturn(enabled: Boolean) = settings.setBoomerangReturn(enabled)
  fun setNightWindowEnabled(enabled: Boolean) = settings.setNightWindowEnabled(enabled)

  fun testEyesFreeCue() = settings.testEyesFreeCue(uiState.value.preferences.eyesFreeAudioCues)

  fun clearLogs() = settings.clearLogs()

  fun openAgentChat() = home.openAgentChat()
  fun startRecording(lockedHandsFree: Boolean = false): Boolean {
    if (!PanelDictationDelivery.homeMayRecord(dictationController.active, floatingState.value.mode)) {
      home.showInfoBanner(PanelDictationDelivery.MICROPHONE_BUSY)
      return false
    }
    return home.startRecording(lockedHandsFree)
  }
  fun cancelRecording() = home.cancelRecording()
  fun stopAndSendRecording(onComplete: (Boolean) -> Unit = {}) = home.stopAndSendRecording(onComplete)

  override fun onCleared() {
    home.close()
    dictationController.close()
    dismissFloatingAssistant(endOperationalContext = false)
    detachInstinctProposals()
    super.onCleared()
  }

  init {
    live.add(this)
    // How text queries ended in ChatGPT (1.83.0): verified, prepared or uncertain. Counts only.
    // The activity follows each routed query's handoff by its id: verified, prepared, uncertain or failed.
    val app = application
    com.example.assist.ChatGptHandoff.routeObserver = { id, attempt, outcome ->
      com.example.phone.RoutedRequests.of(app).update(id, when (outcome) {
        com.example.assist.ChatGptHandoff.Outcome.SENT -> com.example.phone.RouteState.SENT
        com.example.assist.ChatGptHandoff.Outcome.PREPARED -> com.example.phone.RouteState.PREPARED
        com.example.assist.ChatGptHandoff.Outcome.UNCONFIRMED, com.example.assist.ChatGptHandoff.Outcome.UNSEEN ->
          com.example.phone.RouteState.UNCERTAIN
        com.example.assist.ChatGptHandoff.Outcome.NOT_WRITTEN, com.example.assist.ChatGptHandoff.Outcome.OTHER_TEXT ->
          com.example.phone.RouteState.FAILED
      }, failure = when (outcome) {
        com.example.assist.ChatGptHandoff.Outcome.UNSEEN -> com.example.assist.ChatGptHandoffDriver.Messages.UNSEEN
        com.example.assist.ChatGptHandoff.Outcome.NOT_WRITTEN -> com.example.assist.ChatGptHandoffDriver.Messages.NOT_WRITTEN
        com.example.assist.ChatGptHandoff.Outcome.OTHER_TEXT -> com.example.assist.ChatGptHandoffDriver.Messages.OTHER_TEXT
        else -> null
      }, attempt = attempt)
    }
    com.example.assist.ChatGptHandoff.observer = { outcome, textOnly ->
      if (textOnly) com.example.phone.LocalCounters.add(when (outcome) {
        com.example.assist.ChatGptHandoff.Outcome.SENT -> com.example.phone.LocalCounters.Key.CHATGPT_SENT
        com.example.assist.ChatGptHandoff.Outcome.PREPARED -> com.example.phone.LocalCounters.Key.CHATGPT_PREPARED
        com.example.assist.ChatGptHandoff.Outcome.UNCONFIRMED, com.example.assist.ChatGptHandoff.Outcome.UNSEEN ->
          com.example.phone.LocalCounters.Key.CHATGPT_UNCERTAIN
        com.example.assist.ChatGptHandoff.Outcome.NOT_WRITTEN, com.example.assist.ChatGptHandoff.Outcome.OTHER_TEXT ->
          com.example.phone.LocalCounters.Key.CHATGPT_FAILED
      })
    }
  }

  companion object {
    /** «Es una orden del teléfono»: back to the field, interpreted again; nothing runs from the card. */
    /** A request edited on the destination card: the record says so; the edited version is a new record. */
    internal const val EDITED_NOTE = "Lo editaste antes de enviarlo: la versión editada aparece aparte."
    internal const val PHONE_ORDER_PROMPT = "Decilo como orden del teléfono, por ejemplo «poné una alarma a las 7»."
    /** A screenshot's request that could not reach ChatGPT: the query and the capture stay (1.75.0). */
    internal const val CHATGPT_MISSING =
      "No se pudo abrir ChatGPT: no está instalado o no acepta imágenes. La consulta y la captura se conservan."
    internal const val CHATGPT_FAILED = "No se pudo abrir ChatGPT. La consulta y la captura se conservan para reintentar."
    /** How long the hotkey must stay down, after the assistant fires, to count as a hold. */
    const val HOLD_GRACE_MS = 350L
    /**
     * The view models still alive, weakly held. Tests stop their coroutines before restoring Dispatchers.Main
     * (testsupport/TestMain.kt): one resuming from Dispatchers.IO while Main is swapped fails the test at random.
     */
    internal val live: MutableSet<MainViewModel> =
      java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap()))
  }
}
