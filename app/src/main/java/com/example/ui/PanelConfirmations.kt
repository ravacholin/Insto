package com.example.ui

import com.example.phone.AgentIdentity
import com.example.phone.PanelHistory
import com.example.phone.PanelHistoryPolicy
import com.example.phone.PhoneCommand
import com.example.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Owns query previews and the validation required by a history confirmation. */
internal class PanelConfirmations(
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val state: MutableStateFlow<FloatingAssistantState>,
) {
  data class Query(val text: String, val generation: Long)
  var query: Query? = null
    private set
  var approvedText: String? = null
  var source: Pair<Long, suspend () -> Boolean>? = null
  private var checking: Long? = null
  private data class Review(val command: PhoneCommand, val parent: String?, val generation: Long)
  private var review: Review? = null

  fun review(command: PhoneCommand, parent: String? = null) { review = Review(command, parent, session.generation) }

  sealed interface Replay {
    data object Stale : Replay
    data class Ready(val parent: String?) : Replay
  }

  fun takeReplay(command: PhoneCommand, accept: Boolean): Replay {
    val taken = review
    review = null
    if (taken?.command != command) return Replay.Ready(null)
    if (accept) {
      val replay = PanelHistoryPolicy.replay(command, System.currentTimeMillis())
      if (replay is PanelHistoryPolicy.Replay.Stale) {
        state.value = state.value.copy(needsConfirmation = false, confirmHold = false, status = null, error = replay.reason)
        session.lifecycle.transition(session.generation, SessionState.CANCELLED)
        return Replay.Stale
      }
      taken.parent?.let { PanelHistory.linkNext(command, it) }
    }
    return Replay.Ready(taken.parent)
  }

  fun verify(accept: Boolean, apply: (Boolean) -> Unit, invalid: () -> Unit) {
    val generation = session.generation
    if (checking == generation) return
    val binding = source
    if (accept && (binding != null && binding.first != generation || review?.generation?.let { it != generation } == true)) {
      clearReview()
      invalid()
      return
    }
    if (!accept || binding == null) {
      source = null
      apply(accept)
      return
    }
    checking = generation
    scope.launch {
      val valid = try {
        binding.second()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        false
      } finally {
        if (checking == generation) checking = null
      }
      if (!isActive || session.generation != generation || session.paused || source !== binding) return@launch
      source = null
      if (valid) apply(true)
      else {
        review = null
        session.lifecycle.transition(generation, SessionState.CANCELLED)
        invalid()
      }
    }
  }

  fun begin(initial: SessionState): Long {
    val preview = query
    val before = session.generation
    val generation = session.lifecycle.begin(initial)
    source?.takeIf { it.first == before }?.let { source = generation to it.second }
    review?.takeIf { it.generation == before }?.let { review = it.copy(generation = generation) }
    query = preview?.takeIf { it.generation == before }?.copy(generation = generation)
    if (preview != null && query == null) clearPreview()
    return generation
  }

  fun clearPreview() {
    query = null
    state.value = state.value.copy(queryPreview = false, needsConfirmation = false, confirmHold = false)
  }

  fun clearQuery() {
    query = null
    approvedText = null
  }

  fun clear() {
    clearQuery()
    clearReview()
  }

  fun clearReview() {
    source = null
    review = null
  }

  fun takeApprovedText(text: String): Boolean {
    if (approvedText != text) return false
    approvedText = null
    return true
  }

  fun previewQuery(text: String) {
    session.lifecycle.transition(session.generation, SessionState.AWAITING_CONFIRMATION)
    query = Query(text, session.generation)
    state.value = state.value.copy(
      mode = if (session.pendingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      status = "Groq propone enviar esta consulta a ${AgentIdentity.current}. Confirmá para enviar.",
      needsConfirmation = true, confirmHold = false, queryPreview = true, error = null)
  }

  fun reviewTranscription(command: PhoneCommand, text: String?, hold: Boolean) {
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LOCAL_CONFIRMATION)
    session.lifecycle.transition(session.generation, SessionState.AWAITING_CONFIRMATION)
    val heard = text?.let { " Entendí «$it»." } ?: ""
    state.value = state.value.copy(
      mode = if (session.pendingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      needsConfirmation = true, confirmHold = hold, error = null,
      status = "Reconocimiento local, sin Groq.$heard ${com.example.phone.PhoneCommandCodec.summary(command)}. " +
        "Confirmá si es correcto, o editá o reintentá el pedido.")
  }

  fun reviewUncertain(command: PhoneCommand, hold: Boolean) {
    session.lifecycle.transition(session.generation, SessionState.AWAITING_CONFIRMATION)
    state.value = state.value.copy(mode = FloatingMode.IDLE, needsConfirmation = true, confirmHold = hold, error = null,
      status = "El intento anterior pudo haberse realizado: ${com.example.phone.PhoneCommandCodec.summary(command)}. " +
        "Revisalo antes de repetir. Confirmá solo si querés hacerlo de nuevo.")
  }

  fun answerQuery(accept: Boolean, send: suspend (String) -> Unit): Boolean {
    val pending = query ?: return false
    clearPreview()
    if (!accept || pending.generation != session.generation) {
      session.lifecycle.transition(session.generation, SessionState.CANCELLED)
      state.value = state.value.copy(
        mode = if (session.pendingAudio != null) FloatingMode.AUDIO_READY
          else if (state.value.text.isNotBlank()) FloatingMode.TYPING else FloatingMode.IDLE,
        status = "Consulta cancelada.")
    } else {
      session.lifecycle.transition(pending.generation, SessionState.EXECUTING)
      state.value = state.value.copy(mode = FloatingMode.SENDING, text = pending.text, status = AgentSendStatus.of(AgentIdentity.current))
      session.job = scope.launch { send(pending.text) }
    }
    return true
  }
}
