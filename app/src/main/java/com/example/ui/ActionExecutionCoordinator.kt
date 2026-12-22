package com.example.ui

import android.app.Application
import com.example.audio.VoiceLatencyStage
import com.example.phone.ActionResources
import com.example.phone.ActionTrace
import com.example.phone.AndroidActionOutcomeVerifier
import com.example.phone.InstinctCapabilities
import com.example.phone.LocalCounters
import com.example.phone.Observation
import com.example.phone.OutcomeSettling
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.PlaybackDispatch
import com.example.phone.PlaybackMechanism
import com.example.phone.TemporaryModeEdit
import com.example.phone.TimerEdit
import com.example.phone.WorkflowRunner
import com.example.session.ActionExecutionLedger
import com.example.session.SessionState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Owns admission, dispatch and settlement. A panel can stop observing work after it has been handed off. */
internal class ActionExecutionCoordinator(
  private val app: Application,
  private val panel: CoroutineScope,
  private val worker: CoroutineScope,
  private val ledger: ActionExecutionLedger,
  private val execute: (Dispatch) -> PhoneActionResult,
  private val readBeforeDispatch: (PhoneCommand) -> Unit,
  private val clock: () -> Long,
  private val recordLatency: (VoiceLatencyStage, Long) -> Unit,
  /** What a command must read before it can run without blocking the panel's thread; null when nothing is missing. */
  private val prepare: (PhoneCommand) -> (suspend () -> Unit)? = { null },
  private val verify: suspend (PhoneCommand, PhoneActionResult) -> Observation = { command, result ->
    val verifier = AndroidActionOutcomeVerifier(app)
    verifier.settle(command, null, result, verifier.reread(command, null, result))
  },
) {
  data class Request(
    val session: Long,
    val command: PhoneCommand,
    val confirmed: Boolean,
    val workflow: WorkflowRunner?,
    val recordHistory: Boolean,
    val trace: ActionTrace.Trace?,
    val temporaryEdit: TemporaryModeEdit? = null,
    val timerEdit: TimerEdit? = null,
  )

  data class Dispatch(
    val request: Request,
    val reservation: ActionResources.Reservation,
    val canLaunch: () -> Boolean,
    val executionId: String? = null,
    val foreground: Boolean = false,
  )

  enum class WorkflowProgress { NONE, WAITING, ADVANCE, FINISHED }

  sealed interface Update {
    data class Waiting(val keepAudio: Boolean) : Update
    data class Pending(val reason: String, val refreshWorkflow: Boolean = false) : Update
    data class Completed(
      val result: PhoneActionResult,
      val workflowProgress: WorkflowProgress,
      val reservation: ActionResources.Reservation?,
      val history: PanelHistory.Ticket?,
    ) : Update {
      val inWorkflow: Boolean get() = workflowProgress != WorkflowProgress.NONE

      val sessionState: SessionState get() = when {
        inWorkflow && workflowProgress != WorkflowProgress.FINISHED -> SessionState.AWAITING_CONFIRMATION
        result.confirmation != null -> SessionState.AWAITING_CONFIRMATION
        result.outcome == PhoneActionOutcome.NEEDS_INPUT || result.needsCamera || result.needsContacts ||
          result.needsNotifications || result.appOptions.isNotEmpty() || result.contactOptions.isNotEmpty() ->
          SessionState.AWAITING_CLARIFICATION
        result.outcome == PhoneActionOutcome.REJECTED -> SessionState.FAILED
        else -> SessionState.COMPLETED
      }
    }
  }

  private data class Step(val workflow: WorkflowRunner, val snapshot: com.example.phone.WorkflowSnapshot) {
    fun isCurrent(): Boolean = workflow.snapshot?.let { now ->
      !now.finished && now.id == snapshot.id && now.cursor == snapshot.cursor &&
        now.steps[now.cursor] == snapshot.steps[snapshot.cursor]
    } == true
  }

  fun run(request: Request, onAdmitted: () -> Boolean, isCurrent: () -> Boolean,
    canLaunch: () -> Boolean, publish: (Update) -> Unit) {
    val ticket = ledger.admit(request.session, request.command) ?: return
    try {
      runAdmitted(ticket, request, onAdmitted, isCurrent, canLaunch, publish)
    } catch (error: Throwable) {
      // Whatever failed after admission (the panel's own callback, the history, a publish), the ticket is settled:
      // an open ticket would refuse every later action of this request as a duplicate. Nothing was dispatched unless
      // a path below already recorded it, and a recorded ticket is never overwritten (complete() returns false).
      ledger.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
      throw error
    }
  }

  private fun runAdmitted(ticket: ActionExecutionLedger.Ticket, request: Request, onAdmitted: () -> Boolean,
    isCurrent: () -> Boolean, canLaunch: () -> Boolean, publish: (Update) -> Unit) {
    if (!onAdmitted()) {
      ledger.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
      return
    }
    val command = request.command
    val workflow = request.workflow
    try {
      workflow?.beginReplacement(command)
    } catch (_: Exception) {
      ledger.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
      publish(Update.Pending("No se pudo guardar el paso. No se ejecutó la acción.", refreshWorkflow = true))
      return
    }
    val step = workflow?.snapshot?.takeUnless { it.finished }?.let { Step(workflow, it) }

    fun complete(result: PhoneActionResult?, reservation: ActionResources.Reservation? = null,
      history: PanelHistory.Ticket? = null) {
      val recorded = if (result == null) ledger.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
        else ledger.complete(ticket, result)
      if (!recorded || !panel.isActive || !isCurrent() || step?.isCurrent() == false) {
        reservation?.close()
        return
      }
      if (result == null) {
        val reason = "La acción quedó pendiente. Podés reintentar."
        if (step == null) publish(Update.Pending(reason))
        else publishResult(PhoneActionResult(reason, outcome = PhoneActionOutcome.NEEDS_INPUT), step,
          reservation, history, publish)
        return
      }
      publishResult(result, step, reservation, history, publish)
    }

    val writeAhead = request.recordHistory && PanelHistory.needsWriteAhead(command)
    val omniremote = InstinctCapabilities.isOmniremote(command)
    if (writeAhead || omniremote || command is PhoneCommand.Platform && command.action == PlatformAction.EXECUTE_APP_SHORTCUT) {
      publish(Update.Waiting(keepAudio = true))
      val history = if (request.recordHistory) PanelHistory.ticket(command, trace = request.trace) else null
      observe(dispatchBackgroundAction(request, writeAhead, omniremote, history, canLaunch)) { result ->
        complete(result, history = history)
      }
      return
    }

    fun dispatchNow() {
      val reservation = ActionResources.acquire(command)
      if (reservation == null) {
        complete(ActionResources.busy())
        return
      }
      val result = try {
        readBeforeDispatch(command)
        dispatch(Dispatch(request, reservation, canLaunch))
      } catch (error: Throwable) {
        reservation.close()
        ledger.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
        throw error
      }
      if (step != null && OutcomeSettling.timeoutMillis(command, result) > 0) {
        publish(Update.Waiting(keepAudio = false))
        observe(settleWorkflowStep(command, result, reservation)) { complete(it) }
      } else complete(result, reservation)
    }

    val preparation = prepare(command)
    if (preparation == null) {
      dispatchNow()
      return
    }
    publish(Update.Waiting(keepAudio = true))
    // As [observe]: with the panel gone the ticket is still settled, and nothing is dispatched.
    worker.launch(panel.coroutineContext.minusKey(Job)) {
      try {
        preparation()
      } catch (cancelled: CancellationException) {
        ledger.complete(ticket, PhoneActionOutcome.NEEDS_INPUT)
        throw cancelled
      } catch (_: Exception) {
        // The command reads for itself and says what it could not do.
      }
      if (!panel.isActive || !isCurrent() || !canLaunch()) complete(null) else dispatchNow()
    }
  }

  /** Even if the panel scope is cancelled, the process settles the ticket on the same dispatcher as admission. */
  private fun observe(running: Deferred<PhoneActionResult?>, onResult: (PhoneActionResult?) -> Unit) {
    worker.launch(panel.coroutineContext.minusKey(Job)) {
      val result = try {
        running.await()
      } catch (cancelled: CancellationException) {
        if (!isActive) throw cancelled
        uncertainResult()
      } catch (_: Exception) {
        uncertainResult()
      }
      onResult(result)
    }
  }

  private fun dispatchBackgroundAction(request: Request, writeAhead: Boolean, omniremote: Boolean,
    history: PanelHistory.Ticket?, canLaunch: () -> Boolean): Deferred<PhoneActionResult?> = worker.async {
    if (!panel.isActive || !canLaunch()) return@async null
    val reserved = ActionResources.acquire(request.command) ?: return@async ActionResources.busy()
    reserved.use {
      if (writeAhead && (history == null || !PanelHistory.begin(app, history))) {
        return@async PhoneActionResult("No se pudo guardar la ejecución. La acción sigue pendiente.",
          outcome = PhoneActionOutcome.REJECTED)
      }
      if (!panel.isActive || !canLaunch()) {
        if (writeAhead && history != null) PanelHistory.finishDispatch(app, history, null)
        return@async null
      }
      val id = history?.id ?: if (omniremote) UUID.randomUUID().toString() else null
      val result = dispatch(Dispatch(request, reserved, { panel.isActive && canLaunch() }, id, foreground = omniremote))
      if (history != null) {
        if (writeAhead) PanelHistory.finishDispatch(app, history, result)
        else if (result.outcome != PhoneActionOutcome.NEEDS_INPUT)
          PanelHistory.record(app, history, com.example.phone.ActionOutcomeRules.judge(request.command, null, null, result))
      }
      result
    }
  }

  private fun dispatch(call: Dispatch): PhoneActionResult {
    val started = clock()
    val result = try {
      execute(call)
    } catch (_: Exception) {
      uncertainResult()
    }
    runCatching { recordLatency(VoiceLatencyStage.DISPATCH, clock() - started) }
    return result
  }

  private fun uncertainResult() = PhoneActionResult(
    "No se pudo confirmar el resultado. Revisá si la acción se aplicó antes de repetirla.", outcome = PhoneActionOutcome.UNCERTAIN,
  )

  private fun settleWorkflowStep(command: PhoneCommand, result: PhoneActionResult,
    reservation: ActionResources.Reservation): Deferred<PhoneActionResult> = worker.async {
    reservation.use {
      val started = clock()
      val observation = try {
        verify(command, result)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        Observation(OutcomeVerdict.INDETERMINATE, detail = "No se pudo comprobar este paso. Revisá si se aplicó antes de seguir.")
      }
      runCatching { recordLatency(VoiceLatencyStage.VERIFY, clock() - started) }
      val spotify = PlaybackDispatch.of(result.executionData)?.mechanism == PlaybackMechanism.SPOTIFY_API
      when (observation.verdict) {
        OutcomeVerdict.VERIFIED -> result.copy(message = if (spotify) observation.detail else result.message,
          outcome = PhoneActionOutcome.COMPLETED, verifiedLocally = true)
        OutcomeVerdict.NOT_ACHIEVED -> result.copy(message = observation.detail, outcome = PhoneActionOutcome.REJECTED)
        OutcomeVerdict.INDETERMINATE -> result.copy(message = observation.detail, outcome = PhoneActionOutcome.UNCERTAIN)
        OutcomeVerdict.NOT_OBSERVABLE -> if (spotify) result.copy(message = observation.detail,
          outcome = PhoneActionOutcome.UNCERTAIN) else result
      }
    }
  }.also { running -> running.invokeOnCompletion { reservation.close() } }

  private fun publishResult(result: PhoneActionResult, step: Step?, reservation: ActionResources.Reservation?,
    history: PanelHistory.Ticket?, publish: (Update) -> Unit) {
    try {
      val progress = if (step == null) WorkflowProgress.NONE else {
        reservation?.close()
        try {
          step.workflow.accept(result)
        } catch (_: Exception) {
          LocalCounters.add(LocalCounters.Key.ASSURANCE_PERSISTENCE_FAILED)
          step.workflow.markUncertainInMemory()
          publish(Update.Pending("No se pudo guardar el resultado. Revisá la app antes de continuar; no se repetirá el paso.",
            refreshWorkflow = true))
          return
        }
        when {
          step.workflow.snapshot?.finished == true -> WorkflowProgress.FINISHED
          result.outcome == PhoneActionOutcome.COMPLETED -> WorkflowProgress.ADVANCE
          else -> WorkflowProgress.WAITING
        }
      }
      publish(Update.Completed(result, progress, reservation.takeIf { step == null }, history))
    } catch (error: Throwable) {
      reservation?.close()
      throw error
    }
  }
}
