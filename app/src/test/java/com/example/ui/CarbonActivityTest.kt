package com.example.ui

import com.example.phone.OutcomeVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Carbon Alive (1.78.0): what Insto shows it is doing, read only from the states that already exist. */
class CarbonActivityTest {
  private fun of(phase: AssistPhase?, agent: Boolean = false, verdict: OutcomeVerdict? = null, verifying: Boolean = false) =
    CarbonActivity.of(phase, agent, verdict, verifying)

  @Test fun `each phase in flight has its own activity`() {
    assertEquals(CarbonActivity.AVAILABLE, of(null))
    assertEquals(CarbonActivity.LISTENING, of(AssistPhase.LISTENING))
    assertEquals(CarbonActivity.LISTENING, of(AssistPhase.RECORDING))
    assertEquals(CarbonActivity.TRANSCRIBING, of(AssistPhase.TRANSCRIBING))
    assertEquals(CarbonActivity.INTERPRETING, of(AssistPhase.THINKING))
    assertEquals(CarbonActivity.EXECUTING, of(AssistPhase.EXECUTING))
    assertEquals(CarbonActivity.AWAITING, of(AssistPhase.AWAITING_CONFIRMATION))
    assertEquals(CarbonActivity.ERROR, of(AssistPhase.ERROR))
  }

  @Test fun `a request sent to the agent is never drawn as an action that ran`() {
    assertEquals(CarbonActivity.SENDING, of(AssistPhase.EXECUTING, agent = true))
    assertEquals(CarbonActivity.SENDING, of(AssistPhase.TRANSCRIBING, agent = true))
    assertNotEquals(CarbonActivity.EXECUTING, of(AssistPhase.EXECUTING, agent = true))
    // Interpreting stays interpreting: the send has not started.
    assertEquals(CarbonActivity.INTERPRETING, of(AssistPhase.THINKING, agent = true))
  }

  @Test fun `only what Android confirmed is confirmed`() {
    assertEquals(CarbonActivity.VERIFYING, of(AssistPhase.DONE, verdict = OutcomeVerdict.VERIFIED, verifying = true))
    assertEquals(CarbonActivity.CONFIRMED, of(AssistPhase.DONE, verdict = OutcomeVerdict.VERIFIED))
    assertEquals(CarbonActivity.UNCERTAIN, of(AssistPhase.DONE, verdict = OutcomeVerdict.NOT_OBSERVABLE))
    assertEquals(CarbonActivity.UNCERTAIN, of(null, verdict = OutcomeVerdict.INDETERMINATE))
    assertEquals(CarbonActivity.ERROR, of(null, verdict = OutcomeVerdict.NOT_ACHIEVED))
    assertEquals(CarbonActivity.VERIFYING, CarbonActivity.ofResult(OutcomeVerdict.INDETERMINATE, verifying = true))
    assertEquals(CarbonActivity.CONFIRMED, CarbonActivity.ofResult(OutcomeVerdict.VERIFIED, verifying = false))
  }

  @Test fun `the success touch waits for the confirmation`() {
    assertEquals(PhaseHaptic.TICK, CarbonActivity.haptic(null, CarbonActivity.LISTENING))
    assertNull(CarbonActivity.haptic(CarbonActivity.LISTENING, CarbonActivity.LISTENING))
    assertNull(CarbonActivity.haptic(CarbonActivity.LISTENING, CarbonActivity.SENDING))
    assertNull(CarbonActivity.haptic(CarbonActivity.EXECUTING, CarbonActivity.VERIFYING))
    assertEquals(PhaseHaptic.DOUBLE, CarbonActivity.haptic(CarbonActivity.VERIFYING, CarbonActivity.CONFIRMED))
    assertEquals(PhaseHaptic.TICK, CarbonActivity.haptic(CarbonActivity.EXECUTING, CarbonActivity.UNCERTAIN))
    assertEquals(PhaseHaptic.LONG, CarbonActivity.haptic(CarbonActivity.SENDING, CarbonActivity.ERROR))
  }

  @Test fun `the line says where a request goes and keeps the phase's words for the voice`() {
    assertEquals("Enviando a Dot", CarbonActivity.SENDING.line(AssistPhase.EXECUTING, "Dot"))
    assertEquals("Ejecutando en el teléfono", CarbonActivity.EXECUTING.line(AssistPhase.EXECUTING, "Dot"))
    assertEquals("Grabando", CarbonActivity.LISTENING.line(AssistPhase.RECORDING, "Dot"))
    assertEquals("Escuchando", CarbonActivity.LISTENING.line(AssistPhase.LISTENING, "Dot"))
    assertEquals("Sin confirmar. Se lo pasé a la app",
      CarbonActivity.UNCERTAIN.announcement(AssistPhase.DONE, "Dot", "Se lo pasé a la app"))
    // A state in flight is announced alone; its detail is read on focus.
    assertEquals("Interpretando", CarbonActivity.INTERPRETING.announcement(AssistPhase.THINKING, "Dot", "Interpretando tu audio…"))
  }

  @Test fun `the send status is written and read by the same rule`() {
    val status = AgentSendStatus.of("Dot")
    assertEquals("Enviando a Dot…", status)
    assertTrue(AgentSendStatus.matches(status))
    assertFalse(AgentSendStatus.matches("Interpretando tu audio…"))
    assertFalse(AgentSendStatus.matches(null))
  }

  @Test fun `Ahora marks a send on its way and a stale reading`() {
    val outbox = NowStrip.Item("outbox:1", NowStrip.Kind.OUTBOX, "«hola» → Dot", 10L)
    assertEquals(CarbonActivity.SENDING, CarbonActivity.ofNow(outbox))
    assertEquals(CarbonActivity.UNCERTAIN, CarbonActivity.ofNow(outbox.copy(stale = true)))
    assertNull(CarbonActivity.ofNow(NowStrip.Item("timer:1", NowStrip.Kind.TIMER, "Té", 10L)))
  }

  @Test fun `only the states in flight loop`() {
    val looping = CarbonActivity.entries.filter { it.loops }.toSet()
    assertEquals(setOf(CarbonActivity.TRANSCRIBING, CarbonActivity.INTERPRETING, CarbonActivity.EXECUTING,
      CarbonActivity.SENDING, CarbonActivity.AWAITING, CarbonActivity.VERIFYING), looping)
  }
}
