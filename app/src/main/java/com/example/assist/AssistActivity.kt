package com.example.assist

import android.os.SystemClock
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import com.example.ui.playHapticNow
import com.example.ui.theme.InstoMotion
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.speech.GroqSettingsActivity
import com.example.MainActivity
import com.example.data.AssistantPreferencesCache
import com.example.context.SharedTextIntents
import com.example.context.ContextRoutingEngine
import com.example.ui.MainViewModel
import com.example.ui.FloatingMode
import com.example.ui.screens.AssistOverlayScreen
import com.example.ui.theme.PingAssistTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first

class AssistActivity : ComponentActivity() {
  private val viewModel: MainViewModel by viewModels()
  private var warmup: Job? = null
  private var resultClose: Job? = null
  // A listening session can dispatch after rotation. Deliver its close to the current activity.
  private class ListeningDispatch {
    val completed = CompletableDeferred<Unit>()

    fun closePanel() {
      completed.complete(Unit)
    }
  }

  private var listeningDispatch: ListeningDispatch? = null

  /**
   * Closes the panel once its result card has been seen: after the «Deshacer» window, or [RESULT_LINGER_MILLIS]
   * without one; an undo's own card gets the same moment. A card still «Comprobando…» waits for its check (bounded by
   * the verifier's own limit). A new request clears the card and keeps the panel open.
   */
  private fun closeAfterResult(first: com.example.phone.ActionResultCard) {
    resultClose?.cancel()
    resultClose = lifecycleScope.launch {
      var shown = first
      while (true) {
        val linger = when {
          shown.verifying -> com.example.phone.OutcomeSettling.MEDIA_MILLIS + 500L
          else -> shown.undoUntil?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 400L } ?: RESULT_LINGER_MILLIS
        }
        val changed = kotlinx.coroutines.withTimeoutOrNull(linger) {
          viewModel.floatingAssistant.first { it.resultCard != shown }
        }
        val now = (changed ?: viewModel.floatingAssistant.value).resultCard ?: return@launch
        // The panel's own exit (1.42.0), without letting go of the session: as before, a card that closes by itself
        // keeps the follow-up context («¿y mañana?»).
        if (now == shown) { closePanel(release = false); return@launch }
        shown = now
      }
    }
  }
  private var autoSendEnabled by mutableStateOf(false)

  /** 1.42.0: the back gesture's preview and the panel's own exit, drawn by [AssistOverlayScreen]. */
  private val panelMotion = com.example.ui.screens.PanelMotion()
  /** Every way out goes through it, so [finish] runs once ([PanelCloser]). */
  private val closer by lazy { PanelCloser(lifecycleScope, ::finishWindow) }
  /**
   * What the panel showed when its own exit started: letting go of the session clears the state, and the panel must
   * not jump to another screen while it leaves.
   */
  private var frozenState by mutableStateOf<com.example.ui.FloatingAssistantState?>(null)

  /**
   * The person's close (1.42.0): back confirmed, the X, a tap outside without a draft, the result card's own close.
   * [release] lets go of the session at once (the microphone is free right away), as closing always did; a result card
   * that closes by itself never did. Then the panel goes down a little, shrinks and fades, and finishes; directly when
   * not resumed or with reduced motion. Sends and handoffs never come here: they use [finishPanel].
   */
  private fun closePanel(release: Boolean) {
    if (closer.closing) return
    val resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    val reduced = com.example.ui.theme.isReducedMotion(this)
    val animated = resumed && !reduced
    closer.close(resumed, reduced) {
      if (animated) {
        frozenState = viewModel.floatingAssistant.value
        panelMotion.closing = true
      }
      if (release) viewModel.dismissFloatingAssistant()
    }
  }

  /** A send, a handoff to another window or the toast of a completion: finish now, with the theme's transition. */
  private fun finishPanel() = closer.finishNow()

  private fun finishWindow(ownExit: Boolean) {
    // Only after the panel's own exit: the system's closing animation would play on top of it. Elsewhere the theme's.
    if (ownExit && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
    finish()
    if (ownExit && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      @Suppress("DEPRECATION")
      overridePendingTransition(0, 0)
    }
  }
  /**
   * Opened to show the history (the home screen's «Acciones recientes»): a silent panel. No microphone, no audio
   * permission request, no Gemini setup prompt and no network warm-up; the person can still tap the microphone. Kept
   * across recreation ([STATE_HISTORY_ONLY]) so a rotation never turns it into a listening panel.
   */
  private var historyOnly = false
  private var screenOffRegistered = false
  private val screenOff = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = viewModel.clearScreenshot()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    val opened = SystemClock.elapsedRealtime()
    // Keep the launch state even if the panel wakes the display before Compose requests focus.
    val screenInteractiveAtLaunch = intent?.getBooleanExtra(EXTRA_SCREEN_INTERACTIVE_AT_LAUNCH, true) != false &&
      getSystemService(PowerManager::class.java)?.isInteractive == true
    super.onCreate(savedInstanceState)
    // La app es siempre oscura: íconos claros en las barras aunque el sistema esté en modo claro.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    if (intent?.action == ACTION_OPEN_CHAT) {
      // Decided without blocking: immediate when preferences are loaded, otherwise once the first value arrives.
      // Nothing is drawn meanwhile, so no screen shows stale or default preferences.
      lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        val prefs = AssistantPreferencesCache.of(this@AssistActivity).awaitCurrent()
        if ((ContextRoutingEngine.resolveRoute(this@AssistActivity, prefs).contact ?: prefs.pinnedContact) == null) {
          startActivity(Intent(this@AssistActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_PROMPT_CONTACT_SETUP, true))
        } else {
          viewModel.openPinnedWhatsAppChat(prefs)
        }
        finishPanel()
      }
      return
    }
    historyOnly = savedInstanceState?.getBoolean(STATE_HISTORY_ONLY)
      ?: (intent?.getBooleanExtra(EXTRA_RECENT_ACTIONS, false) == true)
    val standardAssist = intent?.action == Intent.ACTION_ASSIST
    val dispatch = (lastCustomNonConfigurationInstance as? ListeningDispatch) ?: ListeningDispatch()
    listeningDispatch = dispatch
    val onListeningDispatched = dispatch::closePanel
    lifecycleScope.launch {
      dispatch.completed.await()
      if (!isChangingConfigurations) finishPanel()
    }
    viewModel.prepareFloatingAssistant()
    // A request kept without Internet («Hacer ahora», 1.43.0) opens the panel like a proposal: never the microphone.
    // An example from the catalog (1.44.0) opens it the same way: the phrase in the field, never the microphone.
    val launchedForProposal = savedInstanceState == null &&
      (receiveProposalConfirmation(intent) || receivePendingRun(intent) || receivePrefill(intent) || receiveNowAction(intent) ||
        receiveProactive(intent))
    if (com.example.BuildConfig.DEBUG) {
      com.example.phone.ProviderHttp.connectionLogger = { android.util.Log.d("InstoVoiceLatency", it) }
    }
    if (savedInstanceState == null && !historyOnly) warmup = lifecycleScope.launch(Dispatchers.IO) {
      com.example.phone.ProviderHttp.warm(com.example.phone.GeminiSettings(this@AssistActivity).isEnabled())
    }
    if (savedInstanceState == null) receiveSharedText(intent)
    if (savedInstanceState == null) receiveScreenshotInvocation(intent)
    // From the home screen: the panel opens with its recent actions shown, silently.
    if (savedInstanceState == null && historyOnly) viewModel.openRecentActionsFromHome()
    // SCREEN_OFF is a protected system broadcast. Android also allows this registration before API 33.
    registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
    screenOffRegistered = true
    lifecycleScope.launch {
      ScreenCapture.available.collect { viewModel.refreshScreenshot() }
    }
    // A native handoff can stop this window before Compose gets another frame.
    // Observe until destruction so completion still closes the stopped overlay.
    lifecycleScope.launch {
      viewModel.floatingAssistant.collect {
        viewModel.consumePhoneActionCompletion()?.let { message ->
          val card = viewModel.floatingAssistant.value.resultCard
          // The result card, in the panel: it closes by itself (about 6 s with «Deshacer», a moment without). Handed to
          // another app, or with the panel already behind it, the same words go in a toast and the panel closes now.
          if (card != null && card.verdict != com.example.phone.OutcomeVerdict.NOT_OBSERVABLE &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) closeAfterResult(card)
          else {
            Toast.makeText(this@AssistActivity, card?.let { "${it.title}. ${it.line}" } ?: message, Toast.LENGTH_SHORT).show()
            finishPanel()
          }
        }
      }
    }
    window.decorView.doOnPreDraw {
      viewModel.recordAssistantLatency(com.example.audio.VoiceLatencyStage.OPEN, SystemClock.elapsedRealtime() - opened)
    }
    setContent {
      PingAssistTheme {
        val live by viewModel.floatingAssistant.collectAsStateWithLifecycle()
        // While the panel leaves by itself it keeps showing what it showed (1.42.0).
        val state = frozenState ?: live
        val gemini = remember { com.example.phone.GeminiSettings(this@AssistActivity) }
        // Car or Bluetooth audio: simple panel with a big microphone. Read once per panel; routing is unchanged.
        val preferencesCache = remember { AssistantPreferencesCache.of(this@AssistActivity) }
        var openKeyboardWithAssistant by remember { mutableStateOf<Boolean?>(null) }
        var carMode by remember {
          mutableStateOf(preferencesCache.current
            ?.let { ContextRoutingEngine.resolveRoute(this@AssistActivity, it).isCarOrBluetoothActive } == true)
        }
        LaunchedEffect(Unit) {
          val prefs = preferencesCache.awaitCurrent()
          carMode = ContextRoutingEngine.resolveRoute(this@AssistActivity, prefs).isCarOrBluetoothActive
          openKeyboardWithAssistant = prefs.openKeyboardWithAssistant
        }
        // While driving, listening starts at once instead of waiting on the Gemini setup prompt. Never over the history.
        var showGeminiSetup by androidx.compose.runtime.saveable.rememberSaveable {
          mutableStateOf(!historyOnly && !carMode && gemini.shouldPromptSetup())
        }
        val setupShownAtLaunch = remember { showGeminiSetup }
        val workflowActiveAtLaunch = remember { state.workflowActive }
        val learnedPhrases by remember {
          com.example.data.LearnedPhraseStore(this@AssistActivity).uiSettings
        }.collectAsStateWithLifecycle(initialValue = null)
        val phraseSuggestions = remember(learnedPhrases) {
          learnedPhrases?.takeIf { it.enabled }?.entries.orEmpty().sortedByDescending { it.uses }
            .take(3).map { it.display ?: it.phrase }
        }
        var hasMic by remember { mutableStateOf(hasMicrophonePermission()) }
        var startAfterPermission by remember { mutableStateOf(false) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          hasMic = granted
          if (granted && startAfterPermission && (state.screenshotSelected || state.mode != FloatingMode.TYPING)) {
            viewModel.startFloatingListening(onListeningDispatched)
          }
          startAfterPermission = false
        }
        val groqSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
          if (result.resultCode == RESULT_OK && viewModel.floatingAssistant.value.needsGroqKey) {
            viewModel.sendFloatingAudio { finishPanel() }
          }
        }
        val geminiSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
          if (result.resultCode == RESULT_OK && hasMic &&
            viewModel.floatingAssistant.value.mode == FloatingMode.IDLE
          ) {
            viewModel.resumeFloatingAssistant()
            viewModel.startFloatingListening(onListeningDispatched)
          }
        }
        val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          viewModel.onFloatingCameraPermission(granted)
        }
        LaunchedEffect(state.openSettings) {
          val target = state.openSettings ?: return@LaunchedEffect
          viewModel.settingsOpened()
          viewModel.pauseFloatingAssistant()
          startActivity(Intent(this@AssistActivity, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
            .putExtra(MainActivity.EXTRA_SETTINGS_TARGET, target)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
          finishPanel()
        }
        // «¿Qué podés hacer?» (1.44.0): the catalog, opened once; the panel leaves as it does for Ajustes.
        LaunchedEffect(state.openCatalog) {
          val category = state.openCatalog ?: return@LaunchedEffect
          viewModel.catalogOpened()
          openCatalog(category)
        }
        // Ejemplos con tus datos (1.44.0): read again when the learned chips change; off the main thread.
        LaunchedEffect(learnedPhrases) {
          val all = learnedPhrases?.takeIf { it.enabled }?.entries.orEmpty().sortedByDescending { it.uses }.map { it.display ?: it.phrase }
          viewModel.refreshExamples(all.drop(3), phraseSuggestions)
        }
        // A finished action may have ended a timer or a mode: the strip reads its sources again.
        LaunchedEffect(state.resultCard?.id) { if (state.resultCard != null) viewModel.refreshNowStrip() }
        val fixPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          val asked = pendingFixPermission
          pendingFixPermission = null
          if (!granted && asked != null && !shouldShowRequestPermissionRationale(asked)) {
            // Denied for good: Android's page for Insto; coming back checks it again.
            viewModel.pauseFloatingAssistant()
            com.example.ui.PhoneReadiness.appDetails(this@AssistActivity)
          } else viewModel.checkFix { com.example.ui.PhoneReadiness.met(this@AssistActivity, it) }
        }
        LaunchedEffect(state.needsCamera) {
          if (state.needsCamera) cameraPermission.launch(Manifest.permission.CAMERA)
        }
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          viewModel.onFloatingNotificationsPermission(granted)
        }
        LaunchedEffect(state.needsNotifications) {
          if (state.needsNotifications && android.os.Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          viewModel.onFloatingContactsPermission(granted)
        }
        LaunchedEffect(state.needsContacts) {
          if (state.needsContacts) contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        }
        val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
          viewModel.onFloatingCalendarPermission(it)
        }
        LaunchedEffect(state.needsCalendarRead) {
          if (state.needsCalendarRead) calendarPermission.launch(Manifest.permission.READ_CALENDAR)
        }
        val weatherPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
          viewModel.onFloatingWeatherPermission()
        }
        LaunchedEffect(state.needsWeatherLocation) {
          if (state.needsWeatherLocation) weatherPermission.launch(arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
          ))
        }
        LaunchedEffect(state.unlockRequest) {
          state.unlockRequest?.let(::requestUnlock)
        }
        val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
          if (uri != null) viewModel.selectFloatingAttachment(uri)
        }
        LaunchedEffect(Unit) {
          // Confirming an Instinct proposal opens the panel to run it, never the microphone; nor does the history.
          if (savedInstanceState == null && hasMic && !showGeminiSetup && !state.workflowActive && !launchedForProposal &&
            !historyOnly)
            viewModel.startFloatingListening(onListeningDispatched)
        }
        val autoFocusText = shouldAutoFocusAssistText(
          enabled = openKeyboardWithAssistant == true,
          firstCreation = savedInstanceState == null,
          standardAssist = standardAssist,
          screenInteractiveAtLaunch = screenInteractiveAtLaunch,
          historyOnly = historyOnly,
          carMode = carMode,
          launchedForProposal = launchedForProposal,
          workflowActive = workflowActiveAtLaunch || state.workflowActive,
          showGeminiSetup = setupShownAtLaunch || showGeminiSetup,
        )
        if (showGeminiSetup) {
          AlertDialog(
            onDismissRequest = { showGeminiSetup = false },
            title = { Text("Configurá Gemini Decisions") },
            text = { Text("Gemini Decisions ayuda a interpretar pedidos nuevos. Podés configurar la clave ahora o seguir usando las acciones locales y el envío a Instinct.") },
            confirmButton = {
              TextButton(onClick = {
                showGeminiSetup = false
                viewModel.pauseFloatingAssistant()
                geminiSetup.launch(
                  Intent(this@AssistActivity, GroqSettingsActivity::class.java)
                    .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.PROVIDER_GEMINI),
                )
              }) { Text("Configurar Gemini") }
            },
            dismissButton = {
              TextButton(onClick = {
                gemini.continueLocally()
                showGeminiSetup = false
                if (hasMic && viewModel.floatingAssistant.value.mode == FloatingMode.IDLE) {
                  viewModel.resumeFloatingAssistant()
                  viewModel.startFloatingListening(onListeningDispatched)
                }
              }) { Text("Configurar después") }
            },
          )
        }
        val dismiss = { closePanel(release = true) }
        // Back (1.42.0). With a screenshot selected it only drops it, without preview or close. While closing it does
        // nothing more (enabled, so the system does not finish the window on its own).
        BackHandler(enabled = panelMotion.closing || state.screenshotSelected) {
          if (!panelMotion.closing) viewModel.clearScreenshot()
        }
        // Otherwise the gesture previews the close: the panel shrinks towards 0.94 from its bottom edge, drops up to
        // 24 dp and the veil fades in proportion. Nothing is stopped while the finger moves (microphone, recording,
        // speech, requests): only a confirmed back closes, exactly as before. Cancelled, it settles back.
        val view = androidx.compose.ui.platform.LocalView.current
        val backScope = androidx.compose.runtime.rememberCoroutineScope()
        androidx.activity.compose.PredictiveBackHandler(enabled = !panelMotion.closing && !state.screenshotSelected) { events ->
          val reduced = com.example.ui.theme.isReducedMotion(this@AssistActivity)
          var armed = false
          try {
            events.collect { event ->
              if (reduced) return@collect
              panelMotion.back.snapTo(com.example.ui.screens.PanelMotion.easeBack(event.progress))
              com.example.ui.AssistPhases.backThreshold(armed, event.progress)?.let {
                armed = it == com.example.ui.PhaseHaptic.THRESHOLD_ON
                view.playHapticNow(it)
              }
            }
            dismiss()
          } catch (cancelled: kotlinx.coroutines.CancellationException) {
            backScope.launch {
              panelMotion.back.animateTo(0f,
                androidx.compose.animation.core.tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
            }
            throw cancelled
          }
        }
        // The panel's own exit: down ~40 dp, to 0.97 and out, with the veil; then finish (or at the 400 ms limit).
        LaunchedEffect(panelMotion.closing) {
          if (!panelMotion.closing) return@LaunchedEffect
          panelMotion.exit.animateTo(1f,
            androidx.compose.animation.core.tween(InstoMotion.Medium, easing = InstoMotion.Exit))
          closer.animationEnded()
        }
        val level = viewModel.floatingAmplitude.collectAsStateWithLifecycle()
        androidx.compose.runtime.CompositionLocalProvider(com.example.ui.screens.LocalFloatingLevel provides level) {
          AssistOverlayScreen(
            state = state,
            extras = com.example.ui.PanelExtrasCallbacks(
              onNotesToggle = viewModel::toggleNote, onNotesShare = viewModel::shareNotes, onNotesUndo = viewModel::undoNotes,
              onLearn = viewModel::learnFromAi, onLearnNever = viewModel::neverLearnFromAi,
              onRechooseContact = viewModel::rechooseContact, onStopFollowUp = viewModel::stopAnswerSpeech,
              onEditHeard = { viewModel.editHeardPhrase(it) }, onRememberWord = viewModel::rememberWord,
              now = com.example.ui.components.NowStripActions(onToggle = viewModel::toggleNowStrip,
                onAct = { item -> viewModel.runNowItem(item) { finishPanel() } }, onDiscard = viewModel::discardNowItem),
              onFix = { fix ->
                if (viewModel.applyFix(fix) { finishPanel() }) {
                  if (fix is com.example.ui.PanelFix.Permission) {
                    pendingFixPermission = fix.permission
                    fixPermission.launch(fix.permission)
                  } else {
                    viewModel.pauseFloatingAssistant()
                    com.example.ui.PhoneReadiness.open(this@AssistActivity, fix)
                  }
                }
              },
              fixCanWait = viewModel::fixCanWait, onFixShown = viewModel::fixShown,
              onOpenCatalog = { openCatalog("") },
              onContextChip = viewModel::tapContextChip, onContextKeep = viewModel::keepContextChip,
              onContextDiscard = viewModel::discardContextChip, onContextCorrect = viewModel::correctContextChip,
              routine = com.example.ui.components.RoutineDraftActions(onRename = viewModel::renameRoutineDraft,
                onToggle = viewModel::toggleRoutineDraftStep, onSave = viewModel::saveRoutineDraft, onCancel = viewModel::cancelRoutineDraft)),
            hasAudioPermission = hasMic,
            autoSendEnabled = autoSendEnabled,
            autoFocusText = autoFocusText,
            onTextFocus = {
              startAfterPermission = false
              viewModel.enterFloatingTextMode()
            },
            onTextChange = viewModel::updateFloatingText,
            onMicrophone = {
              hasMic = hasMicrophonePermission()
              if (hasMic) viewModel.startFloatingListening(onListeningDispatched)
              else {
                startAfterPermission = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
              }
            },
            onAttach = {
              startAfterPermission = false
              viewModel.enterFloatingTextMode()
              attachmentPicker.launch(arrayOf("*/*"))
            },
            onRemoveAttachment = viewModel::removeFloatingAttachment,
            onRemoveContext = { viewModel.setFloatingContext(null) },
            onScreenshot = viewModel::toggleScreenshot,
            onSend = {
              if (state.screenshotSelected && state.mode == FloatingMode.TYPING || state.attachment != null) {
                viewModel.sendFloatingAttachment { finishPanel() }
              } else if (state.mode == FloatingMode.TYPING) viewModel.sendFloatingText { finishPanel() }
              else viewModel.sendFloatingAudio { finishPanel() }
            },
            onConfigureGroq = {
              viewModel.pauseFloatingAssistant()
              groqSetup.launch(
                Intent(this, GroqSettingsActivity::class.java)
                  .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.PROVIDER_GROQ),
              )
            },
            onOpenSettings = {
              viewModel.pauseFloatingAssistant()
              startActivity(Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            },
            onConfigureContact = {
              viewModel.pauseFloatingAssistant()
              startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PROMPT_CONTACT_SETUP, true))
            },
            onConfirm = { accepted -> viewModel.confirmFloatingAction(accepted) { finishPanel() } },
            onChooseApp = viewModel::chooseFloatingApp,
            onChooseRepeat = viewModel::chooseRepeatOption,
            onCancelUnlock = viewModel::cancelUnlock,
            onChooseContact = viewModel::chooseFloatingContact,
            onContinueWorkflow = viewModel::continueFloatingWorkflow,
            onRetryWorkflow = viewModel::retryFloatingWorkflow,
            onCancelWorkflow = viewModel::cancelFloatingWorkflow,
            onInstinct = { viewModel.openFloatingInstinct { finishPanel() } },
            onManualSend = { viewModel.openFloatingInstinctManually { finishPanel() } },
            onInstinctChoice = { choice -> viewModel.chooseInstinctSend(choice) { finishPanel() } },
            onInstinctLocalAction = viewModel::runInstinctLocalAction,
            onOpenRecent = viewModel::openRecentActions,
            recentCallbacks = remember {
              com.example.ui.components.RecentActionsCallbacks(onClose = viewModel::closeRecentActions,
                onRepeat = viewModel::repeatRecentAction, onCheck = viewModel::checkRecentAction,
                onEdit = viewModel::editRecentAction, onPin = viewModel::pinRecentAction,
                onRunQuick = viewModel::runQuickAction, onUnpinQuick = viewModel::unpinQuickAction,
                onDelete = viewModel::deleteRecentActions, onClear = viewModel::clearRecentActions)
            },
            onDismissOverlay = dismiss,
            simpleMode = carMode,
            learnedPhrases = phraseSuggestions,
            onUndo = viewModel::undoFloatingResult,
            onInfoAction = viewModel::runInfoAction,
            onTouchCard = viewModel::stopAnswerSpeech,
            onHabit = viewModel::chooseHabit,
            onMuteHabit = viewModel::muteHabit,
            onSnoozeHabit = viewModel::snoozeHabit,
            onRunPending = { id -> viewModel.runPendingRequest(id) { finishPanel() } },
            onDiscardPending = viewModel::discardPendingRequest,
            motion = panelMotion,
          )
        }
      }
    }
  }

  override fun onPause() {
    com.example.phone.AndroidShortcutEngine.of(this).hidden(this)
    super.onPause()
  }

  override fun onResume() {
    super.onResume()
    com.example.alarmvoice.AlarmVoiceStopService.refreshTimerStandby(this)
    com.example.phone.AndroidShortcutEngine.of(this).visible(this)
    viewModel.resumeFloatingAssistant()
    autoSendEnabled = PingAutoSendAccessibilityService.isEnabled(this)
    if (!ScreenCapture.unlocked(this)) viewModel.clearScreenshot()
    viewModel.prepareFloatingAssistant()
    // Back from applying a fix (1.44.0): met, the request goes on; not met, the error stays.
    viewModel.checkFix { com.example.ui.PhoneReadiness.met(this, it) }
  }

  /** The permission a fix asked for, while Android's dialog is up. */
  private var pendingFixPermission: String? = null

  /** «Qué puede hacer Insto» (1.44.0): its own screen; the panel leaves, as for Ajustes. */
  private fun openCatalog(category: String) {
    viewModel.pauseFloatingAssistant()
    runCatching { startActivity(com.example.ui.CapabilitiesActivity.intent(this, category)) }
    finishPanel()
  }

  /**
   * «Cancelar» or «Terminar ahora» on the Inicio's strip «Ahora» (1.44.0): the person's tap, run here through the same
   * path as a spoken order (verifier, history, result card, «Deshacer»). Consumed once.
   */
  private fun receiveNowAction(incoming: Intent?): Boolean {
    val kind = incoming?.getStringExtra(EXTRA_NOW_ACTION)
      ?.let { runCatching { com.example.ui.NowStrip.Kind.valueOf(it) }.getOrNull() } ?: return false
    incoming.removeExtra(EXTRA_NOW_ACTION)
    val detail = incoming.getStringExtra(EXTRA_NOW_DETAIL)
    incoming.removeExtra(EXTRA_NOW_DETAIL)
    if (kind != com.example.ui.NowStrip.Kind.TIMER && kind != com.example.ui.NowStrip.Kind.MODE &&
      kind != com.example.ui.NowStrip.Kind.SCENE && kind != com.example.ui.NowStrip.Kind.STOPWATCH) return false
    val item = com.example.ui.NowStrip.Item("home:$kind", kind, "", Long.MAX_VALUE, detail)
    viewModel.runNowItem(if (kind == com.example.ui.NowStrip.Kind.STOPWATCH) item.copy(detail = null, since = 0L.takeIf { detail == "running" }) else item) { finishPanel() }
    return true
  }

  /**
   * Sugerencias proactivas (1.46.0): «Activar» on a scene's notice runs the scene as if said (lease, card, «Deshacer»,
   * «Ahora»); «Ver pronóstico» on the rain notice opens today's forecast card. Consumed once.
   */
  private fun receiveProactive(incoming: Intent?): Boolean {
    when (incoming?.action) {
      ACTION_PROACTIVE_SCENE -> {
        val scene = incoming.getStringExtra(com.example.phone.ProactiveScheduler.EXTRA_SCENE)?.takeIf { it.isNotBlank() } ?: return false
        val endsAt = incoming.getLongExtra(com.example.phone.ProactiveScheduler.EXTRA_ENDS_AT, 0L).takeIf { it > 0 }
        val minutes = incoming.getIntExtra(com.example.phone.ProactiveScheduler.EXTRA_MINUTES, 0)
        incoming.action = null
        val seconds = com.example.phone.SceneSuggestionRules.seconds(endsAt, minutes, System.currentTimeMillis())
        com.example.phone.ProactiveScheduler.accepted(this)
        viewModel.runProactive(com.example.phone.PhoneCommand.Scene(scene, seconds))
        return true
      }
      ACTION_PROACTIVE_FORECAST -> {
        incoming.action = null
        com.example.phone.ProactiveScheduler.rainOpened(this)
        viewModel.runProactive(com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_FORECAST, argument = "today"))
        return true
      }
      else -> return false
    }
  }

  /** An example from the catalog: the phrase in the field, as typed; nothing runs. Consumed once. */
  private fun receivePrefill(incoming: Intent?): Boolean {
    val text = incoming?.getStringExtra(EXTRA_PREFILL_TEXT)?.takeIf { it.isNotBlank() } ?: return false
    incoming.removeExtra(EXTRA_PREFILL_TEXT)
    viewModel.prefillFloatingText(text.take(300))
    return true
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    receiveSharedText(intent)
    receiveScreenshotInvocation(intent)
    receiveProposalConfirmation(intent)
    receivePendingRun(intent)
    receivePrefill(intent)
    receiveNowAction(intent)
    receiveProactive(intent)
    // A repeated hotkey brings the existing panel forward without destroying its draft. From the home screen's
    // «Acciones recientes»: the history, silently (an empty listening stops; a recording or a draft is kept).
    if (intent.getBooleanExtra(EXTRA_RECENT_ACTIONS, false)) {
      intent.removeExtra(EXTRA_RECENT_ACTIONS)
      viewModel.openRecentActionsFromHome()
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean(STATE_HISTORY_ONLY, historyOnly)
  }

  override fun onStart() {
    super.onStart()
    ScreenCapture.panelVisible = intent?.action != ACTION_OPEN_CHAT
    viewModel.attachInstinctProposals()
  }

  /**
   * «Confirmar» in an Instinct proposal notification: a user action, so opening this panel is allowed. The id and
   * token are checked by the proposal book; anything else (expired, used, changed, forged) runs nothing.
   */
  private fun receiveProposalConfirmation(incoming: Intent?): Boolean {
    if (incoming?.action != com.example.phone.InstinctProposalCenter.ACTION_CONFIRM) return false
    val id = incoming.getLongExtra(com.example.phone.InstinctProposalCenter.EXTRA_PROPOSAL_ID, -1L)
    val token = incoming.getStringExtra(com.example.phone.InstinctProposalCenter.EXTRA_PROPOSAL_TOKEN)
    // Consumed once: a recreated activity or a repeated delivery of this intent does not confirm again.
    setIntent(Intent(this, AssistActivity::class.java))
    if (id > 0) viewModel.confirmInstinctProposalFromNotification(id, token)
    return true
  }

  /**
   * «Hacer ahora» in the notice of a request kept without Internet (1.43.0): the person's tap, so the request runs
   * again through the usual pipeline. Consumed once: a recreated activity does not run it twice.
   */
  private fun receivePendingRun(incoming: Intent?): Boolean {
    if (incoming?.action != com.example.phone.PendingRequestNotice.ACTION_RUN) return false
    val id = incoming.getStringExtra(com.example.phone.PendingRequestNotice.EXTRA_ID)
    setIntent(Intent(this, AssistActivity::class.java))
    if (id != null) viewModel.runPendingRequest(id) { finishPanel() }
    return true
  }

  /**
   * «Desbloquear y seguir»: asks the system to dismiss the lock screen over this panel (it shows when locked) for the
   * request the view model holds; its answer resumes it or leaves it as it was. Asked once per attempt.
   */
  private fun requestUnlock(operation: Long) {
    if (!viewModel.claimUnlockRequest(operation)) return
    val keyguard = getSystemService(android.app.KeyguardManager::class.java)
    if (keyguard == null || !keyguard.isKeyguardLocked) { viewModel.onUnlockResult(operation, true); return }
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) { viewModel.onUnlockResult(operation, false); return }
    keyguard.requestDismissKeyguard(this, object : android.app.KeyguardManager.KeyguardDismissCallback() {
      override fun onDismissSucceeded() = viewModel.onUnlockResult(operation, true)
      override fun onDismissCancelled() = viewModel.onUnlockResult(operation, false)
      override fun onDismissError() = viewModel.onUnlockResult(operation, false)
    })
  }

  private fun receiveScreenshotInvocation(incoming: Intent?) {
    viewModel.attachScreenshot(incoming?.getStringExtra(EXTRA_SCREEN_INVOCATION))
    incoming?.removeExtra(EXTRA_SCREEN_INVOCATION)
  }

  // A light blur behind the panel where the system allows it (Android 12+, 1.41.0). The listener answers at once with
  // the current state and again when the system turns cross-window blur off (battery saver, for one); without blur
  // only the panel's veil stays.
  private val blurListener = java.util.function.Consumer<Boolean> { enabled -> applyBlur(enabled) }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
      // Never let the blur keep the panel from opening (an emulator or a test window without the service).
      runCatching { windowManager.addCrossWindowBlurEnabledListener(blurListener) }
    }
  }

  override fun onDetachedFromWindow() {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
      runCatching { windowManager.removeCrossWindowBlurEnabledListener(blurListener) }
    }
    super.onDetachedFromWindow()
  }

  private fun applyBlur(enabled: Boolean) {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
    if (enabled) {
      window.attributes = window.attributes.apply { blurBehindRadius = BLUR_BEHIND_RADIUS_PX }
      window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
    } else {
      window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
    }
  }

  override fun onDestroy() {
    if (screenOffRegistered) unregisterReceiver(screenOff)
    if (isFinishing) viewModel.clearScreenshot()
    super.onDestroy()
  }

  private fun receiveSharedText(incoming: Intent?) {
    if (incoming == null) return
    // «Entender con Insto» (1.47.0): an image is checked and reduced off the main thread, then read by Context.
    if (com.example.context.SharedContentIntents.isImage(incoming)) {
      lifecycleScope.launch {
        val read = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          com.example.context.SharedContentIntents.readImage(incoming, contentResolver)
        }
        viewModel.setFloatingImage(read)
      }
      return
    }
    if (!SharedTextIntents.supports(incoming)) return
    runCatching { SharedTextIntents.read(incoming) }
      .onSuccess { viewModel.setFloatingContext(it) }
      .onFailure { viewModel.setFloatingContext(null, it.message ?: "No se pudo leer el texto compartido.") }
  }

  @Suppress("OVERRIDE_DEPRECATION")
  override fun onRetainCustomNonConfigurationInstance(): Any? = listeningDispatch

  override fun onStop() {
    warmup?.cancel()
    warmup = null
    ScreenCapture.panelVisible = false
    if (!isChangingConfigurations || intent?.action != Intent.ACTION_ASSIST) viewModel.pauseFloatingAssistant()
    viewModel.detachInstinctProposals()
    super.onStop()
  }

  private fun hasMicrophonePermission() = ContextCompat.checkSelfPermission(this,
    Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  companion object {
    /** A light blur, so what is behind still reads as a place, not as a screen to read (1.41.0). */
    private const val BLUR_BEHIND_RADIUS_PX = 24
    const val ACTION_OPEN_CHAT = "com.example.assist.ACTION_OPEN_CHAT"
    const val ACTION_RECORD_AUDIO = "com.example.assist.ACTION_RECORD_AUDIO"
    /** 1.46.0: «Activar» on a suggested scene's notice ([com.example.phone.ProactiveScheduler]). */
    const val ACTION_PROACTIVE_SCENE = "com.example.assist.ACTION_PROACTIVE_SCENE"
    /** 1.46.0: «Ver pronóstico» on the rain notice. */
    const val ACTION_PROACTIVE_FORECAST = "com.example.assist.ACTION_PROACTIVE_FORECAST"
    internal const val EXTRA_SCREEN_INTERACTIVE_AT_LAUNCH = "extra_screen_interactive_at_launch"
    const val EXTRA_SCREEN_INVOCATION = "extra_screen_invocation"
    const val EXTRA_RECENT_ACTIONS = "extra_recent_actions"
    /** 1.44.0: a phrase for the field (an example of the catalog); never sent by itself. */
    const val EXTRA_PREFILL_TEXT = "extra_prefill_text"
    /** 1.44.0: the Inicio's strip «Ahora»: a [com.example.ui.NowStrip.Kind] (TIMER or MODE) to cancel or end. */
    const val EXTRA_NOW_ACTION = "extra_now_action"
    const val EXTRA_NOW_DETAIL = "extra_now_detail"
    private const val STATE_HISTORY_ONLY = "insto_history_only"
    /** How long a result card without «Deshacer» stays before the panel closes. */
    const val RESULT_LINGER_MILLIS = 2_500L
  }
}
