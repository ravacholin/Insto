package com.example.ui

import android.app.Application
import com.example.assist.PingAutoSendAccessibilityService
import com.example.audio.RecordedAudio
import com.example.data.AssistantPreferences
import com.example.whatsapp.DispatchResult
import com.example.whatsapp.WhatsAppDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * The panel's Instinct buttons (moved out of [MainViewModel] in 1.58.0, unchanged): open the Instinct chat, or send it
 * the typed text or the transcript; and the manual path when automatic sending needs review.
 */
internal class InstinctChatPanel(private val app: Application, private val scope: CoroutineScope, private val host: Host) {
  interface Host {
    var state: FloatingAssistantState
    var pendingAudio: RecordedAudio?
    var pendingTranscript: String?
    val generation: Long
    suspend fun prefs(): AssistantPreferences
    fun clearScreenshot()
    fun discardCapture()
    fun stopCapture()
    /** The transcript was sent as text: its retained audio is no longer needed. */
    fun dropSentRequest()
    fun autoSendHealth(prefs: AssistantPreferences): com.example.assist.AutoSendHealth.Status?
  }

  fun open(onDispatched: () -> Unit) {
    if (host.state.mode == FloatingMode.SENDING || host.state.screenshotSelected) return
    host.clearScreenshot()
    // Synchronous whenever preferences are loaded; during a cold start it waits without blocking.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val generation = host.generation
      val prefs = host.prefs()
      if (generation == host.generation) open(prefs, onDispatched)
    }
  }

  private fun open(prefs: AssistantPreferences, onDispatched: () -> Unit) {
    val state = host.state
    if (state.mode == FloatingMode.SENDING) return
    val contact = prefs.pinnedContact
    if (contact == null) {
      host.state = state.copy(error = "Configurá el contacto de Instinct para abrir WhatsApp.")
      return
    }
    // After a voice request the text is its transcript: the button sends it instead of only opening the chat.
    val text = text(state)
    val result = when {
      text.isBlank() -> WhatsAppDispatcher.openWhatsAppChat(app, contact.phoneNumber, prefs.preferredFlavor)
      PingAutoSendAccessibilityService.isEnabled(app) && PingAutoSendAccessibilityService.isConnected() ->
        WhatsAppDispatcher.sendWhatsAppText(app, contact.phoneNumber, text, prefs.preferredFlavor,
          isAutoSendServiceEnabled = true, recipientName = contact.displayName)
      else -> WhatsAppDispatcher.openWhatsAppTextDraft(app, contact.phoneNumber, text, prefs.preferredFlavor)
    }
    if (result is DispatchResult.Error) {
      host.state = state.copy(error = result.message)
      return
    }
    host.discardCapture()
    if (text.isNotBlank()) host.dropSentRequest()
    com.example.phone.ActionRepeatMemory.markOther()
    host.state = state.copy(mode = FloatingMode.SENDING, error = null)
    onDispatched()
  }

  /**
   * The manual path when automatic sending needs review: opens the Instinct chat with the prepared text or audio and
   * never arms the accessibility service. After an uncertain send it only opens the chat, so nothing is sent twice.
   */
  fun openManually(onDispatched: () -> Unit) {
    if (host.state.mode == FloatingMode.SENDING || host.state.screenshotSelected) return
    host.clearScreenshot()
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val generation = host.generation
      val prefs = host.prefs()
      if (generation == host.generation) openManually(prefs, onDispatched)
    }
  }

  private fun openManually(prefs: AssistantPreferences, onDispatched: () -> Unit) {
    val state = host.state
    if (state.mode == FloatingMode.SENDING) return
    val contact = prefs.pinnedContact ?: run {
      host.state = state.copy(error = "Configurá el contacto de Instinct para abrir WhatsApp.")
      return
    }
    val audio = host.pendingAudio
    val text = text(state)
    // A tap that beats the background read of the health still honours an uncertain last send (same as before).
    val reviewOnly = (state.autoSendHealth ?: host.autoSendHealth(prefs))?.lastUncertain == true
    val result = when {
      reviewOnly || text.isBlank() && audio == null ->
        WhatsAppDispatcher.openWhatsAppChat(app, contact.phoneNumber, prefs.preferredFlavor)
      text.isBlank() && audio != null -> WhatsAppDispatcher.sendWhatsAppAudio(app, contact.phoneNumber, audio.file,
        prefs.preferredFlavor, isAutoSendServiceEnabled = false, mimeType = audio.mimeType)
      else -> WhatsAppDispatcher.openWhatsAppTextDraft(app, contact.phoneNumber, text, prefs.preferredFlavor)
    }
    if (result is DispatchResult.Error) {
      host.state = state.copy(error = result.message)
      return
    }
    if (reviewOnly) { onDispatched(); return } // The prepared request stays here; the user decides after checking.
    host.stopCapture()
    if (result is DispatchResult.AudioDispatched) host.pendingAudio = null // WhatsApp owns the shared file now.
    else if (text.isNotBlank()) host.dropSentRequest()
    com.example.phone.ActionRepeatMemory.markOther()
    host.pendingTranscript = null
    host.state = state.copy(mode = FloatingMode.SENDING, error = null)
    onDispatched()
  }

  /** What the Instinct buttons send: the typed text or, after a voice request, its transcript. */
  private fun text(state: FloatingAssistantState): String =
    state.text.ifBlank { state.transcript ?: host.pendingTranscript.orEmpty() }
}
