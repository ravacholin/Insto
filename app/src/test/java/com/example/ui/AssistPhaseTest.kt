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

  // 1.42.0: what each touch plays on each Android, through View.performHapticFeedback.
  @Test fun `success and error use CONFIRM and REJECT from Android 11, the old touches before`() {
    assertEquals(listOf(16), AssistPhases.feedback(PhaseHaptic.DOUBLE, 30))
    assertEquals(listOf(16), AssistPhases.feedback(PhaseHaptic.DOUBLE, 36))
    assertEquals("the double tick, not added to CONFIRM", listOf(4, 4), AssistPhases.feedback(PhaseHaptic.DOUBLE, 29))
    assertEquals(listOf(17), AssistPhases.feedback(PhaseHaptic.LONG, 30))
    assertEquals("LONG_PRESS before Android 11", listOf(0), AssistPhases.feedback(PhaseHaptic.LONG, 24))
    assertEquals("listening starts with the same tick everywhere", listOf(4), AssistPhases.feedback(PhaseHaptic.TICK, 36))
    assertEquals(listOf(4), AssistPhases.feedback(PhaseHaptic.TICK, 24))
  }

  @Test fun `list toggles use TOGGLE_ON and OFF from Android 14, a tick before`() {
    assertEquals(listOf(21), AssistPhases.feedback(PhaseHaptic.TOGGLE_ON, 34))
    assertEquals(listOf(22), AssistPhases.feedback(PhaseHaptic.TOGGLE_OFF, 36))
    assertEquals(listOf(4), AssistPhases.feedback(PhaseHaptic.TOGGLE_ON, 33))
    assertEquals(listOf(4), AssistPhases.feedback(PhaseHaptic.TOGGLE_OFF, 30))
  }

  @Test fun `the back gesture's threshold only exists from Android 14`() {
    assertEquals(listOf(23), AssistPhases.feedback(PhaseHaptic.THRESHOLD_ON, 34))
    assertEquals(listOf(24), AssistPhases.feedback(PhaseHaptic.THRESHOLD_OFF, 35))
    assertEquals(emptyList<Int>(), AssistPhases.feedback(PhaseHaptic.THRESHOLD_ON, 33))
    assertEquals(emptyList<Int>(), AssistPhases.feedback(PhaseHaptic.THRESHOLD_OFF, 24))
  }

  @Test fun `the back gesture touches once forwards past the middle and once coming back`() {
    assertNull(AssistPhases.backThreshold(armed = false, progress = 0.3f))
    assertEquals(PhaseHaptic.THRESHOLD_ON, AssistPhases.backThreshold(armed = false, progress = 0.5f))
    assertNull("past the middle, nothing more", AssistPhases.backThreshold(armed = true, progress = 0.9f))
    assertEquals(PhaseHaptic.THRESHOLD_OFF, AssistPhases.backThreshold(armed = true, progress = 0.4f))
    assertNull(AssistPhases.backThreshold(armed = false, progress = 0.1f))
  }
}
