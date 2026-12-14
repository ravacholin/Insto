package com.example.ui

import android.app.Application
import android.widget.Toast
import com.example.audio.RecordedAudio
import com.example.session.SessionState
import com.example.phone.AgentDelivery
import com.example.phone.AgentIdentity
import com.example.phone.AgentTransport
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The panel's agent buttons (1.58.0; on Slack since 1.67.0): open the chat with the agent, or send it the typed text or
 * the transcript; and «Abrir y enviar a mano», which opens the Slack DM with the prepared text on the clipboard. Every
 * send goes through [AgentTransport]: queued first, then one attempt the panel waits for (about 8 s). «Enviado» only
 * when Slack accepted it; otherwise «En cola» and the row in «Ahora». A definite refusal keeps the request here.
 */
internal class InstinctChatPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val host: Host,
) {
  interface Host {
    var state: FloatingAssistantState
    fun clearScreenshot()
    fun finishDispatch(onDispatched: () -> Unit)
    /** «Ahora» changed: a send waits in the queue. */
    fun refreshNow()
  }

  private val transport: AgentTransport get() = AgentTransport.current

  /** How the last send the panel waited for ended (its outbox id included), for the routed request it belongs to. */
  var lastDelivery: AgentDelivery? = null
    private set

  fun open(onDispatched: () -> Unit) {
    if (host.state.mode == FloatingMode.SENDING || host.state.screenshotSelected) return
    host.clearScreenshot()
    val state = host.state
    // After a voice request the text is its transcript: the button sends it instead of only opening the chat.
    val text = text(state)
    if (text.isBlank()) {
      if (!transport.openChat(app)) { host.state = state.copy(error = notConfigured()); return }
      com.example.phone.ActionRepeatMemory.markOther()
      host.finishDispatch(onDispatched)
      return
    }
    session.interrupt(discardAudio = false)
    session.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val failureMode = if (session.pendingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING
      if (deliverText(failureMode, text)) {
        com.example.phone.ActionRepeatMemory.markOther()
        host.finishDispatch(onDispatched)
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
   * One send to the agent, with the panel waiting for its first attempt. True when the current request left the panel.
   * The outbox owns a saved delivery even when the panel has stopped waiting for it.
   */
  suspend fun deliver(failureMode: FloatingMode, send: suspend () -> AgentDelivery): Boolean {
    val generation = session.generation
    host.state = host.state.copy(mode = FloatingMode.SENDING, error = null, status = AgentSendStatus.of(AgentIdentity.name(app)))
    val delivery = send()
    lastDelivery = delivery
    if (!session.lifecycle.isCurrent(generation) || !currentCoroutineContext().isActive) return false
    if (!delivery.ok) {
      host.state = host.state.copy(mode = failureMode, error = delivery.message(), status = null)
      return false
    }
    host.state = host.state.copy(status = delivery.message())
    Toast.makeText(app, delivery.message(), Toast.LENGTH_SHORT).show()
    if (delivery is AgentDelivery.Queued) host.refreshNow()
    return true
  }

  sealed interface Request {
    data class Text(val text: String, val recording: RecordedAudio? = null) : Request
    data class Audio(val recording: RecordedAudio) : Request
  }

  /** One handoff for typed text, a transcript or the original recording. The outbox owns accepted bytes. */
  suspend fun submit(request: Request, ready: suspend () -> Boolean, refused: (String) -> Unit,
    finished: () -> Unit) {
    lastDelivery = null
    val generation = session.generation
    if (!ready() || !session.lifecycle.isCurrent(generation) || !currentCoroutineContext().isActive) return
    com.example.phone.ActionRepeatMemory.markOther()
    val failureMode = if (session.pendingAudio != null || request is Request.Audio ||
      request is Request.Text && request.recording != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING
    val sent = when (request) {
      is Request.Text -> {
        val text = host.state.sourceContext?.query(request.text) ?: request.text
        deliverText(failureMode, text)
      }
      is Request.Audio -> {
        val recording = request.recording
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        deliverFile(failureMode, recording.file, "audio-$stamp.m4a", recording.mimeType.ifBlank { "audio/mp4" }, "Audio de Insto")
      }
    }
    if (!session.lifecycle.isCurrent(generation) || !currentCoroutineContext().isActive) return
    if (!sent) {
      if (request is Request.Audio || request is Request.Text && request.recording != null)
        refused(host.state.error ?: AgentDelivery.NOT_CONFIGURED)
      return
    }
    session.lifecycle.transition(generation, SessionState.COMPLETED)
    when (request) {
      is Request.Text -> request.recording?.let(session::release)
      is Request.Audio -> session.release(request.recording)
    }
    finished()
  }

  suspend fun deliverText(failureMode: FloatingMode, text: String): Boolean =
    deliver(failureMode) { transport.send(app, text) }

  /** A follow-up in an earlier request's thread («decile también que…»): the same outbox, with Slack's thread. */
  suspend fun deliverInThread(text: String, threadTs: String): Boolean {
    lastDelivery = null
    return deliver(FloatingMode.TYPING) { transport.sendInThread(app, text, threadTs) }
  }

  /** An audio or a file for the agent: uploaded to the DM, with [comment] as its message. */
  suspend fun deliverFile(failureMode: FloatingMode, file: File, name: String, mimeType: String, comment: String?): Boolean =
    deliver(failureMode) { transport.sendFile(app, file, name, mimeType, comment) }

  private fun notConfigured() = AgentDelivery.NOT_CONFIGURED

  /** What the agent buttons send: the typed text or, after a voice request, its transcript. */
  private fun text(state: FloatingAssistantState): String =
    state.text.ifBlank { state.transcript ?: session.pendingTranscript.orEmpty() }
}
