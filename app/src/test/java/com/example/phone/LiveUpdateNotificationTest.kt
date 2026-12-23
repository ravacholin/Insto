package com.example.phone

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.view.View
import android.widget.Chronometer
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.example.R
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
    // 1.96.0: the time is in the body, not in the header too.
    assertFalse(running.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(checkNotNull(chronometer(running)).isCountDown)
    assertEquals(3, running.actions.size)

    control(TimerOp.ADD, first, seconds = 60)
    val extended = checkNotNull(published())
    assertTrue(checkNotNull(chronometer(extended)).base > checkNotNull(chronometer(running)).base)

    LocalClockController.control(app, PhoneCommand.TimerControl(TimerOp.CANCEL, label = "Arroz"))
    control(TimerOp.PAUSE, first)
    val paused = checkNotNull(published())
    assertNull(chronometer(paused))
    assertEquals(2, paused.actions.size)

    control(TimerOp.RESUME, first)
    assertTrue(checkNotNull(chronometer(checkNotNull(published()))).isCountDown)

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
    assertFalse(checkNotNull(chronometer(running)).isCountDown)
    assertEquals(listOf("Pausar"), running.actions.map { it.title.toString() })

    LocalClockController.stopwatch(app, StopwatchOp.PAUSE, confirmed = false)
    assertEquals(listOf("Seguir", "Poner en cero"), checkNotNull(stopwatch()).actions.map { it.title.toString() })

    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)
    assertNull(stopwatch())
    assertNotNull(published())
  }

  @Test fun startingTheStopwatchSaysWhyItWillNotShow() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    // 1.60.4: published by refresh only, as a timer; on the main thread the reply does not wait for the check.
    assertEquals("Cronómetro en marcha.", LocalClockController.stopwatch(app, StopwatchOp.START, confirmed = false).message)
    assertNotNull(stopwatch())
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

  /** 1.60.6: a timer's and the stopwatch's touch opens the clock sheet, one intent per item; a scene's, as before. */
  @Test fun touchingATimerOrTheStopwatchOpensTheClockSheet() {
    val now = System.currentTimeMillis()
    val settings = LiveUpdatePlan.Settings()
    fun opened(item: com.example.ui.NowStrip.Item): android.content.Intent {
      val shown = checkNotNull(LiveUpdatePlan.plan(listOf(item), now, settings))
      return shadowOf(LiveUpdatePublisher.build(app, shown, now).contentIntent).savedIntent
    }
    val pasta = opened(com.example.ui.NowStrip.Item("timer:a", com.example.ui.NowStrip.Kind.TIMER, "Pasta", now + 60_000L, detail = "a"))
    val arroz = opened(com.example.ui.NowStrip.Item("timer:b", com.example.ui.NowStrip.Kind.TIMER, "Arroz", now + 90_000L, detail = "b"))
    val watch = opened(com.example.ui.NowStrip.stopwatch(running = true, elapsed = 5_000L, now = now))
    val scene = opened(com.example.ui.NowStrip.Item("scene:1", com.example.ui.NowStrip.Kind.SCENE, "Cine", now + 60_000L, detail = "cine"))

    listOf(pasta, arroz, watch).forEach { assertEquals(com.example.clock.ClockSheetActivity::class.java.name, it.component?.className) }
    assertEquals(3, setOf(pasta.data, arroz.data, watch.data).size)
    assertEquals(com.example.MainActivity::class.java.name, scene.component?.className)
  }

  /** The chronometer drawn in the notification, collapsed and open alike; null when it shows a frozen time. */
  private fun chronometer(notification: Notification): Chronometer? {
    val shown = listOf(notification.contentView, notification.bigContentView).map { views ->
      views.apply(app, FrameLayout(app)).findViewById<Chronometer>(R.id.notification_time_running)
        .takeIf { it.visibility == View.VISIBLE }
    }
    assertEquals(shown[0]?.base, shown[1]?.base)
    return shown[1]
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
