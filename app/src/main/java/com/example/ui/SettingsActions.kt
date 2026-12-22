package com.example.ui

import android.app.Application
import com.example.assist.PingAssistWidgetProvider
import com.example.assist.ShortcutHelper
import com.example.audio.EyesFreeFeedbackManager
import com.example.data.AssistantPreferencesRepository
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
      banner("${updated?.displayName ?: phone} quedó como contacto fijado.", false)
    }
  }

  fun setEyesFreeAudioCues(enabled: Boolean) { scope.launch { repository.setEyesFreeAudioCues(enabled) } }
  fun clearLogs() { scope.launch { repository.clearLogs() } }

  fun testEyesFreeCue(eyesFreeAudioCues: Boolean) {
    EyesFreeFeedbackManager.playStartCue(
      app,
      eyesFreeAudioCues,
    )
    banner("Así suena y vibra el aviso de grabación.", false)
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
