package com.example.ui

import android.app.Application
import com.example.assist.PingAssistWidgetProvider
import com.example.assist.ShortcutHelper
import com.example.audio.EyesFreeFeedbackManager
import com.example.data.AssistantActivationMode
import com.example.data.AssistantPreferencesRepository
import com.example.data.FloatingPillMode
import com.example.data.OrbHoldBehavior
import com.example.data.VoiceRecordingMode
import com.example.data.VolumeKeyTrigger
import com.example.data.WhatsAppFlavor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The preference setters of the main screen, extracted from [MainViewModel] without changing behaviour: each one
 * writes through [repository] in [scope] (the ViewModel's) and, where it did before, shows a banner.
 */
internal class SettingsActions(
  private val app: Application,
  private val scope: CoroutineScope,
  private val repository: AssistantPreferencesRepository,
  private val banner: (message: String, error: Boolean) -> Unit,
) {
  fun markMicPermissionPrompted() {
    scope.launch { repository.markMicPermissionPrompted() }
  }

  fun savePinnedContact(name: String, phone: String) {
    scope.launch {
      repository.savePinnedContact(name, phone)
      val updated = repository.getCurrentPreferences().pinnedContact
      syncAgentShortcuts(app)
      banner("Pinned ${updated?.displayName ?: phone} as your target contact.", false)
    }
  }

  fun saveDrivingContact(name: String, phone: String) {
    scope.launch {
      repository.saveDrivingContact(name, phone)
      banner("Driving contact updated.", false)
    }
  }

  fun clearDrivingContact() {
    scope.launch {
      repository.clearDrivingContact()
      banner("Using primary contact while driving.", false)
    }
  }

  fun setActivationMode(mode: AssistantActivationMode) { scope.launch { repository.setActivationMode(mode) } }
  fun setOrbHoldBehavior(behavior: OrbHoldBehavior) { scope.launch { repository.setOrbHoldBehavior(behavior) } }
  fun setPreferredFlavor(flavor: WhatsAppFlavor) { scope.launch { repository.setPreferredFlavor(flavor) } }
  fun setVoiceRecordingMode(mode: VoiceRecordingMode) { scope.launch { repository.setVoiceRecordingMode(mode) } }
  fun setVolumeKeyTrigger(trigger: VolumeKeyTrigger) { scope.launch { repository.setVolumeKeyTrigger(trigger) } }
  fun setFloatingPillMode(mode: FloatingPillMode) { scope.launch { repository.setFloatingPillMode(mode) } }
  fun setEyesFreeAudioCues(enabled: Boolean) { scope.launch { repository.setEyesFreeAudioCues(enabled) } }
  fun setBoomerangReturn(enabled: Boolean) { scope.launch { repository.setBoomerangReturn(enabled) } }
  fun setCarBtAutoVoice(enabled: Boolean) { scope.launch { repository.setCarBtAutoVoice(enabled) } }
  fun setNightWindowEnabled(enabled: Boolean) { scope.launch { repository.setNightWindowEnabled(enabled) } }
  fun clearLogs() { scope.launch { repository.clearLogs() } }

  fun testEyesFreeCue(eyesFreeAudioCues: Boolean) {
    EyesFreeFeedbackManager.playStartCue(
      app,
      eyesFreeAudioCues,
    )
    banner("Played start audio & haptic cue.", false)
  }
}

/** 1.67.0: the launcher shortcuts and the widget name the agent (its Dot after the move). Small files: off the main thread. */
internal suspend fun syncAgentShortcuts(app: android.app.Application) {
  val name = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    runCatching { if (com.example.phone.DotSlackSettings(app).configured()) com.example.phone.AgentIdentity.refresh(app) else null }.getOrNull()
  }
  ShortcutHelper.syncShortcuts(app, name)
  PingAssistWidgetProvider.requestUpdate(app, name)
}
