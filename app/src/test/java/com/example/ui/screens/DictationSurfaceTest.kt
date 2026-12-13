package com.example.ui.screens

import com.example.speech.DictationController.Phase
import com.example.speech.DictationController.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Carbon Dictation (1.82.0): which surface each real dictation state gets, and the head's word count. */
class DictationSurfaceTest {
  private fun of(state: State, mode: DictationMode = DictationMode.SHOW) = DictationSurface.of(state, mode)

  @Test fun aRecordingStillBeingMadeIsCapturedInAWell() {
    assertEquals(DictationSurface.CAPTURE, of(State(phase = Phase.LISTENING)))
    assertEquals(DictationSurface.CAPTURE, of(State(phase = Phase.LISTENING, text = "hola", pending = 2)))
    assertEquals(DictationSurface.CAPTURE, of(State(phase = Phase.FINISHING, text = "hola")))
    assertTrue(DictationSurface.CAPTURE.sunken)
  }

  @Test fun aFinishedTextIsReviewedOnThePlateAndEditedInAWell() {
    val done = State(phase = Phase.DONE, text = "Listo el texto.")
    assertEquals(DictationSurface.REVIEW, of(done))
    assertFalse(DictationSurface.REVIEW.sunken)
    assertEquals(DictationSurface.EDIT, of(done, DictationMode.EDIT))
    assertTrue(DictationSurface.EDIT.sunken)
    assertEquals(DictationSurface.ASK, of(done, DictationMode.ASK))
  }

  @Test fun theAiWorkingWinsAndAnEmptyFailureIsAFault() {
    assertEquals(DictationSurface.WORKING,
      of(State(phase = Phase.DONE, text = "texto", rewriting = true), DictationMode.ASK))
    assertEquals(DictationSurface.FAULT, of(State(phase = Phase.DONE, failed = 1)))
    assertEquals(DictationSurface.FAULT, of(State(error = "Sin micrófono")))
    // Some text survived the failure: it is still reviewed, with the notice under it.
    assertEquals(DictationSurface.REVIEW, of(State(phase = Phase.DONE, text = "Bueno", failed = 1)))
  }

  @Test fun theWordCountReadsOnlyWords() {
    assertEquals(0, DictationReadout.words(""))
    assertEquals(0, DictationReadout.words("  … — "))
    assertEquals(4, DictationReadout.words("Bueno, la idea es"))
    assertEquals(3, DictationReadout.words("son las 19:47\n"))
  }
}
