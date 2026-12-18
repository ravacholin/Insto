package com.example.banking

import com.example.banking.BankingModePolicy.Start
import com.example.banking.BankingModePolicy.Verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Modo bancario's transitions, pure: each phase against what Android reports, the clock and repeated events. */
class BankingModePolicyTest {
  private val on = AccessibilityStatus(enabled = true, connected = true)
  private val enabledOnly = AccessibilityStatus(enabled = true, connected = false)
  private val off = AccessibilityStatus(enabled = false, connected = false)
  private val t0 = 1_000_000L

  private fun record(phase: BankingPhase, expiresAt: Long = t0 + BankingModePolicy.PAUSE_MS, updatedAt: Long = t0) =
    BankingRecord("p", phase, t0, expiresAt, updatedAt)

  @Test fun startsOnlyWithAConnectedServiceAndNoPauseInProgress() {
    val begin = BankingModePolicy.start(null, on, t0, "p") as Start.Begin
    assertEquals(BankingRecord("p", BankingPhase.DEACTIVATING, t0, t0 + 120_000L, t0), begin.record)
    assertEquals(Start.Rejected(BankingButton.SERVICE_OFF), BankingModePolicy.start(null, off, t0, "p"))
    assertEquals(Start.Rejected(BankingButton.NOT_CONNECTED), BankingModePolicy.start(null, enabledOnly, t0, "p"))
    for (phase in listOf(BankingPhase.DEACTIVATING, BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING)) {
      assertEquals(phase.name, Start.AlreadyActive, BankingModePolicy.start(record(phase), on, t0, "q"))
    }
    // A failed pause does not block a new one.
    assertEquals(BankingPhase.DEACTIVATING,
      (BankingModePolicy.start(record(BankingPhase.ERROR), on, t0, "q") as Start.Begin).record.phase)
  }

  @Test fun verificationWaitsForAndroidThenPausesOrFails() {
    val deactivating = record(BankingPhase.DEACTIVATING)
    assertEquals(Verify.Wait, BankingModePolicy.verify(deactivating, "p", on, t0 + 250, timedOut = false))
    assertEquals(BankingPhase.PAUSED, (BankingModePolicy.verify(deactivating, "p", off, t0 + 250, false) as Verify.Done).record.phase)
    // At the limit Android's list decides: unlisted is paused even if the instance is still unbinding.
    assertEquals(BankingPhase.PAUSED,
      (BankingModePolicy.verify(deactivating, "p", AccessibilityStatus(false, true), t0 + 5_000, true) as Verify.Done).record.phase)
    val failed = (BankingModePolicy.verify(deactivating, "p", on, t0 + 5_000, true) as Verify.Done).record
    assertEquals(BankingPhase.ERROR, failed.phase)
    assertEquals(BankingError.DISABLE_FAILED, failed.error)
    // Another pause, or one already moved on: the late check does nothing.
    assertEquals(Verify.Stale, BankingModePolicy.verify(deactivating, "other", off, t0, false))
    assertEquals(Verify.Stale, BankingModePolicy.verify(record(BankingPhase.PAUSED), "p", off, t0, false))
    assertEquals(Verify.Stale, BankingModePolicy.verify(null, "p", off, t0, false))
  }

  @Test fun aFailedCallIsAnErrorUnlessTheServiceIsGoneAnyway() {
    val deactivating = record(BankingPhase.DEACTIVATING)
    assertEquals(BankingError.DISABLE_FAILED, BankingModePolicy.disableFailed(deactivating, "p", on, t0)?.error)
    assertEquals(BankingPhase.PAUSED, BankingModePolicy.disableFailed(deactivating, "p", off, t0)?.phase)
    assertSame(deactivating, BankingModePolicy.disableFailed(deactivating, "other", on, t0))
  }

  @Test fun settleFollowsAndroid() {
    val paused = record(BankingPhase.PAUSED)
    assertSame(paused, BankingModePolicy.settle(paused, off, t0 + 1_000))
    assertEquals(BankingPhase.AWAITING_REACTIVATION, BankingModePolicy.settle(paused, off, t0 + 120_000)?.phase)
    // Reactivated by hand, early: a connected service ends the pause; enabled but not connected is on its way.
    assertNull(BankingModePolicy.settle(paused, on, t0 + 1_000))
    assertEquals(BankingPhase.REACTIVATING, BankingModePolicy.settle(paused, enabledOnly, t0 + 1_000)?.phase)
    // Back from Android's page without turning it on: after the grace, the pause again (or awaiting, once over).
    val reactivating = record(BankingPhase.REACTIVATING, updatedAt = t0 + 1_000)
    assertSame(reactivating, BankingModePolicy.settle(reactivating, off, t0 + 2_000))
    assertEquals(BankingPhase.PAUSED, BankingModePolicy.settle(reactivating, off, t0 + 10_000)?.phase)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, BankingModePolicy.settle(reactivating, off, t0 + 200_000)?.phase)
    // A deactivation that never finished (process death): an error after its limit while the service stays on.
    val deactivating = record(BankingPhase.DEACTIVATING)
    assertSame(deactivating, BankingModePolicy.settle(deactivating, on, t0 + 1_000))
    assertEquals(BankingPhase.ERROR, BankingModePolicy.settle(deactivating, on, t0 + 6_000)?.phase)
    assertEquals(BankingPhase.PAUSED, BankingModePolicy.settle(deactivating, off, t0 + 6_000)?.phase)
    // A clock moved back never leaves a deactivation waiting forever.
    assertEquals(BankingPhase.ERROR, BankingModePolicy.settle(deactivating, on, t0 - 60_000)?.phase)
    // An error stays until read; nothing at all stays nothing.
    val error = record(BankingPhase.ERROR)
    assertSame(error, BankingModePolicy.settle(error, on, t0))
    assertNull(BankingModePolicy.settle(null, off, t0))
  }

  @Test fun aConnectionEndsEveryPauseAndInterruptsADeactivation() {
    for (phase in listOf(BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING, BankingPhase.ERROR)) {
      assertNull(phase.name, BankingModePolicy.connected(record(phase), t0))
    }
    assertEquals(BankingError.INTERRUPTED, BankingModePolicy.connected(record(BankingPhase.DEACTIVATING), t0)?.error)
    assertNull(BankingModePolicy.connected(null, t0))
  }

  @Test fun extendAddsTwoMinutesFromTheEndOrFromNowCapped() {
    val paused = record(BankingPhase.PAUSED)
    assertEquals(t0 + 240_000L, BankingModePolicy.extend(paused, t0 + 10_000)?.expiresAt)
    val over = BankingModePolicy.extend(record(BankingPhase.AWAITING_REACTIVATION), t0 + 500_000)!!
    assertEquals(BankingPhase.PAUSED, over.phase)
    assertEquals(t0 + 620_000L, over.expiresAt)
    val far = record(BankingPhase.PAUSED, expiresAt = t0 + BankingModePolicy.MAX_AHEAD_MS)
    assertEquals(t0 + BankingModePolicy.MAX_AHEAD_MS, BankingModePolicy.extend(far, t0)?.expiresAt)
    assertEquals(BankingPhase.REACTIVATING, BankingModePolicy.extend(record(BankingPhase.REACTIVATING), t0)?.phase)
    assertNull(BankingModePolicy.extend(null, t0))
    assertNull(BankingModePolicy.extend(record(BankingPhase.DEACTIVATING), t0))
    assertNull(BankingModePolicy.extend(record(BankingPhase.ERROR), t0))
  }

  @Test fun expiryActsOnceAndOnlyOnItsOwnDueAlarm() {
    val paused = record(BankingPhase.PAUSED)
    val expired = BankingModePolicy.expire(paused, "p", t0 + 120_000)!!
    assertEquals(BankingPhase.AWAITING_REACTIVATION, expired.phase)
    // Duplicated, early (extended or a clock change) or another pause's alarm: unchanged.
    assertSame(expired, BankingModePolicy.expire(expired, "p", t0 + 130_000))
    assertSame(paused, BankingModePolicy.expire(paused, "p", t0 + 60_000))
    assertSame(paused, BankingModePolicy.expire(paused, "other", t0 + 200_000))
    assertNull(BankingModePolicy.expire(null, "p", t0))
  }

  @Test fun buttonsAndTapsFollowTheRealState() {
    assertEquals(BankingButton.AVAILABLE, BankingModePolicy.button(null, on, t0))
    assertEquals(BankingButton.NOT_CONNECTED, BankingModePolicy.button(null, enabledOnly, t0))
    assertEquals(BankingButton.SERVICE_OFF, BankingModePolicy.button(null, off, t0))
    assertEquals(BankingButton.PAUSED, BankingModePolicy.button(record(BankingPhase.PAUSED), off, t0))
    assertEquals(BankingButton.EXPIRED, BankingModePolicy.button(record(BankingPhase.PAUSED), off, t0 + 120_000))
    assertEquals(BankingButton.EXPIRED, BankingModePolicy.button(record(BankingPhase.AWAITING_REACTIVATION), off, t0))
    assertEquals(BankingTap.START, BankingModePolicy.tap(BankingButton.AVAILABLE))
    assertEquals(BankingTap.REACTIVATE, BankingModePolicy.tap(BankingButton.EXPIRED))
    assertEquals(BankingTap.ACKNOWLEDGE, BankingModePolicy.tap(BankingButton.ERROR))
    assertEquals(BankingTap.NOTHING, BankingModePolicy.tap(BankingButton.DEACTIVATING))
    assertEquals(BankingTap.EXPLAIN, BankingModePolicy.tap(BankingButton.SERVICE_OFF))
  }

  @Test fun recordsRoundTripAndBadOnesAreNoPause() {
    val error = record(BankingPhase.ERROR).copy(error = BankingError.INTERRUPTED)
    assertEquals(error, BankingRecord.parse(error.json()))
    assertEquals(record(BankingPhase.PAUSED), BankingRecord.parse(record(BankingPhase.PAUSED).json()))
    assertNull(BankingRecord.parse("{"))
    assertNull(BankingRecord.parse("""{"id":"p","phase":"SOMETHING","startedAt":1,"expiresAt":2,"updatedAt":1}"""))
  }
}
