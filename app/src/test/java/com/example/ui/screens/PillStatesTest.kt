package com.example.ui.screens

import com.example.speech.DictationController
import com.example.ui.AssistPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Insto Carbon (1.74.0): what the pill's microphone and layout show, read from the existing states. */
class PillStatesTest {
  @Test fun `the microphone follows the panel's phase`() {
    assertEquals(MicMotion.REST, MicMotion.of(null))
    assertEquals(MicMotion.LISTENING, MicMotion.of(AssistPhase.LISTENING))
    assertEquals(MicMotion.RECORDING, MicMotion.of(AssistPhase.RECORDING))
    listOf(AssistPhase.TRANSCRIBING, AssistPhase.THINKING, AssistPhase.EXECUTING).forEach {
      assertEquals(it.name, MicMotion.PROCESSING, MicMotion.of(it))
    }
    // Waiting for the person, done or failed: the circle rests (success and error are one-off effects, not states).
    listOf(AssistPhase.AWAITING_CONFIRMATION, AssistPhase.DONE, AssistPhase.ERROR).forEach {
      assertEquals(it.name, MicMotion.REST, MicMotion.of(it))
    }
  }

  @Test fun `the voice leads while capturing, then a result, then the keyboard`() {
    assertEquals(PillFocus.VOICE, PillFocus.of(capturing = false, showingResult = false, writing = false))
    assertEquals(PillFocus.VOICE, PillFocus.of(capturing = true, showingResult = true, writing = true))
    assertEquals(PillFocus.RESULT, PillFocus.of(capturing = false, showingResult = true, writing = true))
    assertEquals(PillFocus.WRITING, PillFocus.of(capturing = false, showingResult = false, writing = true))
    assertEquals(80, PillFocus.VOICE.circle)
    assertEquals(56, PillFocus.WRITING.circle)
    assertEquals(56, PillFocus.RESULT.circle)
  }

  @Test fun `only a confirmed success flashes`() {
    assertEquals(7L, confirmedSuccessKey(7L, verified = true, verifying = false))
    assertNull(confirmedSuccessKey(7L, verified = true, verifying = true))
    assertNull(confirmedSuccessKey(7L, verified = false, verifying = false))
    assertNull(confirmedSuccessKey(null, verified = true, verifying = false))
  }

  @Test fun `a dictation moves the circle while it listens and while it transcribes the last words`() {
    assertEquals(MicMotion.LISTENING, MicMotion.of(null, DictationController.Phase.LISTENING))
    assertEquals(MicMotion.PROCESSING, MicMotion.of(null, DictationController.Phase.FINISHING))
    assertEquals(MicMotion.REST, MicMotion.of(null, DictationController.Phase.DONE))
    assertEquals(MicMotion.RECORDING, MicMotion.of(AssistPhase.RECORDING, DictationController.Phase.OFF))
  }
}
