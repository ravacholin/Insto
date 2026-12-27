package com.example.ui

import android.app.Application
import android.os.SystemClock
import com.example.phone.ActionAssurance
import com.example.phone.ActionResources
import com.example.phone.ActionResultCard
import com.example.phone.AndroidActionOutcomeVerifier
import com.example.phone.CompoundChainPolicy
import com.example.phone.InstinctUndoActions
import com.example.phone.Observation
import com.example.phone.OutcomeSettling
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PanelReversal
import com.example.phone.PanelUndo
import com.example.phone.PhoneActionExecutor
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.ResultCardText
import com.example.phone.ResultUndoPolicy
import com.example.phone.UndoKind
import com.example.phone.WorkflowRunner
import com.example.phone.namesAnApp
import com.example.runCatchingCancellable
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs a chained request (1.39.0, [com.example.phone.CompoundRequestParser]) step by step, in the order said, with a
 * [WorkflowRunner] of its own. Every step has the discipline of a panel action: a reservation, the state read before,
 * the write-ahead of alarms, timers and events, the verifier and a history row; each row after the first is linked to
 * the first one (journal column `parent`). A step that fails stops the chain: the next ones never run.
 *
 * One card for the whole chain («Alarma 7:00 ✓ · No molestar 1 h ✓»). «Deshacer» reverts, in reverse order, the steps
 * that can be undone (the same [PanelUndo] as a single action) and says which could not. The run and the undo live in
 * [history], which no screen owns: closing the panel never leaves a step half written. The card is shown only for the
 * same request ([generation]).
 */
internal class ChainExecution(
  private val app: Application,
  private val scope: CoroutineScope,
  private val executor: PhoneActionExecutor,
  private val generation: () -> Long,
  private val card: () -> ActionResultCard?,
  private val show: (ActionResultCard?) -> Unit,
  private val history: CoroutineScope = com.example.BackgroundScope.scope,
  private val verifier: AndroidActionOutcomeVerifier = AndroidActionOutcomeVerifier(app),
  /** 1.71.0: the trace of the current session's request: every step of the chain carries it. */
  private val trace: () -> com.example.phone.ActionTrace.Trace? = { null },
) {
  /** How one step ended. */
  data class Step(val command: PhoneCommand, val mark: CompoundChainPolicy.Mark, val message: String, val historyId: String?)

  /** The whole chain, for the panel (status, speech, counters). */
  data class Outcome(val steps: List<Step>, val card: ActionResultCard) {
    val failed: Step? get() = steps.firstOrNull { it.mark == CompoundChainPolicy.Mark.FAILED }
  }

  private class Undo(val cardId: Long, val reversals: List<Pair<PhoneCommand, PanelReversal>>, val irreversible: List<PhoneCommand>)

  private var pending: Undo? = null
  private var nextId = CHAIN_CARD_BASE

  /** Whether the card on screen is a chain's (its «Deshacer» is handled here). */
  fun owns(shown: ActionResultCard?): Boolean = shown != null && shown.id >= CHAIN_CARD_BASE

  /**
   * Runs [commands]. [confirmed]: the person confirmed the whole chain (one confirmation for all of it). [repeatOf]:
   * «otra vez», the first row of the chain it repeats. [done] gets the outcome on the main thread, only while the
   * request is still the same.
   */
  fun run(commands: List<PhoneCommand>, confirmed: Boolean, session: Long, repeatOf: String? = null, done: (Outcome) -> Unit) {
    forget()
    val chain = UUID.randomUUID().toString().replace("-", "").take(16)
    val request = generation()
    val running = history.async(Dispatchers.Main.immediate) { execute(commands, confirmed, session, chain, repeatOf) }
    scope.launch {
      val (outcome, undo) = running.await()
      if (generation() != request) return@launch
      pending = undo
      show(outcome.card)
      done(outcome)
    }
  }

  private suspend fun execute(commands: List<PhoneCommand>, confirmed: Boolean, session: Long, chain: String,
    repeatOf: String?): Pair<Outcome, Undo?> {
    val runner = WorkflowRunner()
    runner.prepare(commands)
    runner.confirm()
    val steps = ArrayList<Step>()
    val reversals = ArrayList<Pair<PhoneCommand, PanelReversal>>()
    var first: String? = null
    var stopped = false
    val request = trace()
    while (!stopped) {
      val command = runner.next() ?: break
      val index = steps.size
      val ticket = PanelHistory.chainTicket(command, chain, index, commands.size, parent = if (index == 0) repeatOf else first,
        trace = request)
      if (index == 0) first = ticket?.id
      val (result, observation, reversal) = step(command, confirmed, session, ticket)
      runner.accept(result)
      // 1.59.0: the same criterion as the workflow and Instinct ([ActionAssurance]): a possibly applied effect is «?».
      val mark = ActionAssurance.chainMark(result, observation)
      steps += Step(command, mark, observation.detail.ifBlank { result.message }, ticket?.id)
      reversal?.let { reversals += command to it }
      when (mark) {
        CompoundChainPolicy.Mark.FAILED -> stopped = true
        CompoundChainPolicy.Mark.HANDED -> runner.resumeHandoff()
        // «No pude confirmarlo» is not a failure: the next step still runs, and the card says «?».
        CompoundChainPolicy.Mark.UNCERTAIN -> runner.acknowledgeUncertain()
        else -> Unit
      }
    }
    // The steps a failure left undone: on the card, never run.
    commands.drop(steps.size).forEach { steps += Step(it, CompoundChainPolicy.Mark.SKIPPED, "", null) }
    val id = ++nextId
    val until = if (reversals.isNotEmpty() && steps.none { it.mark == CompoundChainPolicy.Mark.FAILED })
      SystemClock.elapsedRealtime() + ResultUndoPolicy.WINDOW_MILLIS else null
    val card = ChainCardText.of(steps, until).copy(id = id)
    val irreversible = steps.filter { step ->
      (step.mark == CompoundChainPolicy.Mark.DONE || step.mark == CompoundChainPolicy.Mark.HANDED) && reversals.none { it.first == step.command }
    }.map { it.command }
    return Outcome(steps, card) to until?.let { Undo(id, reversals.reversed(), irreversible) }
  }

  /** One step, as a panel action: reservation, reading before, write-ahead, dispatch, check and its history row. */
  private suspend fun step(command: PhoneCommand, confirmed: Boolean, session: Long,
    ticket: PanelHistory.Ticket?): Triple<PhoneActionResult, Observation, PanelReversal?> {
    val reservation = ActionResources.acquire(command)
      ?: return ActionResources.busy().let { Triple(it, Observation(OutcomeVerdict.NOT_ACHIEVED, detail = it.message), null) }
    return reservation.use {
      val before = runCatching { verifier.read(command) }.getOrNull()
      val capture = if (ResultUndoPolicy.kind(command) != null)
        InstinctUndoActions.captureFrom(command, before) ?: InstinctUndoActions.capture(app, command) else null
      val writeAhead = ticket != null && PanelHistory.needsWriteAhead(command)
      if (writeAhead && !withContext(Dispatchers.IO) { PanelHistory.begin(app, ticket!!) }) {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ASSURANCE_PERSISTENCE_FAILED)
        val refused = PhoneActionResult("No se pudo guardar la ejecución. No la hice.", outcome = PhoneActionOutcome.REJECTED)
        return@use Triple(refused, Observation(OutcomeVerdict.NOT_ACHIEVED, detail = refused.message), null)
      }
      if (command.namesAnApp()) runCatchingCancellable { com.example.phone.AppCatalog.of(app).await() }
      val raw = executor.execute(command, confirmed, executionId = ticket?.id, healthSession = session, reservation = reservation)
      // A step that asks for something (a confirmation, a choice, a permission) cannot be answered inside a chain.
      val result = if (raw.outcome == PhoneActionOutcome.NEEDS_INPUT || raw.confirmation != null || raw.needsCamera ||
        raw.needsContacts || raw.needsNotifications || raw.appOptions.isNotEmpty() || raw.contactOptions.isNotEmpty())
        PhoneActionResult(NEEDS_MORE.format(CompoundChainPolicy.label(command)), outcome = PhoneActionOutcome.REJECTED)
        else raw
      val first = runCatching { verifier.reread(command, before, result) }.getOrElse { Observation(OutcomeVerdict.INDETERMINATE) }
      val observation = if (OutcomeSettling.conclusive(first) || OutcomeSettling.timeoutMillis(command, result) <= 0 ||
        result.outcome == PhoneActionOutcome.REJECTED) first
        else withContext(Dispatchers.IO) { runCatchingCancellable { verifier.settle(command, before, result, first) }.getOrDefault(first) }
      val judged = if (result.outcome == PhoneActionOutcome.REJECTED)
        Observation(ActionAssurance.verdict(result, observation), detail = result.message) else observation
      if (ticket != null) withContext(Dispatchers.IO) {
        // Asked for something (never answered inside a chain): no row, as a single action that waits leaves none.
        if (raw.outcome == PhoneActionOutcome.NEEDS_INPUT) { if (writeAhead) PanelHistory.delete(app, listOf(ticket.id)) }
        else if (writeAhead) PanelHistory.settle(app, ticket, judged)
        else PanelHistory.record(app, ticket, judged)
      }
      ActionAssurance.count(judged.verdict)
      com.example.phone.CapabilityHealthRuntime.current()?.verdict(command, result, judged.verdict, session)
      val kind = ResultUndoPolicy.kind(command, result.executionData)
      val reversal: PanelReversal? = when {
        !ResultUndoPolicy.offered(kind, judged.verdict) -> null
        kind == UndoKind.CALENDAR_EVENT -> result.executionData?.let { PanelReversal.Calendar(it) }
        else -> capture?.let { InstinctUndoActions.complete(it, result, judged) }?.let { PanelReversal.State(it) }
      }
      Triple(result, judged, reversal)
    }
  }

  /** A new request: the chain's «Deshacer» goes. */
  fun forget() { pending = null }

  /**
   * «Deshacer» on a chain's card: once, within its window. The steps that can be undone are reverted in reverse order;
   * the card then says which were reverted and which could not be. False when the card on screen is not a chain's.
   */
  fun undo(): Boolean {
    val shown = card()
    if (!owns(shown)) return false
    val undo = pending?.takeIf { it.cardId == shown!!.id } ?: return true
    pending = null
    show(shown!!.copy(undoUntil = null, actions = emptyList()))
    if (!ResultUndoPolicy.open(shown, SystemClock.elapsedRealtime())) return true
    val request = generation()
    val running = history.async {
      undo.reversals.map { (command, reversal) -> command to PanelUndo.run(app, command, reversal).verdict }
    }
    scope.launch {
      val results = running.await()
      val done = ChainCardText.undone(results, undo.irreversible).copy(id = shown.id)
      if (PanelResultGuard.applies(request, generation(), shown.id, card())) show(done)
    }
    return true
  }

  companion object {
    /** Chain cards have ids of their own, far from the single actions' ([PanelActionResults]). */
    const val CHAIN_CARD_BASE = 1L shl 40
    const val NEEDS_MORE = "«%s» necesita una respuesta tuya: pedilo solo."
  }
}

/** The chain's card, worded from each step's mark (pure). */
internal object ChainCardText {
  fun of(steps: List<ChainExecution.Step>, undoUntil: Long?): ActionResultCard {
    val marks = steps.map { it.command to it.mark }
    val failed = steps.firstOrNull { it.mark == CompoundChainPolicy.Mark.FAILED }
    val verdict = when {
      failed != null -> OutcomeVerdict.NOT_ACHIEVED
      steps.any { it.mark == CompoundChainPolicy.Mark.UNCERTAIN } -> OutcomeVerdict.INDETERMINATE
      steps.all { it.mark == CompoundChainPolicy.Mark.DONE } -> OutcomeVerdict.VERIFIED
      else -> OutcomeVerdict.NOT_OBSERVABLE
    }
    val reason = failed?.let {
      val skipped = steps.count { s -> s.mark == CompoundChainPolicy.Mark.SKIPPED }
      "${CompoundChainPolicy.label(it.command)}: ${it.message.trim().trimEnd('.').ifBlank { "sin motivo conocido" }}." +
        if (skipped > 0) " No hice ${if (skipped == 1) "el paso siguiente" else "los $skipped pasos siguientes"}." else ""
    }
    return ActionResultCard(verdict, ResultCardText.title(verdict), CompoundChainPolicy.line(marks), reason = reason, undoUntil = undoUntil)
  }

  /** After «Deshacer»: what was put back, in the order it was undone, and what could not be. */
  fun undone(results: List<Pair<PhoneCommand, OutcomeVerdict>>, irreversible: List<PhoneCommand>): ActionResultCard {
    val reverted = results.filter { it.second == OutcomeVerdict.VERIFIED }.map { it.first }
    val notReverted = results.filter { it.second != OutcomeVerdict.VERIFIED }.map { it.first } + irreversible
    val verdict = when {
      reverted.isEmpty() -> OutcomeVerdict.NOT_ACHIEVED
      notReverted.isEmpty() -> OutcomeVerdict.VERIFIED
      else -> OutcomeVerdict.INDETERMINATE
    }
    val line = "Deshacer: " + results.joinToString(" · ") { (command, verdict) ->
      "${CompoundChainPolicy.label(command)} ${if (verdict == OutcomeVerdict.VERIFIED) "✓" else "✗"}"
    }
    val note = notReverted.takeIf { it.isNotEmpty() }?.let { list ->
      "No se pudo revertir: ${list.joinToString(", ") { CompoundChainPolicy.label(it) }}."
    }
    return ActionResultCard(verdict, if (verdict == OutcomeVerdict.VERIFIED) "Deshecho" else ResultCardText.title(verdict), line,
      reason = note.takeIf { verdict == OutcomeVerdict.NOT_ACHIEVED }, isUndo = true,
      note = note.takeIf { verdict != OutcomeVerdict.NOT_ACHIEVED })
  }
}
