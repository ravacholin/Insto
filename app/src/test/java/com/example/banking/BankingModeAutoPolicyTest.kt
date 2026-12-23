package com.example.banking

import com.example.ui.screens.BankingModeSettingsText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Modo banco automático, pure: the record, the configuration, the reading of usage events and the transitions. */
class BankingModeAutoPolicyTest {
  private val mp = BankingAutoConfig.MERCADO_PAGO
  private val bank2 = "ar.bank.other"
  private val on = AccessibilityStatus(true, true)
  private val off = AccessibilityStatus(false, false)
  private val grace = 30_000L

  private fun auto(phase: BankingPhase = BankingPhase.PAUSED, at: Long = 1_000L, leftAt: Long? = null) =
    BankingRecord("a", phase, at, at, at, trigger = BankingTrigger.AUTO, app = mp, leftAt = leftAt)

  private fun manual(phase: BankingPhase = BankingPhase.PAUSED, at: Long = 1_000L) =
    BankingRecord("m", phase, at, at + BankingModePolicy.PAUSE_MS, at)

  @Test fun anAutomaticRecordSurvivesItsFileAndAnOldOneReadsAsManual() {
    val record = auto(leftAt = 5_000L)
    assertEquals(record, BankingRecord.parse(record.json()))
    val old = """{"id":"x","phase":"PAUSED","startedAt":1,"expiresAt":2,"updatedAt":1}"""
    val parsed = BankingRecord.parse(old)!!
    assertEquals(BankingTrigger.MANUAL, parsed.trigger)
    assertNull(parsed.app)
    assertNull(parsed.leftAt)
  }

  @Test fun theDefaultsAreOnWithMercadoPagoAndThirtySeconds() {
    assertEquals(BankingAutoConfig(true, setOf(mp), 30_000L), BankingAutoConfig.from(null, null, null))
    assertEquals(BankingAutoConfig(false, emptySet(), 30_000L), BankingAutoConfig.from(false, emptySet(), 12_345L))
    assertEquals(120_000L, BankingAutoConfig.from(true, setOf(mp), 120_000L).graceMs)
  }

  @Test fun theReaderIgnoresSystemSurfacesAndCountsTheLauncherAndRecentsAsLeaving() {
    val banks = setOf(mp, bank2)
    assertEquals(ForegroundSample.Unchanged, BankingForegroundReader.read(emptyList(), banks))
    // The shade, the lock screen, a permission dialog and the keyboard over Mercado Pago: still Mercado Pago.
    assertEquals(ForegroundSample.Bank(mp), BankingForegroundReader.read(listOf(mp to 1L, "com.android.systemui" to 2L,
      "com.google.android.permissioncontroller" to 3L, "android" to 4L, "com.google.android.inputmethod.latin" to 5L), banks))
    // Home, then the recents screen (the launcher): left since the first of them.
    assertEquals(ForegroundSample.Other(10L, bankAt = 1L), BankingForegroundReader.read(listOf(mp to 1L, "launcher" to 10L,
      "com.android.systemui" to 11L, "launcher" to 12L), banks))
    // Back from the recents screen to the bank: in again.
    assertEquals(ForegroundSample.Bank(mp), BankingForegroundReader.read(listOf(mp to 1L, "launcher" to 10L, mp to 12L), banks))
    // From one banking app to another.
    assertEquals(ForegroundSample.Bank(bank2), BankingForegroundReader.read(listOf(mp to 1L, bank2 to 2L), banks))
    // No bank in the window at all: left at least since the first app seen.
    assertEquals(ForegroundSample.Other(7L), BankingForegroundReader.read(listOf("x" to 7L, "y" to 9L), banks))
  }

  @Test fun startAutoBeginsUpgradesAManualPauseAndNeverFightsAReactivation() {
    val begin = BankingModePolicy.startAuto(null, on, 1_000L, "a", mp) as BankingModePolicy.Start.Begin
    assertEquals(BankingPhase.DEACTIVATING, begin.record.phase)
    assertEquals(BankingTrigger.AUTO, begin.record.trigger)
    assertEquals(mp, begin.record.app)
    assertEquals(BankingModePolicy.Start.Rejected(BankingButton.SERVICE_OFF), BankingModePolicy.startAuto(null, off, 1L, "a", mp))
    assertEquals(BankingModePolicy.Start.Rejected(BankingButton.NOT_CONNECTED),
      BankingModePolicy.startAuto(null, AccessibilityStatus(true, false), 1L, "a", mp))

    val upgraded = BankingModePolicy.startAuto(manual(), off, 2_000L, "b", mp) as BankingModePolicy.Start.Upgrade
    assertEquals(BankingTrigger.AUTO, upgraded.record.trigger)
    assertEquals("m", upgraded.record.id)
    val fromExpired = BankingModePolicy.startAuto(manual(BankingPhase.AWAITING_REACTIVATION), off, 2_000L, "b", mp)
    assertEquals(BankingPhase.PAUSED, (fromExpired as BankingModePolicy.Start.Upgrade).record.phase)
    assertSame(BankingModePolicy.Start.AlreadyActive, BankingModePolicy.startAuto(manual(BankingPhase.REACTIVATING), off, 2_000L, "b", mp))
    assertSame(BankingModePolicy.Start.AlreadyActive, BankingModePolicy.startAuto(auto(), off, 2_000L, "b", mp))
  }

  @Test fun aFailedAutomaticPauseIsNotRetriedInALoop() {
    val error = BankingRecord("e", BankingPhase.ERROR, 1_000L, 1_000L, 1_000L, BankingError.DISABLE_FAILED, BankingTrigger.AUTO, mp)
    assertSame(BankingModePolicy.Start.AlreadyActive, BankingModePolicy.startAuto(error, on, 1_000L + 59_000L, "n", mp))
    assertTrue(BankingModePolicy.startAuto(error, on, 1_000L + 61_000L, "n", mp) is BankingModePolicy.Start.Begin)
  }

  @Test fun anAutomaticPauseHasNoTimerItLastsWhileTheBankIsInFront() {
    val record = auto()
    val hourLater = 1_000L + 3_600_000L
    assertEquals(record, BankingModePolicy.settle(record, off, hourLater))
    assertEquals(record, BankingModePolicy.expire(record, null, hourLater))
    assertNull(BankingModePolicy.extend(record, hourLater))
    assertEquals(BankingButton.AUTO, BankingModePolicy.button(record, off, hourLater))
    assertEquals(BankingTap.REACTIVATE, BankingModePolicy.tap(BankingButton.AUTO))
    // The service back (from Android's page or the volume shortcut) ends it like any pause.
    assertNull(BankingModePolicy.settle(record, on, hourLater))
  }

  @Test fun leavingCountsDownTheWaitAndComingBackCancelsIt() {
    val record = auto()
    assertEquals(record, BankingModePolicy.observe(record, ForegroundSample.Bank(mp), grace, 50_000L))
    assertEquals(bank2, BankingModePolicy.observe(record, ForegroundSample.Bank(bank2), grace, 50_000L)!!.app)
    val left = BankingModePolicy.observe(record, ForegroundSample.Other(40_000L), grace, 50_000L)!!
    assertEquals(BankingPhase.PAUSED, left.phase)
    assertEquals(40_000L, left.leftAt)
    assertEquals(70_000L, BankingModePolicy.nextCheck(left, grace, 50_000L))
    // Back in before the wait: nothing ended.
    assertNull(BankingModePolicy.observe(left, ForegroundSample.Bank(mp), grace, 60_000L)!!.leftAt)
    // Locked, or nothing new, after leaving: the wait still runs out.
    assertEquals(left, BankingModePolicy.observe(left, ForegroundSample.Unchanged, grace, 60_000L))
    val ended = BankingModePolicy.observe(left, ForegroundSample.Unchanged, grace, 70_000L)!!
    assertEquals(BankingPhase.AWAITING_REACTIVATION, ended.phase)
    assertEquals(BankingButton.AUTO_ENDED, BankingModePolicy.button(ended, off, 70_000L))
    assertNull(BankingModePolicy.nextCheck(ended, grace, 70_000L))
    // Without usage access nothing is known: the pause stays.
    assertEquals(record, BankingModePolicy.observe(record, ForegroundSample.Unknown, grace, 10_000_000L))
    assertEquals(50_000L + BankingModePolicy.AUTO_CHECK_MS, BankingModePolicy.nextCheck(record, grace, 50_000L))
    assertNull(BankingModePolicy.nextCheck(manual(), grace, 50_000L))
  }

  @Test fun theManualTimerNeverEndsABankingSessionInProgress() {
    val record = manual()
    val end = record.expiresAt
    val kept = BankingModePolicy.expire(record, "m", end, bankInFront = mp)!!
    assertEquals(BankingPhase.PAUSED, kept.phase)
    assertEquals(BankingTrigger.AUTO, kept.trigger)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, BankingModePolicy.expire(record, "m", end)!!.phase)
  }

  @Test fun settingsSayWhatAndroidSays() {
    assertEquals("Accesibilidad de Insto: desactivada en Android.", BankingModeSettingsText.accessibility(off))
    assertTrue(BankingModeSettingsText.accessibility(AccessibilityStatus(true, false)).contains("sin conectar"))
    val snapshot = BankingSnapshot(auto(), off, BankingButton.AUTO)
    assertTrue(BankingModeSettingsText.mode(snapshot).startsWith("Modo banco automático"))
    assertTrue(BankingModeSettingsText.mode(BankingSnapshot(manual(), off, BankingButton.PAUSED)).startsWith("Modo banco manual"))
    assertEquals("30 segundos", BankingModeSettingsText.grace(30_000L))
    assertEquals("1 minuto", BankingModeSettingsText.grace(60_000L))
    assertEquals("5 minutos", BankingModeSettingsText.grace(300_000L))
  }
}
