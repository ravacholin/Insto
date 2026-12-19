package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.phone.ActionResultCard
import com.example.phone.ActionResources
import com.example.phone.InstinctExecutionRecoveryManager
import com.example.phone.ExecutionState
import com.example.phone.ExecutionTransport
import com.example.phone.InstinctExecutionJournal
import com.example.phone.InstinctExecutions
import com.example.phone.Observation
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.ui.PanelActionResults
import com.example.ui.ActionExecutionCoordinator
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.StepStatus
import com.example.phone.WorkflowRunner
import com.example.session.ActionExecutionLedger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The panel's history in the execution journal and its quick actions in the configured routines: the structured
 * command comes back as it was stored, Instinct's own listing never shows it, and both can be removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PanelHistoryFlowTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()

  @Before @After fun clean() {
    InstinctExecutionJournal.resetAll()
    InstinctExecutions.reset()
    PanelHistory.routines(app).save(emptyList())
    PanelHistory.clear(app)
  }

  @Test fun theStructuredCommandIsKeptAndRemovable() {
    val timer = PhoneCommand.Timer(720)
    assertTrue(PanelHistory.record(app, timer, Observation(OutcomeVerdict.NOT_OBSERVABLE)))
    assertFalse("a message is never kept",
      PanelHistory.record(app, PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola"), Observation(OutcomeVerdict.VERIFIED)))
    val entries = PanelHistory.recent(app)
    assertEquals(listOf(timer), entries.map { it.command })
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, entries.single().verdict)
    assertEquals(timer, PanelHistory.entry(app, entries.single().id)?.command)
    val journal = InstinctExecutions.journal(app)
    assertTrue("Instinct's «ver ejecuciones» does not list the panel's history",
      journal.recent().none { it.transport == ExecutionTransport.PANEL })
    assertTrue("terminal from the start: nothing for the recovery", journal.unfinished().isEmpty())
    assertTrue(PanelHistory.clear(app))
    assertTrue(PanelHistory.recent(app).isEmpty())
  }

  @Test fun aPersistentHandoffIsAdmittedOnceWithItsCommandBeforeTheResult() {
    val command = PhoneCommand.Alarm(7, 30)
    val ticket = checkNotNull(PanelHistory.ticket(command))
    assertTrue(PanelHistory.begin(app, ticket))
    assertFalse(PanelHistory.begin(app, ticket))
    val journal = InstinctExecutions.journal(app)
    assertEquals(ExecutionState.DISPATCHING, journal.get(ticket.id)?.state)
    assertEquals(command, PanelHistory.entry(app, ticket.id)?.command)
    PanelHistory.finishDispatch(app, ticket, PhoneActionResult("Entregada", outcome = PhoneActionOutcome.HANDOFF))
    assertEquals(ExecutionState.HANDED_OFF, journal.get(ticket.id)?.state)
  }

  @Test fun aProcessInterruptionLeavesTheHandoffUncertainAndNeverDispatchesItAgain() {
    val ticket = checkNotNull(PanelHistory.ticket(PhoneCommand.CalendarEvent("Turno", 1_900_000_000_000, 1_900_000_060_000)))
    val originalOwner = InstinctExecutionJournal.owner
    try {
      assertTrue(PanelHistory.begin(app, ticket))
      InstinctExecutionJournal.owner = "test-next-process"
      InstinctExecutionRecoveryManager.recover(app, localOnly = true)
      val journal = InstinctExecutions.journal(app)
      assertEquals(ExecutionState.UNCERTAIN, journal.get(ticket.id)?.state)
      assertEquals(1, journal.get(ticket.id)?.attempts)
      assertEquals(0, InstinctExecutionRecoveryManager.recover(app, localOnly = true))
      assertEquals(null, org.robolectric.Shadows.shadowOf(app).nextStartedActivity)
    } finally {
      InstinctExecutionJournal.owner = originalOwner
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun aDelayedObservationSettlesTheRowAfterThePanelIsClosed() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val process = CoroutineScope(SupervisorJob() + dispatcher)
    val signal = CompletableDeferred<Observation>()
    var card: ActionResultCard? = null
    val results = PanelActionResults(app, this, generation = { 1L }, card = { card }, show = { card = it },
      io = dispatcher, history = process, awaitVerification = { _, _, _, _ -> signal.await() })
    val command = PhoneCommand.Torch(true)
    try {
      card = results.present(command, PhoneActionResult("Linterna encendida.")).card
      assertTrue(card!!.verifying)
      runCurrent()
      val row = PanelHistory.recent(app).single()
      assertEquals(OutcomeVerdict.INDETERMINATE, row.verdict)
      // While the card says «Comprobando», the activity says «en curso», not «sin verificar».
      assertTrue(row.running)
      assertEquals(ExecutionState.VERIFYING, InstinctExecutions.journal(app).get(row.id)?.state)
      results.forget()
      card = null
      signal.complete(Observation(OutcomeVerdict.VERIFIED))
      runCurrent()
      assertEquals(OutcomeVerdict.VERIFIED, PanelHistory.entry(app, row.id)?.verdict)
      assertFalse(PanelHistory.entry(app, row.id)!!.running)
      assertEquals(null, card)
    } finally {
      process.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
  }

  @Test fun aCheckInterruptedByAProcessDeathEndsUncertainNotRunning() {
    val ticket = checkNotNull(PanelHistory.ticket(PhoneCommand.Torch(true)))
    val originalOwner = InstinctExecutionJournal.owner
    try {
      assertTrue(PanelHistory.recordVerifying(app, ticket))
      assertTrue(PanelHistory.recent(app).single().running)
      InstinctExecutionJournal.owner = "test-next-process"
      // Before the recovery runs, another process's unfinished row is already not «en curso».
      assertFalse(PanelHistory.recent(app).single().running)
      InstinctExecutionRecoveryManager.recover(app, localOnly = true)
      assertEquals(ExecutionState.UNCERTAIN, InstinctExecutions.journal(app).get(ticket.id)?.state)
      // A late settle of the dead process's check still lands on its own row.
      assertTrue(PanelHistory.settle(app, ticket, Observation(OutcomeVerdict.VERIFIED)))
    } finally {
      InstinctExecutionJournal.owner = originalOwner
    }
  }

  @Test fun aQuickActionIsAOneStepRoutineThatCanBeRemoved() {
    val torch = PhoneCommand.Torch(true)
    val pinned = PanelHistory.pin(app, torch) as PanelHistory.Pin.Pinned
    assertEquals("Encender linterna", pinned.name)
    assertTrue("pinned once", PanelHistory.pin(app, torch) is PanelHistory.Pin.Refused)
    assertTrue(PanelHistory.pin(app, PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)) is PanelHistory.Pin.Refused)
    assertEquals(listOf(listOf(torch)), PanelHistory.quickActions(app).map { it.commands })
    assertTrue(PanelHistory.unpin(app, PanelHistory.quickActions(app).single().id))
    assertTrue(PanelHistory.quickActions(app).isEmpty())
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun aDispatchThatLosesItsScreenSettlesItsOwnRowAndDoesNotLaunchTwice() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val panel = CoroutineScope(SupervisorJob() + dispatcher)
    val ledger = ActionExecutionLedger()
    val command = PhoneCommand.Timer(60)
    var dispatches = 0
    val updates = mutableListOf<ActionExecutionCoordinator.Update>()
    val coordinator = ActionExecutionCoordinator(app, panel, backgroundScope, ledger, execute = { dispatch ->
      dispatches++
      val row = InstinctExecutions.journal(app).get(checkNotNull(dispatch.executionId))
      assertEquals(ExecutionState.DISPATCHING, row?.state)
      panel.cancel()
      throw IllegalStateException("Lost the executor callback after dispatch")
    }, readBeforeDispatch = {}, clock = { testScheduler.currentTime }, recordLatency = { _, _ -> })
    val request = ActionExecutionCoordinator.Request(1, command, true, null, true, null)
    try {
      repeat(2) { coordinator.run(request, { true }, { true }, { true }, updates::add) }
      runCurrent()
      assertEquals(1, dispatches)
      assertEquals(listOf(ActionExecutionCoordinator.Update.Waiting(true)), updates)
      assertTrue(ledger.needsReconfirmation(command))
      assertEquals(OutcomeVerdict.INDETERMINATE, PanelHistory.recent(app).single().verdict)
      assertFalse("the dispatch gave up: unconfirmed, not running", PanelHistory.recent(app).single().running)
      checkNotNull(ActionResources.acquire(command)).close()
    } finally { panel.cancel() }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun aFailedReadbackLeavesTheWorkflowUncertainAndReleasesTheReservation() = runTest {
    val command = PhoneCommand.Torch(true)
    val workflow = WorkflowRunner().apply {
      prepare(listOf(command, PhoneCommand.Timer(60)))
      confirm()
      next()
    }
    val ledger = ActionExecutionLedger()
    val updates = mutableListOf<ActionExecutionCoordinator.Update>()
    val coordinator = ActionExecutionCoordinator(app, this, backgroundScope, ledger,
      execute = { PhoneActionResult("Se pidió encender la linterna") }, readBeforeDispatch = {},
      clock = { testScheduler.currentTime }, recordLatency = { _, _ -> },
      verify = { _, _ -> throw IllegalStateException("Readback is unavailable") })
    coordinator.run(ActionExecutionCoordinator.Request(1, command, true, workflow, false, null),
      { true }, { true }, { true }, updates::add)
    runCurrent()
    val completed = updates.last() as ActionExecutionCoordinator.Update.Completed
    assertEquals(PhoneActionOutcome.UNCERTAIN, completed.result.outcome)
    assertEquals(listOf(StepStatus.UNCERTAIN, StepStatus.PENDING), workflow.snapshot?.steps?.map { it.status })
    assertFalse(workflow.retry())
    assertTrue(ledger.needsReconfirmation(command))
    val released = ActionResources.acquire(command)
    try { assertNotNull(released) } finally { released?.close() }
  }

  /**
   * The panel's own callback failed right after admission: the ticket is settled, so the next action of the same
   * request is admitted instead of being refused forever as a duplicate, and nothing was dispatched.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun aFailureAfterAdmissionNeverLeavesTheTicketOpen() = runTest {
    val ledger = ActionExecutionLedger()
    val command = PhoneCommand.Torch(true)
    var dispatches = 0
    val coordinator = ActionExecutionCoordinator(app, this, backgroundScope, ledger,
      execute = { dispatches++; PhoneActionResult("Se pidió encender la linterna") }, readBeforeDispatch = {},
      clock = { testScheduler.currentTime }, recordLatency = { _, _ -> })
    val request = ActionExecutionCoordinator.Request(1, command, true, null, false, null)
    val failed = runCatching {
      coordinator.run(request, { throw IllegalStateException("panel callback") }, { true }, { true }, {})
    }.exceptionOrNull()
    assertTrue(failed is IllegalStateException)
    assertEquals(0, dispatches)
    assertEquals(com.example.session.DispatchState.NOT_DISPATCHED, ledger.lastState(command))
    val updates = mutableListOf<ActionExecutionCoordinator.Update>()
    coordinator.run(request, { true }, { true }, { true }, updates::add)
    runCurrent()
    assertEquals(1, dispatches)
    (updates.last() as ActionExecutionCoordinator.Update.Completed).reservation?.close()
  }
}
