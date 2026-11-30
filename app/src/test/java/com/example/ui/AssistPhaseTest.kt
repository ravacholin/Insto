package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The panel's phase: one reading of the state the pipeline already publishes, its touch and its announcement. */
class AssistPhaseTest {
  private fun phase(s: PhaseSignals) = AssistPhases.of(s)

  @Test fun `each state maps to one phase`() {
    assertNull("idle or typing: no phase", phase(PhaseSignals()))
    assertEquals(AssistPhase.LISTENING, phase(PhaseSignals(listening = true)))
    assertEquals(AssistPhase.RECORDING, phase(PhaseSignals(recording = true)))
    assertEquals(AssistPhase.TRANSCRIBING, phase(PhaseSignals(sending = true)))
    assertEquals(AssistPhase.THINKING, phase(PhaseSignals(sending = true, deciding = true, transcriptKnown = true)))
    assertEquals("Decisions before the text is known still thinks", AssistPhase.THINKING, phase(PhaseSignals(sending = true, deciding = true)))
    assertEquals(AssistPhase.EXECUTING, phase(PhaseSignals(sending = true, transcriptKnown = true)))
    assertEquals("a written request never transcribes", AssistPhase.EXECUTING, phase(PhaseSignals(sending = true, typedText = true)))
    assertEquals(AssistPhase.AWAITING_CONFIRMATION, phase(PhaseSignals(awaitingChoice = true)))
    assertEquals(AssistPhase.DONE, phase(PhaseSignals(completed = true)))
    assertEquals(AssistPhase.ERROR, phase(PhaseSignals(error = true)))
  }

  @Test fun `an error wins over everything, and capture over the rest`() {
    assertEquals(AssistPhase.ERROR, phase(PhaseSignals(error = true, sending = true, recording = true, completed = true)))
    assertEquals(AssistPhase.RECORDING, phase(PhaseSignals(recording = true, listening = true, awaitingChoice = true)))
    assertEquals("busy beats a stale confirmation", AssistPhase.EXECUTING, phase(PhaseSignals(sending = true, typedText = true, awaitingChoice = true)))
    assertEquals(AssistPhase.AWAITING_CONFIRMATION, phase(PhaseSignals(awaitingChoice = true, completed = true)))
  }

  @Test fun `haptics fire once per change`() {
    assertEquals(PhaseHaptic.TICK, AssistPhases.haptic(null, AssistPhase.LISTENING))
    assertEquals(PhaseHaptic.TICK, AssistPhases.haptic(AssistPhase.DONE, AssistPhase.RECORDING))
    assertNull("listening into recording is the same capture", AssistPhases.haptic(AssistPhase.LISTENING, AssistPhase.RECORDING))
    assertEquals(PhaseHaptic.DOUBLE, AssistPhases.haptic(AssistPhase.EXECUTING, AssistPhase.DONE))
    assertEquals(PhaseHaptic.LONG, AssistPhases.haptic(AssistPhase.TRANSCRIBING, AssistPhase.ERROR))
    assertNull(AssistPhases.haptic(AssistPhase.ERROR, AssistPhase.ERROR))
    assertNull(AssistPhases.haptic(AssistPhase.TRANSCRIBING, AssistPhase.THINKING))
    assertNull(AssistPhases.haptic(AssistPhase.DONE, null))
  }

  @Test fun `the announcement adds the detail only where it matters`() {
    assertEquals("Escuchando", AssistPhases.announcement(AssistPhase.LISTENING, "Consultando…"))
    assertEquals("Listo. Volumen al 30 %", AssistPhases.announcement(AssistPhase.DONE, " Volumen al 30 % "))
    assertEquals("Error", AssistPhases.announcement(AssistPhase.ERROR, null))
  }
}
