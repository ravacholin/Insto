package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.phone.ExecutionState
import com.example.phone.ExecutionTransport
import com.example.phone.InstinctExecutionJournal
import com.example.phone.InstinctExecutions
import com.example.phone.Observation
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
