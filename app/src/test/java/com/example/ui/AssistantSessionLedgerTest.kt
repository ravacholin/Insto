package com.example.ui

import com.example.ui.AssistantSession.Surface.HOME
import com.example.ui.AssistantSession.Surface.PILL
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one session of the process (1.63.0): it ends only when no surface holds it and no handoff waits. */
class AssistantSessionLedgerTest {
  private var now = 0L
  private val ledger = AssistantSessionLedger { now }

  @Test fun theLastSurfaceToLetGoEndsTheSession() {
    ledger.acquire(1, PILL)
    ledger.acquire(2, HOME)
    assertTrue(ledger.heldByOthers(1))
    assertFalse(ledger.release(1))
    assertFalse(ledger.heldByOthers(2))
    assertTrue(ledger.release(2))
  }

  @Test fun aHandoffKeepsTheSessionUntilTheOtherSurfaceTakesIt() {
    ledger.acquire(1, PILL)
    ledger.beginHandoff(HOME)
    // The pill finishes before Inicio is created: nothing is cleared.
    assertFalse(ledger.release(1))
    assertFalse(ledger.expireHandoff())
    ledger.acquire(2, HOME)
    assertTrue(ledger.completeHandoff(HOME))
    assertFalse(ledger.handingOff(null))
    assertTrue(ledger.release(2))
  }

  @Test fun aHandoffNobodyTakesExpires() {
    ledger.acquire(1, HOME)
    ledger.beginHandoff(PILL)
    assertFalse(ledger.release(1))
    now += AssistantSession.HANDOFF_MILLIS + 1
    assertFalse(ledger.handingOff(PILL))
    assertTrue(ledger.expireHandoff())
  }

  @Test fun aHandoffIsCompletedOnlyByItsTarget() {
    ledger.beginHandoff(HOME)
    assertFalse(ledger.completeHandoff(PILL))
    assertTrue(ledger.handingOff(HOME))
    assertTrue(ledger.completeHandoff(HOME))
    assertFalse(ledger.completeHandoff(HOME))
  }

  @Test fun visibilityIsPerSurface() {
    ledger.started(PILL)
    ledger.started(HOME)
    ledger.stopped(HOME)
    assertTrue(ledger.isStarted(PILL))
    assertFalse(ledger.isStarted(HOME))
  }
}
