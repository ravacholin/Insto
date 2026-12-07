package com.example.phone

import android.content.Context
import java.util.UUID
import org.json.JSONObject

/** What the panel's «Deshacer» puts back: a state read before the action, or a calendar event Insto created. */
internal sealed interface PanelReversal {
  data class State(val reversal: Reversal) : PanelReversal
  /** The `executionData` the calendar action left (`"undo":"create"`). */
  data class Calendar(val data: String) : PanelReversal
  /**
   * A voice correction of a level Android does not report back (brightness, 1.38.0): the value before the correction
   * is set again with the same command, inside the same reservation.
   */
  data class Reapply(val command: PhoneCommand.Platform) : PanelReversal
  /**
   * 1.45.0: the opposite order, whose own result is its check: play after a pause (and the other way round), or the end
   * of a scene, which puts back its photo.
   */
  data class Run(val command: PhoneCommand) : PanelReversal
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
    val reservation = ActionResources.acquire(command)
      ?: return ResultCardText.undone(OutcomeVerdict.NOT_ACHIEVED, command, ActionResources.busy().message)
    return reservation.use { runAdmitted(context.applicationContext, command, reversal) }
  }

  private suspend fun runAdmitted(app: Context, command: PhoneCommand, reversal: PanelReversal): ActionResultCard {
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
        val dispatched = InstinctUndoActions.dispatch(app, reversal.reversal)
        val verifier = AndroidActionOutcomeVerifier(app)
        fun judge() = InstinctUndoActions.observe(verifier, reversal.reversal, dispatched)
        val wait = OutcomeSettling.undoTimeoutMillis(reversal.reversal, dispatched)
        OutcomeSettling.settle(judge(), wait, verifier.watch(command), reverify = ::judge)
      }
      is PanelReversal.Calendar -> {
        val result = runCatching { InstinctCalendarActions(app.contentResolver).undo(JSONObject(reversal.data)) }
          .getOrElse { PhoneActionResult("No pude comprobar si se deshizo. Revisá el calendario.", outcome = PhoneActionOutcome.UNCERTAIN) }
        Observation(ResultUndoPolicy.verdictOf(result), detail = result.message)
      }
      is PanelReversal.Reapply -> {
        val result = runCatching { PlatformActionExecutor(app).execute(reversal.command, confirmed = true) }
          .getOrElse { PhoneActionResult("No pude volver al valor anterior.", outcome = PhoneActionOutcome.REJECTED) }
        // The setting's write is its own check: Android accepted the value or refused it.
        if (result.outcome == PhoneActionOutcome.COMPLETED) Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.CAUSED, "volvió al valor anterior")
        else Observation(ResultUndoPolicy.verdictOf(result), detail = result.message)
      }
      is PanelReversal.Run -> {
        val result = runCatching {
          when (val run = reversal.command) {
            is PhoneCommand.Media -> MediaControllerAdapter(app).execute(run)
            is PhoneCommand.Scene -> SceneRunner(app).end(run.name)
            else -> PhoneActionResult("No se puede deshacer.", outcome = PhoneActionOutcome.REJECTED)
          }
        }.getOrElse { PhoneActionResult("No pude deshacerlo.", outcome = PhoneActionOutcome.REJECTED) }
        if (result.outcome == PhoneActionOutcome.COMPLETED) Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.CAUSED, "volvió a como estaba")
        else Observation(ResultUndoPolicy.verdictOf(result), detail = result.message)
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
