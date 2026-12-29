package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.splashscreen.SplashScreenViewProvider
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.assist.AssistActivity
import com.example.assist.AssistantRoleHelper
import com.example.assist.PingAutoSendAccessibilityService
import com.example.ui.AssistantSession
import com.example.ui.MainViewModel
import com.example.ui.components.ContactEditorSheet
import com.example.ui.screens.AssistantHomeScreen
import com.example.ui.screens.InicioScreen
import com.example.ui.screens.InicioTab
import com.example.ui.screens.PanelMotion
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.LocalRevealGate
import com.example.ui.theme.PingAssistTheme
import com.example.ui.theme.isReducedMotion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

private enum class ContactEditorTarget {
  PRIMARY,
}

/**
 * Inicio (1.63.0): the pill stretched to the whole screen. It draws the same [com.example.ui.AssistSurface] as
 * [AssistActivity] on the same [MainViewModel]: the process keeps one ([AssistantSession]), so the pill and Inicio
 * never show two sessions, and only one microphone listens. Opened from the launcher it starts quiet (no listening,
 * no keyboard, no capture, no request); reached from the pill («Ampliar») it takes the session as it is, and a swipe
 * down or back gives it back. Ajustes opens from its gear, and every earlier route to them still works.
 */
class MainActivity : ComponentActivity() {

  private lateinit var ownerId: String
  private val session by lazy { AssistantSession.of(this) }
  private val viewModel: MainViewModel by lazy {
    session?.viewModel() ?: ViewModelProvider(this)[MainViewModel::class.java]
  }
  /** 1.63.0: Inicio continues the stretch from the pill. */
  private val panelMotion = PanelMotion(expanded = 1f)
  /** Reached from the pill: a swipe down or back returns there (kept across recreation). */
  private val fromPill = mutableStateOf(false)
  /** Giving the session back to the pill: nothing is paused, detached or released meanwhile. */
  private var handingOff = false
  /** Changes each time Inicio comes to the front, so its local sections read again. */
  private val resumedTick = mutableIntStateOf(0)
  private var homeDrawn = false
  private val tabRequest = mutableStateOf<InicioTab?>(null)
  /** 1.86.0: bumped when the pill's pencil hands over the transcriber: Inicio's page comes to the front. */
  private val homeRequest = mutableIntStateOf(0)
  private val editorTarget = mutableStateOf<ContactEditorTarget?>(null)

  override fun onPause() {
    com.example.phone.AndroidShortcutEngine.of(this).hidden(this)
    super.onPause()
  }

  override fun onResume() {
    super.onResume()
    com.example.alarmvoice.AlarmVoiceStopService.refreshTimerStandby(this)
    AppForegroundCoordinator.onAppOpened(this)
    com.example.banking.BankingModeAndroid.onMainOpened(this)
    viewModel.resumeFloatingAssistant()
    if (homeDrawn) prepareHomeAssistant()
    resumedTick.intValue++
  }

  private fun prepareHomeAssistant() {
    viewModel.prepareFloatingAssistant()
    viewModel.checkFix { com.example.ui.PhoneReadiness.met(this, it) }
  }

  /** 1.113.0: the screen stays on while a dictation is heard or finished here ([com.example.ui.DictationAwake]). */
  private fun keepScreenOnWhileDictating() {
    val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        try {
          com.example.ui.DictationAwake.of(viewModel.dictation).collect { if (it) window.addFlags(flag) else window.clearFlags(flag) }
        } finally {
          window.clearFlags(flag)
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    session?.started(ownerId)
    viewModel.attachInstinctProposals()
  }

  override fun onStop() {
    session?.stopped(ownerId)
    // Handed to the pill, or the pill in front over Inicio: the session goes on there.
    val pillShown = session?.isStarted(AssistantSession.Surface.PILL) == true
    if (!handingOff && session?.handingOff() != true && !pillShown && !isChangingConfigurations) {
      viewModel.pauseFloatingAssistant()
      viewModel.detachInstinctProposals()
    }
    super.onStop()
  }

  /**
   * Modo bancario, before the service is disabled: Insto Main stays, but its session lets go of the microphone, the
   * capture and the request on screen, as a close does. Deliveries already handed off keep their own course.
   */
  private val bankingReleaser = com.example.banking.BankingReleaser {
    viewModel.dismissFloatingAssistant(endOperationalContext = false)
  }

  override fun onDestroy() {
    com.example.banking.BankingModeAndroid.manager(this).removeReleaser(bankingReleaser)
    // Inicio leaving lets go of the session; the last surface to let go ends it ([MainViewModel.onCleared]). When the
    // pill still holds it but is not on screen, the same release is made here, as a closed panel always did.
    val shared = session
    if (shared != null && isChangingConfigurations) shared.recreating(ownerId)
    else if (shared != null) {
      val cleared = shared.release(ownerId)
      if (!cleared && isFinishing && !handingOff && !shared.handingOff() && !shared.isStarted(AssistantSession.Surface.PILL)) {
        viewModel.dismissFloatingAssistant(endOperationalContext = false)
      }
    }
    super.onDestroy()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(AssistantSession.OWNER_STATE, ownerId)
    outState.putBoolean(STATE_FROM_PILL, fromPill.value)
    outState.putFloat(PanelMotion.PILL_HEIGHT, panelMotion.pillHeightFraction)
    // What was typed and not sent survives a process death; a request in progress is never kept to run again.
    viewModel.floatingAssistant.value.text.takeIf { it.isNotBlank() }?.let { outState.putString(STATE_TYPED, it) }
  }

  /**
   * When the Home's opening cascade may start (1.42.0): as the launch splash starts to leave, so both read as one
   * movement. Open from the start when the activity is recreated (no splash then), and at the latest
   * [SPLASH_FALLBACK_MS] after the first composition, for a launch the system shows without a splash.
   */
  private val introGate = mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    val opened = SystemClock.elapsedRealtime()
    // Before super.onCreate: it swaps Theme.MyApplication.Starting for Theme.MyApplication. Nothing holds it on screen.
    val splash = installSplashScreen()
    super.onCreate(savedInstanceState)
    ownerId = savedInstanceState?.getString(AssistantSession.OWNER_STATE) ?: java.util.UUID.randomUUID().toString()
    com.example.banking.BankingModeAndroid.manager(this).addReleaser(bankingReleaser)
    introGate.value = savedInstanceState != null
    splash.setOnExitAnimationListener { provider -> leaveSplash(provider) }
    // La app es siempre oscura: íconos claros en las barras aunque el sistema esté en modo claro.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )
    val retainedOwner = session?.acquire(ownerId, AssistantSession.Surface.HOME) == true
    fromPill.value = savedInstanceState?.getBoolean(STATE_FROM_PILL) ?: false
    savedInstanceState?.getFloat(PanelMotion.PILL_HEIGHT, panelMotion.pillHeightFraction)
      ?.let(panelMotion::restorePillHeight)
    // A recreation (or a restore after the process died) never takes the pill's order again: nothing starts by itself.
    receiveFromPill(intent, fresh = savedInstanceState == null)

    if (intent?.getBooleanExtra(EXTRA_PROMPT_CONTACT_SETUP, false) == true) editorTarget.value = ContactEditorTarget.PRIMARY
    if (savedInstanceState == null) consumeOpenSettings(intent)
    // After a process death the session is new: what was typed comes back as typed, and nothing runs by itself.
    savedInstanceState?.getString(STATE_TYPED)?.let { typed ->
      if (!retainedOwner && viewModel.floatingAssistant.value.mode == com.example.ui.FloatingMode.IDLE &&
        viewModel.floatingAssistant.value.text.isBlank() && viewModel.structuredReadiness(viewModel.floatingAssistant.value).reason() == null) {
        viewModel.prefillFloatingText(typed)
      }
    }
    keepScreenOnWhileDictating()
    // A phone action that finished while Inicio is the only surface: its card stays in Inicio; without one (or
    // handed to another app) the same words go in a toast. While the pill exists it shows them, as it always did.
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.floatingAssistant.collect {
          if (handingOff || session?.isStarted(AssistantSession.Surface.PILL) == true) return@collect
          viewModel.consumePhoneActionCompletion()?.let { message ->
            val card = viewModel.floatingAssistant.value.resultCard
            if (card == null || card.verdict == com.example.phone.OutcomeVerdict.NOT_OBSERVABLE) {
              Toast.makeText(this@MainActivity, card?.let { "${it.title}. ${it.line}" } ?: message, Toast.LENGTH_SHORT).show()
            }
          }
        }
      }
    }
    // Centro de salud: «Apertura de Inicio», next to «Apertura del asistente».
    window.decorView.doOnPreDraw {
      viewModel.recordAssistantLatency(com.example.audio.VoiceLatencyStage.HOME_OPEN, SystemClock.elapsedRealtime() - opened)
      homeDrawn = true
      window.decorView.post {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) prepareHomeAssistant()
      }
    }

    setContent {
      LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(SPLASH_FALLBACK_MS)
        introGate.value = true
      }
      CompositionLocalProvider(LocalRevealGate provides introGate) { PingAssistTheme {
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val recording = viewModel.recordingUi.collectAsStateWithLifecycle()
        val lifecycleOwner = LocalLifecycleOwner.current

        // One microphone permission state for the WhatsApp orb (Ajustes) and the assistant's field (Inicio).
        val hasMic = remember { mutableStateOf(com.example.ui.hasMicrophonePermission(this@MainActivity)) }
        val hasAudioPermission = hasMic.value
        var attemptedPermissionInSession by remember { mutableStateOf(false) }
        var autoSendEnabled by remember { mutableStateOf(PingAutoSendAccessibilityService.isEnabled(this@MainActivity)) }

        val audioPermissionLauncher =
          rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
          ) { granted ->
            hasMic.value = granted
            if (granted) {
              viewModel.showInfoBanner("Micrófono listo. Mantené presionado el atajo a WhatsApp y soltá para enviar un audio.")
            } else {
              viewModel.showErrorBanner(
                "No se permitió el micrófono. Tocá «Permitir el micrófono» o abrilo desde los ajustes de la app."
              )
            }
          }

        fun requestMicOrOpenSettings() {
          val grantedNow =
            ContextCompat.checkSelfPermission(
              this@MainActivity,
              Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
          if (grantedNow) {
            hasMic.value = true
            return
          }

          val shouldShowRationale =
            ActivityCompat.shouldShowRequestPermissionRationale(
              this@MainActivity,
              Manifest.permission.RECORD_AUDIO,
            )

          if (attemptedPermissionInSession && !shouldShowRationale) {
            val settingsIntent =
              Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
              )
            runCatching { startActivity(settingsIntent) }
          } else {
            attemptedPermissionInSession = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
          }
        }

        val assistantRoleLauncher =
          rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult()
          ) {
            viewModel.refreshSystemStatus()
          }

        DisposableEffect(lifecycleOwner) {
          val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
              viewModel.refreshSystemStatus()
              hasMic.value = com.example.ui.hasMicrophonePermission(this@MainActivity)
              autoSendEnabled = PingAutoSendAccessibilityService.isEnabled(this@MainActivity)
            }
          }
          lifecycleOwner.lifecycle.addObserver(observer)
          onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        LaunchedEffect(uiState.preferences.hasPromptedMicPermission, hasAudioPermission) {
          if (!hasAudioPermission && !uiState.preferences.hasPromptedMicPermission) {
            viewModel.markMicPermissionPrompted()
            attemptedPermissionInSession = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
          }
        }

        AssistantHomeScreen(
          uiState = uiState,
          recording = recording,
          hasAudioPermission = hasAudioPermission,
          onEditContactClick = { editorTarget.value = ContactEditorTarget.PRIMARY },
          onTapOpenChat = { viewModel.openAgentChat() },
          onStartRecording = { viewModel.startRecording(lockedHandsFree = false) },
          onStopAndSend = { viewModel.stopAndSendRecording() },
          onCancelRecording = { viewModel.cancelRecording() },
          onRequestAudioPermission = { requestMicOrOpenSettings() },
          onConfigurationImported = { viewModel.onConfigurationImported() },
          onToggleEyesFreeCues = { viewModel.setEyesFreeAudioCues(it) },
          onTestAudioCue = { viewModel.testEyesFreeCue() },
          onSetDefaultAssistantClick = {
            val intent = AssistantRoleHelper.buildSetDefaultAssistantIntent(this@MainActivity)
            runCatching { assistantRoleLauncher.launch(intent) }
          },
          onClearLogs = { viewModel.clearLogs() },
          onDismissBanner = { viewModel.clearBanner() },
          openSettingsRequest = openSettingsRequest,
          onSettingsRequestHandled = { openSettingsRequest = null },
          homeRequest = homeRequest.intValue,
          inicio = { openSettings ->
            // From the pill, back previews the return: Inicio follows the finger down towards the pill's size, and
            // a confirmed gesture hands the session back. From the launcher back leaves, as any app.
            val backScope = androidx.compose.runtime.rememberCoroutineScope()
            PredictiveBackHandler(enabled = fromPill.value && !handingOff) { events ->
              val reduced = isReducedMotion(this@MainActivity)
              try {
                events.collect { event ->
                  panelMotion.arrivalTarget = null
                  if (!reduced) panelMotion.expand.snapTo(1f - PanelMotion.easeBack(event.progress) * 0.3f)
                }
                collapseToPill()
              } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (!reduced) backScope.launch {
                  panelMotion.expand.animateTo(1f,
                    androidx.compose.animation.core.tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
                }
                throw cancelled
              }
            }
            val host = remember {
              com.example.ui.AssistSurfaceHost(
                // Inicio stays where it is: the result shows here as a card.
                onDispatched = {},
                onListeningDispatched = {},
                // The X or the card's close: this request ends here, Inicio stays.
                onDismiss = {
                  viewModel.dismissHomeRequest()
                  viewModel.prepareFloatingAssistant()
                },
                openSettingsTarget = { target -> openSettingsRequest = target },
                onGear = { openSettingsRequest = "" },
                openCatalog = { tabRequest.value = InicioTab.APRENDER },
                onConfigureContact = { openSettingsRequest = com.example.ui.screens.SettingsKeys.AGENT },
              )
            }
            InicioScreen(
              viewModel = viewModel,
              host = host,
              ownerId = ownerId,
              hasMic = hasMic,
              autoSendEnabled = autoSendEnabled,
              motion = panelMotion,
              canCollapse = fromPill.value,
              onCollapse = ::collapseToPill,
              onOpenSettings = openSettings,
              resumed = resumedTick.intValue,
              tabRequest = tabRequest,
            )
          },
        )

        val currentEditor = editorTarget.value
        if (currentEditor != null) {
          ContactEditorSheet(
            initialContact =
              when (currentEditor) {
                ContactEditorTarget.PRIMARY -> uiState.preferences.pinnedContact
              },
            onDismiss = { editorTarget.value = null },
            onSaveContact = { name, phone ->
              when (currentEditor) {
                ContactEditorTarget.PRIMARY -> {
                  viewModel.savePinnedContact(name, phone)
                  if (!hasAudioPermission) {
                    attemptedPermissionInSession = true
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                  }
                }
              }
              editorTarget.value = null
            },
          )
        }
      } }
    }
  }

  /** «Ampliar» in the pill (1.63.0): the session was handed over; consumed once. */
  private fun receiveFromPill(incoming: Intent?, fresh: Boolean = true) {
    if (incoming?.getBooleanExtra(EXTRA_FROM_PILL, false) != true) return
    incoming.removeExtra(EXTRA_FROM_PILL)
    val token = incoming.getStringExtra(EXTRA_HANDOFF_TOKEN)
    incoming.removeExtra(EXTRA_HANDOFF_TOKEN)
    if (!com.example.ui.PillHandoffToken.consume(token)) {
      // Not from this process's pill: Inicio as the launcher opens it, never the microphone.
      incoming.removeExtra(PanelMotion.PILL_HEIGHT)
      incoming.removeExtra(EXTRA_DICTATION)
      return
    }
    session?.completeHandoff(AssistantSession.Surface.HOME)
    fromPill.value = true
    handingOff = false
    panelMotion.restorePillHeight(incoming.getFloatExtra(PanelMotion.PILL_HEIGHT, panelMotion.pillHeightFraction))
    incoming.removeExtra(PanelMotion.PILL_HEIGHT)
    panelMotion.arrivingFromHandoff = true
    if (!isReducedMotion(this)) lifecycleScope.launch(AndroidUiDispatcher.Main, start = CoroutineStart.UNDISPATCHED) {
      panelMotion.expand.snapTo(PanelMotion.TO_HOME)
      panelMotion.arrivalTarget = 1f
    }
    // The splash never stands between the pill and Inicio.
    introGate.value = true
    // 1.86.0: the pill's pencil: Insto Main's transcriber, consumed once when resumed ([com.example.ui.DictationHandoff]).
    // The transcriber is Main's own screen: back leaves it as any app (never towards a pill that would hand it back).
    com.example.ui.DictationHandoff.Order.of(incoming.getStringExtra(EXTRA_DICTATION))?.let { order ->
      incoming.removeExtra(EXTRA_DICTATION)
      if (!fresh) return@let
      viewModel.receiveDictationHandoff(order)
      fromPill.value = false
      homeRequest.intValue++
    }
  }

  /**
   * Back to the pill (1.63.0): Inicio shrinks and the same session goes on in the floating panel, as it is. Nothing
   * is cancelled, discarded or run again on the way; the pill opens silently ([AssistActivity.EXTRA_FROM_HOME]).
   */
  private fun collapseToPill() {
    if (handingOff || !fromPill.value || viewModel.surfaceDialogOpen()) return
    handingOff = true
    session?.beginHandoff(AssistantSession.Surface.PILL)
    lifecycleScope.launch(AndroidUiDispatcher.Main) {
      if (!isReducedMotion(this@MainActivity)) {
        panelMotion.arrivalTarget = null
        val preview = panelMotion.progress
        panelMotion.dragProgress = 0f
        panelMotion.expand.snapTo(preview)
        panelMotion.expand.animateTo(PanelMotion.TO_PILL,
          androidx.compose.animation.core.tween(InstoMotion.Medium, easing = InstoMotion.Exit))
      }
      val options = android.app.ActivityOptions.makeCustomAnimation(this@MainActivity, 0, 0).toBundle()
      val started = runCatching {
        startActivity(Intent(this@MainActivity, AssistActivity::class.java)
          .putExtra(AssistActivity.EXTRA_FROM_HOME, true)
          .putExtra(PanelMotion.PILL_HEIGHT, panelMotion.pillHeightFraction)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
      }.isSuccess
      if (!started) {
        // The pill could not open: Inicio stays, as it was.
        handingOff = false
        session?.completeHandoff(AssistantSession.Surface.PILL)
        panelMotion.expand.snapTo(1f)
        return@launch
      }
      fromPill.value = false
      finish()
      if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
      } else {
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
      }
    }
  }

  /**
   * The splash leaves as the Home comes in (1.42.0): the icon rises 24 dp, shrinks to 0.9 and fades while the black
   * behind it fades ([InstoMotion.Medium], [InstoMotion.Exit]); the Home's cascade starts at the same moment. With
   * reduced motion it goes at once.
   */
  private fun leaveSplash(provider: SplashScreenViewProvider) {
    introGate.value = true
    if (isReducedMotion(this)) {
      provider.remove()
      return
    }
    val duration = InstoMotion.Medium.toLong()
    runCatching { provider.iconView }.getOrNull()?.animate()
      ?.translationY(-24f * resources.displayMetrics.density)
      ?.scaleX(0.9f)?.scaleY(0.9f)?.alpha(0f)
      ?.setDuration(duration)?.setInterpolator(InstoMotion.ExitInterpolator)
      ?.start()
    provider.view.animate().alpha(0f).setDuration(duration).setInterpolator(InstoMotion.ExitInterpolator)
      .withEndAction { provider.remove() }
      .start()
  }

  // Set by the floating pill's gear or Inicio's; the home screen opens its settings and clears it.
  private var openSettingsRequest by mutableStateOf<String?>(null)

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    receiveFromPill(intent)
    if (intent.getBooleanExtra(EXTRA_PROMPT_CONTACT_SETUP, false)) editorTarget.value = ContactEditorTarget.PRIMARY
    consumeOpenSettings(intent)
  }

  private fun consumeOpenSettings(intent: Intent?) {
    if (intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) != true) return
    intent.removeExtra(EXTRA_OPEN_SETTINGS)
    // A section («weather») or a search («?clima») from a spoken order (1.40.0); "" opens Ajustes as they are.
    openSettingsRequest = intent.getStringExtra(EXTRA_SETTINGS_TARGET).orEmpty()
    intent.removeExtra(EXTRA_SETTINGS_TARGET)
  }

  companion object {
    /** The latest the Home's cascade waits for the splash's exit (1.42.0). */
    private const val SPLASH_FALLBACK_MS = 300L
    private const val STATE_FROM_PILL = "inicio_from_pill"
    private const val STATE_TYPED = "inicio_typed"
    const val EXTRA_PROMPT_CONTACT_SETUP = "extra_prompt_contact_setup"
    const val EXTRA_OPEN_SETTINGS = "extra_open_settings"
    const val EXTRA_SETTINGS_TARGET = "extra_settings_target"
    /** «Ampliar» in the pill (1.63.0): Inicio takes the session the pill hands over. */
    const val EXTRA_FROM_PILL = "extra_from_pill"
    /** 1.86.0: with [EXTRA_FROM_PILL], a [com.example.ui.DictationHandoff.Order] name: open the transcriber. */
    const val EXTRA_DICTATION = "extra_dictation"
    /** With [EXTRA_FROM_PILL]: the [com.example.ui.PillHandoffToken] without which neither is taken. */
    const val EXTRA_HANDOFF_TOKEN = "extra_handoff_token"
  }
}
