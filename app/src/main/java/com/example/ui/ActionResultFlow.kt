package com.example.ui

import android.app.Application
import com.example.phone.ArrivalMemory
import com.example.phone.ActionCorrectionPolicy
import com.example.phone.ActionRepeatMemory
import com.example.phone.ActionRepeatPolicy
import com.example.phone.CorrectableAction
import com.example.phone.InstinctAck
import com.example.phone.InstinctProposalCenter
import com.example.phone.InterpretationRequest
import com.example.phone.LocalCounters
import com.example.phone.MusicLearning
import com.example.phone.Observation
import com.example.phone.OperationalContext
import com.example.phone.OutcomeSettling
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 1.62.0, out of [MainViewModel]: the parts of an action's result that only the result uses. «Avisale a X que llego»
 * sent from its card (the message, then, once its result arrives, the count, the remembered destination and the
 * chained steps) and what the result teaches (a confirmed phrase, the local count, the AI's outcomes). The same logic,
 * order, scope and dispatchers as before; the rest of the result (the card, the session, the workflow) stays in the
 * view model, which calls these at the same points.
 */
internal class ActionResultFlow(
  private val app: Application,
  private val scope: CoroutineScope,
  private val proposals: ProposalCoordinator,
  private val operationalContext: OperationalContext,
  private val correctable: CorrectableAction,
  private val host: Host,
) {
  interface Host {
    /** Without a message, «Avisale a X que llego» is a card to review ([PanelInfoQueries.queryArrival]). */
    fun reviewArrival(command: PhoneCommand.Arrival)
    fun retainDecisionRequest(message: String)
    fun runPhoneCommand(command: PhoneCommand, confirmed: Boolean)
    fun runStructured(command: PhoneCommand)
    /** Starts the panel's structured request and runs [steps] as a chain, if it may start now. */
    fun runChain(steps: List<PhoneCommand>)
    /** The current request was resolved locally, without the model. */
    val localRequest: Boolean
    fun saveConfirmed(learning: InterpretationRequest, command: PhoneCommand, result: PhoneActionResult)
    /** The model's outcomes for [command] ([com.example.phone.AiOutcomeTracker.executed]), kept and offered to learn. */
    fun aiExecuted(command: PhoneCommand, result: PhoneActionResult)
  }

  /** «Avisale a X que llego» sent from its card, until its result arrives ([arrivalResult]). */
  private var sentArrival: Pair<PhoneCommand.Platform, PhoneCommand.Arrival>? = null

  /**
   * «Avisale a X que llego» (1.46.0): without a message it is a card to review ([PanelInfoQueries.queryArrival]). With
   * one, the card's «Enviar» was the confirmation: the WhatsApp message goes like any other, with its auto-send check.
   */
  fun arrival(command: PhoneCommand.Arrival) {
    val number = command.number
    val message = command.message?.trim()
    if (message == null || number == null) { host.reviewArrival(command); return }
    if (message.isEmpty()) { host.retainDecisionRequest("El mensaje está vacío. Escribilo antes de enviarlo."); return }
    val send = PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, argument = number, content = message)
    sentArrival = send to command
    host.runPhoneCommand(send, confirmed = true)
  }

  /** The result of [command]: if it was a sent arrival message and it went, counted, remembered and its steps run. */
  fun arrivalResult(command: PhoneCommand, result: PhoneActionResult) {
    sentArrival?.takeIf { it.first == command }?.let { (_, arrival) ->
      sentArrival = null
      val sent = result.confirmation == null &&
        (result.outcome == PhoneActionOutcome.COMPLETED || result.outcome == PhoneActionOutcome.HANDOFF)
      if (sent) {
        LocalCounters.add(LocalCounters.Key.ARRIVAL_SENT)
        arrival.destination?.let { destination ->
          scope.launch(Dispatchers.IO) {
            runCatching { ArrivalMemory.of(app).remember(arrival.shown ?: arrival.contact, destination) }
          }
        }
        if (arrival.then.isNotEmpty()) afterArrival(arrival.then)
      }
    }
  }

  /** The steps chained after a sent arrival message, as a new request once its card is on screen. */
  private fun afterArrival(steps: List<PhoneCommand>) {
    scope.launch {
      delay(ARRIVAL_THEN_DELAY_MILLIS)
      if (steps.size == 1) { host.runStructured(steps.single()); return@launch }
      host.runChain(steps)
    }
  }

  /** What [result] teaches: the phrase confirmed by it, the local count and the AI's outcomes, in this order. */
  fun learn(command: PhoneCommand, result: PhoneActionResult, learning: InterpretationRequest?) {
    if (learning != null) host.saveConfirmed(learning, command, result)
    if (host.localRequest && result.confirmation == null &&
      (result.outcome == PhoneActionOutcome.COMPLETED || result.outcome == PhoneActionOutcome.HANDOFF))
      LocalCounters.add(LocalCounters.Key.LOCAL_EXECUTED)
    host.aiExecuted(command, result)
  }

  class Attribution(val fromAgent: Boolean, val agentRoutine: Boolean, val reportVerified: ((Observation) -> Unit)?)

  /** Only the user's actions become references for the next request. Proposals use their own acknowledgement. */
  fun attribute(command: PhoneCommand, result: PhoneActionResult, inWorkflow: Boolean): Attribution {
    val proposal = proposals.runningProposal
    val fromAgent = command == proposals.proposalCommand
    val routine = proposal?.let { InstinctProposalCenter.isRoutine(it.command) } == true
    if (!inWorkflow && !routine && fromAgent && proposal != null && OutcomeSettling.timeoutMillis(command, result) > 0) {
      proposals.runningProposal = null
      return Attribution(fromAgent, routine) { observation -> InstinctProposalCenter.report(app, proposal, result, observation) }
    }
    if (!fromAgent && !routine) operationalContext.record(command, result)
    else if (!routine && proposal != null) {
      InstinctProposalCenter.report(app, proposal, result)
      if (InstinctAck.kindOf(result).final) proposals.runningProposal = null
    }
    return Attribution(fromAgent, routine, null)
  }

  fun remember(command: PhoneCommand, result: PhoneActionResult, inWorkflow: Boolean, attribution: Attribution,
    historyId: String?) {
    val userAction = !attribution.fromAgent && !attribution.agentRoutine && !inWorkflow
    if (result.confirmation == null && result.outcome != PhoneActionOutcome.NEEDS_INPUT &&
      (!userAction || !ActionRepeatPolicy.repeatable(command))) ActionRepeatMemory.markOther()
    if (command !is PhoneCommand.MusicSearch) MusicLearning.clear()
    if (userAction && result.confirmation == null && ActionCorrectionPolicy.correctable(command, result.outcome)) {
      correctable.remember(command, historyId, result.modeLease?.id, result.timerId)
    }
  }

  private companion object {
    const val ARRIVAL_THEN_DELAY_MILLIS = 1_200L
  }
}
