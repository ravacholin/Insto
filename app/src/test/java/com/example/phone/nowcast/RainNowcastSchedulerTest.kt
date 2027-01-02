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
import kotlinx.coroutines.launch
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
  private val realPublisher = RainNowcastScheduler.publisher
  private val realStatus = RainNowcastSettings.readStatus
  private val realCells = RainNowcastScheduler.cellsFor
  private val realElapsed = RainNowcastScheduler.elapsed
  private val realFix = RainNowcastScheduler.fixFor
  private var key: String? = null
  private var time = now
  private var requests = 0
  private var failure: NowcastReply.Failed? = null
  private var rate = 3.0
  private var snapshot: Long? = null

  @Before fun setUp() {
    RainNowcastScheduler.clock = { time }
    // Android's last position, in the habitual locality: what is pending is known to be about here.
    RainNowcastScheduler.fixFor = { com.example.phone.weather.WeatherFix(WeatherPoint(-34.6, -58.38), time, approximate = false) }
    RainNowcastSettings.readKey = { key }
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> error("the radar failed") }
    RainNowcastScheduler.stationFor = { _, _ -> error("the SMN failed") }
    // Dry until a start fixed at 15:20, strong enough to need no confirmation.
    RainNowcastScheduler.sourceFor = { object : RainNowcastSource {
      override val name = "prueba"
      override suspend fun snapshot() = snapshot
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
    RainNowcastScheduler.publisher = realPublisher
    RainNowcastSettings.readStatus = realStatus
    RainNowcastScheduler.cellsFor = realCells
    RainNowcastScheduler.elapsed = realElapsed
    RainNowcastScheduler.fixFor = realFix
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  private fun alarms(): List<Long> = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    .filter { shadowOf(it.operation).savedIntent.action == RainNowcastScheduler.ACTION_TICK }.map { it.triggerAtTime }

  @Test fun `a key taken away in the middle of a run stops Rainbow and not the radar`() = runBlocking<Unit> {
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    val note = RadarNote(now, "RMA2", RadarNote.View.DRY, frameAt = now - 10 * MINUTE)
    var wrote = false
    RainNowcastScheduler.radarFor = { _, _, _, save -> save { wrote = true }; note.copy(at = time) }
    val source = RainNowcastScheduler.sourceFor
    RainNowcastScheduler.sourceFor = { context -> source(context).let { real -> object : RainNowcastSource by real {
      override suspend fun forecast(point: WeatherPoint, budgetMillis: Long): NowcastReply = real.forecast(point).also { key = null; RainNowcastScheduler.clearKey(app) }
    } } }
    RainNowcastScheduler.tick(app)
    val after = RainNowcastScheduler.state(app)
    assertTrue(wrote)
    assertEquals(note, after.radar)
    assertEquals("nothing of the old key is left", Triple(null, null, 0), Triple(after.last, after.error, after.failures))
    assertEquals(emptyList<NowcastLog.Record>(), RainNowcastScheduler.log(app).records)

    time = after.radarCheckAt
    RainNowcastScheduler.tick(app)
    assertEquals("neither asked nor counted", 1 to 1, requests to RainNowcastScheduler.state(app).usage.dayCount)
    assertEquals(time, RainNowcastScheduler.state(app).radarAnsweredAt)
    val next = RainNowcastScheduler.state(app).radarCheckAt
    assertTrue(next > time)
    assertEquals("only the radar's turn", listOf(next), alarms())
    RainNowcastScheduler.restored(app)
    assertTrue("a copy without the key keeps the switch", RainNowcastSettings(app).on())
  }

  @Test fun `one alarm is armed again after each run and turning it off cancels it`() = runBlocking<Unit> {
    assertTrue("without a key it is on, with the radar alone", RainNowcastScheduler.setOn(app, true))
    assertEquals(1, alarms().size)
    RainNowcastScheduler.setOn(app, false)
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
    fun kept(state: NowcastState) = state.copy(usage = before.usage, manualAt = 0L)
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

    // With old data Open-Meteo answers alone, and it is not asked again at once; the count is the one of a request (1.123.0).
    snapshot = time / 1_000 - 28 * 60
    val salta = WeatherPoint(-24.79, -65.41)
    val used = RainNowcastScheduler.state(app).usage.dayCount
    assertEquals(snapshot, ask(salta, own = false)!!.snapshot)
    time += 4 * MINUTE
    assertEquals("kept, and it expired meanwhile", null, ask(salta, own = false))
    val jujuy = WeatherPoint(-24.19, -65.30)
    assertEquals("just asked", null, ask(jujuy, own = false))
    assertEquals(2 to used + 2, requests - 3 to RainNowcastScheduler.state(app).usage.dayCount)
    requests -= 2
    snapshot = null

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
    val words = notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    assertTrue(words, words.endsWith(SmnAlertText.line(alert)))
    // The phases, their end and the confidence, with a description for who does not see them (1.118.0).
    val open = notice.bigContentView.apply(app, FrameLayout(app))
    fun text(id: Int) = open.findViewById<android.widget.TextView>(id).takeIf { it.visibility == View.VISIBLE }?.text?.toString()
    assertEquals(View.VISIBLE, open.findViewById<View>(R.id.notification_rain_phases).visibility)
    assertTrue(open.findViewById<View>(R.id.notification_rain_strip).contentDescription.toString() in words)
    assertEquals("Confianza media" to "Fuentes: Rainbow Weather, SMN", text(R.id.notification_rain_more) to text(R.id.notification_rain_sources))

    val before = Triple(RainNowcastScheduler.state(app), RainNowcastScheduler.log(app), requests)
    val armed = alarms()
    for (example in listOf(NowcastExample.STOPS, NowcastExample.DRY, NowcastExample.RAINING, NowcastExample.HEAVIER)) assertNull("$example", RainNowcastScheduler.example(app, example))
    assertEquals(before, Triple(RainNowcastScheduler.state(app), RainNowcastScheduler.log(app), requests))
    assertEquals(armed, alarms())
    assertEquals(setOf(RainNowcastScheduler.NOTICE_NOTIFICATION, RainNowcastScheduler.EXAMPLE_NOTIFICATION), manager.activeNotifications.map { it.id }.toSet())
    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    assertEquals("No se puede mostrar: ${NoticeGate.PERMISSION.problem}", RainNowcastScheduler.example(app, NowcastExample.LIGHT))
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `the example follows its rain to the end, and does not come back once closed`() = kotlinx.coroutines.test.runTest {
    val manager = app.getSystemService(NotificationManager::class.java)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    fun title() = manager.activeNotifications.singleOrNull()?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    assertNull(RainNowcastScheduler.exampleLife(app))
    assertEquals("Ejemplo · Ya no llueve", title())
    val closed = launch { RainNowcastScheduler.exampleLife(app) }
    testScheduler.runCurrent()
    assertTrue(title()!!, title()!!.startsWith("Ejemplo · Lluvia probable"))
    manager.cancelAll()
    closed.join()
    assertNull(title())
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
    assertEquals(NowcastLog.Delivery.SILENCED, record().delivery)
    start("rodaje")
    RainNowcastScheduler.sceneOver(app)
    assertEquals("another scene took its place", "rodaje", SceneRunner(app).active()?.name)
    assertEquals(0, manager.activeNotifications.count { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION })

    // Its time is over: nobody ended it.
    val asked = requests
    SceneRunner(app).reconcile(System.currentTimeMillis() + 120_000)
    withTimeout(5_000) { while (record().delivery != NowcastLog.Delivery.POSTED || manager.activeNotifications.none { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }) delay(5) }
    val notice = manager.activeNotifications.single { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }.notification
    assertEquals(0, notice.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    assertEquals("Moderada · al menos 3 h 40 · al menos 11 mm · en Capital Federal, tu localidad habitual", notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString().replace('\u00a0', ' '))
    assertEquals(asked, requests)
    manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
    RainNowcastScheduler.sceneOver(app)
    assertEquals("once", 0, manager.activeNotifications.count { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION })
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `a notice that did not get to the screen goes out once, when it can`() = runBlocking<Unit> {
    val manager = app.getSystemService(NotificationManager::class.java)
    fun channel(importance: Int) = manager.createNotificationChannel(NotificationChannel(RainNoticeChannel.ID, "x", importance))
    fun delivery() = RainNowcastScheduler.log(app).records.single().delivery
    fun shown() = manager.activeNotifications.count { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    channel(NotificationManager.IMPORTANCE_NONE)
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    assertEquals(NowcastLog.Delivery.BLOCKED to 0, delivery() to shown())
    // The channel is open again, and Android says so; this time it refuses the notice.
    manager.getNotificationChannel(RainNoticeChannel.ID).importance = NotificationManager.IMPORTANCE_HIGH
    var posted = 0
    RainNowcastScheduler.publisher = { _, _ -> error("refused") }
    RainNowcastScheduler.rearm(app)
    assertEquals(NowcastLog.Delivery.FAILED to 0, delivery() to shown())
    RainNowcastScheduler.publisher = { to, notice -> posted++; realPublisher(to, notice) }
    val undelivered = RainNowcastScheduler.state(app) to RainNowcastScheduler.log(app)
    time = now + 5 * MINUTE
    RainNowcastScheduler.rearm(app)
    assertEquals(NowcastLog.Delivery.POSTED to 1, delivery() to shown())
    assertEquals(time, RainNowcastScheduler.log(app).records.single().postedAt)

    // The process died just before saving that it had been posted: it is on screen, so it is not posted again.
    fun died(records: NowcastLog) {
      File(app.noBackupFilesDir, RainNowcastScheduler.STATE_FILE).writeText(undelivered.first.encode())
      File(app.noBackupFilesDir, RainNowcastScheduler.LOG_FILE).writeText(records.encode())
    }
    val pending = NowcastLog(undelivered.second.records.map { it.copy(delivery = NowcastLog.Delivery.PENDING) })
    died(pending)
    RainNowcastScheduler.rearm(app)
    assertEquals(NowcastLog.Delivery.POSTED to 1, delivery() to posted)
    // It died before posting it; and after its time nobody needs it.
    manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
    died(pending)
    RainNowcastScheduler.rearm(app)
    RainNowcastScheduler.rearm(app)
    assertEquals(NowcastLog.Delivery.POSTED to 2, delivery() to posted)
    manager.cancel(RainNowcastScheduler.NOTICE_NOTIFICATION)
    died(pending)
    time = now + 20 * MINUTE
    RainNowcastScheduler.rearm(app)
    assertEquals(NowcastLog.Delivery.FAILED to 2, delivery() to posted)
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `a run whose time is over is kept, and the network brings the next one forward`() = runBlocking<Unit> {
    val jobs = app.getSystemService(android.app.job.JobScheduler::class.java)
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.signalsFor = { delay(60_000); RainNowcastScheduler.Signals() }
    rate = 0.0
    kotlinx.coroutines.withTimeoutOrNull(1_000) { RainNowcastScheduler.tick(app) }
    val cut = RainNowcastScheduler.state(app)
    assertEquals(NowcastState.Run.Result.TIMEOUT to NowcastError.TIMEOUT, cut.runs.single().result to cut.error)
    assertEquals(listOf(now + 10 * MINUTE), alarms())
    val job = jobs.allPendingJobs.single()
    assertEquals(com.example.phone.JobIds.RAIN_NOWCAST_NETWORK to 10 * MINUTE, job.id to job.minLatencyMillis)

    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    val asked = requests
    time = now + 9 * MINUTE
    RainNowcastScheduler.networkBack(app)
    assertEquals("never within ten minutes", asked, requests)
    time = now + 10 * MINUTE
    RainNowcastScheduler.networkBack(app)
    assertEquals(asked + 1 to null, requests to RainNowcastScheduler.state(app).error)
    time = now + 21 * MINUTE
    RainNowcastScheduler.networkBack(app)
    assertEquals("the check had its answer", asked + 1, requests)
    RainNowcastScheduler.setOn(app, false)
    assertEquals(emptyList<Any>(), jobs.allPendingJobs)
  }

  @Test fun `with Rainbow down the radar still records`() = runBlocking<Unit> {
    key = "clave"
    failure = NowcastReply.Failed(NowcastError.SERVER)
    RainNowcastScheduler.radarFor = { _, _, _, _ -> RadarNote(time, "RMA2", RadarNote.View.ARRIVAL, startAt = now + 30 * MINUTE, frameAt = time - 12 * MINUTE) }
    assertTrue(RainNowcastScheduler.setOn(app, true))
    repeat(2) { RainNowcastScheduler.tick(app); time += 10 * MINUTE }
    val log = RainNowcastScheduler.log(app)
    assertEquals(listOf(NowcastLog.Kind.RADAR to now + 30 * MINUTE), log.records.map { it.kind to it.startAt })
    assertEquals(listOf(NowcastLog.SourceDay("2026-12-29", 2, 0, 2, 2)), log.sources)
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `the shadow records what it would do, asks nobody and notifies nothing`() = runBlocking<Unit> {
    val manager = app.getSystemService(NotificationManager::class.java)
    fun shown() = manager.activeNotifications.filter { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    key = "clave"
    rate = 0.0
    RainNowcastScheduler.radarFor = { _, _, _, _ -> RadarNote(time, "RMA2", RadarNote.View.ARRIVAL, startAt = now + 20 * MINUTE, frameAt = time - 12 * MINUTE, quality = RadarQuality.HIGH) }
    RainNowcastScheduler.cellsFor = { _, _, _, _ -> RadarCells.Outlook.Arrival(now + 20 * MINUTE, RadarCells.Trend.STEADY) }
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    assertEquals("only Rainbow's own request", 1, requests)
    assertEquals(0, shown().size)
    val frame = RainNowcastScheduler.recording(app).frames.single()
    assertEquals(setOf(NowcastRule.CELLS, NowcastRule.RADAR, NowcastRule.NEIGHBORS), frame.shadow.keys)
    assertEquals(null, frame.decided!!.notice)
    // No time left: it is skipped, and said.
    var spent = 0L
    RainNowcastScheduler.elapsed = { spent.also { spent += 14_000 } }
    RainNowcastScheduler.cellsFor = { _, _, _, _ -> error("no time") }
    time = now + 10 * MINUTE
    RainNowcastScheduler.tick(app)
    assertEquals(listOf(false, true), RainNowcastScheduler.recording(app).frames.map { it.cut })
    assertTrue(RainNowcastScheduler.clearRecorded(app))
    assertEquals(NowcastRecording(), RainNowcastScheduler.recording(app))
    RainNowcastScheduler.elapsed = realElapsed
    // With the experimental switch the radar's one does go out, as such, even with Rainbow down.
    failure = NowcastReply.Failed(NowcastError.SERVER)
    RainNowcastSettings(app).setRadarAlerts(true)
    RainNowcastScheduler.setOn(app, false)
    RainNowcastScheduler.clearLog(app)
    time = now + 11 * MINUTE
    RainNowcastScheduler.setOn(app, true)
    RainNowcastScheduler.tick(app)
    val notice = shown().single().notification
    assertEquals("Según el radar · en Capital Federal, tu localidad habitual" to "SINARAME", notice.extras.getString("android.text") to notice.extras.getString("android.subText"))
    assertEquals(NowcastLog.Kind.RADAR to NowcastLog.Delivery.POSTED, RainNowcastScheduler.log(app).records.single().let { it.kind to it.delivery })
    RainNowcastScheduler.setOn(app, false)
  }

  @Test fun `a saved key is not enough for the Centro de salud`() = runBlocking<Unit> {
    fun code() = runBlocking { com.example.phone.AiHealthChecks(app).checks().single { it.id == "rainbow.key" }.probe().code }
    RainNowcastSettings.readStatus = { com.example.speech.StoredKey.Status.PRESENT }
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    assertEquals("no permission to notify", com.example.phone.HealthCode.PERMISSION, code())
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    assertFalse("nobody has answered yet", code() == com.example.phone.HealthCode.VERIFIED)
    val before = requests
    RainNowcastScheduler.tick(app)
    assertEquals(com.example.phone.HealthCode.VERIFIED, code())
    assertEquals("looking asks nothing", before + 1, requests)
    RainNowcastScheduler.setOn(app, false)
  }
}
