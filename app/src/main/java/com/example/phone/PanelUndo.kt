package com.example.phone

import android.content.Context
import java.util.UUID
import org.json.JSONObject

/** What the panel's «Deshacer» puts back: a state read before the action, or a calendar event Insto created. */
internal sealed interface PanelReversal {
  data class State(val reversal: Reversal) : PanelReversal
  /** The `executionData` the calendar action left (`"undo":"create"`). */
  data class Calendar(val data: String) : PanelReversal
}

/**
 * «Deshacer» from the panel's result card. The same discipline as an order of Instinct: written in the execution
 * journal before touching the phone, read back with the same verifier as the action ([AndroidActionOutcomeVerifier]
 * or the calendar's own check) and ended in the journal with what was observed. A row left unfinished by a crash is
 * settled as «incierta» and never repeated ([InstinctExecutionRecoveryManager]). Off the main thread; the wait for
 * Android's report suspends ([OutcomeSettling.settle]), as the panel's own check does.
 */
internal object PanelUndo {
  suspend fun run(context: Context, command: PhoneCommand, reversal: PanelReversal): ActionResultCard {
    val app = context.applicationContext
    val journal = runCatching { InstinctExecutions.journal(app) }.getOrNull()
    val admitted = journal?.let { j ->
      runCatching {
        (j.admit("undo-" + UUID.randomUUID(), ExecutionTransport.UNDO, listOf(ResultCardText.journalLine(command)), claim = false)
          as? InstinctExecutionJournal.Admission.Admitted)?.records?.firstOrNull()
      }.getOrNull()
    }
    // Without a line in the journal nothing is touched: every undo leaves its trace.
    if (journal == null || admitted == null || !runCatching { journal.beginDispatch(admitted.executionId, null) }.getOrDefault(false))
      return ResultCardText.undone(OutcomeVerdict.NOT_ACHIEVED, command, "no se pudo anotar en el diario; no se deshizo nada")
    val observation = when (reversal) {
      is PanelReversal.State -> {
        val reverted = InstinctUndoActions.revert(app, reversal.reversal)
        val verifier = AndroidActionOutcomeVerifier(app)
        fun judge() = ResultUndoPolicy.judgeUndo(reversal.reversal, reverted, runCatching { verifier.read(command) }.getOrNull())
        // The torch, the ringer and Do not disturb report the undo asynchronously too: the same bounded wait.
        val wait = if (reverted) OutcomeSettling.timeoutMillis(command, PhoneActionResult("", outcome = PhoneActionOutcome.COMPLETED)) else 0
        OutcomeSettling.settle(judge(), wait, verifier.watch(command), reverify = ::judge)
      }
      is PanelReversal.Calendar -> {
        val result = runCatching { InstinctCalendarActions(app.contentResolver).undo(JSONObject(reversal.data)) }
          .getOrElse { PhoneActionResult("No pude comprobar si se deshizo. Revisá el calendario.", outcome = PhoneActionOutcome.UNCERTAIN) }
        Observation(ResultUndoPolicy.verdictOf(result), detail = result.message)
      }
    }
    val state = ResultUndoPolicy.journalState(observation.verdict)
    val ok = state == ExecutionState.VERIFIED
    runCatching {
      journal.transition(admitted.executionId, ExecutionState.VERIFYING)
      journal.transition(admitted.executionId, state, result = observation.detail.takeIf { ok }, reason = observation.detail.takeUnless { ok },
        attribution = observation.attribution)
    }
    return ResultCardText.undone(observation.verdict, command, observation.detail)
  }
}
