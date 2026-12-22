package com.example.ui

import android.app.Application
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesCache
import com.example.phone.TemporaryModeManager
import com.example.speech.VocabularyHintProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Warms the providers and caches used at panel opening and before a delivery. */
internal class PanelSetup(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val preferencesCache: AssistantPreferencesCache,
  private val vocabularyHints: VocabularyHintProvider,
  private val onPreferences: () -> Unit,
  private val afterPrepare: () -> Unit,
) {
  var preferences: AssistantPreferences? = null
    private set
  fun prepare() {
    // Reads a file under a lock and may reschedule an alarm: never on the main thread. Nothing in the panel waits on it.
    val app = application
    com.example.BackgroundScope.scope.launch { runCatching { TemporaryModeManager(app).reconcile() } }
    // The torch reports its state a moment after its callback is registered: known before any order.
    com.example.BackgroundScope.scope.launch { runCatching { com.example.phone.TorchState.prime(app) } }
    // The labels «abrí…» looks for: ready before the order, and read once for everyone.
    com.example.BackgroundScope.scope.launch { runCatching { com.example.phone.launcherApps(app) } }
    val cached = preferencesCache.current
    if (cached != null) applyFloatingPrefs(cached)
    else if (floatingPrefsLoad?.isActive != true) {
      // Cold start: the panel shows "Instinct" until the first value arrives; nothing waits on the main thread.
      floatingPrefsLoad = viewModelScope.launch { applyFloatingPrefs(preferencesCache.awaitCurrent()) }
    }
    afterPrepare()
    val gemini = com.example.phone.GeminiSettings(application)
    // From the process cache computed at start (no Keystore decryption on the main thread); before that, one read.
    val configured = gemini.hasUsableKey()
    floatingState.value = floatingState.value.copy(geminiConfigured = configured, geminiEnabled = configured && gemini.enabledFlag())
  }

  private var floatingPrefsLoad: Job? = null

  private fun applyFloatingPrefs(prefs: AssistantPreferences) {
    vocabularyHints.refresh(viewModelScope, prefs)
    preferences = prefs
    onPreferences()
    // Loading routing preferences during a send must not erase the active text/recording state. Since 1.67.0 the
    // panel's agent is the Dot on Slack (its name after the move); WhatsApp's auto-send health is not the agent's.
    floatingState.value = floatingState.value.copy(contactName = com.example.phone.AgentIdentity.name(application),
      autoSendHealth = null)
  }

  /** A cold start awaits current preferences in the caller’s coroutine. */
  suspend fun await(): Boolean {
    val generation = session.generation
    prepare()
    if (preferencesCache.current == null) applyFloatingPrefs(preferencesCache.awaitCurrent())
    return generation == session.generation
  }

}
