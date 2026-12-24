package com.example.ui

import android.app.Application
import android.widget.Toast
import com.example.audio.RecordedAudio
import com.example.session.SessionState
import com.example.phone.AgentDelivery
import com.example.phone.AgentIdentity
import com.example.phone.AgentTransport
import com.example.phone.Destination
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
  /** The lock check of the panel's agent buttons; a request the router sends passed it before. */
  private val gate: OutboundGate,
  private val notice: (String) -> Unit = { Toast.makeText(app, it, Toast.LENGTH_SHORT).show() },
) {
  interface Host {
    var state: FloatingAssistantState
    fun clearScreenshot()
    fun finishDispatch(onDispatched: () -> Unit)
    /** «Ahora» changed: a send waits in the queue. */
    fun refreshNow()
  }

  private val transport: AgentTransport get() = AgentTransport.current

  fun open(onDispatched: () -> Unit) {
    if (host.state.mode == FloatingMode.SENDING || host.state.screenshotSelected) return
    host.clearScreenshot()
    val state = host.state
    // After a voice request the text is its transcript: the button sends it instead of only opening the chat.
    val text = text(state)
    if (!gate.held(Destination.DOT) { openNow(text, onDispatched) }) openNow(text, onDispatched)
  }

  private fun openNow(text: String, onDispatched: () -> Unit) {
    if (text.isBlank()) {
      if (!transport.openChat(app)) { host.state = host.state.copy(error = notConfigured()); return }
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
    val text = text(host.state)
    if (!gate.held(Destination.DOT) { openManuallyNow(text, onDispatched) }) openManuallyNow(text, onDispatched)
  }

  private fun openManuallyNow(text: String, onDispatched: () -> Unit) {
    if (!transport.openChat(app, text.takeIf { it.isNotBlank() })) { host.state = host.state.copy(error = notConfigured()); return }
    if (text.isNotBlank()) notice(com.example.phone.SlackAgentTransport.copiedNotice(app))
    onDispatched()
  }

  /**
   * How one send the panel waited for ended (1.85.0), returned to the caller that started it: never read from a shared
   * «last delivery». [delivery] belongs to that send whatever happened to the panel; [current]: the panel's session was
   * still the one that sent it, so the panel showed the result. A later session never gets an older send's result.
   */
  data class Handoff(val delivery: AgentDelivery, val current: Boolean) {
    /** The request left the panel and the panel is still the one that sent it. */
    val left: Boolean get() = current && delivery.ok
  }

  /**
   * One send to the agent, with the panel waiting for its first attempt. The outbox owns a saved delivery even when the
   * panel has stopped waiting for it.
   */
  suspend fun send(failureMode: FloatingMode, attempt: suspend () -> AgentDelivery): Handoff {
    val generation = session.generation
    host.state = host.state.copy(mode = FloatingMode.SENDING, error = null, status = AgentSendStatus.of(AgentIdentity.name(app)))
    val delivery = attempt()
    if (!session.lifecycle.isCurrent(generation) || !currentCoroutineContext().isActive) return Handoff(delivery, current = false)
    if (!delivery.ok) {
      host.state = host.state.copy(mode = failureMode, error = delivery.message(), status = null)
      return Handoff(delivery, current = true)
    }
    host.state = host.state.copy(status = delivery.message())
    notice(delivery.message())
    if (delivery is AgentDelivery.Queued) host.refreshNow()
    return Handoff(delivery, current = true)
  }

  /** [send], for callers that only need to know whether the current request left the panel. */
  suspend fun deliver(failureMode: FloatingMode, attempt: suspend () -> AgentDelivery): Boolean = send(failureMode, attempt).left

  sealed interface Request {
    data class Text(val text: String, val recording: RecordedAudio? = null) : Request
    data class Audio(val recording: RecordedAudio) : Request
  }

  /**
   * One handoff for typed text, a transcript or the original recording. The outbox owns accepted bytes. Returns how
   * this send ended, for its own routed request; null when nothing was attempted.
   */
  suspend fun submit(request: Request, ready: suspend () -> Boolean, refused: (String) -> Unit,
    finished: () -> Unit): AgentDelivery? {
    val generation = session.generation
    if (!ready() || !session.lifecycle.isCurrent(generation) || !currentCoroutineContext().isActive) return null
    com.example.phone.ActionRepeatMemory.markOther()
    val failureMode = if (session.pendingAudio != null || request is Request.Audio ||
      request is Request.Text && request.recording != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING
    val handoff = when (request) {
      is Request.Text -> {
        val text = host.state.sourceContext?.query(request.text) ?: request.text
        send(failureMode) { transport.send(app, text) }
      }
      is Request.Audio -> {
        val recording = request.recording
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        send(failureMode) {
          transport.sendFile(app, recording.file, "audio-$stamp.m4a", recording.mimeType.ifBlank { "audio/mp4" }, "Audio de Insto")
        }
      }
    }
    if (!handoff.current || !session.lifecycle.isCurrent(generation) || !currentCoroutineContext().isActive) return handoff.delivery
    if (!handoff.left) {
      if (request is Request.Audio || request is Request.Text && request.recording != null)
        refused(host.state.error ?: AgentDelivery.NOT_CONFIGURED)
      return handoff.delivery
    }
    session.lifecycle.transition(generation, SessionState.COMPLETED)
    when (request) {
      is Request.Text -> request.recording?.let(session::release)
      is Request.Audio -> session.release(request.recording)
    }
    finished()
    return handoff.delivery
  }

  suspend fun deliverText(failureMode: FloatingMode, text: String): Boolean =
    deliver(failureMode) { transport.send(app, text) }

  /** A follow-up in an earlier request's thread («decile también que…»): the same outbox, with Slack's thread. */
  suspend fun deliverInThread(text: String, threadTs: String): Handoff =
    send(FloatingMode.TYPING) { transport.sendInThread(app, text, threadTs) }

  /** An audio or a file for the agent: uploaded to the DM, with [comment] as its message. */
  suspend fun deliverFile(failureMode: FloatingMode, file: File, name: String, mimeType: String, comment: String?): Boolean =
    deliver(failureMode) { transport.sendFile(app, file, name, mimeType, comment) }

  private fun notConfigured() = AgentDelivery.NOT_CONFIGURED

  /** What the agent buttons send: the typed text or, after a voice request, its transcript. */
  private fun text(state: FloatingAssistantState): String =
    state.text.ifBlank { state.transcript ?: session.pendingTranscript.orEmpty() }
}
