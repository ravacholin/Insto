package com.example.assist

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.speech.GroqSettingsActivity
import com.example.MainActivity
import com.example.data.AssistantPreferencesCache
import com.example.context.ScreenContextBridge
import com.example.context.SharedTextIntents
import com.example.context.ContextRoutingEngine
import com.example.ui.MainViewModel
import com.example.ui.FloatingMode
import com.example.ui.screens.AssistOverlayScreen
import com.example.ui.theme.PingAssistTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

class AssistActivity : ComponentActivity() {
  private val viewModel: MainViewModel by viewModels()
  private var warmup: Job? = null
  private var autoSendEnabled by mutableStateOf(false)
  /** «Permitir que Insto toque y escriba en otras apps», read again on every resume. */
  private var handsEnabled by mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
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
        finish()
      }
      return
    }
    viewModel.prepareFloatingAssistant()
    val launchedForProposal = savedInstanceState == null && receiveProposalConfirmation(intent)
    if (com.example.BuildConfig.DEBUG) {
      com.example.phone.ProviderHttp.connectionLogger = { android.util.Log.d("InstoVoiceLatency", it) }
    }
    if (savedInstanceState == null) warmup = lifecycleScope.launch(Dispatchers.IO) {
      com.example.phone.ProviderHttp.warm(com.example.phone.GeminiSettings(this@AssistActivity).isEnabled())
    }
    if (savedInstanceState == null) receiveSharedText(intent)
    if (savedInstanceState == null) receiveScreenInvocation(intent)
    // The screen read by the assistant session arrives here, after the panel is already listening.
    lifecycleScope.launch {
      ScreenContextBridge.deliveries.collect { delivery -> delivery?.let(viewModel::attachScreenContext) }
    }
    // A native handoff can stop this window before Compose gets another frame.
    // Observe until destruction so completion still closes the stopped overlay.
    lifecycleScope.launch {
      viewModel.floatingAssistant.collect {
        viewModel.consumePhoneActionCompletion()?.let { message ->
          Toast.makeText(this@AssistActivity, message, Toast.LENGTH_SHORT).show()
          finish()
        }
      }
    }
    setContent {
      PingAssistTheme {
        val state by viewModel.floatingAssistant.collectAsStateWithLifecycle()
        val gemini = remember { com.example.phone.GeminiSettings(this@AssistActivity) }
        // Car or Bluetooth audio: simple panel with a big microphone. Read once per panel; routing is unchanged.
        var carMode by remember {
          mutableStateOf(AssistantPreferencesCache.of(this@AssistActivity).current
            ?.let { ContextRoutingEngine.resolveRoute(this@AssistActivity, it).isCarOrBluetoothActive } == true)
        }
        LaunchedEffect(Unit) {
          val prefs = AssistantPreferencesCache.of(this@AssistActivity).awaitCurrent()
          carMode = ContextRoutingEngine.resolveRoute(this@AssistActivity, prefs).isCarOrBluetoothActive
        }
        // While driving, listening starts at once instead of waiting on the Gemini setup prompt.
        var showGeminiSetup by remember { mutableStateOf(!carMode && gemini.shouldPromptSetup()) }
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
          if (granted && startAfterPermission && state.mode != FloatingMode.TYPING) {
            viewModel.startFloatingListening { finish() }
          }
          startAfterPermission = false
        }
        val groqSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
          if (result.resultCode == RESULT_OK && viewModel.floatingAssistant.value.needsGroqKey) {
            // A request about the screen waiting for the key is retried once; otherwise the kept audio.
            if (viewModel.hasPendingScreenAnswer()) viewModel.retryScreenAnswer()
            else viewModel.sendFloatingAudio { finish() }
          }
        }
        val geminiScreenSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
          // A request with the image waiting for the Gemini key is retried once.
          if (result.resultCode == RESULT_OK && viewModel.hasPendingScreenAnswer()) viewModel.retryScreenAnswer()
        }
        var markingZone by remember { mutableStateOf(false) }
        val geminiSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
          if (result.resultCode == RESULT_OK && hasMic &&
            viewModel.floatingAssistant.value.mode == FloatingMode.IDLE
          ) {
            viewModel.resumeFloatingAssistant()
            viewModel.startFloatingListening { finish() }
          }
        }
        val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          viewModel.onFloatingCameraPermission(granted)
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
        val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
          if (uri != null) viewModel.selectFloatingAttachment(uri)
        }
        LaunchedEffect(Unit) {
          // Confirming an Instinct proposal opens the panel to run it, never the microphone.
          if (savedInstanceState == null && hasMic && !showGeminiSetup && !state.workflowActive && !launchedForProposal)
            viewModel.startFloatingListening { finish() }
        }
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
                  viewModel.startFloatingListening { finish() }
                }
              }) { Text("Configurar después") }
            },
          )
        }
        if (state.needsScreenConsent) {
          AlertDialog(
            onDismissRequest = { viewModel.respondScreenConsent(false) },
            title = { Text(androidx.compose.ui.res.stringResource(if (state.screenConsentForImage)
              com.example.R.string.screen_image_consent_title else com.example.R.string.screen_consent_title)) },
            text = { Text(androidx.compose.ui.res.stringResource(if (state.screenConsentForImage)
              com.example.R.string.screen_image_consent_text else com.example.R.string.screen_consent_text)) },
            confirmButton = {
              TextButton(onClick = { viewModel.respondScreenConsent(true) }) {
                Text(androidx.compose.ui.res.stringResource(com.example.R.string.screen_consent_accept))
              }
            },
            dismissButton = {
              TextButton(onClick = { viewModel.respondScreenConsent(false) }) {
                Text(androidx.compose.ui.res.stringResource(com.example.R.string.overlay_cancel))
              }
            },
          )
        }
        val dismiss = { viewModel.dismissFloatingAssistant(); finish() }
        BackHandler(onBack = dismiss)
        val level = viewModel.floatingAmplitude.collectAsStateWithLifecycle()
        val hands by viewModel.screenHands.collectAsStateWithLifecycle()
        val forward by viewModel.screenForwardUi.collectAsStateWithLifecycle()
        // With the marks on screen the panel is a compact bar: the app under it stays visible and its badges reachable.
        LaunchedEffect(hands.active) { compactWindow(hands.active) }
        val listenForHands = {
          hasMic = hasMicrophonePermission()
          if (hasMic) viewModel.startFloatingListening { finish() }
          else { startAfterPermission = true; permission.launch(Manifest.permission.RECORD_AUDIO) }
        }
        if (hands.active) {
          com.example.ui.screens.ScreenHandsBar(hands, state.mode, onMicrophone = listenForHands,
            onStop = viewModel::stopScreenHands, onConfirm = viewModel::confirmScreenHands)
        } else {
        androidx.compose.runtime.CompositionLocalProvider(com.example.ui.screens.LocalFloatingLevel provides level) {
        AssistOverlayScreen(
          state = state,
          hasAudioPermission = hasMic,
          autoSendEnabled = autoSendEnabled,
          onTextFocus = {
            startAfterPermission = false
            viewModel.enterFloatingTextMode()
          },
          onTextChange = viewModel::updateFloatingText,
          onMicrophone = {
            hasMic = hasMicrophonePermission()
            if (hasMic) viewModel.startFloatingListening { finish() }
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
          onRemoveScreen = viewModel::removeScreenContext,
          onRemoveScreenImage = viewModel::removeScreenImage,
          onMarkScreenZone = { markingZone = true },
          onDiscardScreenZone = viewModel::discardScreenZone,
          onConfigureGeminiForScreen = {
            viewModel.pauseFloatingAssistant()
            geminiScreenSetup.launch(
              Intent(this, GroqSettingsActivity::class.java)
                .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.PROVIDER_GEMINI),
            )
          },
          onScreenEntity = { entity -> viewModel.useScreenEntity(entity) { finish() } },
          onScreenSettings = {
            viewModel.pauseFloatingAssistant()
            viewModel.dismissScreenHint()
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)) }
          },
          onCopyScreenAnswer = viewModel::copyScreenAnswer,
          onCloseScreenAnswer = viewModel::closeScreenAnswer,
          onRetryScreenAnswer = viewModel::retryScreenAnswer,
          onStopScreenSpeech = viewModel::stopScreenSpeech,
          onSend = {
            if (state.attachment != null) viewModel.sendFloatingAttachment { finish() }
            else if (state.mode == FloatingMode.TYPING) viewModel.sendFloatingText { finish() }
            else viewModel.sendFloatingAudio { finish() }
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
          onConfigureClockAccessibility = {
            viewModel.pauseFloatingAssistant()
            com.example.ui.AccessibilitySetup.open(this)
          },
          onConfigureContact = {
            viewModel.pauseFloatingAssistant()
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PROMPT_CONTACT_SETUP, true))
          },
          onConfirm = { accepted -> viewModel.confirmFloatingAction(accepted) { finish() } },
          onChooseApp = viewModel::chooseFloatingApp,
          onChooseContact = viewModel::chooseFloatingContact,
          onContinueWorkflow = viewModel::continueFloatingWorkflow,
          onRetryWorkflow = viewModel::retryFloatingWorkflow,
          onCancelWorkflow = viewModel::cancelFloatingWorkflow,
          onInstinct = { viewModel.openFloatingInstinct { finish() } },
          onManualSend = { viewModel.openFloatingInstinctManually { finish() } },
          onDismissOverlay = dismiss,
          simpleMode = carMode,
          learnedPhrases = phraseSuggestions,
          handsEnabled = handsEnabled,
          handsUi = hands,
          onPoint = viewModel::startScreenHands,
          forwardUi = forward,
          onForwardScreen = { viewModel.forwardScreenToInstinct { finish() } },
          onForwardIncludeImage = viewModel::setScreenForwardImage,
          onForwardSend = viewModel::confirmScreenForward,
          onForwardCancel = viewModel::cancelScreenForward,
          onForwardRetry = viewModel::retryScreenForward,
        )
        }
        }
        // «Marcar zona»: full screen over the panel, on the capture of the whole screen.
        val zoneImage = state.screenContext?.takeIf { !it.zoned }?.image
        if (markingZone && zoneImage != null) {
          com.example.ui.screens.ScreenZoneSelector(
            image = zoneImage,
            onConfirm = { zone -> markingZone = false; viewModel.applyScreenZone(zone) },
            onCancel = { markingZone = false },
          )
        } else if (markingZone) {
          LaunchedEffect(Unit) { markingZone = false }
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
    com.example.phone.AndroidShortcutEngine.of(this).visible(this)
    viewModel.resumeFloatingAssistant()
    autoSendEnabled = PingAutoSendAccessibilityService.isEnabled(this)
    handsEnabled = com.example.context.ScreenContextSettings(this).handsEnabled()
    viewModel.prepareFloatingAssistant()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    receiveSharedText(intent)
    receiveScreenInvocation(intent)
    receiveProposalConfirmation(intent)
    // A repeated hotkey brings the existing panel forward without destroying its draft.
  }

  override fun onStart() {
    super.onStart()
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

  /** Opened by the system assistant with a screen on its way: wait for that invocation only. */
  private fun receiveScreenInvocation(incoming: Intent?) {
    val id = incoming?.getStringExtra(EXTRA_SCREEN_INVOCATION) ?: return
    viewModel.expectScreenContext(id)
    // Consumed once: a recreated activity does not wait again for the same screen.
    incoming.removeExtra(EXTRA_SCREEN_INVOCATION)
  }

  override fun onDestroy() {
    // The screen lives only while the panel is open.
    if (isFinishing) ScreenContextBridge.clear()
    super.onDestroy()
  }

  private fun receiveSharedText(incoming: Intent?) {
    if (incoming == null || !SharedTextIntents.supports(incoming)) return
    runCatching { SharedTextIntents.read(incoming) }
      .onSuccess { viewModel.setFloatingContext(it) }
      .onFailure { viewModel.setFloatingContext(null, it.message ?: "No se pudo leer el texto compartido.") }
  }

  override fun onStop() {
    warmup?.cancel()
    warmup = null
    viewModel.pauseFloatingAssistant()
    viewModel.detachInstinctProposals()
    super.onStop()
  }

  /**
   * The compact bar: the window shrinks to its content at the bottom, lets touches outside it reach the app below
   * (FLAG_NOT_TOUCH_MODAL) and does not take focus (FLAG_NOT_FOCUSABLE), so «volvé» and typing go to that app.
   */
  private fun compactWindow(compact: Boolean) {
    val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    if (compact) {
      window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
      window.setGravity(android.view.Gravity.BOTTOM)
      window.addFlags(flags)
      window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    } else {
      window.clearFlags(flags)
      window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
      window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }
  }

  private fun hasMicrophonePermission() = ContextCompat.checkSelfPermission(this,
    Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  companion object {
    const val ACTION_OPEN_CHAT = "com.example.assist.ACTION_OPEN_CHAT"
    const val ACTION_RECORD_AUDIO = "com.example.assist.ACTION_RECORD_AUDIO"
    const val EXTRA_FROM_SYSTEM_ASSIST = "extra_from_system_assist"
    /** Identifies one system-assistant invocation; its screen, if any, is tagged with it. */
    const val EXTRA_SCREEN_INVOCATION = "extra_screen_invocation"
  }
}
