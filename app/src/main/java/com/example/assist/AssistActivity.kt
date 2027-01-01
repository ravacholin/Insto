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
import com.example.ui.theme.CarbonDialog
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.speech.GroqSettingsActivity
import com.example.MainActivity
import com.example.data.AssistantPreferencesCache
import com.example.context.SharedTextIntents
import com.example.ui.AssistantSession
import com.example.ui.MainViewModel
import com.example.ui.screens.PanelMotion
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
  private lateinit var ownerId: String
  /** 1.63.0: the pill and Inicio draw the process's shared session. */
  private val session by lazy { AssistantSession.of(this) }
  private val viewModel: MainViewModel by lazy {
    session?.viewModel() ?: androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java]
  }
  /** «Ampliar» handed the session to Inicio: this window leaves without stopping, discarding or closing anything. */
  private var handingOff = false
  /** Opened by Inicio going back to the pill: the session goes on as it was; no microphone starts by itself. */
  private var fromHome = false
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
  private val panelMotion = PanelMotion()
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
    if (closer.closing || handingOff) return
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

  /**
   * Modo bancario, before the service is disabled: the pill leaves now, letting go of the session as the person's
   * close does (the microphone, the capture, the request on screen); work already delivered keeps its own course.
   */
  private val bankingReleaser = com.example.banking.BankingReleaser {
    if (!handingOff) viewModel.dismissFloatingAssistant()
    finishPanel()
  }

  private fun finishWindow(ownExit: Boolean) {
    // Only after the panel's own exit: the system's closing animation would play on top of it. Elsewhere the theme's.
    // A handoff to Inicio too: the panel already stretched to the whole screen, and Inicio takes it as it is.
    if ((ownExit || handingOff) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
    finish()
    if ((ownExit || handingOff) && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      @Suppress("DEPRECATION")
      overridePendingTransition(0, 0)
    }
  }
  /**
   * «Ampliar» (1.63.0): the panel stretches until it fills the screen and Inicio takes the same session, as it is: a
   * written text, a request in progress, a card or a confirmation go on there. Never through [closePanel] or
   * [finishPanel]'s release, and no request runs again. The one exception: a capture in progress (listening,
   * recording, dictation) is discarded ([MainViewModel.discardCaptureForExpand]); Inicio records only from its mic.
   */
  private var unlockingForHome = false

  private fun expandToHome() = expandWith(null)

  /**
   * 1.86.0: the pencil (or a dictation started here, as «respondele a Juan») goes to Insto Main's transcriber: the
   * same handoff as «Ampliar» with the order ([com.example.ui.DictationHandoff]). Repeated touches while it is on its
   * way do nothing.
   */
  private fun openDictation(order: com.example.ui.DictationHandoff.Order) = expandWith(order)

  private fun expandWith(dictation: com.example.ui.DictationHandoff.Order?) {
    if (closer.closing || handingOff || viewModel.surfaceDialogOpen() || unlockingForHome) return
    // Over the lock screen (1.63.0): Inicio is not shown there, so «desbloquear y seguir» first; cancelled, the pill
    // stays as it is.
    val keyguard = getSystemService(android.app.KeyguardManager::class.java)
    if (keyguard?.isKeyguardLocked == true) {
      unlockingForHome = true
      keyguard.requestDismissKeyguard(this, object : android.app.KeyguardManager.KeyguardDismissCallback() {
        override fun onDismissSucceeded() {
          unlockingForHome = false
          if (!isFinishing && !isDestroyed) handOffToHome(dictation)
          else if (dictation != null) viewModel.dictationHandoffFailed()
        }
        override fun onDismissCancelled() {
          unlockingForHome = false
          if (dictation != null) viewModel.dictationHandoffFailed()
        }
        override fun onDismissError() {
          unlockingForHome = false
          if (dictation != null) viewModel.dictationHandoffFailed()
        }
      })
      return
    }
    handOffToHome(dictation)
  }

  private fun handOffToHome(dictation: com.example.ui.DictationHandoff.Order?) {
    if (closer.closing || handingOff || viewModel.surfaceDialogOpen()) return
    handingOff = true
    // Inicio never goes on with the pill's capture: what was being recorded is discarded, and the microphone there
    // starts only from its own button.
    viewModel.discardCaptureForExpand()
    session?.beginHandoff(AssistantSession.Surface.HOME)
    lifecycleScope.launch(AndroidUiDispatcher.Main) {
      val resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
      val animate = resumed && !com.example.ui.theme.isReducedMotion(this@AssistActivity)
      if (animate) {
        panelMotion.arrivalTarget = null
        panelMotion.expand.animateTo(PanelMotion.TO_HOME,
          androidx.compose.animation.core.tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
      }
      val options = android.app.ActivityOptions.makeCustomAnimation(this@AssistActivity, 0, 0).toBundle()
      runCatching {
        startActivity(Intent(this@AssistActivity, MainActivity::class.java)
          .putExtra(MainActivity.EXTRA_FROM_PILL, true)
          .putExtra(MainActivity.EXTRA_HANDOFF_TOKEN, com.example.ui.PillHandoffToken.issue())
          .putExtra(PanelMotion.PILL_HEIGHT, panelMotion.pillHeightFraction)
          .apply {
            // 1.86.0: the transcriber, in the Insto Main already open if there is one (above Ajustes' own screens).
            if (dictation != null) putExtra(MainActivity.EXTRA_DICTATION, dictation.name)
              .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
          }
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
      }.onFailure {
        // Inicio could not open: the pill stays, as it was; a dictation never keeps listening out of sight.
        com.example.ui.PillHandoffToken.drop()
        handingOff = false
        session?.completeHandoff(AssistantSession.Surface.HOME)
        panelMotion.expand.snapTo(0f)
        if (dictation != null) viewModel.dictationHandoffFailed()
        return@launch
      }
      finishPanel()
    }
  }

  /** Inicio handed the session back (1.63.0): consumed once. */
  private fun receiveFromHome(incoming: Intent?): Boolean {
    if (incoming?.getBooleanExtra(EXTRA_FROM_HOME, false) != true) return false
    incoming.removeExtra(EXTRA_FROM_HOME)
    session?.completeHandoff(AssistantSession.Surface.PILL)
    fromHome = true
    panelMotion.arrivingFromHandoff = true
    panelMotion.restorePillHeight(incoming.getFloatExtra(PanelMotion.PILL_HEIGHT, panelMotion.pillHeightFraction))
    incoming.removeExtra(PanelMotion.PILL_HEIGHT)
    if (!com.example.ui.theme.isReducedMotion(this)) {
      lifecycleScope.launch(AndroidUiDispatcher.Main, start = CoroutineStart.UNDISPATCHED) {
        panelMotion.expand.snapTo(PanelMotion.TO_PILL)
        panelMotion.arrivalTarget = 0f
      }
    }
    return true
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
    ownerId = savedInstanceState?.getString(AssistantSession.OWNER_STATE) ?: java.util.UUID.randomUUID().toString()
    com.example.banking.BankingModeAndroid.manager(this).addReleaser(bankingReleaser)
    // La app es siempre oscura: íconos claros en las barras aunque el sistema esté en modo claro.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    if (!acceptIntent(intent)) {
      refused = true
      finishPanel()
      return
    }
    if (intent?.action == ACTION_OPEN_CHAT) {
      // The agent's Slack DM (1.73.0: no preference decides it any more); without it, Ajustes → Agente. Nothing is drawn.
      if (!viewModel.openAgentChat()) {
        startActivity(Intent(this@AssistActivity, MainActivity::class.java)
          .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
          .putExtra(MainActivity.EXTRA_SETTINGS_TARGET, com.example.ui.screens.SettingsKeys.AGENT))
      }
      finishPanel()
      return
    }
    session?.acquire(ownerId, AssistantSession.Surface.PILL)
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
        receiveProactive(intent) || receiveFromHome(intent))
    if (com.example.BuildConfig.DEBUG) {
      com.example.phone.ProviderHttp.connectionLogger = { android.util.Log.d("InstoVoiceLatency", it) }
    }
    if (savedInstanceState == null && !historyOnly && !fromHome) warmup = lifecycleScope.launch(Dispatchers.IO) {
      com.example.phone.ProviderHttp.warm(com.example.phone.GeminiSettings(this@AssistActivity).isEnabled())
    }
    if (savedInstanceState == null) receiveSharedText(intent)
    // Back from Inicio (1.63.0) the session goes on as it was: no capture of Inicio itself is attached.
    if (savedInstanceState == null && !fromHome) receiveScreenshotInvocation(intent)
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
        if (handingOff || (session?.isStarted(AssistantSession.Surface.HOME) == true &&
          !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))) return@collect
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
        val preferencesCache = remember { AssistantPreferencesCache.of(this@AssistActivity) }
        var openKeyboardWithAssistant by remember { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(Unit) {
          openKeyboardWithAssistant = preferencesCache.awaitCurrent().openKeyboardWithAssistant
        }
        // Never over the history.
        var showGeminiSetup by androidx.compose.runtime.saveable.rememberSaveable {
          mutableStateOf(!historyOnly && !fromHome && gemini.shouldPromptSetup())
        }
        val setupShownAtLaunch = remember { showGeminiSetup }
        val workflowActiveAtLaunch = remember { state.workflowActive }
        val hasMic = remember { mutableStateOf(com.example.ui.hasMicrophonePermission(this@AssistActivity)) }
        val geminiSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
          if (result.resultCode == RESULT_OK && hasMic.value &&
            viewModel.floatingAssistant.value.mode == FloatingMode.IDLE
          ) {
            viewModel.resumeFloatingAssistant()
            viewModel.startFloatingListening(onListeningDispatched)
          }
        }
        LaunchedEffect(Unit) {
          // Confirming an Instinct proposal opens the panel to run it, never the microphone; nor does the history.
          if (savedInstanceState == null && hasMic.value && !showGeminiSetup && !state.workflowActive && !launchedForProposal &&
            !historyOnly)
            viewModel.startFloatingListening(onListeningDispatched)
        }
        val autoFocusText = shouldAutoFocusAssistText(
          enabled = openKeyboardWithAssistant == true,
          firstCreation = savedInstanceState == null,
          standardAssist = standardAssist,
          screenInteractiveAtLaunch = screenInteractiveAtLaunch,
          historyOnly = historyOnly,
          launchedForProposal = launchedForProposal,
          workflowActive = workflowActiveAtLaunch || state.workflowActive,
          showGeminiSetup = setupShownAtLaunch || showGeminiSetup,
        )
        if (showGeminiSetup) {
          CarbonDialog(
            onDismissRequest = { showGeminiSetup = false },
            title = { Text("Configurá Gemini Decisions") },
            text = { Text("Gemini Decisions ayuda a interpretar pedidos nuevos. Podés configurar la clave ahora o seguir usando las acciones locales y el envío a ${com.example.phone.AgentIdentity.current}.") },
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
                if (hasMic.value && viewModel.floatingAssistant.value.mode == FloatingMode.IDLE) {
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
        val host = remember {
          com.example.ui.AssistSurfaceHost(
            onDispatched = { finishPanel() },
            onListeningDispatched = onListeningDispatched,
            onDismiss = dismiss,
            openSettingsTarget = { target ->
              viewModel.pauseFloatingAssistant()
              startActivity(Intent(this@AssistActivity, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                .putExtra(MainActivity.EXTRA_SETTINGS_TARGET, target)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
              finishPanel()
            },
            onGear = {
              viewModel.pauseFloatingAssistant()
              startActivity(Intent(this@AssistActivity, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            },
            openCatalog = ::openCatalog,
            onConfigureContact = {
              viewModel.pauseFloatingAssistant()
              startActivity(Intent(this@AssistActivity, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                .putExtra(MainActivity.EXTRA_SETTINGS_TARGET, com.example.ui.screens.SettingsKeys.AGENT)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            },
            openDictation = { openDictation(com.example.ui.DictationHandoff.PENCIL) },
          )
        }
        // 1.86.0: a dictation listening here (started by voice, or one the pill found going on) goes to Insto Main's
        // transcriber at once: the pill never hosts it.
        val dictation by viewModel.dictation.collectAsStateWithLifecycle()
        LaunchedEffect(dictation.active) {
          if (com.example.ui.DictationHandoff.pillHandsOver(dictation)) openDictation(com.example.ui.DictationHandoff.Order.OPEN)
        }
        com.example.ui.AssistSurface(
          viewModel = viewModel,
          state = state,
          host = host,
          ownerId = ownerId,
          hasMic = hasMic,
          autoSendEnabled = autoSendEnabled,
          autoFocusText = autoFocusText,
          motion = panelMotion,
          onExpand = ::expandToHome,
        )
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
      ACTION_NOWCAST_RAIN -> {
        incoming.action = null
        // Only which notice: its place is read from disk, also in a new process (1.118.0).
        val notice = incoming.getLongExtra(com.example.phone.nowcast.RainNowcastScheduler.EXTRA_ID, 0L).takeIf { it > 0 }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.example.phone.nowcast.RainNowcastScheduler.opened(applicationContext, notice) }
        // The notice of a rain about to stop is about when it does (1.120.0).
        val asked = com.example.phone.WeatherIntentParser.startHere(notice)
        viewModel.runProactive(com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_RAIN,
          if (incoming.getBooleanExtra(com.example.phone.nowcast.RainNowcastScheduler.EXTRA_STOP, false)) com.example.phone.WeatherIntentParser.stopHere(asked) else asked))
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

  /** Another app opened the panel with nothing to read: it leaves without touching the session. */
  private var refused = false

  /**
   * Keeps [incoming] as this activity's intent. One that came from another app keeps only its text or shared content
   * ([com.example.context.ExternalPanelIntents]); false when it brings none.
   */
  private fun acceptIntent(incoming: Intent?): Boolean {
    if (incoming == null || !com.example.context.ExternalPanelIntents.isExternal(incoming, AssistActivity::class.java)) {
      setIntent(incoming)
      return true
    }
    val content = com.example.context.ExternalPanelIntents.contentOnly(incoming,
      android.content.ComponentName(this, AssistActivity::class.java))
    setIntent(content ?: Intent(this, AssistActivity::class.java))
    return content != null
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    if (!acceptIntent(intent)) return
    val accepted = this.intent ?: return
    if (receiveFromHome(accepted)) return
    receiveSharedText(accepted)
    receiveScreenshotInvocation(accepted)
    receiveProposalConfirmation(accepted)
    receivePendingRun(accepted)
    receivePrefill(accepted)
    receiveNowAction(accepted)
    receiveProactive(accepted)
    // A repeated hotkey brings the existing panel forward without destroying its draft. From the home screen's
    // «Acciones recientes»: the history, silently (an empty listening stops; a recording or a draft is kept).
    if (accepted.getBooleanExtra(EXTRA_RECENT_ACTIONS, false)) {
      accepted.removeExtra(EXTRA_RECENT_ACTIONS)
      viewModel.openRecentActionsFromHome()
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(AssistantSession.OWNER_STATE, ownerId)
    outState.putBoolean(STATE_HISTORY_ONLY, historyOnly)
  }

  override fun onStart() {
    super.onStart()
    ScreenCapture.panelVisible = intent?.action != ACTION_OPEN_CHAT
    session?.started(ownerId)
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

  private fun receiveScreenshotInvocation(incoming: Intent?) {
    viewModel.attachScreenshot(incoming?.getStringExtra(EXTRA_SCREEN_INVOCATION))
    incoming?.removeExtra(EXTRA_SCREEN_INVOCATION)
  }

  // A light blur behind the panel where the system allows it (1.41.0). The listener answers at once with
  // the current state and again when the system turns cross-window blur off (battery saver, for one); without blur
  // only the panel's veil stays.
  private val blurListener = java.util.function.Consumer<Boolean> { enabled -> applyBlur(enabled) }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    // Never let the blur keep the panel from opening (an emulator or a test window without the service).
    runCatching { windowManager.addCrossWindowBlurEnabledListener(blurListener) }
  }

  override fun onDetachedFromWindow() {
    runCatching { windowManager.removeCrossWindowBlurEnabledListener(blurListener) }
    super.onDetachedFromWindow()
  }

  private fun applyBlur(enabled: Boolean) {
    if (enabled) {
      window.attributes = window.attributes.apply { blurBehindRadius = BLUR_BEHIND_RADIUS_PX }
      window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
    } else {
      window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
    }
  }

  override fun onDestroy() {
    com.example.banking.BankingModeAndroid.manager(this).removeReleaser(bankingReleaser)
    if (screenOffRegistered) unregisterReceiver(screenOff)
    if (isFinishing && !handingOff && !refused) viewModel.clearScreenshot()
    // 1.63.0: the panel ending lets go of the session as its own view model's end always did ([MainViewModel.onCleared]);
    // when Inicio still holds it, the same release is made here. A handoff to Inicio lets go of nothing.
    val shared = session?.takeUnless { refused }
    if (shared != null && isChangingConfigurations) shared.recreating(ownerId)
    else if (shared != null) {
      val cleared = shared.release(ownerId)
      if (!cleared && isFinishing && !handingOff && !shared.handingOff() && !shared.isStarted(AssistantSession.Surface.HOME)) {
        viewModel.dismissFloatingAssistant(endOperationalContext = false)
      }
    }
    super.onDestroy()
  }

  private var sharedImageRead: kotlinx.coroutines.Job? = null

  private fun receiveSharedText(incoming: Intent?) {
    if (incoming == null) return
    val image = com.example.context.SharedContentIntents.isImage(incoming)
    if (!image && !SharedTextIntents.supports(incoming)) return
    sharedImageRead?.cancel()
    sharedImageRead = null
    val share = Intent(incoming)
    incoming.action = null
    // «Entender con Insto» (1.47.0): an image is checked and reduced off the main thread, then read by Context.
    if (image) {
      sharedImageRead = lifecycleScope.launch {
        val read = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          com.example.context.SharedContentIntents.readImage(share, contentResolver)
        }
        viewModel.setFloatingImage(read)
      }
      return
    }
    runCatching { SharedTextIntents.read(share) }
      .onSuccess { viewModel.setFloatingContext(it) }
      .onFailure { viewModel.setFloatingContext(null, it.message ?: "No se pudo leer el texto compartido.") }
  }

  @Suppress("OVERRIDE_DEPRECATION")
  override fun onRetainCustomNonConfigurationInstance(): Any? = listeningDispatch

  override fun onStop() {
    warmup?.cancel()
    warmup = null
    ScreenCapture.panelVisible = false
    session?.stopped(ownerId)
    // Handed to Inicio (1.63.0): the listening, the request and the proposals go on there.
    if (!handingOff && !isChangingConfigurations && session?.handingOff() != true &&
      session?.isStarted(AssistantSession.Surface.HOME) != true) {
      viewModel.pauseFloatingAssistant()
      viewModel.detachInstinctProposals()
    }
    super.onStop()
  }


  companion object {
    /** A light blur, so what is behind still reads as a place, not as a screen to read (1.41.0). */
    private const val BLUR_BEHIND_RADIUS_PX = 24
    const val ACTION_OPEN_CHAT = "com.example.assist.ACTION_OPEN_CHAT"
    const val ACTION_RECORD_AUDIO = "com.example.assist.ACTION_RECORD_AUDIO"
    /** 1.46.0: «Activar» on a suggested scene's notice ([com.example.phone.ProactiveScheduler]). */
    const val ACTION_PROACTIVE_SCENE = "com.example.assist.ACTION_PROACTIVE_SCENE"
    /** 1.46.0: «Ver pronóstico» on the rain notice. */
    const val ACTION_PROACTIVE_FORECAST = "com.example.assist.ACTION_PROACTIVE_FORECAST"
    /** 1.107.0: a tap on «Lluvia probable en unos 15 minutos»: the existing rain answer. */
    const val ACTION_NOWCAST_RAIN = "com.example.assist.ACTION_NOWCAST_RAIN"
    internal const val EXTRA_SCREEN_INTERACTIVE_AT_LAUNCH = "extra_screen_interactive_at_launch"
    const val EXTRA_SCREEN_INVOCATION = "extra_screen_invocation"
    const val EXTRA_RECENT_ACTIONS = "extra_recent_actions"
    /** 1.44.0: a phrase for the field (an example of the catalog); never sent by itself. */
    const val EXTRA_PREFILL_TEXT = "extra_prefill_text"
    /** 1.44.0: the Inicio's strip «Ahora»: a [com.example.ui.NowStrip.Kind] (TIMER or MODE) to cancel or end. */
    const val EXTRA_NOW_ACTION = "extra_now_action"
    const val EXTRA_NOW_DETAIL = "extra_now_detail"
    /** 1.63.0: Inicio handed the session back to the pill (a swipe down or back from Inicio opened from the pill). */
    const val EXTRA_FROM_HOME = "extra_from_home"
    private const val STATE_HISTORY_ONLY = "insto_history_only"
    /** How long a result card without «Deshacer» stays before the panel closes. */
    const val RESULT_LINGER_MILLIS = 2_500L
  }
}
