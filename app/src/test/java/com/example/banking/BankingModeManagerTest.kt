package com.example.banking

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
 * [BankingModeManager] on fakes: storage, the service, the alarm, the notification, the wall clock and the checks
 * after `disableSelf()` on virtual time. Nothing here needs Android or Robolectric.
 */
class BankingModeManagerTest {
  private val storage = FakeBankingStorage()
  private val service = FakeBankingService().also { it.storage = storage }
  private val alarms = FakeBankingAlarms()
  private val notices = FakeBankingNotices()
  private val clock = VirtualBankingClock()
  private var ids = 0
  private val failures = mutableListOf<Throwable>()

  private fun manager(store: FakeBankingStorage = storage) = BankingModeManager(store, service, alarms, notices, { clock.now }, clock,
    newId = { "p${++ids}" }, swallowed = { failures += it })

  @Test fun startPersistsReleasesThenDisablesAndPausesOnceAndroidConfirms() {
    val manager = manager()
    val order = mutableListOf<String>()
    manager.addReleaser { order += "released:${storage.record?.phase}" }
    assertEquals(BankingButton.AVAILABLE, manager.refresh().button)

    val result = manager.tap()
    assertFalse(result.openSettings)
    assertNull(result.message)
    // Persisted before anything else; every screen let go before the service was asked.
    assertEquals(listOf("released:DEACTIVATING"), order)
    assertEquals(BankingPhase.DEACTIVATING, service.phaseAtCall)
    assertEquals(BankingButton.DEACTIVATING, manager.state.value.button)

    service.answer()
    clock.advance(BankingModeManager.VERIFY_STEP_MS)
    val paused = storage.record!!
    assertEquals(BankingPhase.PAUSED, paused.phase)
    assertEquals(clock.now - BankingModeManager.VERIFY_STEP_MS + BankingModePolicy.PAUSE_MS, paused.expiresAt)
    assertEquals("p1" to paused.expiresAt, alarms.at)
    assertEquals(paused, notices.shown)
    assertEquals(BankingButton.PAUSED, manager.state.value.button)
    // The watchdog for an answer that never comes ends without touching a pause that was answered.
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS)
    assertEquals(paused, storage.record)
    assertEquals(0, clock.pending)
  }

  /**
   * The instance accepted the request and died before answering: after the deactivation limit the pause settles from
   * what Android says, and a banking app Insto was about to open is launched instead of waiting forever.
   */
  @Test fun anAnswerThatNeverComesStillSettlesThePauseAndItsWaitingLaunch() {
    val manager = manager()
    manager.start()
    assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
    // Android removed the service without the instance ever calling back.
    service.status = AccessibilityStatus(false, false)
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS + BankingModeManager.VERIFY_STEP_MS)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(0, clock.pending)
    // A late answer changes nothing.
    service.answer()
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
  }

  @Test fun anAnswerThatNeverComesWithTheServiceStillOnIsAnError() {
    val manager = manager()
    manager.start()
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS + BankingModeManager.VERIFY_STEP_MS)
    assertEquals(BankingPhase.ERROR, storage.record?.phase)
    assertEquals(BankingError.DISABLE_FAILED, storage.record?.error)
  }

  @Test fun repeatedTapsWhileDeactivatingOrPausedStartNothingNew() {
    val manager = manager()
    manager.tap()
    manager.tap()
    manager.start()
    assertEquals(1, service.calls.size)
    service.answer()
    clock.advance(1_000)
    // Paused: a tap is now «Reactivar», never a second pause.
    val tap = manager.tap()
    assertTrue(tap.openSettings)
    assertEquals(BankingPhase.REACTIVATING, storage.record?.phase)
    assertEquals(0, service.calls.size)
  }

  @Test fun simultaneousTapsFromManyThreadsAskAndroidOnce() {
    val manager = manager()
    val pool = Executors.newFixedThreadPool(8)
    val gate = CountDownLatch(1)
    repeat(16) { pool.submit { gate.await(); manager.start() } }
    gate.countDown()
    pool.shutdown()
    assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
    assertEquals(1, service.calls.size)
    assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
  }

  @Test fun aServiceAlreadyOffOrNotConnectedIsExplainedAndNothingIsStored() {
    service.status = AccessibilityStatus(false, false)
    val manager = manager()
    assertEquals(BankingButton.SERVICE_OFF, manager.refresh().button)
    assertNotNull(manager.tap().message)
    service.status = AccessibilityStatus(true, false)
    assertEquals(BankingButton.NOT_CONNECTED, manager.refresh().button)
    assertNotNull(manager.start().message)
    assertNull(storage.record)
    assertEquals(0, service.calls.size)
  }

  @Test fun anInstanceGoneBeforeTheCallOrARefusedCallIsAnError() {
    val manager = manager()
    manager.start()
    service.answer(called = false)
    assertEquals(BankingPhase.ERROR, storage.record?.phase)
    assertEquals(BankingButton.ERROR, manager.state.value.button)
    assertNull(alarms.at)
    assertNull(notices.shown)
    // Read by a tap: back to what Android says, and a new pause can start.
    manager.tap()
    assertNull(storage.record)
    assertEquals(BankingButton.AVAILABLE, manager.state.value.button)
    manager.tap()
    assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
  }

  @Test fun androidKeepingTheServiceOnIsAnErrorAfterTheLimit() {
    val manager = manager()
    manager.start()
    service.answer(called = true, androidDisables = false)
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS - 500)
    assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
    clock.advance(1_000)
    assertEquals(BankingPhase.ERROR, storage.record?.phase)
    assertEquals(BankingError.DISABLE_FAILED, storage.record?.error)
    assertEquals(0, clock.pending)
  }

  @Test fun aStorageFailureNeverAsksAndroid() {
    storage.failWrites = true
    val result = manager().start()
    assertNotNull(result.message)
    assertEquals(0, service.calls.size)
    assertEquals(1, failures.size)
  }

  @Test fun theEndUpdatesTheNoticeOnceAndDuplicatedOrStaleAlarmsChangeNothing() {
    val manager = paused()
    val id = storage.record!!.id
    clock.advance(60_000)
    manager.expire(id) // early: the end is still ahead
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    clock.advance(60_000)
    manager.expire(id)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, notices.shown?.phase)
    assertNull(alarms.at)
    assertEquals(BankingButton.EXPIRED, manager.state.value.button)
    val writes = storage.writes
    manager.expire(id)
    manager.expire("old-pause")
    assertEquals(writes, storage.writes)
    // Still disabled: the service is never turned back on by Insto.
    assertEquals(AccessibilityStatus(false, false), service.status)
  }

  @Test fun plusTwoMinutesMovesTheEndAndTheAlarm() {
    val manager = paused()
    val end = storage.record!!.expiresAt
    assertTrue(manager.extend())
    assertEquals(end + BankingModePolicy.EXTEND_MS, storage.record?.expiresAt)
    assertEquals(end + BankingModePolicy.EXTEND_MS, alarms.at?.second)
    clock.advance(10 * 60_000)
    manager.expire(null)
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
    assertTrue(manager.extend())
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(clock.now + BankingModePolicy.EXTEND_MS, alarms.at?.second)
  }

  @Test fun reactivationIsConfirmedByTheConnectionAndClearsAlarmAndNotice() {
    val manager = paused()
    assertTrue(manager.tap().openSettings)
    assertEquals(BankingButton.REACTIVATING, manager.state.value.button)
    // Android lists it again; the instance is not connected yet: still reactivating.
    service.status = AccessibilityStatus(true, false)
    clock.advance(10_000)
    assertEquals(BankingButton.REACTIVATING, manager.refresh().button)
    service.status = AccessibilityStatus(true, true)
    assertTrue(manager.onServiceConnected())
    assertNull(storage.record)
    assertNull(alarms.at)
    assertNull(notices.shown)
    assertEquals(BankingButton.AVAILABLE, manager.state.value.button)
    // A normal connection later is not a reactivation.
    assertFalse(manager.onServiceConnected())
  }

  @Test fun anEarlyManualReactivationEndsThePauseAtTheNextCheck() {
    val manager = paused()
    clock.advance(30_000)
    service.status = AccessibilityStatus(true, true)
    assertEquals(BankingButton.AVAILABLE, manager.refresh().button)
    assertNull(storage.record)
    assertNull(alarms.at)
    assertNull(notices.shown)
  }

  @Test fun aNewProcessRecoversThePauseFromStorage() {
    paused()
    val end = storage.record!!.expiresAt
    alarms.at = null // a reboot clears the system's alarms
    notices.shown = null
    val revived = manager()
    revived.expire(null) // BOOT_COMPLETED
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertEquals(end, alarms.at?.second)
    assertNotNull(notices.shown)
    // The clock moved past the end while the phone was off.
    clock.now = end + 1
    revived.expire(null) // TIME_SET
    assertEquals(BankingPhase.AWAITING_REACTIVATION, storage.record?.phase)
  }

  @Test fun aProcessDeathWhileDeactivatingIsResolvedByAndroidsState() {
    val manager = manager()
    manager.start()
    // The process dies here: no answer ever comes. Android did disable the service.
    service.status = AccessibilityStatus(false, false)
    assertEquals(BankingPhase.PAUSED, manager().refresh().record?.phase)
  }

  @Test fun disabledNotificationsStillPauseAndSaySo() {
    notices.allowedValue = false
    val manager = manager()
    val result = manager.start()
    assertEquals(BankingModeText.NOTIFICATIONS_OFF, result.message)
    service.answer()
    clock.advance(BankingModeManager.VERIFY_STEP_MS)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    assertNotNull(alarms.at)
  }

  @Test fun aFailingReleaserDoesNotStopThePause() {
    val manager = manager()
    manager.addReleaser { error("panel already gone") }
    val second = mutableListOf<Int>()
    manager.addReleaser { second += 1 }
    manager.start()
    assertEquals(listOf(1), second)
    assertEquals(1, service.calls.size)
    assertEquals(1, failures.size)
  }

  @Test fun aReconnectionWhileDeactivatingIsAnInterruptionNotAPause() {
    val manager = manager()
    manager.start()
    assertTrue(manager.onServiceConnected())
    assertEquals(BankingError.INTERRUPTED, storage.record?.error)
    // The late answer of the old instance changes nothing.
    service.answer()
    clock.advance(BankingModePolicy.DEACTIVATE_TIMEOUT_MS)
    assertEquals(BankingPhase.ERROR, storage.record?.phase)
    assertNull(alarms.at)
  }

  private fun paused(): BankingModeManager {
    val manager = manager()
    manager.start()
    service.answer()
    clock.advance(BankingModeManager.VERIFY_STEP_MS)
    assertEquals(BankingPhase.PAUSED, storage.record?.phase)
    return manager
  }
}
