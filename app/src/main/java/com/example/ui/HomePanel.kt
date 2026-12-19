package com.example.ui

import android.app.Application
import android.content.Context
import com.example.assist.AssistantRoleHelper
import com.example.assist.PingAutoSendAccessibilityService
import com.example.audio.VoiceRecorderManager
import com.example.context.ContextRoutingEngine
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.data.PingActionLog
import com.example.data.PingActionType
import com.example.whatsapp.WhatsAppDispatcher
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Owns Inicio's system status, preferences, banners and original orb recording. */
internal class HomePanel(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val repository: AssistantPreferencesRepository,
  livePreferences: () -> AssistantPreferences,
  transcribe: suspend (File) -> String?,
) {
  private val recorder = VoiceRecorderManager(application)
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
    livePreferences = livePreferences, log = ::logAction, transcribe = transcribe)

  /**
   * Preferences with their route. 1.73.0: the route reads only the preferences and the hour (the night window), so it
   * changes with the preferences or [refreshSystemStatus], never with an audio device coming or going.
   */
  private val routedPreferences =
    combine(repository.preferencesFlow, contextRefreshTick) { prefs, _ ->
        prefs to ContextRoutingEngine.resolveRoute(prefs)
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
    systemState.value = readSystemState(application)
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

  val settings = SettingsActions(application, viewModelScope, repository) { message, error ->
    bannerState.value = message to error
  }

  /**
   * «Abrir el chat»: the agent's Slack DM (1.67.0; 1.73.0 without the driving contact's WhatsApp).
   */
  fun openAgentChat(): Boolean {
    val agent = com.example.phone.AgentIdentity.name(application)
    if (!com.example.phone.AgentTransport.current.openChat(application)) {
      bannerState.value = com.example.phone.AgentDelivery.NOT_CONFIGURED to true
      return false
    }
    logAction(PingActionType.OPEN_CHAT, agent, null, "Chat de Slack abierto")
    return true
  }

  fun startRecording(lockedHandsFree: Boolean = false): Boolean = mainRecording.startRecording(lockedHandsFree)

  /** Inicio's orb holds the microphone now (a voice note recording). */
  val isRecording: Boolean get() = recorder.isRecording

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

  fun close() = mainRecording.close()
}
