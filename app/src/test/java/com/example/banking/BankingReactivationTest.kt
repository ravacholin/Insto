package com.example.banking

import com.example.phone.HealthCode
import com.example.phone.bankingReactivation
import com.example.ui.HealthFix
import com.example.ui.HealthFixes
import com.example.ui.screens.BankingModeSettingsText
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Insto turning its own accessibility service back on after Modo banco, on fakes and virtual time: who may ask, the
 * look at the app in front, the attempt and its one retry, and everything that must leave the service off.
 */
class BankingReactivationTest {
  private val mp = BankingAutoConfig.MERCADO_PAGO
  private val grace = 30_000L
  private val storage = FakeBankingStorage()
  private val service = FakeBankingService().also { it.storage = storage; it.permission = true }
  private val alarms = FakeBankingAlarms()
  private val notices = FakeBankingNotices()
  private val clock = VirtualBankingClock()
  private val foreground = FakeBankingForeground()
  private var config = BankingAutoConfig(true, setOf(mp), grace)
  private var ids = 0
  private val failures = mutableListOf<Throwable>()
  private val log = object : BankingReactivationLog {
    val notes = mutableListOf<BankingReactivation>()
    override fun last() = notes.lastOrNull()
    override fun note(value: BankingReactivation) { notes += value }
  }

  private fun manager(delays: BankingDelays = clock) = BankingModeManager(storage, service, alarms, notices, { clock.now }, delays,
    newId = { "p${++ids}" }, swallowed = { failures += it }, autoConfig = { config }, foreground = foreground, log = log)

  private fun androidDisables() {
    service.answer()
    clock.advance(BankingModeManager.VERIFY_STEP_MS)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
  }

  private fun inBank(manager: BankingModeManager = manager()): BankingModeManager {
    foreground.sample = ForegroundSample.Bank(mp)
    manager.onAppInFront(mp)
    androidDisables()
    return manager
  }

  private fun manual(manager: BankingModeManager = manager()): BankingModeManager {
    foreground.sample = ForegroundSample.Unchanged
    manager.tap()
    androidDisables()
    return manager
  }

  private fun leave(manager: BankingModeManager) {
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = clock.now - 1)
    manager.checkForeground()
    clock.advance(grace)
    manager.checkForeground()
  }

  private fun androidConnects(manager: BankingModeManager): Boolean {
    service.status = AccessibilityStatus(true, true)
    return manager.onServiceConnected()
  }

  // Who and when

  @Test fun leavingTheBankTurnsItBackOnAfterTheWaitAndEndsOnlyWithTheConnection() {
    val manager = inBank()
    assertTrue("the notice promises it", notices.alone)
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = clock.now - 1)
    manager.checkForeground()
    assertEquals("not before the wait", 0, service.enables)
    clock.advance(grace)
    manager.checkForeground()
    assertEquals(1, service.enables)
    assertEquals("persisted before the write", 1, service.recordAtEnable?.attempt?.number)
    // Written is not done: the pause is still there, and its limit survives the process.
    assertEquals(BankingPhase.REACTIVATING, storage.record?.phase)
    assertEquals(BankingButton.REACTIVATING, manager.state.value.button)
    assertEquals(clock.now + BankingModePolicy.RECONNECT_TIMEOUT_MS, alarms.check)
    assertTrue(log.notes.isEmpty())

    clock.advance(800)
    assertTrue("what was armed before the pause is dropped", androidConnects(manager))
    assertNull(storage.record)
    assertNull(notices.shown)
    assertNull(alarms.check)
    assertEquals(BankingReactivation(clock.now, BankingReactivationResult.CONFIRMED, 800L), manager.lastReactivation.value)
    clock.advance(60_000)
    assertEquals(1, service.enables)
    assertNull(storage.record)
  }

  @Test fun withoutThePermissionEverythingIsAsBefore() {
    service.permission = false
    val manager = inBank()
    assertFalse(notices.alone)
    leave(manager)
    manager.onMainOpened()
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertTrue(manager.tap().openSettings)
    assertEquals(BankingPhase.REACTIVATING, storage.record?.phase)
    assertEquals(0, service.enables)
    // Turned on by hand: no result of Insto's, and a bank in front waits for its next window, as always.
    foreground.sample = ForegroundSample.Bank(mp)
    androidConnects(manager)
    assertNull(storage.record)
    assertTrue(log.notes.isEmpty())
  }

  @Test fun thePermissionIsAskedEachTime() {
    val manager = inBank()
    service.permission = false
    leave(manager)
    assertEquals(0, service.enables)
    service.permission = true
    manager.refresh()
    assertEquals(1, service.enables)
  }

  @Test fun theManualPauseComesBackWhenItsTimerEnds() {
    val manager = manual()
    clock.advance(BankingModePolicy.PAUSE_MS)
    manager.expire("another pause")
    manager.expire(storage.record!!.id)
    assertEquals(1, service.enables)
    assertEquals(BankingPhase.REACTIVATING, storage.record?.phase)
  }

  @Test fun theManualTimerWithABankInFrontWaitsUntilItIsLeftEvenWithTheAutomaticModeOff() {
    config = config.copy(enabled = false)
    val manager = manual()
    foreground.sample = ForegroundSample.Bank(mp)
    clock.advance(BankingModePolicy.PAUSE_MS)
    manager.expire(storage.record!!.id)
    assertEquals(0, service.enables)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertNotNull("someone keeps looking", alarms.check)
    leave(manager)
    assertEquals(1, service.enables)
  }

  @Test fun theSwitchOffLeavesOnlyThePersonsTap() {
    config = config.copy(reactivate = false)
    val manager = inBank()
    assertFalse(notices.alone)
    leave(manager)
    manager.onMainOpened()
    assertEquals(0, service.enables)
    assertEquals(BankingTapResult(), manager.tap())
    assertEquals(1, service.enables)
  }

  @Test fun withoutUsageAccessOnlyThePersonsTapWorks() {
    foreground.available = false
    val manager = manual()
    clock.advance(BankingModePolicy.PAUSE_MS)
    manager.expire(null)
    manager.onMainOpened()
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(0, service.enables)
    assertEquals(BankingTapResult(), manager.reactivate())
    assertEquals(1, service.enables)
    assertNotNull("the attempt has its limit all the same", alarms.check)
  }

  @Test fun openingInstoMainDoesNotWait() {
    val manager = inBank()
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = clock.now - 1)
    manager.refresh() // the panel, or the key redrawn: they wait
    assertEquals(0, service.enables)
    manager.onMainOpened()
    assertEquals(1, service.enables)
  }

  @Test fun openingInstoMainLooksOnceMoreWhenTheBankStillSeemsInFront() {
    val manager = inBank()
    manager.onMainOpened()
    assertEquals(0, service.enables)
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = clock.now - 1)
    clock.advance(BankingModeManager.MAIN_LOOK_AGAIN_MS)
    assertEquals(1, service.enables)
  }

  @Test fun instoMainBeforeTheBankWasOpenedKeepsThePause() {
    // The money key in Insto Main, home, and Insto Main again.
    var manager = manual()
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = storage.record!!.startedAt - 60_000)
    manager.onMainOpened()
    assertEquals(0, service.enables)
    // The same pause, with the bank visited in between.
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = storage.record!!.startedAt + 10)
    manager.onMainOpened()
    assertEquals(1, service.enables)

    // Insto asked to open the bank, which is still on its way.
    storage.record = null
    service.status = AccessibilityStatus(true, true)
    manager = manager()
    manager.beforeLaunch(mp) {}
    androidDisables()
    foreground.sample = ForegroundSample.Other(clock.now)
    manager.onMainOpened()
    assertEquals(1, service.enables)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
  }

  // The bank in front

  @Test fun theLookBeforeWritingKeepsThePauseEvenForATap() {
    val manager = inBank()
    val tap = manager.tap()
    assertEquals(BankingModeText.STILL_IN_BANK, tap.message)
    assertFalse(tap.openSettings)
    assertEquals(0, service.enables)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    // Left, the pause over and nothing written yet; then back in the bank, which the service cannot see.
    service.permission = false
    leave(manager)
    service.permission = true
    foreground.sample = ForegroundSample.Bank(mp)
    manager.refresh()
    assertEquals(0, service.enables)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    leave(manager)
    assertEquals(1, service.enables)
  }

  @Test fun aBankOpenedLongAgoIsStillFound() {
    val manager = manual()
    val start = storage.record!!.startedAt
    repeat(10) { clock.advance(60_000); manager.extend() }
    clock.advance(30 * 60_000L)
    manager.expire(null)
    assertEquals("the whole pause is looked at, not the last minutes", start - BankingModePolicy.LOOKBACK_MS, foreground.from)
  }

  @Test fun reconnectingWithABankInFrontPausesAgain() {
    val manager = inBank()
    leave(manager)
    foreground.sample = ForegroundSample.Bank(mp)
    assertTrue(androidConnects(manager))
    assertEquals(1, service.calls.size)
    assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
    assertEquals(BankingTrigger.AUTO, storage.record?.trigger)
    androidDisables()
    leave(manager)
    assertEquals("a new pause has its own attempt", 2, service.enables)
  }

  // The attempt

  @Test fun noConnectionGetsOneRetryAndThenTheWayByHand() {
    val manager = inBank()
    leave(manager)
    clock.advance(BankingModePolicy.RECONNECT_TIMEOUT_MS)
    assertEquals(2, service.enables)
    assertEquals(BankingPhase.REACTIVATING, storage.record?.phase)
    clock.advance(BankingModePolicy.RECONNECT_TIMEOUT_MS)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, notices.shown?.phase)
    assertFalse(notices.alone)
    assertEquals(BankingReactivationResult.NOT_CONNECTED, manager.lastReactivation.value?.result)
    // No loop: not by time, not by a screen, not by Insto Main; still listed, it does not go back to «reactivating».
    repeat(5) { clock.advance(60_000); manager.refresh(); manager.onMainOpened(); manager.expire(null) }
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(2, service.enables)
    assertEquals(1, log.notes.size)
    // A tap takes the person to Android's page.
    assertTrue(manager.tap().openSettings)
    assertEquals(2, service.enables)
  }

  @Test fun aConnectionAtTheRetryConfirmsIt() {
    val manager = inBank()
    leave(manager)
    clock.advance(BankingModePolicy.RECONNECT_TIMEOUT_MS + 500)
    androidConnects(manager)
    assertEquals(BankingReactivation(clock.now, BankingReactivationResult.CONFIRMED, 10_500L), log.last())
    clock.advance(60_000)
    assertEquals(2, service.enables)
    assertNull(storage.record)
  }

  @Test fun aLateConnectionStillEndsThePause() {
    val manager = inBank()
    leave(manager)
    clock.advance(25_000)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertTrue(androidConnects(manager))
    assertNull(storage.record)
    assertNull(notices.shown)
    assertEquals(BankingReactivationResult.CONFIRMED, log.last()?.result)
  }

  @Test fun aRefusedWriteGoesStraightToTheWayByHand() {
    service.acceptsWrite = false
    val manager = manual()
    val tap = manager.tap()
    assertTrue(tap.openSettings)
    assertEquals(BankingReactivationResult.REJECTED, log.last()?.result)
    clock.advance(5 * 60_000L)
    manager.refresh()
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(1, service.enables)
  }

  @Test fun aStoreThatFailsNeverWritesAndroidsList() {
    val manager = inBank()
    storage.failWrites = true
    leave(manager)
    assertEquals(0, service.enables)
  }

  @Test fun theBankBackBeforeTheRetryStopsIt() {
    val manager = inBank()
    service.listsAfterWrite = false
    leave(manager)
    foreground.sample = ForegroundSample.Bank(mp)
    clock.advance(BankingModePolicy.RECONNECT_TIMEOUT_MS)
    assertEquals(1, service.enables)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(BankingTrigger.AUTO, storage.record?.trigger)
  }

  @Test fun simultaneousTapsWriteOnce() {
    // The pool's threads must not share the virtual clock's queue: the attempt's limit is not under test here.
    val manager = manual(manager())
    val racing = manager(delays = { _, _ -> })
    val pool = Executors.newFixedThreadPool(8)
    val gate = CountDownLatch(1)
    val results = java.util.concurrent.ConcurrentLinkedQueue<BankingTapResult>()
    repeat(16) { i -> pool.submit { gate.await(); if (i % 4 == 0) racing.refresh() else results += racing.reactivate() } }
    gate.countDown()
    pool.shutdown()
    assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
    assertEquals(1, service.enables)
    assertEquals(12, results.size)
    assertTrue(results.all { it == BankingTapResult() })
    assertEquals(BankingButton.REACTIVATING, manager.refresh().button)
  }

  // Process death, reboot, clock

  @Test fun aProcessDeathDuringTheAttemptIsFinishedByTheAlarm() {
    val dead = mutableListOf<() -> Unit>()
    val manager = inBank(manager())
    foreground.sample = ForegroundSample.Other(clock.now, bankAt = clock.now - 1)
    manager.checkForeground()
    clock.now += grace
    // The process that starts the attempt never runs its timer.
    manager(delays = { _, block -> dead += block }).checkForeground()
    assertEquals(1, service.enables)
    val reborn = manager()
    reborn.checkForeground() // too early: nothing repeated
    assertEquals(1, service.enables)
    clock.now = alarms.check!!
    reborn.checkForeground()
    assertEquals(2, service.enables)
    clock.now += BankingModePolicy.RECONNECT_TIMEOUT_MS
    manager().expire(null) // a boot
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(2, service.enables)
    dead.forEach { it() } // the old timers, late
    assertEquals(2, service.enables)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
  }

  @Test fun aProcessDeathDuringThePauseStillTurnsItBackOn() {
    inBank()
    storage.record = BankingRecord.parse(storage.record!!.json())
    leave(manager())
    assertEquals(1, service.enables)
    assertEquals(storage.record, BankingRecord.parse(storage.record!!.json()))
  }

  @Test fun theClockMovedBackDoesNotLeaveTheAttemptWaiting() {
    val manager = manual()
    manager.reactivate()
    clock.now -= 3_600_000L
    manager.expire(null) // TIME_SET
    assertEquals(2, service.enables)
    clock.now -= 3_600_000L
    manager.expire(null)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(2, service.enables)
  }

  // Only Insto's own pause

  @Test fun accessibilityTurnedOffByThePersonIsNeverTurnedOn() {
    // No pause at all.
    service.status = AccessibilityStatus(false, false)
    val manager = manager()
    manager.refresh()
    manager.onMainOpened()
    assertTrue("the button of Ajustes opens Android's page", manager.reactivate().openSettings)
    assertEquals(0, service.enables)

    // Turned off in the very moment of a pause: `disableSelf()` was never called.
    service.status = AccessibilityStatus(true, true)
    foreground.sample = ForegroundSample.Bank(mp)
    manager.onAppInFront(mp)
    service.status = AccessibilityStatus(false, false)
    service.answer(called = false)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    leave(manager)
    assertTrue(manager.tap().openSettings)
    assertEquals(0, service.enables)
  }

  @Test fun aPauseNobodyConfirmedIsNotInstos() {
    val manager = manager()
    foreground.sample = ForegroundSample.Bank(mp)
    manager.onAppInFront(mp)
    service.status = AccessibilityStatus(false, false)
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS + BankingModeManager.VERIFY_STEP_MS)
    leave(manager)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(0, service.enables)
    // Nor is one kept by a version that did not say so.
    val old = BankingRecord.parse("""{"id":"x","phase":"AWAITING_REACTIVATION","startedAt":1,"expiresAt":2,"updatedAt":3}""")!!
    assertFalse(BankingModePolicy.reactivatable(old))
  }

  @Test fun turningItOffAfterInstosWriteIsRespected() {
    val manager = inBank()
    leave(manager)
    service.status = AccessibilityStatus(false, false)
    clock.advance(BankingModePolicy.RECONNECT_TIMEOUT_MS)
    assertEquals(1, service.enables)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(BankingReactivationResult.TURNED_OFF, log.last()?.result)
    manager.onMainOpened()
    assertTrue(manager.tap().openSettings)
    assertEquals(1, service.enables)
  }

  @Test fun turnedOnAndOffByHandDuringThePauseBelongsToThePerson() {
    val manager = inBank()
    service.status = AccessibilityStatus(true, false)
    manager.refresh()
    service.status = AccessibilityStatus(false, false)
    clock.advance(BankingModePolicy.REACTIVATION_GRACE_MS + 1)
    manager.refresh()
    leave(manager)
    assertEquals(0, service.enables)
  }

  @Test fun askingToOpenTheBankNeverReactivates() {
    val manager = inBank()
    service.permission = false
    leave(manager)
    service.permission = true
    manager.beforeLaunch(mp) {}
    manager.onAppInFront(mp)
    assertEquals(0, service.enables)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
  }

  // «Probar»

  @Test fun theTestPausesAndComesBackOnItsOwnPath() {
    config = config.copy(reactivate = false)
    foreground.available = false
    val manager = manager()
    val since = clock.now
    assertNull(manager.test().message)
    assertTrue(BankingModeSettingsText.test(since, manager.state.value, manager.lastReactivation.value).startsWith("Probando"))
    service.answer()
    assertEquals(1, service.enables)
    clock.advance(1_200)
    androidConnects(manager)
    assertEquals("Resultado de la prueba: Android la reconectó en 1,2 segundos.",
      BankingModeSettingsText.test(since, manager.state.value, manager.lastReactivation.value))
    assertNull(storage.record)
  }

  @Test fun theTestNeedsThePermission() {
    service.permission = false
    assertEquals(BankingModeText.PERMISSION_MISSING, manager().test().message)
    assertNull(storage.record)
  }

  // Android's list and the texts

  @Test fun androidsListKeepsEveryOtherService() {
    val insto = "com.aistudio.pingassist.qvrtkm/com.example.assist.PingAutoSendAccessibilityService"
    assertEquals(insto, EnabledServices.with(null, insto))
    assertEquals(insto, EnabledServices.with("", insto))
    val others = "com.google.android.marvin.talkback/.TalkBackService:a.b/a.b.C:a.b/a.b.C"
    assertEquals("$others:$insto", EnabledServices.with(others, insto))
    assertEquals("a.b/a.b.C:$insto", EnabledServices.with("a.b/a.b.C:", insto))
    // Already there, once or more, first or last: nothing changes.
    for (list in listOf("$insto:$others", "$others:$insto", "$insto:$insto")) assertEquals(list, EnabledServices.with(list, insto))
    assertEquals("a.b/.C", EnabledServices.with("a.b/.C", "a.b/a.b.C"))
  }

  @Test fun theTextsSayWhatIsGranted() {
    val record = BankingRecord("a", BankingPhase.PAUSED, 0, 0, 0, trigger = BankingTrigger.AUTO, own = true)
    assertEquals(BankingModeText.AUTO_PAUSED, BankingModeText.notice(record, 1, alone = false))
    assertEquals(BankingModeText.AUTO_PAUSED_ALONE, BankingModeText.notice(record, 1, alone = true))
    // Over and not on its way back: it always says what to do, whatever is granted.
    assertEquals(BankingModeText.AUTO_ENDED,
      BankingModeText.notice(record.copy(phase = BankingPhase.AWAITING_REACTIVATION), 1, alone = true))
    assertEquals("pm grant a.b android.permission.WRITE_SECURE_SETTINGS", BankingModeSettingsText.grant("a.b"))
    assertTrue(BankingModeSettingsText.exit(false, true, true).contains("falta el permiso"))
    assertTrue(BankingModeSettingsText.exit(true, true, true).contains("Insto reactiva su accesibilidad"))
    assertTrue(BankingModeSettingsText.exit(true, true, false).contains("tocá"))
    assertTrue(BankingAutoConfig.from(null, null, null).reactivate)
  }

  @Test fun theHealthCheckIsOptional() {
    assertEquals(HealthCode.DISABLED, bankingReactivation(permission = false, switch = true, usageAccess = true).code)
    assertEquals(HealthCode.PREFLIGHT, bankingReactivation(permission = true, switch = true, usageAccess = true).code)
    val limited = bankingReactivation(permission = true, switch = true, usageAccess = false).code
    for (code in listOf(HealthCode.DISABLED, limited)) {
      assertFalse(code.state.isProblem)
      assertEquals("banking", (HealthFixes.fixFor("system.banking_reactivation", code) as HealthFix.Section).key)
    }
  }
}
