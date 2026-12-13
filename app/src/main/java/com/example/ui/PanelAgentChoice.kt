package com.example.ui

import android.app.Application
import com.example.phone.AgentIdentity
import com.example.phone.EarlyInstinctChoice
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommand
import com.example.phone.PhoneRoute
import kotlinx.coroutines.flow.MutableStateFlow

/** The choice shown after a transcript, and the optional phone action checked while the card is open. */
internal class PanelAgentChoice(
  private val app: Application,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val earlyInstinct: EarlyInstinctChoice,
  private val interpret: suspend (InterpretationRequest, PhoneRoute) -> InterpretationResult,
  private val summary: (PhoneCommand) -> String,
) {
  private val floatingGeneration get() = session.generation
  private val floatingPaused get() = session.paused
  private val pendingFloatingAudio get() = session.pendingAudio
  private val sessions get() = session.lifecycle

  fun show(transcript: String, checking: Boolean = false, reason: String? = null) {
    sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CONFIRMATION)
    val hasAudio = pendingFloatingAudio != null
    // The audio stays for «Enviar audio» even when the interpretation handled the request.
    floatingState.value = floatingState.value.copy(mode = if (hasAudio) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
      instinctChoice = transcript, transcript = if (hasAudio) transcript else null, error = null,
      needsConfirmation = false, confirmHold = false, queryPreview = false, instinctChecking = checking, instinctEarly = checking,
      instinctLocalAction = null, instinctReason = reason, instinctHasAudio = hasAudio,
      status = AgentIdentity.name(app).let { agent ->
        when {
          reason != null -> if (hasAudio) unrecognizedAudioStatus(agent) else unrecognizedTextStatus(agent)
          checking -> "¿Envío a $agent este texto o el audio original?"
          else -> choiceStatus(agent)
        }
      })
  }

  fun startCheck(text: String, local: PhoneRoute) {
    val request = InterpretationRequest(text)
    earlyOffer = null
    earlyInstinct.start(floatingGeneration,
      interpret = { interpret(request, local) },
      isCurrent = { generation ->
        generation == floatingGeneration && !floatingPaused && floatingState.value.instinctChoice == text &&
          floatingState.value.mode != FloatingMode.SENDING
      },
      deliver = { outcome ->
        floatingState.value = floatingState.value.copy(instinctChecking = false)
        when (outcome) {
          // The slot below the buttons now says it is not a phone action; the status stays, so nothing moves.
          com.example.phone.EarlyInstinctChoice.Outcome.Keep -> Unit
          is com.example.phone.EarlyInstinctChoice.Outcome.Offer -> {
            earlyOffer = EarlyOffer(request, local, text)
            floatingState.value = floatingState.value.copy(instinctLocalAction =
              outcome.plan.commands.joinToString(" · ") { summary(it) })
          }
        }
      })
  }

  /** What [takePlan] needs to apply the offered plan like any interpretation of [text]. */
  private class EarlyOffer(val request: InterpretationRequest, val local: PhoneRoute, val text: String)
  private var earlyOffer: EarlyOffer? = null

  /** Closing the panel, editing or a new request: Gemini's answer for the shown card is no longer wanted. */
  fun cancel() {
    earlyOffer = null
    earlyInstinct.cancel()
    if (floatingState.value.instinctChecking || floatingState.value.instinctLocalAction != null)
      floatingState.value = floatingState.value.copy(instinctChecking = false, instinctLocalAction = null)
  }


  data class Plan(val request: InterpretationRequest, val local: PhoneRoute, val plan: InterpretationResult.Plan)

  fun takePlan(): Plan? {
    val state = floatingState.value
    val offer = earlyOffer?.takeIf { it.text == state.instinctChoice } ?: return null
    if (state.mode == FloatingMode.SENDING) return null
    val plan = earlyInstinct.takeOffer(floatingGeneration) ?: return null
    earlyOffer = null
    clearChoice()
    return Plan(offer.request, offer.local, plan)
  }

  fun take(choice: MainViewModel.InstinctChoice): String? {
    val state = floatingState.value
    val text = state.instinctChoice ?: return null
    if (state.mode == FloatingMode.SENDING) return null
    earlyInstinct.chosen(sent = choice != MainViewModel.InstinctChoice.EDIT)
    earlyOffer = null
    clearChoice()
    return text
  }

  fun missingAudio(text: String) {
    floatingState.value = floatingState.value.copy(instinctChoice = text, instinctHasAudio = false,
      error = "El audio ya no está disponible. Enviá el texto.")
  }

  fun retryAfterFailure(text: String, choice: MainViewModel.InstinctChoice) {
    val state = floatingState.value
    if (state.error == null) return
    floatingState.value = state.copy(instinctChoice = text,
      mode = if (choice == MainViewModel.InstinctChoice.AUDIO) FloatingMode.AUDIO_READY else state.mode)
  }

  private fun clearChoice() {
    floatingState.value = floatingState.value.copy(instinctChoice = null, instinctChecking = false,
      instinctEarly = false, instinctLocalAction = null, status = null)
  }

  /** The agent choice once the phone, and Gemini if it was asked, found no action of their own. */
  private fun choiceStatus(agent: String) = "No es una orden del teléfono. ¿Envío a $agent este texto o el audio original?"
  private fun unrecognizedTextStatus(agent: String) = "No lo reconocí como orden del teléfono. ¿Lo envío a $agent o lo editás?"
  private fun unrecognizedAudioStatus(agent: String) =
    "No lo reconocí como orden del teléfono. ¿Envío a $agent la transcripción o el audio, o la editás?"
}
