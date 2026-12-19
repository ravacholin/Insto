package com.example.banking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Modo banco automático through [BankingModeManager], on the same fakes as the manual mode: the accessibility service
 * seeing a banking app, Insto opening one, the usage events, the alarms and the notification, on virtual time.
 */
class BankingModeAutoManagerTest {
  private val mp = BankingAutoConfig.MERCADO_PAGO
  private val bank2 = "ar.bank.other"
  private val storage = FakeBankingStorage()
  private val service = FakeBankingService().also { it.storage = storage }
  private val alarms = FakeBankingAlarms()
  private val notices = FakeBankingNotices()
  private val clock = VirtualBankingClock()
  private val foreground = FakeBankingForeground()
  private var config = BankingAutoConfig(true, setOf(mp, bank2), 30_000L)
  private var ids = 0
  private val failures = mutableListOf<Throwable>()

  private fun manager() = BankingModeManager(storage, service, alarms, notices, { clock.now }, clock, newId = { "p${++ids}" },
    swallowed = { failures += it }, autoConfig = { config }, foreground = foreground)

  /** Android answers `disableSelf()` and the first check confirms it. */
  private fun androidDisables() {
    service.answer()
    clock.advance(BankingModeManager.VERIFY_STEP_MS)
  }

  private fun inMercadoPago(manager: BankingModeManager): BankingModeManager {
    foreground.sample = ForegroundSample.Bank(mp)
    assertTrue(manager.onAppInFront(mp))
    androidDisables()
    return manager
  }

  @Test fun openingMercadoPagoFromTheLauncherPausesAtOnceWithoutATimer() {
    val manager = manager()
    val released = mutableListOf<BankingPhase?>()
    manager.addReleaser { released += storage.record?.phase }
    foreground.sample = ForegroundSample.Bank(mp)
    assertTrue(manager.onAppInFront(mp))
    assertEquals(listOf<BankingPhase?>(BankingPhase.DEACTIVATING), released)
    assertEquals(1, service.calls.size)
    androidDisables()

    val record = storage.record!!
    assertEquals(BankingPhase.PAUSED, record.phase)
    assertEquals(BankingTrigger.AUTO, record.trigger)
    assertEquals(BankingButton.AUTO, manager.state.value.button)
    assertNull("no expiry alarm for an automatic pause", alarms.at)
    assertEquals(record.updatedAt + BankingModePolicy.AUTO_CHECK_MS, alarms.check)
    assertEquals(record, notices.shown)
    assertTrue(failures.isEmpty())
  }

  @Test fun otherAppsAndTheModeOffChangeNothing() {
    val manager = manager()
    assertFalse(manager.onAppInFront("com.whatsapp"))
    config = config.copy(enabled = false)
    assertFalse(manager.onAppInFront(mp))
    assertTrue(service.calls.isEmpty())
    assertNull(storage.record)
  }

  @Test fun repeatedWindowsOfTheBankAskAndroidOnce() {
    val manager = manager()
    repeat(5) { manager.onAppInFront(mp) }
    assertEquals(1, service.calls.size)
    androidDisables()
    manager.onAppInFront(mp)
    assertEquals(0, service.calls.size)
  }

  @Test fun openedFromInstoTheAppStartsOnlyOnceAndroidDroppedTheService() {
    val manager = manager()
    val launched = mutableListOf<Boolean>()
    var listedAtLaunch: AccessibilityStatus? = null
    manager.beforeLaunch(mp) { launched += it; listedAtLaunch = service.status }
    assertTrue("not before Android answers", launched.isEmpty())
    assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
    service.answer()
    assertEquals(listOf(true), launched)
    // Mercado Pago never finds Insto's service in Android's list, nor an instance connected.
    assertEquals(AccessibilityStatus(false, false), listedAtLaunch)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(BankingTrigger.AUTO, storage.record?.trigger)
  }

  /** The instance never answers: the banking app still opens after the deactivation limit, once, never before. */
  @Test fun openedFromInstoWithoutAnAnswerOpensOnceAfterTheLimit() {
    val manager = manager()
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch(mp) { launched += it }
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS)
    assertTrue("not before the limit", launched.isEmpty())
    service.status = AccessibilityStatus(false, false)
    clock.advance(BankingModeManager.VERIFY_STEP_MS)
    assertEquals(listOf(true), launched)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    service.answer()
    assertEquals(listOf(true), launched)
  }

  @Test fun openedFromInstoWhileTheLauncherAlreadyStartedTheSamePauseWaitsForIt() {
    val manager = manager()
    manager.onAppInFront(mp)
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch(mp) { launched += it }
    assertEquals(1, service.calls.size)
    assertTrue(launched.isEmpty())
    androidDisables()
    assertEquals(listOf(true), launched)
  }

  @Test fun anOrdinaryAppOrAnAlreadyPausedServiceOpensAtOnce() {
    val manager = manager()
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch("com.spotify.music") { launched += it }
    assertEquals(listOf(false), launched)
    inMercadoPago(manager)
    manager.beforeLaunch(bank2) { launched += it }
    assertEquals(listOf(false, true), launched)
    assertEquals(bank2, storage.record?.app)
  }

  @Test fun aFailedPauseStillOpensTheAppAndIsNotRetriedInALoop() {
    val manager = manager()
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch(mp) { launched += it }
    service.answer(called = false)
    assertEquals(listOf(false), launched)
    assertEquals(BankingPhase.ERROR, storage.record?.phase)
    clock.advance(10_000L)
    manager.onAppInFront(mp)
    manager.beforeLaunch(mp) { launched += it }
    assertEquals(0, service.calls.size)
    assertEquals(listOf(false, false), launched)
  }

  @Test fun theLaunchWaitsAtMostTheDeactivationLimit() {
    val manager = manager()
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch(mp) { launched += it }
    service.answer(androidDisables = false) // Android keeps it listed
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS)
    assertEquals(listOf(false), launched)
    assertEquals(BankingPhase.ERROR, storage.record?.phase)
  }

  @Test fun switchingBetweenBankingAppsKeepsThePause() {
    val manager = inMercadoPago(manager())
    foreground.sample = ForegroundSample.Bank(bank2)
    clock.advance(BankingModePolicy.AUTO_CHECK_MS)
    manager.checkForeground()
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(bank2, storage.record?.app)
  }

  @Test fun moreThanTwoMinutesInTheBankKeepTheServiceOff() {
    val manager = inMercadoPago(manager())
    repeat(30) {
      clock.advance(BankingModePolicy.AUTO_CHECK_MS)
      manager.checkForeground()
    }
    manager.expire(null) // a boot, a clock change or a stray alarm
    assertTrue(clock.now - storage.record!!.startedAt > 10 * 60_000L)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(BankingButton.AUTO, manager.state.value.button)
    assertEquals(AccessibilityStatus(false, false), service.status)
  }

  @Test fun leavingTheBankEndsTheSessionAfterTheWaitButTheServiceStaysOff() {
    val manager = inMercadoPago(manager())
    foreground.sample = ForegroundSample.Other(clock.now)
    manager.checkForeground()
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(clock.now + BankingModePolicy.AUTO_CHECK_MS, alarms.check)
    clock.advance(30_000L)
    manager.checkForeground()
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(BankingButton.AUTO_ENDED, manager.state.value.button)
    assertNull("no more looks once it ended", alarms.check)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, notices.shown?.phase)
    // Android lets only the person turn it back on: the tap takes them to its page.
    assertTrue(manager.tap().openSettings)
    assertEquals(BankingPhase.REACTIVATING, storage.record?.phase)
  }

  @Test fun aQuickTripToRecentsOrTheLockScreenDoesNotEndIt() {
    val manager = inMercadoPago(manager())
    foreground.sample = ForegroundSample.Other(clock.now)
    manager.checkForeground()
    clock.advance(10_000L)
    foreground.sample = ForegroundSample.Bank(mp)
    manager.checkForeground()
    assertNull(storage.record?.leftAt)
    foreground.sample = ForegroundSample.Unchanged // locked in the bank
    clock.advance(30 * 60_000L)
    manager.checkForeground()
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
  }

  @Test fun manualAndAutomaticTogether() {
    val manager = manager()
    // Manual first: Insto then opens Mercado Pago. No second disable; the timer no longer ends it.
    manager.tap()
    androidDisables()
    assertEquals(BankingTrigger.MANUAL, storage.record?.trigger)
    assertNotNull(alarms.at)
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch(mp) { launched += it }
    assertEquals(listOf(true), launched)
    assertEquals(0, service.calls.size)
    assertEquals(BankingTrigger.AUTO, storage.record?.trigger)
    assertNull(alarms.at)
  }

  @Test fun theManualTimerDoesNotInterruptABankOpenedFromTheLauncherDuringIt() {
    val manager = manager()
    manager.tap()
    androidDisables()
    val id = storage.record!!.id
    // The service is off, so only the usage events know Mercado Pago came to the front.
    foreground.sample = ForegroundSample.Bank(mp)
    clock.advance(BankingModePolicy.PAUSE_MS)
    manager.expire(id)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(BankingTrigger.AUTO, storage.record?.trigger)
    assertNotNull(alarms.check)
    // Without a bank in front the manual timer ends as always.
    val other = BankingModeManager(FakeBankingStorage().also { it.record = storage.record!!.copy(trigger = BankingTrigger.MANUAL, app = null) },
      service, FakeBankingAlarms(), FakeBankingNotices(), { clock.now }, clock, autoConfig = { config },
      foreground = FakeBankingForeground(sample = ForegroundSample.Other(0L)))
    assertEquals(BankingButton.EXPIRED, other.expire(null).button)
  }

  @Test fun withoutUsageAccessThePauseStaysUntilThePersonEndsIt() {
    foreground.available = false
    val manager = inMercadoPago(manager())
    assertNull("no looks without usage access", alarms.check)
    clock.advance(60 * 60_000L)
    manager.refresh()
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    // The manual timer is unchanged by it.
    assertNull(alarms.at)
  }

  @Test fun withTheServiceOffOrNotConnectedNothingIsPausedAndTheAppOpens() {
    service.status = AccessibilityStatus(false, false)
    val manager = manager()
    val launched = mutableListOf<Boolean>()
    manager.beforeLaunch(mp) { launched += it }
    assertEquals(listOf(true), launched)
    assertNull(storage.record)
    service.status = AccessibilityStatus(true, false)
    manager.beforeLaunch(mp) { launched += it }
    assertEquals(listOf(true, false), launched)
    assertTrue(service.calls.isEmpty())
  }

  @Test fun theServiceBackEndsTheAutomaticPauseAndTheNextBankWindowStartsAnother() {
    val manager = inMercadoPago(manager())
    service.status = AccessibilityStatus(true, true)
    assertTrue(manager.onServiceConnected())
    assertNull(storage.record)
    assertNull(alarms.check)
    assertNull(notices.shown)
    assertEquals(BankingButton.AVAILABLE, manager.state.value.button)
    assertTrue(manager.onAppInFront(mp))
    assertEquals(1, service.calls.size)
  }

  @Test fun aProcessDeathKeepsTheAutomaticPauseAndItsLooks() {
    inMercadoPago(manager())
    alarms.check = null
    val reborn = manager()
    reborn.expire(null) // the receiver after a boot
    assertEquals(BankingButton.AUTO, reborn.state.value.button)
    assertNotNull(alarms.check)
  }
}
