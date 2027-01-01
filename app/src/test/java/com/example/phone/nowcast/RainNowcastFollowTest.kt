package com.example.phone.nowcast

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.example.phone.PhoneCommand
import com.example.phone.RingerChoice
import com.example.phone.SceneDefinition
import com.example.phone.SceneRunner
import com.example.phone.SceneStep
import com.example.phone.SceneStore
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** 1.120.0: the notice on screen goes with the rain until it ends, without one more request or alarm. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RainNowcastFollowTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val manager = app.getSystemService(NotificationManager::class.java)
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private val realClock = RainNowcastScheduler.clock
  private val realSource = RainNowcastScheduler.sourceFor
  private val realSignals = RainNowcastScheduler.signalsFor
  private val realRadar = RainNowcastScheduler.radarFor
  private val realStation = RainNowcastScheduler.stationFor
  private val realFix = RainNowcastScheduler.fixFor
  private val realKey = RainNowcastSettings.readKey
  private var time = now
  private var requests = 0
  private var failure: NowcastReply.Failed? = null
  private var point = WeatherPoint(-34.6, -58.38)
  /** From 15:20 to 16:00, dry until 17:10 and another rain. */
  private var rate: (Int) -> Double = { if (it in 20 until 60) 4.0 else if (it in 130..200) 3.0 else 0.0 }

  @Before fun setUp() {
    RainNowcastScheduler.clock = { time }
    RainNowcastScheduler.fixFor = { WeatherFix(point, time, approximate = false) }
    RainNowcastSettings.readKey = { "clave" }
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> null }
    RainNowcastScheduler.stationFor = { _, _ -> null }
    RainNowcastScheduler.sourceFor = { object : RainNowcastSource {
      override val name = "prueba"
      override suspend fun forecast(point: WeatherPoint): NowcastReply {
        requests++
        return failure ?: NowcastReply.Forecast(List(240) { (time + it * MINUTE).let { begin -> NowcastSlot(begin, begin + MINUTE, rate(((begin - now) / MINUTE).toInt()), "rain") } })
      }
    } }
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
  }

  @After fun tearDown() {
    RainNowcastScheduler.setOn(app, false)
    RainNowcastScheduler.clock = realClock
    RainNowcastScheduler.sourceFor = realSource
    RainNowcastScheduler.signalsFor = realSignals
    RainNowcastScheduler.radarFor = realRadar
    RainNowcastScheduler.stationFor = realStation
    RainNowcastScheduler.fixFor = realFix
    RainNowcastSettings.readKey = realKey
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  private fun notice(id: Int = RainNowcastScheduler.NOTICE_NOTIFICATION) = manager.activeNotifications.firstOrNull { it.id == id }?.notification
  private fun title(id: Int = RainNowcastScheduler.NOTICE_NOTIFICATION) = notice(id)?.extras?.getCharSequence("android.title")?.toString()
  private fun silent() = notice()!!.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0
  /** One check, always the one the alarm would make. */
  private fun check(minute: Int) = runBlocking {
    time = now + minute * MINUTE
    val before = requests
    RainNowcastScheduler.tick(app)
    assertEquals("one request", before + 1, requests)
    assertEquals("one alarm", 1, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
      .count { shadowOf(it.operation).savedIntent.action == RainNowcastScheduler.ACTION_TICK })
  }
  private fun again() {
    RainNowcastScheduler.setOn(app, false)
    manager.cancelAll()
    time = now
    java.io.File(app.noBackupFilesDir, RainNowcastScheduler.STATE_FILE).let(com.example.phone.DurableFiles::delete)
    assertTrue(RainNowcastScheduler.setOn(app, true))
  }

  @Test fun `the notice goes with the rain while it is on screen`() {
    again()
    check(0)
    assertEquals("Lluvia probable cerca de las 15:20" to false, title() to silent())
    check(21)
    assertEquals("Llueve, hasta cerca de las 16:00" to true, title() to silent())
    assertEquals(30 * MINUTE, notice()!!.timeoutAfter)
    check(43)
    assertEquals("Por parar, cerca de las 16:00", title())
    assertEquals("forty minutes after it began it still knows its place", -34.6, RainNowcastScheduler.notified(app, now)!!.point.latitude, 0.01)
    // Rainbow fails: what is on screen stays as it was, and its time goes on.
    failure = NowcastReply.Failed(NowcastError.NETWORK)
    check(55)
    assertEquals("Por parar, cerca de las 16:00", title())
    failure = null
    check(66)
    assertEquals("Ya no llueve" to true, title() to silent())
    assertEquals("Seco hasta cerca de las 17:10", notice()!!.extras.getCharSequence("android.text")?.toString())

    // Closed in the middle of the rain, it does not come back.
    again()
    check(0)
    check(21)
    manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
    check(32)
    assertNull(notice())

    // Loose drops and a pause are not the end (1.123.0): it says so without a sound, and the rain that comes back goes on with it.
    val whole = rate
    for (closed in listOf(false, true)) {
      again()
      check(0)
      check(21)
      rate = { if (it < 50 && it % 4 == 0) 0.5 else if (it in 50 until 80) 4.0 else 0.0 }
      check(32)
      assertEquals("Parece que está parando" to true, title() to silent())
      assertEquals("Puede volver cerca de las 15:50", notice()!!.extras.getCharSequence("android.text")?.toString())
      if (closed) manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
      check(51)
      assertEquals("closed: $closed", if (closed) null else "Llueve, hasta cerca de las 16:20", title())
      rate = whole
    }

    // Fifty kilometres away it leaves the screen.
    again()
    check(0)
    check(21)
    point = WeatherPoint(-34.15, -58.38)
    rate = { 0.0 }
    check(32)
    assertNull(notice())
    assertNull(RainNowcastScheduler.notified(app, now))
  }

  @Test fun `it says once that the rain is about to stop, on its own channel`() {
    val stop = RainNowcastScheduler.STOP_NOTIFICATION
    fun block(on: Boolean) = manager.getNotificationChannel(RainNowcastScheduler.STOP_CHANNEL).let { it.importance = if (on) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_DEFAULT }
    fun records() = RainNowcastScheduler.log(app).stops.map { it.delivery }
    again()
    RainNowcastScheduler.clearLog(app)
    for (minute in listOf(0, 21, 32, 43)) check(minute)
    assertNull("off by default", title(stop))

    // Closing the notice of the rain does not matter.
    again()
    RainNowcastScheduler.setStopAlerts(app, true)
    for (minute in listOf(0, 21, 32)) check(minute)
    manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
    check(43)
    assertEquals("Para cerca de las 16:00" to RainNowcastScheduler.STOP_CHANNEL, title(stop) to notice(stop)!!.channelId)
    assertEquals("Seco hasta cerca de las 17:10", notice(stop)!!.extras.getCharSequence("android.text")?.toString())
    // The end moves: the same one, without a sound.
    rate = { if (it in 20 until 80) 4.0 else 0.0 }
    check(54)
    assertEquals("Sigue lloviendo, hasta cerca de las 16:20", title(stop))
    assertTrue(notice(stop)!!.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0)
    assertEquals(1, records().size)
    rate = { if (it in 20 until 60) 4.0 else if (it in 130..200) 3.0 else 0.0 }

    // It takes the notice of the rain with it. What a closed channel lost is not given later.
    for (blocked in listOf(false, true)) {
      again()
      block(blocked)
      for (minute in listOf(0, 21, 32, 43)) check(minute)
      assertEquals("blocked: $blocked", (if (blocked) null else "Para cerca de las 16:00") to blocked, title(stop) to (notice() != null))
      block(false)
      check(54)
      assertEquals("blocked: $blocked", !blocked, notice(stop) != null)
    }

    // Nor what a scene kept quiet.
    again()
    for (minute in listOf(0, 21, 32)) check(minute)
    SceneStore(app).save(listOf(SceneDefinition("clase", "clase", steps = listOf(SceneStep.Ringer(RingerChoice.VIBRATE)))))
    SceneRunner(app).run(PhoneCommand.Scene("clase", seconds = 60), confirmed = true)
    check(43)
    SceneRunner(app).reconcile(System.currentTimeMillis() + 120_000)
    assertNull(SceneRunner(app).active())
    check(54)
    assertNull(notice(stop))
    assertEquals(listOf(NowcastLog.Delivery.POSTED, NowcastLog.Delivery.POSTED, NowcastLog.Delivery.BLOCKED, NowcastLog.Delivery.SILENCED), records())
  }
}
