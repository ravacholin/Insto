package com.example.ui

import com.example.phone.Destination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * The one lock check of whatever the panel sends out (1.102.0). The panel shows over the lock screen, so whoever holds
 * the phone could send something to the agent or ChatGPT: with the phone locked the request waits in [UnlockController],
 * already resolved, before it is queued, before ChatGPT opens and before the activity records it. Unlocked, exactly that
 * request leaves, once, without transcribing nor asking a model. Cancelled, lapsed or replaced, nothing leaves and its
 * text or audio stays.
 *
 * Only what is born on the panel passes here. The outbox's retries of accepted sends, the receipts, the log and the
 * answers to the agent's questions have their own ways and keep working on a locked phone.
 */
internal class OutboundGate(
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val unlock: UnlockController,
  val locked: () -> Boolean,
  private val agentName: () -> String,
  /** The request's recording stays while it waits (its turn would delete it on ending). */
  private val keepAudio: () -> Unit,
) {
  /** Runs [leave] now or, locked, once after the unlock. [cancelled]: the unlock did not happen, with what was said. */
  suspend fun send(destination: Destination, cancelled: (String) -> Unit = {}, leave: suspend () -> Unit) {
    if (!held(destination, cancelled, leave)) leave()
  }

  /** True when the phone is locked: [leave] waits for the unlock and the caller must do nothing else. */
  fun held(destination: Destination, cancelled: (String) -> Unit = {}, leave: suspend () -> Unit): Boolean =
    held(message(destination), cancelled, leave)

  /** The text of an earlier request is not shown nor read aloud on a locked phone; [show] waits like a send. */
  fun heldPrivate(show: suspend () -> Unit): Boolean = held(PRIVATE, {}, show)

  /** The person edited or cancelled what waits: it never leaves. */
  fun drop() = unlock.dropUnlock()

  private fun held(message: String, cancelled: (String) -> Unit, resume: suspend () -> Unit): Boolean {
    if (!locked()) return false
    keepAudio()
    val state = floatingState.value
    if (state.mode == FloatingMode.SENDING) floatingState.value =
      state.copy(mode = if (session.pendingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING, deciding = false)
    val generation = session.generation
    unlock.holdForUnlock(message, cancelled = { if (session.lifecycle.isCurrent(generation)) cancelled(message) }, prompt = message) {
      // Assigned before it runs: what it launches replaces it as the request's job, never the other way round.
      val job = scope.launch(start = CoroutineStart.LAZY) { resume() }
      session.job = job
      job.start()
    }
    return true
  }

  private fun message(destination: Destination) =
    "Desbloqueá el teléfono para mandárselo a ${if (destination == Destination.CHATGPT) "ChatGPT" else agentName()}."

  companion object {
    const val PRIVATE = "Desbloqueá el teléfono para ver tu pedido anterior."
  }
}
