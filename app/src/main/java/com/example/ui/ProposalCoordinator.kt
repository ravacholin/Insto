package com.example.ui

import android.app.Application
import com.example.phone.AckEntry
import com.example.phone.AckKind
import com.example.phone.InstinctAutonomyGate
import com.example.phone.InstinctProposalCenter
import com.example.phone.InstinctProposalIntake
import com.example.phone.InstinctRoutineGrants
import com.example.phone.MailboxPollOrigin
import com.example.phone.PhoneCommand
import com.example.phone.ProposalBook
import com.example.session.SessionState

/**
 * Instinct's proposals inside the floating assistant: attach and detach, the waiting queue, the confirmation shown
 * to the person and the claim that runs one ([InstinctProposalCenter.claim]). Extracted from [MainViewModel]
 * without changing behaviour; the assistant's own state stays there and is reached through [Host].
 */
internal class ProposalCoordinator(private val app: Application, private val host: Host) {
  /** What the coordinator needs from the assistant session it lives in. */
  interface Host {
    var state: FloatingAssistantState
    var confirmation: PhoneCommand?
    /** A request, draft, choice or confirmation of the assistant itself is in progress. */
    fun assistantBusy(): Boolean
    fun beginSession(state: SessionState)
    fun transition(state: SessionState)
    fun canExecute(): Boolean
    /** A proposal is shown: what the last order would teach no longer applies. */
    fun forgetLearning()
    /** A claimed proposal runs as a new request: it is not a retry nor a routed text. */
    fun prepareProposalRun()
    fun previewWorkflow(commands: List<PhoneCommand>)
    fun runPhoneCommand(command: PhoneCommand)
    /** Prepares [commands] as a workflow and, when it still needs it, confirms and starts it. */
    fun startConfirmedWorkflow(commands: List<PhoneCommand>)
    fun retainDecisionRequest(message: String)
    /** «Mantener para confirmar» (1.49.0) is on in Ajustes. */
    fun confirmHoldEnabled(): Boolean = true
  }

  /** Instinct's proposal shown as the pending confirmation; executes only through [InstinctProposalCenter.claim]. */
  var activeProposal: ProposalBook.Proposal? = null
  /** The command of a confirmed proposal while it runs: it never feeds the operational context or learning. */
  var proposalCommand: PhoneCommand? = null
  /** The claimed proposal whose result Instinct hears about ([InstinctProposalCenter.report]). */
  var runningProposal: ProposalBook.Proposal? = null
  val waitingProposals = ArrayDeque<ProposalBook.Proposal>()
  private var proposalsAttached = false
  private val proposalListener = object : InstinctProposalCenter.Listener {
    override fun onProposal(proposal: ProposalBook.Proposal) = receiveInstinctProposal(proposal)
    override fun onNotUnderstood() {
      if (proposalBusy()) return // Discreet: a request in progress keeps its own status line.
      host.state = host.state.copy(status = InstinctProposalCenter.NOT_UNDERSTOOD + ". No se ejecutó nada.")
    }
  }

  /** The floating assistant is visible: Instinct's proposals go to this session instead of a notification. */
  fun attachInstinctProposals() {
    if (proposalsAttached) return
    proposalsAttached = true
    InstinctProposalCenter.attach(proposalListener)
    // The panel opened: a good moment to read the signed mailbox (off the main thread, at most every 20 seconds).
    runCatching { com.example.phone.InstinctMailbox.pollSoon(app, MailboxPollOrigin.PANEL) }
  }

  /** The panel is no longer visible: proposals it could not show go back to notifications while they are valid. */
  fun detachInstinctProposals() {
    if (!proposalsAttached) return
    proposalsAttached = false
    InstinctProposalCenter.detach(proposalListener)
    handBackProposals()
  }

  fun handBackProposals() {
    val shown = activeProposal?.takeIf { host.confirmation == it.command }
    if (shown != null) {
      activeProposal = null; host.confirmation = null
      host.state = host.state.copy(needsConfirmation = false, confirmHold = false, status = null)
    }
    (listOfNotNull(shown) + waitingProposals).forEach { InstinctProposalCenter.handBack(app, it) }
    waitingProposals.clear()
    host.state = host.state.copy(proposalsWaiting = 0)
  }

  /**
   * A routine Instinct may run, through the assistant's own routine flow: re-resolved now (enabled and unchanged),
   * prepared as a workflow and started at once, since the proposal was already confirmed or allowed to run alone.
   */
  private fun runInstinctRoutine(proposal: ProposalBook.Proposal) {
    val name = (proposal.command as PhoneCommand.Platform).argument.orEmpty()
    val routine = InstinctRoutineGrants(app).access().resolve(name)
    if (routine == null) {
      runningProposal = null
      InstinctProposalCenter.report(app, proposal.id, AckEntry(AckKind.ERROR,
        proposal.order, "la rutina ya no está habilitada o cambió; no se ejecutó nada."))
      host.transition(SessionState.FAILED)
      host.state = host.state.copy(mode = FloatingMode.IDLE, status = null,
        error = "${com.example.phone.AgentIdentity.current} pidió la rutina $name, pero ya no está habilitada o cambió. No se ejecutó nada.")
      return
    }
    host.startConfirmedWorkflow(routine.commands)
  }

  /** A claimed proposal that ends without running: Instinct hears it once, if it was still waiting. */
  fun endRunningProposal(reason: String) {
    val proposal = runningProposal ?: return
    runningProposal = null
    val entry = if (InstinctProposalCenter.isRoutine(proposal.command))
      AckEntry(AckKind.ERROR, proposal.order, "la rutina se detuvo antes de terminar; los pasos hechos no se repiten.")
      else AckEntry(AckKind.DISCARDED, proposal.order, reason)
    InstinctProposalCenter.report(app, proposal.id, entry)
  }

  /** A shown proposal that the user replaced with another order is discarded: it never runs later. */
  fun dropActiveProposal() {
    val proposal = activeProposal ?: return
    activeProposal = null
    InstinctProposalCenter.discard(app, proposal.id)
  }

  /**
   * Busy means a request, draft, choice or confirmation is in progress; a proposal never replaces it. Typed text that
   * was not sent is a draft too.
   */
  fun proposalBusy(): Boolean = activeProposal != null || host.assistantBusy()

  fun receiveInstinctProposal(proposal: ProposalBook.Proposal) {
    if (proposalBusy()) {
      if (waitingProposals.none { it.id == proposal.id }) waitingProposals.addLast(proposal)
      InstinctProposalCenter.report(app, proposal.id, AckEntry(AckKind.WAITING,
        proposal.order, "el asistente estaba ocupado con otro pedido; se ejecuta cuando se libere."))
      host.state = host.state.copy(proposalsWaiting = waitingProposals.size)
      return
    }
    presentProposal(proposal)
  }

  /** Shows the next waiting proposal once nothing is in progress. Expired or discarded ones are skipped. */
  fun presentWaitingProposal() {
    while (waitingProposals.isNotEmpty() && !proposalBusy()) {
      val next = waitingProposals.removeFirst()
      host.state = host.state.copy(proposalsWaiting = waitingProposals.size)
      if (InstinctProposalCenter.book.isPending(next.id)) { presentProposal(next); return }
    }
  }

  private fun presentProposal(proposal: ProposalBook.Proposal) {
    if (!InstinctProposalCenter.book.isPending(proposal.id)) return
    host.forgetLearning()
    InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.OFFERED)
    // Instinct acts on its own: with the panel free, the proposal runs now, like a local order.
    val gate = InstinctProposalCenter.gate(app, proposal.command, foreground = true, proposal.source)
    if (gate is InstinctAutonomyGate.Gate.Run) {
      host.beginSession(SessionState.IDLE)
      host.state = host.state.copy(status = "${com.example.phone.AgentIdentity.current} pidió: ${proposal.summary}.", error = null)
      executeInstinctProposal(proposal.id, auto = true)
      return
    }
    if (gate is InstinctAutonomyGate.Gate.Refuse) {
      InstinctProposalCenter.refuse(app, proposal, gate.reason)
      host.state = host.state.copy(status = null,
        error = "${com.example.phone.AgentIdentity.current} pidió: ${proposal.summary}. No se ejecutó: elegiste que ${com.example.phone.AgentIdentity.current} nunca haga esto.")
      presentWaitingProposal()
      return
    }
    val blocker = InstinctProposalCenter.sentence((gate as InstinctAutonomyGate.Gate.Wait).reason)
    host.beginSession(SessionState.AWAITING_CONFIRMATION)
    activeProposal = proposal
    host.confirmation = proposal.command
    InstinctProposalCenter.report(app, proposal.id, AckEntry(AckKind.WAITING, proposal.order, gate.reason))
    // 1.49.0: held when the proposal (a routine: any of its steps) leaves the phone or cannot be undone.
    val hold = host.confirmHoldEnabled() && com.example.phone.ConfirmHoldPolicy.requiresHold(
      runCatching { InstinctProposalCenter.steps(app, proposal.command) }.getOrNull() ?: listOf(proposal.command))
    host.state = host.state.copy(needsConfirmation = true, confirmHold = hold, queryPreview = false, error = null,
      proposalsWaiting = waitingProposals.size,
      status = "${com.example.phone.AgentIdentity.current} propone: ${proposal.summary}. $blocker Confirmá o decí dale para hacerlo; si no, cancelala.")
  }

  /** «Confirmar» in an Instinct proposal notification. Never replaces a request in progress. */
  fun reviewNotification(id: Long, token: String?, unlock: UnlockController) {
    val proposal = InstinctProposalCenter.book.pending().firstOrNull { it.id == id && it.token == token }
    if (proposal != null && app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true &&
      !com.example.phone.LockScreenPolicy.runsLocked(proposal.command)) {
      host.transition(SessionState.AWAITING_CONFIRMATION)
      unlock.holdForUnlock("Desbloqueá el teléfono para revisar la propuesta de ${com.example.phone.AgentIdentity.current}.",
        cancelled = { InstinctProposalCenter.handBack(app, proposal) }) { confirmInstinctProposalFromNotification(id, token) }
      return
    }
    confirmInstinctProposalFromNotification(id, token)
  }

  fun confirmInstinctProposalFromNotification(id: Long, token: String?) {
    if (proposalBusy()) {
      val proposal = InstinctProposalCenter.book.pending().firstOrNull { it.id == id && it.token == token }
      if (proposal == null) { host.retainDecisionRequest(unavailableProposal(InstinctProposalCenter.claim(app, id, token, fromNotification = true))); return }
      receiveInstinctProposal(proposal)
      host.state = host.state.copy(status = "Terminá o cancelá el pedido en curso: la propuesta de ${com.example.phone.AgentIdentity.current} queda en espera.")
      return
    }
    executeInstinctProposal(id, token, fromNotification = true)
  }

  fun executeInstinctProposal(id: Long, token: String? = null, fromNotification: Boolean = false, auto: Boolean = false) {
    when (val claim = InstinctProposalCenter.claim(app, id, token, fromNotification, auto)) {
      is ProposalBook.Claim.Granted -> {
        val command = claim.proposal.command
        if (!host.canExecute()) host.beginSession(SessionState.IDLE)
        proposalCommand = command
        runningProposal = claim.proposal
        host.prepareProposalRun()
        // An event keeps its current confirmation: the plan preview before writing to the calendar.
        if (command is PhoneCommand.CalendarEvent) {
          host.transition(SessionState.AWAITING_CONFIRMATION)
          host.previewWorkflow(listOf(command))
          InstinctProposalCenter.report(app, claim.proposal.id, AckEntry(
            AckKind.WAITING, claim.proposal.order, "el evento espera que la persona lo revise antes de guardarlo."))
        } else if (InstinctProposalCenter.isRoutine(command)) runInstinctRoutine(claim.proposal)
        else host.runPhoneCommand(command)
      }
      else -> {
        host.transition(SessionState.FAILED)
        host.state = host.state.copy(mode = FloatingMode.IDLE, error = unavailableProposal(claim), status = null)
      }
    }
  }

  fun unavailableProposal(claim: ProposalBook.Claim): String = when (claim) {
    ProposalBook.Claim.Expired -> "La propuesta de ${com.example.phone.AgentIdentity.current} venció. No se ejecutó nada."
    ProposalBook.Claim.Used -> "Esa propuesta ya se ejecutó o se descartó. No se repite."
    ProposalBook.Claim.Changed -> "Cambió la configuración desde que llegó la propuesta. No se ejecutó nada."
    else -> "Esa propuesta ya no está disponible. No se ejecutó nada."
  }
}
