package com.example.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusDissolveTest {
  @Test fun aResultDissolvesOnlyWithThePanelOpenOnAndroid13WithMotion() {
    assertTrue(StatusDissolve.dissolvesOut(fromResult = true, closing = false, sdk = 33, reduced = false))
    assertTrue(StatusDissolve.dissolvesOut(fromResult = true, closing = false, sdk = 36, reduced = false))
    assertFalse(StatusDissolve.dissolvesOut(fromResult = true, closing = true, sdk = 36, reduced = false))
    assertFalse(StatusDissolve.dissolvesOut(fromResult = true, closing = false, sdk = 32, reduced = false))
    assertFalse(StatusDissolve.dissolvesOut(fromResult = true, closing = false, sdk = 36, reduced = true))
    // Errors, answers, notes and info leave as today.
    assertFalse(StatusDissolve.dissolvesOut(fromResult = false, closing = false, sdk = 36, reduced = false))
  }

  @Test fun onlyTheUndoCardBuildsItselfUp() {
    assertTrue(StatusDissolve.assemblesIn(toUndo = true, fromResult = true, closing = false, sdk = 33, reduced = false))
    // Result → Info: the old card dissolves, the line comes in as today.
    assertFalse(StatusDissolve.assemblesIn(toUndo = false, fromResult = true, closing = false, sdk = 33, reduced = false))
    assertFalse(StatusDissolve.assemblesIn(toUndo = true, fromResult = true, closing = false, sdk = 32, reduced = false))
    assertFalse(StatusDissolve.assemblesIn(toUndo = true, fromResult = true, closing = false, sdk = 33, reduced = true))
    assertFalse(StatusDissolve.assemblesIn(toUndo = true, fromResult = true, closing = true, sdk = 33, reduced = false))
  }

  @Test fun theNewCardStartsHalfwayThroughTheOld() {
    assertTrue(StatusDissolve.IN_DELAY_MILLIS * 2 == StatusDissolve.OUT_MILLIS)
  }
}
