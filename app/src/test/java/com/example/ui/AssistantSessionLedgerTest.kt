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
    ledger.acquire("1", PILL)
    ledger.acquire("2", HOME)
    assertTrue(ledger.heldByOthers("1"))
    assertFalse(ledger.release("1"))
    assertFalse(ledger.heldByOthers("2"))
    assertTrue(ledger.release("2"))
  }

  @Test fun aHandoffKeepsTheSessionUntilTheOtherSurfaceTakesIt() {
    ledger.acquire("1", PILL)
    ledger.beginHandoff(HOME)
    // The pill finishes before Inicio is created: nothing is cleared.
    assertFalse(ledger.release("1"))
    assertFalse(ledger.expire())
    ledger.acquire("2", HOME)
    assertTrue(ledger.completeHandoff(HOME))
    assertFalse(ledger.handingOff(null))
    assertTrue(ledger.release("2"))
  }

  @Test fun aHandoffNobodyTakesExpires() {
    ledger.acquire("1", HOME)
    ledger.beginHandoff(PILL)
    assertFalse(ledger.release("1"))
    now += AssistantSession.HANDOFF_MILLIS + 1
    assertFalse(ledger.handingOff(PILL))
    assertTrue(ledger.expire())
  }

  @Test fun aHandoffIsCompletedOnlyByItsTarget() {
    ledger.beginHandoff(HOME)
    assertFalse(ledger.completeHandoff(PILL))
    assertTrue(ledger.handingOff(HOME))
    assertTrue(ledger.completeHandoff(HOME))
    assertFalse(ledger.completeHandoff(HOME))
  }

  @Test fun closingHomeAfterOneRotationEndsTheSession() = rotateHomeAndClose(1)

  @Test fun closingHomeAfterThreeRotationsEndsTheSession() = rotateHomeAndClose(3)

  private fun rotateHomeAndClose(rotations: Int) {
    ledger.acquire("home", HOME)
    repeat(rotations) {
      ledger.recreating("home")
      now += 1_000L
      assertFalse(ledger.expire())
      ledger.acquire("home", HOME)
    }
    now += AssistantSession.HANDOFF_MILLIS
    assertFalse(ledger.expire())
    assertTrue(ledger.release("home"))
  }

  @Test fun rotatingThePillDuringHandoffPreservesBothHolders() {
    ledger.acquire("pill", PILL)
    ledger.beginHandoff(HOME)
    ledger.recreating("pill")
    now += 1_000L
    ledger.acquire("pill", PILL)
    ledger.acquire("home", HOME)
    assertTrue(ledger.completeHandoff(HOME))
    assertFalse(ledger.release("pill"))
    assertTrue(ledger.release("home"))
  }

  @Test fun anOwnerThatDoesNotReturnExpires() {
    ledger.acquire("home", HOME)
    ledger.recreating("home")
    now += AssistantSession.HANDOFF_MILLIS - 1L
    assertFalse(ledger.expire())
    now++
    assertTrue(ledger.expire())
  }

  @Test fun visibilitySurvivesAnotherOwnerOfTheSameSurfaceStopping() {
    ledger.acquire("pill", PILL)
    ledger.acquire("home", HOME)
    ledger.acquire("other home", HOME)
    ledger.started("pill")
    ledger.started("home")
    ledger.started("other home")
    ledger.stopped("home")
    assertTrue(ledger.isStarted(HOME))
    ledger.release("other home")
    assertTrue(ledger.isStarted(PILL))
    assertFalse(ledger.isStarted(HOME))
  }

  @Test fun expiryNotifiesOnlyTheOwnerThatFailedToReturn() {
    ledger.acquire("pill", PILL)
    ledger.acquire("home", HOME)
    ledger.recreating("pill")
    now += AssistantSession.HANDOFF_MILLIS
    val expired = mutableListOf<String>()
    assertFalse(ledger.expire { expired.add(it) })
    assertFalse(ledger.expire { expired.add(it) })
    org.junit.Assert.assertEquals(listOf("pill"), expired)
  }
}
