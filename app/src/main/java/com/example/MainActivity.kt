package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.splashscreen.SplashScreenViewProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.assist.AssistantRoleHelper
import com.example.speech.GroqSettingsActivity
import com.example.ui.MainViewModel
import com.example.ui.components.ContactEditorSheet
import com.example.ui.screens.AssistantHomeScreen
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.LocalRevealGate
import com.example.ui.theme.PingAssistTheme
import com.example.ui.theme.isReducedMotion

private enum class ContactEditorTarget {
  PRIMARY,
  DRIVING,
}

class MainActivity : ComponentActivity() {

  private val viewModel: MainViewModel by viewModels()

  override fun onPause() {
    com.example.phone.AndroidShortcutEngine.of(this).hidden(this)
    super.onPause()
  }

  override fun onResume() {
    super.onResume()
    com.example.alarmvoice.AlarmVoiceStopService.refreshTimerStandby(this)
    AppForegroundCoordinator.onAppOpened(this)
  }

  /**
   * When the Home's opening cascade may start (1.42.0): as the launch splash starts to leave, so both read as one
   * movement. Open from the start when the activity is recreated (no splash then), and at the latest
   * [SPLASH_FALLBACK_MS] after the first composition, for a launch the system shows without a splash.
   */
  private val introGate = mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    // Before super.onCreate: it swaps Theme.MyApplication.Starting for Theme.MyApplication. Nothing holds it on screen.
    val splash = installSplashScreen()
    super.onCreate(savedInstanceState)
    introGate.value = savedInstanceState != null
    splash.setOnExitAnimationListener { provider -> leaveSplash(provider) }
    // La app es siempre oscura: íconos claros en las barras aunque el sistema esté en modo claro.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )

    val openContactOnLaunch = intent?.getBooleanExtra(EXTRA_PROMPT_CONTACT_SETUP, false) == true
    if (savedInstanceState == null) consumeOpenSettings(intent)

    setContent {
      LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(SPLASH_FALLBACK_MS)
        introGate.value = true
      }
      CompositionLocalProvider(LocalRevealGate provides introGate) { PingAssistTheme {
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val recording = viewModel.recordingUi.collectAsStateWithLifecycle()
        val lifecycleOwner = LocalLifecycleOwner.current

        var editorTarget by remember {
          mutableStateOf(if (openContactOnLaunch) ContactEditorTarget.PRIMARY else null)
        }
        var hasAudioPermission by remember {
          mutableStateOf(
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
              PackageManager.PERMISSION_GRANTED
          )
        }
        var attemptedPermissionInSession by remember { mutableStateOf(false) }

        val audioPermissionLauncher =
          rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
          ) { granted ->
            hasAudioPermission = granted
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
            hasAudioPermission = true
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
              hasAudioPermission =
                ContextCompat.checkSelfPermission(
                  this@MainActivity,
                  Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
            }
          }
          lifecycleOwner.lifecycle.addObserver(observer)
          onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        LaunchedEffect(openContactOnLaunch) {
          if (openContactOnLaunch) {
            editorTarget = ContactEditorTarget.PRIMARY
          }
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
          onEditContactClick = { editorTarget = ContactEditorTarget.PRIMARY },
          onEditDrivingContactClick = { editorTarget = ContactEditorTarget.DRIVING },
          onClearDrivingContact = { viewModel.clearDrivingContact() },
          onTapOpenChat = { viewModel.openPinnedWhatsAppChat() },
          onStartRecording = { viewModel.startRecording(lockedHandsFree = false) },
          onStopAndSend = { viewModel.stopAndSendRecording() },
          onCancelRecording = { viewModel.cancelRecording() },
          onRequestAudioPermission = { requestMicOrOpenSettings() },
          onOpenProviderSettings = {
            startActivity(Intent(this@MainActivity, GroqSettingsActivity::class.java))
          },
          onOpenLearnedPhrases = {
            startActivity(Intent(this@MainActivity, GroqSettingsActivity::class.java)
              .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.SECTION_PHRASES))
          },
          onConfigurationImported = { viewModel.onConfigurationImported() },
          onToggleEyesFreeCues = { viewModel.setEyesFreeAudioCues(it) },
          onTestAudioCue = { viewModel.testEyesFreeCue() },
          onToggleBoomerangReturn = { viewModel.setBoomerangReturn(it) },
          onToggleCarBtAutoVoice = { viewModel.setCarBtAutoVoice(it) },
          onToggleNightWindow = { viewModel.setNightWindowEnabled(it) },
          onSetDefaultAssistantClick = {
            val intent = AssistantRoleHelper.buildSetDefaultAssistantIntent(this@MainActivity)
            runCatching { assistantRoleLauncher.launch(intent) }
          },
          onClearLogs = { viewModel.clearLogs() },
          onDismissBanner = { viewModel.clearBanner() },
          openSettingsRequest = openSettingsRequest,
          onSettingsRequestHandled = { openSettingsRequest = null },
        )

        val currentEditor = editorTarget
        if (currentEditor != null) {
          ContactEditorSheet(
            initialContact =
              when (currentEditor) {
                ContactEditorTarget.PRIMARY -> uiState.preferences.pinnedContact
                ContactEditorTarget.DRIVING -> uiState.preferences.contextRule.drivingContact
              },
            onDismiss = { editorTarget = null },
            onSaveContact = { name, phone ->
              when (currentEditor) {
                ContactEditorTarget.PRIMARY -> {
                  viewModel.savePinnedContact(name, phone)
                  if (!hasAudioPermission) {
                    attemptedPermissionInSession = true
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                  }
                }
                ContactEditorTarget.DRIVING -> viewModel.saveDrivingContact(name, phone)
              }
              editorTarget = null
            },
          )
        }
      } }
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

  // Set by the floating pill's gear; the home screen opens its settings and clears it.
  private var openSettingsRequest by mutableStateOf<String?>(null)

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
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
    const val EXTRA_PROMPT_CONTACT_SETUP = "extra_prompt_contact_setup"
    const val EXTRA_OPEN_SETTINGS = "extra_open_settings"
    const val EXTRA_SETTINGS_TARGET = "extra_settings_target"
  }
}
