package com.example.ui

import android.app.Application
import android.widget.Toast
import com.example.audio.RecordedAudio
import com.example.phone.AgentDelivery
import com.example.phone.AgentIdentity
import com.example.phone.AgentTransport
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * The panel's agent buttons (1.58.0; on Slack since 1.67.0): open the chat with the agent, or send it the typed text or
 * the transcript; and «Abrir y enviar a mano», which opens the Slack DM with the prepared text on the clipboard. Every
 * send goes through [AgentTransport]: queued first, then one attempt the panel waits for (about 8 s). «Enviado» only
 * when Slack accepted it; otherwise «En cola» and the row in «Ahora». A definite refusal keeps the request here.
 */
internal class InstinctChatPanel(private val app: Application, private val scope: CoroutineScope, private val host: Host) {
  interface Host {
    var state: FloatingAssistantState
    var pendingAudio: RecordedAudio?
    var pendingTranscript: String?
    val generation: Long
    fun clearScreenshot()
    fun discardCapture()
    fun stopCapture()
    /** The transcript was sent as text: its retained audio is no longer needed. */
    fun dropSentRequest()
    /** «Ahora» changed: a send waits in the queue. */
    fun refreshNow()
    /**
     * 1.68.0: the request [text] left the panel as the outbox's [outboxId]: the panel waits for the Dot's answer, or,
     * without an id, finishes as before ([onDispatched]).
     */
    fun agentRequestSent(outboxId: String?, text: String, onDispatched: () -> Unit)
  }

  private val transport: AgentTransport get() = AgentTransport.current

  fun open(onDispatched: () -> Unit) {
    if (host.state.mode == FloatingMode.SENDING || host.state.screenshotSelected) return
    host.clearScreenshot()
    val state = host.state
    // After a voice request the text is its transcript: the button sends it instead of only opening the chat.
    val text = text(state)
    if (text.isBlank()) {
      if (!transport.openChat(app)) { host.state = state.copy(error = notConfigured()); return }
      host.discardCapture()
      com.example.phone.ActionRepeatMemory.markOther()
      onDispatched()
      return
    }
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val failureMode = if (host.pendingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING
      var outboxId: String? = null
      if (deliver(failureMode) { transport.sendRequest(app, text).also { outboxId = it.outboxId }.delivery }) {
        host.discardCapture()
        host.dropSentRequest()
        com.example.phone.ActionRepeatMemory.markOther()
        host.agentRequestSent(outboxId, text, onDispatched)
      }
    }
  }

  /**
   * «Abrir y enviar a mano»: opens the Slack DM with the prepared text on the clipboard; nothing is sent by Insto, so
   * the request stays in the panel until the person sends it there.
   */
  fun openManually(onDispatched: () -> Unit) {
    if (host.state.mode == FloatingMode.SENDING || host.state.screenshotSelected) return
    host.clearScreenshot()
    val state = host.state
    val text = text(state)
    if (!transport.openChat(app, text.takeIf { it.isNotBlank() })) { host.state = state.copy(error = notConfigured()); return }
    if (text.isNotBlank()) Toast.makeText(app, com.example.phone.SlackAgentTransport.copiedNotice(app), Toast.LENGTH_SHORT).show()
    onDispatched()
  }

  /**
   * One send to the agent, with the panel waiting for its first attempt. True when Slack accepted it or it waits in
   * the queue (the request has left the panel); false when it stays here with the reason.
   */
  suspend fun deliver(failureMode: FloatingMode, send: suspend () -> AgentDelivery): Boolean {
    val generation = host.generation
    host.state = host.state.copy(mode = FloatingMode.SENDING, error = null, status = "Enviando a ${AgentIdentity.name(app)}…")
    val delivery = send()
    if (generation != host.generation) return delivery.ok
    if (!delivery.ok) {
      host.state = host.state.copy(mode = failureMode, error = delivery.message(), status = null)
      return false
    }
    host.state = host.state.copy(status = delivery.message())
    Toast.makeText(app, delivery.message(), Toast.LENGTH_SHORT).show()
    if (delivery is AgentDelivery.Queued) host.refreshNow()
    return true
  }

  /** An audio or a file for the agent: uploaded to the DM, with [comment] as its message. */
  suspend fun deliverFile(failureMode: FloatingMode, file: File, name: String, mimeType: String, comment: String?): Boolean =
    deliver(failureMode) { transport.sendFile(app, file, name, mimeType, comment) }

  private fun notConfigured() = AgentDelivery.NOT_CONFIGURED

  /** What the agent buttons send: the typed text or, after a voice request, its transcript. */
  private fun text(state: FloatingAssistantState): String =
    state.text.ifBlank { state.transcript ?: host.pendingTranscript.orEmpty() }
}
