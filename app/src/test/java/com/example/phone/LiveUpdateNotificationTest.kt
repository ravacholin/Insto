package com.example.phone

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.example.clock.LocalClockController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33, 35, 36])
class LiveUpdateNotificationTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val manager get() = app.getSystemService(NotificationManager::class.java)

  @Test fun theOngoingNotificationFollowsTheTimer() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    LocalClockController.startTimer(app, 120, "Pasta")
    LocalClockController.startTimer(app, 240, "Arroz")
    val first = LocalClockController.timers(app).first { it.label == "Pasta" }.id

    val running = checkNotNull(published())
    assertEquals(LiveUpdatePlan.Status.OK, LiveUpdates.status(app))
    assertTrue(running.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertTrue(running.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(running.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
    assertEquals(3, running.actions.size)

    control(TimerOp.ADD, first, seconds = 60)
    val extended = checkNotNull(published())
    assertTrue(extended.`when` > running.`when`)

    LocalClockController.control(app, PhoneCommand.TimerControl(TimerOp.CANCEL, label = "Arroz"))
    control(TimerOp.PAUSE, first)
    val paused = checkNotNull(published())
    assertFalse(paused.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertEquals(2, paused.actions.size)

    control(TimerOp.RESUME, first)
    assertTrue(checkNotNull(published()).extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))

    control(TimerOp.CANCEL, first)
    assertNull(published())
  }

  @Test
  @Config(sdk = [35, 36])
  fun grantingNotificationPermissionPublishesAnExistingTimer() {
    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    LocalClockController.startTimer(app, 120, "Pasta")
    assertNull(published())
    assertEquals(LiveUpdatePlan.Status.APP_BLOCKED, LiveUpdates.status(app))

    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    assertNotNull(published())
  }

  @Test fun theStopwatchHasItsOwnOngoingNotification() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    LocalClockController.stopwatch(app, StopwatchOp.START, confirmed = false)
    LocalClockController.startTimer(app, 120, "Pasta")

    // Beside the timer's, not instead of it.
    assertNotNull(published())
    val running = checkNotNull(stopwatch())
    assertEquals("En marcha", running.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    assertTrue(running.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertFalse(running.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
    assertEquals(listOf("Pausar"), running.actions.map { it.title.toString() })

    LocalClockController.stopwatch(app, StopwatchOp.PAUSE, confirmed = false)
    assertEquals(listOf("Seguir", "Poner en cero"), checkNotNull(stopwatch()).actions.map { it.title.toString() })

    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)
    assertNull(stopwatch())
    assertNotNull(published())
  }

  @Test fun startingTheStopwatchChecksThatAndroidShowsIt() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    assertEquals("Cronómetro en marcha.", LocalClockController.stopwatch(app, StopwatchOp.START, confirmed = false).message)
    assertNotNull(manager.activeNotifications.singleOrNull { it.id == LiveUpdates.STOPWATCH_NOTIFICATION_ID })
    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)

    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val blocked = LocalClockController.stopwatch(app, StopwatchOp.START, confirmed = false).message
    assertTrue(blocked, blocked.startsWith("Cronómetro en marcha. No lo vas a ver en las notificaciones"))
  }

  @Test fun startingATimerWithNotificationsBlockedSaysWhy() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val shown = LocalClockController.startTimer(app, 120, "Pasta").message
    assertFalse(shown, shown.contains("No lo vas a ver"))
    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val blocked = LocalClockController.startTimer(app, 240, "Arroz").message
    assertTrue(blocked, blocked.contains("No lo vas a ver en las notificaciones: Android bloqueó las notificaciones de Insto"))
  }

  @Test fun directStopwatchCommandsPublishWithoutSharedRefresh() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    fun active() = manager.activeNotifications.singleOrNull { it.id == LiveUpdates.STOPWATCH_NOTIFICATION_ID }?.notification
    LocalClockController.stopwatch(app, StopwatchOp.START, confirmed = false)
    assertTrue(checkNotNull(active()).extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
    LocalClockController.stopwatch(app, StopwatchOp.PAUSE, confirmed = false)
    assertFalse(checkNotNull(active()).extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    LocalClockController.stopwatch(app, StopwatchOp.RESUME, confirmed = false)
    assertTrue(checkNotNull(active()).extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)
    assertNull(active())
  }

  @Test fun stopwatchSwitchDoesNotCancelTimer() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    LocalClockController.startTimer(app, 120, "Pasta")
    assertNotNull(published())
    LocalClockController.stopwatch(app, StopwatchOp.START, confirmed = false)
    val settings = LiveUpdateSettings(app)
    settings.setStopwatch(false)
    assertNull(stopwatch())
    assertNotNull(published())
    settings.setStopwatch(true)
    assertNotNull(stopwatch())
    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)
  }

  private fun control(operation: TimerOp, id: String, seconds: Int = 0) {
    LocalClockController.control(app, PhoneCommand.TimerControl(operation, seconds = seconds, id = id))
  }

  private fun stopwatch(): Notification? {
    LiveUpdates.publishNow(app)
    return manager.activeNotifications.singleOrNull { it.id == LiveUpdates.STOPWATCH_NOTIFICATION_ID }?.notification
  }

  private fun published(): Notification? {
    LiveUpdates.publishNow(app)
    return manager.activeNotifications.singleOrNull { it.id == LiveUpdates.NOTIFICATION_ID }?.notification
  }
}
