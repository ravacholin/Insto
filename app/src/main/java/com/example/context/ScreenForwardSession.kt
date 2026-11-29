package com.example.context

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the panel shows of «Mandar a Instinct». In memory only; [toString] never carries content. */
data class ForwardUi(
  val phase: Phase = Phase.IDLE,
  /** The request and the screen: kept after a failure, to retry by hand with the same id. */
  val draft: ScreenForwardDraft? = null,
  val failure: ScreenForwarder.Failure? = null,
  /** The image did not fit even at the smallest step: only the text went. */
  val imageDropped: Boolean = false,
) {
  enum class Phase { IDLE, PREVIEW, SENDING, FAILED, SENT, EMPTY }
  val canRetry: Boolean get() = phase == Phase.FAILED && draft != null
  override fun toString() = "ForwardUi(phase=$phase, draft=$draft, failure=$failure, imageDropped=$imageDropped)"
}

/**
 * «Mandar a Instinct» by the log, for the floating panel. Only the person's words or taps start it. The payload, the
 * image reduction and the network run on [io]; the state changes on the caller's (main) thread. One attempt per
 * tap: no outbox, nothing on disk.
 *
 * [onSent] runs on the main thread after the script confirmed the id, with the wake-up message when «Avisarle a
 * Instinct por WhatsApp» is on (never any screen content).
 */
class ScreenForwardSession(
  private val scope: CoroutineScope,
  private val io: CoroutineDispatcher,
  /** The log's URL and token, read on [io]; null when it is not configured. */
  private val config: () -> Pair<String, String>?,
  private val forwarder: ScreenForwarder,
  /** Re-encodes the capture at one step (Bitmap work); called on [io]. */
  private val reduce: (ScreenImage, ScreenForwardImagePolicy.Step) -> ByteArray?,
  private val base64: (ByteArray) -> String,
  private val skipPreview: () -> Boolean,
  private val wakeEnabled: () -> Boolean,
  private val onSent: (ScreenForwardDraft, String?) -> Unit,
) {
  private val state = MutableStateFlow(ForwardUi())
  val ui: StateFlow<ForwardUi> = state
  private var job: Job? = null

  /** A new request. With the preview on (default) it waits for «Enviar»; otherwise it goes now. */
  fun start(draft: ScreenForwardDraft) {
    if (state.value.phase == ForwardUi.Phase.SENDING) return
    if (!ScreenForward.sendable(draft)) { state.value = ForwardUi(ForwardUi.Phase.EMPTY); return }
    if (ScreenForward.needsPreview(skipPreview())) state.value = ForwardUi(ForwardUi.Phase.PREVIEW, draft)
    else send(draft)
  }

  /** «Incluir imagen» in the preview. */
  fun setIncludeImage(include: Boolean) {
    val current = state.value
    val draft = current.draft ?: return
    if (current.phase != ForwardUi.Phase.PREVIEW && current.phase != ForwardUi.Phase.FAILED) return
    val changed = draft.withImage(include)
    state.value = current.copy(draft = changed, phase = if (ScreenForward.sendable(changed)) current.phase else ForwardUi.Phase.PREVIEW)
  }

  /** «Enviar» in the preview. */
  fun confirm() {
    val current = state.value
    if (current.phase != ForwardUi.Phase.PREVIEW) return
    current.draft?.let(::send)
  }

  /** «Reintentar» after a failure: the same draft, the same id, once. */
  fun retry() {
    val current = state.value
    if (!current.canRetry) return
    current.draft?.let(::send)
  }

  /** «Cancelar», closing the panel or removing the screen: the request is forgotten. */
  fun cancel() {
    job?.cancel(); job = null
    state.value = ForwardUi()
  }

  /** After «Enviada…» was shown: back to idle. */
  fun dismiss() { if (state.value.phase == ForwardUi.Phase.SENT || state.value.phase == ForwardUi.Phase.EMPTY) state.value = ForwardUi() }

  private fun send(draft: ScreenForwardDraft) {
    if (!ScreenForward.sendable(draft)) { state.value = ForwardUi(ForwardUi.Phase.EMPTY); return }
    state.value = ForwardUi(ForwardUi.Phase.SENDING, draft)
    job = scope.launch {
      val outcome = try {
        withContext(io) { attempt(draft) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        Outcome(ScreenForwarder.Result.Failed(ScreenForwarder.Failure.NETWORK), false)
      }
      if (state.value.draft !== draft || state.value.phase != ForwardUi.Phase.SENDING) return@launch
      when (val result = outcome.result) {
        is ScreenForwarder.Result.Sent -> {
          state.value = ForwardUi(ForwardUi.Phase.SENT, draft, imageDropped = outcome.imageDropped)
          onSent(draft, if (wakeEnabled()) ScreenForward.wakeMessage(draft) else null)
        }
        // The request and the screen stay in the panel, in memory, to retry by hand.
        is ScreenForwarder.Result.Failed -> state.value = ForwardUi(ForwardUi.Phase.FAILED, draft, result.failure, outcome.imageDropped)
      }
    }
  }

  private class Outcome(val result: ScreenForwarder.Result, val imageDropped: Boolean)

  /** Off the main thread: the configuration, the image reduction, the payload and the POST. */
  private fun attempt(draft: ScreenForwardDraft): Outcome {
    val (url, token) = config() ?: return Outcome(ScreenForwarder.Result.Failed(ScreenForwarder.Failure.NOT_CONFIGURED), false)
    val original = draft.image?.takeIf { draft.includeImage }
    val image = original?.let { capture -> ScreenForwardImagePolicy.fit(capture.jpeg) { step -> reduce(capture, step) } }
    val dropped = original != null && image == null
    // Without text and with an image that did not fit there is nothing left to send.
    if (dropped && draft.text.text.isBlank()) return Outcome(ScreenForwarder.Result.Failed(ScreenForwarder.Failure.TOO_LARGE), true)
    val body = ScreenForward.payload(token, draft, image, base64)
    return Outcome(forwarder.send(url, token, draft, body), dropped)
  }
}
