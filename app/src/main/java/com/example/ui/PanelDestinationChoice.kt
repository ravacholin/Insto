package com.example.ui

import android.app.Application
import com.example.phone.AgentIdentity
import com.example.phone.Destination
import com.example.phone.DeliveryMode
import com.example.phone.InterpretationResult
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The destination card (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): a request that is not a phone action and could not, or
 * may not, be delivered by itself. It offers ChatGPT and the agent (the suggested one first, if any), editing (also to
 * say it as a phone order), the original audio for the agent, and cancelling. It replaces the agent choice shown while
 * Gemini was still interpreting: the card appears only once the destination is resolved or undetermined.
 *
 * One card per request: [Pending] is bound to the exact text, the request's generation and the suggested destination,
 * and is taken once ([take]). Anything that starts another request, closes the panel or edits drops it ([cancel]).
 * Choosing a destination here never authorizes a phone action: «Es una orden del teléfono» only opens the editor.
 */
internal class PanelDestinationChoice(
  private val app: Application,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
) {
  data class Pending(
    val text: String,
    val generation: Long,
    val suggested: Destination?,
    val result: InterpretationResult.External,
    /** A destination the person corrected to before, offered as «Siempre a …» ([com.example.phone.DestinationPreferences]). */
    val remember: Destination?,
    /** The request's record in the activity ([com.example.phone.RoutedRequests]). */
    val routeId: String? = null,
  )

  var pending: Pending? = null
    private set

  private val generation get() = session.generation

  fun show(text: String, result: InterpretationResult.External, reason: String? = null, remember: Destination? = null,
    routeId: String? = null) {
    val suggested = result.destination.takeIf { result.mode != DeliveryMode.CHOOSE }
    pending = Pending(text, generation, suggested, result, remember, routeId)
    session.lifecycle.transition(generation, com.example.session.SessionState.AWAITING_CONFIRMATION)
    val hasAudio = session.pendingAudio != null
    val agent = AgentIdentity.name(app)
    floatingState.value = floatingState.value.copy(mode = if (hasAudio) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      instinctChoice = text, transcript = if (hasAudio) text else null, error = null,
      needsConfirmation = false, confirmHold = false,
      instinctReason = reason, instinctHasAudio = hasAudio,
      destinationSuggestion = suggested, destinationRemember = remember,
      status = DestinationStatus.card(suggested, agent))
  }

  /**
   * The card's choice, once, for the request it was shown for. A tap needs the card on screen; a [spoken] answer comes
   * in its own capture, which carried the card's request to its generation ([carry]).
   */
  fun take(spoken: Boolean = false): Pending? {
    val shown = current(spoken) ?: return null
    pending = null
    clearCard()
    return shown
  }

  /** The card [take] would take now; it stays on screen. */
  fun current(spoken: Boolean): Pending? {
    val shown = pending ?: return null
    val state = floatingState.value
    if (shown.generation != generation) return null
    return shown.takeIf { spoken || state.mode != FloatingMode.SENDING && state.instinctChoice == shown.text }
  }

  /** A new capture began while the card waited: a spoken answer may still choose for the same request. */
  fun carry(previous: Long, next: Long) {
    pending = pending?.takeIf { it.generation == previous }?.copy(generation = next)
  }

  /**
   * Why a card went away without a choice (1.85.0): each ends its request's record differently, and none of them
   * touches a request that already left (the record refuses it: [com.example.phone.RouteState.canMoveTo]).
   */
  enum class Drop(val note: String) {
    /** The panel closed with the card on screen. */
    CLOSED("Se cerró Insto sin elegir destino: no se envió nada."),
    /** Another request started (typed, spoken or from a shortcut). */
    REPLACED("Lo reemplazó un pedido nuevo: no se envió nada."),
    /** «Cancelar» on the panel. */
    CANCELLED("Lo cancelaste: no se envió nada."),
  }

  /** Closing the panel, editing or a new request: the card and its binding go away. Returns the card it dropped. */
  fun cancel(): Pending? {
    val dropped = pending
    if (dropped == null && floatingState.value.instinctChoice == null) return null
    pending = null
    clearCard()
    return dropped
  }

  /** A delivery that did not leave the phone: the same card again, with what went wrong. Nothing is lost. */
  fun retain(previous: Pending, error: String) {
    show(previous.text, previous.result, remember = previous.remember, routeId = previous.routeId)
    floatingState.value = floatingState.value.copy(error = error)
  }

  fun missingAudio(previous: Pending) = retain(previous, "El audio ya no está disponible. Enviá el texto.")

  private fun clearCard() {
    floatingState.value = floatingState.value.copy(instinctChoice = null, instinctReason = null,
      destinationSuggestion = null, destinationRemember = null, status = null)
  }
}

/** The discreet Carbon states of an external request (docs/CARBON.md): one line, never a guarantee. */
internal object DestinationStatus {
  const val INTERPRETING = "Interpretando…"
  const val OPENING_CHATGPT = "Abriendo consulta."
  /** The destination tags (1.84.0): an instrument's readout, never a confirmation of success. */
  const val LOCAL = "LOCAL"
  const val CHATGPT = "CHATGPT"
  const val CHATGPT_MISSING = "ChatGPT no está instalado o no acepta texto. El pedido se conserva."
  const val CHATGPT_FAILED = "No se pudo abrir ChatGPT. El pedido se conserva."

  fun card(suggested: Destination?, agent: String): String = when (suggested) {
    Destination.CHATGPT -> "Parece una consulta para ChatGPT. ¿La envío?"
    Destination.DOT -> "Parece una tarea para $agent. ¿Se la envío?"
    null -> "Por decidir: no es una orden del teléfono. ¿A dónde lo envío?"
  }
}
