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

  // 1.81.0 (Carbon 3.0): the adapters of a followed request, a health check and a dictation.

  @Test fun `a followed request is never drawn as confirmed, and each of its states has its own form`() {
    val forms = com.example.phone.DotTrackState.entries.associateWith { CarbonActivity.ofDot(it) }
    assertFalse(forms.values.contains(CarbonActivity.CONFIRMED))
    assertFalse(forms.values.contains(CarbonActivity.EXECUTING))
    assertEquals(CarbonActivity.SENDING, forms[com.example.phone.DotTrackState.QUEUED])
    assertEquals(CarbonActivity.SENDING, forms[com.example.phone.DotTrackState.SENDING])
    // Delivery, waiting, an answer, doubt and error read apart.
    val apart = listOf(com.example.phone.DotTrackState.DELIVERED, com.example.phone.DotTrackState.AWAITING_REPLY,
      com.example.phone.DotTrackState.REPLIED, com.example.phone.DotTrackState.UNCERTAIN, com.example.phone.DotTrackState.FAILED)
      .map { forms.getValue(it) }
    assertEquals(apart.size, apart.toSet().size)
    assertEquals(CarbonActivity.REPLIED, forms[com.example.phone.DotTrackState.REPLIED])
    assertEquals(CarbonActivity.ERROR, forms[com.example.phone.DotTrackState.FAILED])
  }

  @Test fun `an answer of the agent is a plain tick, not the success touch`() {
    assertEquals(PhaseHaptic.TICK, CarbonActivity.haptic(CarbonActivity.VERIFYING, CarbonActivity.REPLIED))
    assertNull(CarbonActivity.haptic(CarbonActivity.SENDING, CarbonActivity.DELIVERED))
  }

  @Test fun `only a passed health check is confirmed`() {
    com.example.phone.HealthState.entries.forEach { state ->
      val activity = CarbonActivity.ofHealth(state)
      if (activity == CarbonActivity.CONFIRMED) assertEquals(com.example.phone.HealthState.VERIFIED, state)
      if (state.isProblem) assertEquals(CarbonActivity.ERROR, activity)
    }
    assertEquals(CarbonActivity.UNCERTAIN, CarbonActivity.ofHealth(com.example.phone.HealthState.AVAILABLE))
    assertEquals(CarbonActivity.UNCERTAIN, CarbonActivity.ofHealth(com.example.phone.HealthState.UNKNOWN))
    assertEquals(CarbonActivity.AVAILABLE, CarbonActivity.ofHealth(com.example.phone.HealthState.OFF))
    assertEquals(CarbonActivity.VERIFYING, CarbonActivity.ofHealth(com.example.phone.HealthState.VERIFIED, checking = true))
  }

  @Test fun `a dictation is never drawn as a success, and a partial one is uncertain`() {
    val state = com.example.speech.DictationController.State()
    val listening = state.copy(phase = com.example.speech.DictationController.Phase.LISTENING, hearing = true)
    assertEquals(CarbonActivity.LISTENING, CarbonActivity.ofDictation(listening))
    assertEquals(CarbonActivity.TRANSCRIBING, CarbonActivity.ofDictation(listening.copy(recovering = 1)))
    assertEquals(CarbonActivity.TRANSCRIBING,
      CarbonActivity.ofDictation(state.copy(phase = com.example.speech.DictationController.Phase.FINISHING)))
    val done = state.copy(phase = com.example.speech.DictationController.Phase.DONE, text = "hola")
    assertEquals(CarbonActivity.AVAILABLE, CarbonActivity.ofDictation(done))
    assertEquals(CarbonActivity.UNCERTAIN, CarbonActivity.ofDictation(done.copy(failed = 1)))
    assertEquals(CarbonActivity.INTERPRETING, CarbonActivity.ofDictation(done.copy(rewriting = true)))
    assertEquals(CarbonActivity.ERROR, CarbonActivity.ofDictation(done.copy(text = "", error = "Sin red")))
    val all = listOf(listening, done, done.copy(failed = 1), done.copy(rewriting = true)).map(CarbonActivity::ofDictation)
    assertFalse(all.contains(CarbonActivity.CONFIRMED))
  }
}

