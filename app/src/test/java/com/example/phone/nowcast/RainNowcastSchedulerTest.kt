package com.example.phone.nowcast

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.phone.PhoneCommand
import com.example.phone.RingerChoice
import com.example.phone.SceneDefinition
import com.example.phone.SceneRunner
import com.example.phone.SceneStep
import com.example.phone.SceneStore
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.SmnAlert
import com.example.phone.weather.SmnAlertText
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RainNowcastSchedulerTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private val realClock = RainNowcastScheduler.clock
  private val realSource = RainNowcastScheduler.sourceFor
  private val realSignals = RainNowcastScheduler.signalsFor
  private val realRadar = RainNowcastScheduler.radarFor
  private val realStation = RainNowcastScheduler.stationFor
  private val realKey = RainNowcastSettings.readKey
  private var key: String? = null
  private var time = now
  private var requests = 0
  private var failure: NowcastReply.Failed? = null
  private var rate = 3.0

  @Before fun setUp() {
    RainNowcastScheduler.clock = { time }
    RainNowcastSettings.readKey = { key }
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> error("the radar failed") }
    RainNowcastScheduler.stationFor = { _, _ -> error("the SMN failed") }
    // Dry until a start fixed at 15:20, strong enough to need no confirmation.
    RainNowcastScheduler.sourceFor = { object : RainNowcastSource {
      override val name = "prueba"
      override suspend fun forecast(point: WeatherPoint): NowcastReply {
        requests++
        failure?.let { return it }
        return NowcastReply.Forecast(List(240) {
          val begin = time + it * MINUTE
          NowcastSlot(begin, begin + MINUTE, if (begin >= now + 20 * MINUTE) rate else 0.0, "rain")
        })
      }
    } }
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
  }

  @After fun tearDown() {
    RainNowcastScheduler.clock = realClock
    RainNowcastScheduler.sourceFor = realSource
    RainNowcastScheduler.signalsFor = realSignals
    RainNowcastScheduler.radarFor = realRadar
    RainNowcastScheduler.stationFor = realStation
    RainNowcastSettings.readKey = realKey
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  private fun alarms(): List<Long> = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    .filter { shadowOf(it.operation).savedIntent.action == RainNowcastScheduler.ACTION_TICK }.map { it.triggerAtTime }

  @Test fun `one alarm is armed again after each run and turning it off cancels it`() = runBlocking<Unit> {
    assertFalse("without a key it stays off", RainNowcastScheduler.setOn(app, true))
    assertEquals(emptyList<Long>(), alarms())
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    assertEquals(listOf(now + 5_000), alarms())

    RainNowcastScheduler.tick(app)
    assertEquals("rain ahead: every ten minutes", listOf(now + 10 * MINUTE), alarms())
    assertEquals(1, RainNowcastScheduler.log(app).records.size)
    time = now + 2 * MINUTE
    RainNowcastScheduler.rearm(app)
    RainNowcastScheduler.tick(app)
    assertEquals("neither a boot nor an early run asks again", 1, requests)
    assertEquals(listOf(now + 12 * MINUTE), alarms())

    RainNowcastScheduler.setOn(app, false)
    assertEquals(emptyList<Long>(), alarms())
    RainNowcastScheduler.tick(app)
    assertEquals(emptyList<Long>(), alarms())
    assertEquals(1, requests)
    assertEquals(NowcastLog.Answer.NONE, RainNowcastScheduler.log(app).records.single().answer)
  }

  @Test fun `a notice does not wait for the other sources and its own forecast answers whoever taps it`() = runBlocking<Unit> {
    val manager = app.getSystemService(NotificationManager::class.java)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    key = "clave"
    rate = 1.5
    // The SMN and Open-Meteo answer only once the notice is on screen.
    RainNowcastScheduler.signalsFor = {
      withTimeout(5_000) { while (manager.activeNotifications.isEmpty()) delay(5) }
      RainNowcastScheduler.Signals()
    }
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    val state = RainNowcastScheduler.state(app)
    assertEquals("the place and the four around, all counted", 5 to 5, requests to state.usage.dayCount)
    assertEquals(NowcastLog.Reason.AROUND to 5, RainNowcastScheduler.log(app).records.single().let { it.reason to it.around })
    assertEquals(1, manager.activeNotifications.size)

    val place = state.last!!.point
    val open = manager.activeNotifications.single().notification.contentIntent
    val id = shadowOf(open).savedIntent.getLongExtra(RainNowcastScheduler.EXTRA_ID, 0L)
    assertEquals("from disk, by its id", NowcastState.Notified(place, home = true), RainNowcastScheduler.notified(app, id))
    suspend fun ask(minute: Int, tapped: Boolean): Int {
      time = now + minute * MINUTE
      RainNowcastScheduler.minutes(app, place, own = true, tapped = tapped)
      return requests
    }
    assertEquals("the alarm's own, for five minutes", 5, ask(5, tapped = false))
    assertEquals("the notice's, for ten", 5, ask(10, tapped = true))
    assertEquals(6, ask(10, tapped = false))
    assertEquals(7, ask(16, tapped = true))
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `a question counts its request and leaves the rule as it was`() = runBlocking<Unit> {
    val here = WeatherPoint(-34.60372, -58.38159)
    suspend fun ask(at: WeatherPoint = here, own: Boolean = true) = RainNowcastScheduler.minutes(app, at, own)
    assertEquals("without a key", null, ask())
    assertEquals(0, requests)
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    val before = RainNowcastScheduler.state(app)
    val log = RainNowcastScheduler.log(app)
    val armed = alarms()
    fun kept(state: NowcastState) = state.copy(usage = before.usage, answeredAt = before.answeredAt, error = null, errorAt = 0L, pausedUntil = 0L, pausedBy = null)
    fun unchanged() {
      assertEquals(before, kept(RainNowcastScheduler.state(app)))
      assertEquals(log, RainNowcastScheduler.log(app))
    }

    time = now + 2 * MINUTE
    assertEquals(240, ask()!!.slots.size)
    assertEquals(before.usage.dayCount + 1, RainNowcastScheduler.state(app).usage.dayCount)
    unchanged()
    assertEquals(armed, alarms())
    time = now + 6 * MINUTE
    ask(WeatherPoint(here.latitude + 0.0001, here.longitude))
    assertEquals("the same rounded place within five minutes", 2, requests)
    RainNowcastScheduler.setOn(app, true)
    time = now + 12 * MINUTE
    RainNowcastScheduler.tick(app)
    assertEquals("the alarm asks for itself", 3, requests)

    // A city without coverage does not stop the notice; no requests left does, and then nothing is asked.
    val rosario = WeatherPoint(-32.95, -60.67)
    failure = NowcastReply.Failed(NowcastError.NO_COVERAGE)
    assertEquals(null, ask(rosario, own = false))
    assertEquals(0L, RainNowcastScheduler.state(app).pausedUntil)
    failure = null
    assertEquals("nor is it asked again near there", null to 4, ask(rosario, own = false) to requests)
    failure = NowcastReply.Failed(NowcastError.QUOTA, 60 * MINUTE)
    val mendoza = WeatherPoint(-32.89, -68.85)
    assertEquals(null, ask(mendoza, own = false))
    assertEquals(time + 60 * MINUTE, RainNowcastScheduler.state(app).pausedUntil)
    failure = null
    assertEquals(null, ask(mendoza, own = false))
    assertEquals("paused", 5, requests)

    val state = File(app.noBackupFilesDir, RainNowcastScheduler.STATE_FILE)
    val free = RainNowcastScheduler.state(app).copy(pausedUntil = 0L, pausedBy = null)
    state.writeText(free.copy(usage = free.usage.copy(dayCount = NowcastRules.DAY_MAX)).encode())
    assertEquals(null, ask(mendoza, own = false))
    assertEquals("over the own limit, without pausing anything", 0L, RainNowcastScheduler.state(app).pausedUntil)
    state.writeText(free.copy(keyRejected = true).encode())
    assertEquals(null, ask(mendoza, own = false))
    assertEquals(5, requests)
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `the notice takes the new channel, both its views inflate and an example leaves no trace`() = runBlocking<Unit> {
    val manager = app.getSystemService(NotificationManager::class.java)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    // The person had silenced the notice of 1.114.1.
    manager.createNotificationChannel(NotificationChannel(RainNoticeChannel.OLD_ID, "viejo", NotificationManager.IMPORTANCE_LOW))
    key = "clave"
    val alert = SmnAlert("1", "tormentas fuertes con ráfagas y lluvias intensas", null, now, emptyList())
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals(alerts = listOf(alert)) }
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)

    val notice = manager.activeNotifications.single().notification
    assertEquals(RainNoticeChannel.ID, notice.channelId)
    val channel = manager.getNotificationChannel(RainNoticeChannel.ID)
    assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    assertEquals("android.resource://${app.packageName}/raw/insto_rain", channel.sound.toString())
    assertNull(manager.getNotificationChannel(RainNoticeChannel.OLD_ID))
    listOf(notice.contentView, notice.bigContentView).forEach { views ->
      val view = views.apply(app, FrameLayout(app))
      assertEquals(View.VISIBLE, view.findViewById<View>(R.id.notification_rain_moderate).visibility)
      assertEquals(View.GONE, view.findViewById<View>(R.id.notification_rain_heavy).visibility)
    }
    assertTrue(notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().endsWith(SmnAlertText.line(alert)))

    val before = Triple(RainNowcastScheduler.state(app), RainNowcastScheduler.log(app), requests)
    val armed = alarms()
    assertNull(RainNowcastScheduler.example(app, NowcastExample.HEAVIER))
    assertEquals(before, Triple(RainNowcastScheduler.state(app), RainNowcastScheduler.log(app), requests))
    assertEquals(armed, alarms())
    assertEquals(setOf(RainNowcastScheduler.NOTICE_NOTIFICATION, RainNowcastScheduler.EXAMPLE_NOTIFICATION), manager.activeNotifications.map { it.id }.toSet())
    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    assertEquals(NowcastText.EXAMPLE_NOT_ALLOWED, RainNowcastScheduler.example(app, NowcastExample.LIGHT))
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `a notice silenced by a scene waits for its end, not for another scene, and is shown once`() = runBlocking<Unit> {
    val manager = app.getSystemService(NotificationManager::class.java)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    key = "clave"
    fun scene(name: String) = SceneDefinition(name, name, steps = listOf(SceneStep.Ringer(RingerChoice.VIBRATE)))
    fun start(name: String) = SceneRunner(app).run(PhoneCommand.Scene(name, seconds = 60), confirmed = true)
    SceneStore(app).save(listOf(scene("clase"), scene("rodaje")))
    start("clase")
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    fun record() = RainNowcastScheduler.log(app).records.single()
    assertEquals(NowcastLog.Notice.SILENCED, record().notice)
    start("rodaje")
    RainNowcastScheduler.sceneOver(app)
    assertEquals("another scene took its place", "rodaje", SceneRunner(app).active()?.name)
    assertEquals(0, manager.activeNotifications.count { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION })

    // Its time is over: nobody ended it.
    val asked = requests
    SceneRunner(app).reconcile(System.currentTimeMillis() + 120_000)
    withTimeout(5_000) { while (record().notice != NowcastLog.Notice.SHOWN || manager.activeNotifications.none { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }) delay(5) }
    val notice = manager.activeNotifications.single { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }.notification
    assertEquals(0, notice.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    assertEquals("Moderada · al menos 3 h 40 · al menos 11 mm · en Capital Federal, tu localidad habitual", notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString().replace('\u00a0', ' '))
    assertEquals(asked, requests)
    manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
    RainNowcastScheduler.sceneOver(app)
    assertEquals("once", 0, manager.activeNotifications.count { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION })
    RainNowcastScheduler.setOn(app, false)
  }
}
