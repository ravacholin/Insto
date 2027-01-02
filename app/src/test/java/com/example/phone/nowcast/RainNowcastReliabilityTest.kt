package com.example.phone.nowcast

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** 1.119.0: a notice never goes out for a place that was left, a question is asked once it was shown, and asking by hand leaves the monitoring as it was. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RainNowcastReliabilityTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val manager = app.getSystemService(NotificationManager::class.java)
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private val realClock = RainNowcastScheduler.clock
  private val realSource = RainNowcastScheduler.sourceFor
  private val realSignals = RainNowcastScheduler.signalsFor
  private val realRadar = RainNowcastScheduler.radarFor
  private val realSought = RainNowcastScheduler.soughtFor
  private val realStation = RainNowcastScheduler.stationFor
  private val realKey = RainNowcastSettings.readKey
  private var time = now
  private val realFix = RainNowcastScheduler.fixFor
  private var fix: WeatherFix? = null
  private var requests = 0
  private var rate = 3.0
  private var failure: NowcastReply.Failed? = null
  private val here = WeatherPoint(-34.6, -58.38)

  @Before fun setUp() {
    RainNowcastScheduler.clock = { time }
    RainNowcastScheduler.fixFor = { fix.takeIf { _ -> app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED } }
    RainNowcastSettings.readKey = { "clave" }
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> null }
    RainNowcastScheduler.stationFor = { _, _ -> null }
    RainNowcastScheduler.sourceFor = { object : RainNowcastSource {
      override val name = "prueba"
      override suspend fun forecast(point: WeatherPoint): NowcastReply {
        requests++
        return failure ?: NowcastReply.Forecast(List(240) {
          val begin = time + it * MINUTE
          NowcastSlot(begin, begin + MINUTE, if (begin >= now + 20 * MINUTE) rate else 0.0, "rain")
        })
      }
    } }
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
  }

  @After fun tearDown() {
    RainNowcastScheduler.setOn(app, false)
    RainNowcastScheduler.clock = realClock
    RainNowcastScheduler.fixFor = realFix
    RainNowcastScheduler.sourceFor = realSource
    RainNowcastScheduler.signalsFor = realSignals
    RainNowcastScheduler.radarFor = realRadar
    RainNowcastScheduler.soughtFor = realSought
    RainNowcastScheduler.stationFor = realStation
    RainNowcastSettings.readKey = realKey
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  /** The phone is [km] north of [here]; null: nobody knows where. */
  private fun at(km: Double?) {
    val permissions = arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    if (km == null) return shadowOf(app).denyPermissions(*permissions)
    shadowOf(app).grantPermissions(*permissions)
    fix = WeatherFix(WeatherPoint(here.latitude + km / 111.2, here.longitude), time, approximate = false)
  }

  private fun channel(id: String, importance: Int) {
    if (manager.getNotificationChannel(id) == null) manager.createNotificationChannel(NotificationChannel(id, "x", importance))
    else manager.getNotificationChannel(id).importance = importance
  }
  private fun shown() = manager.activeNotifications.count { it.id == RainNowcastScheduler.NOTICE_NOTIFICATION }
  private fun questions() = manager.activeNotifications.count { it.id == RainNowcastScheduler.QUESTION_NOTIFICATION }
  private fun delivery() = RainNowcastScheduler.log(app).records.single().delivery

  /** A notice decided at [km], that the closed channel did not let out. */
  private fun pending(km: Double?) = runBlocking {
    time = now
    requests = 0
    RainNowcastScheduler.setOn(app, false)
    RainNowcastScheduler.clearLog(app)
    manager.cancelAll()
    channel(RainNoticeChannel.ID, NotificationManager.IMPORTANCE_NONE)
    com.example.phone.DurableFiles.delete(java.io.File(app.noBackupFilesDir, RainNowcastScheduler.STATE_FILE))
    at(km)
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    assertEquals(NowcastLog.Delivery.BLOCKED to 0, delivery() to shown())
    channel(RainNoticeChannel.ID, NotificationManager.IMPORTANCE_HIGH)
    time = now + 2 * MINUTE
  }

  @Test fun `a pending notice goes out only where its rain is`() = runBlocking<Unit> {
    val said = ArrayList<String>()
    fun note(what: String) { said += "$what: ${delivery()} ${shown()}" }
    for (km in listOf(5.0, 50.0, null)) {
      pending(0.0)
      at(km)
      RainNowcastScheduler.rearm(app)
      RainNowcastScheduler.sceneOver(app)
      note("$km km")
    }
    // After a boot nobody knows where the phone is: the next check decides, here and there.
    time = now + 10 * MINUTE
    at(3.0)
    RainNowcastScheduler.tick(app)
    note("the next check, here")
    pending(0.0)
    at(null)
    RainNowcastScheduler.rearm(app)
    time = now + 10 * MINUTE
    at(50.0)
    rate = 0.0
    RainNowcastScheduler.tick(app)
    note("the next check, far")
    rate = 3.0
    pending(null)
    assertNotNull(RainNowcastScheduler.state(app).homeWarned)
    at(50.0)
    RainNowcastScheduler.rearm(app)
    note("the habitual locality, far")
    assertEquals(listOf("5.0 km: POSTED 1", "50.0 km: ABANDONED 0", "null km: BLOCKED 0", "the next check, here: POSTED 1", "the next check, far: ABANDONED 0", "the habitual locality, far: ABANDONED 0"), said)
  }

  @Test fun `a question is asked once it was shown, and only once`() = runBlocking<Unit> {
    at(null)
    assertTrue(RainNowcastScheduler.setOn(app, true))
    RainNowcastScheduler.tick(app)
    channel(RainNowcastScheduler.QUESTION_CHANNEL, NotificationManager.IMPORTANCE_NONE)
    rate = 0.0
    time = now + 95 * MINUTE
    RainNowcastScheduler.tick(app)
    fun asked() = RainNowcastScheduler.log(app).records.first().askedAt
    assertEquals("nobody saw it", 0L to 0, asked() to questions())
    channel(RainNowcastScheduler.QUESTION_CHANNEL, NotificationManager.IMPORTANCE_LOW)
    time = now + 115 * MINUTE
    RainNowcastScheduler.tick(app)
    assertEquals(time to 1, asked() to questions())
    manager.cancelAll()
    time = now + 135 * MINUTE
    RainNowcastScheduler.tick(app)
    assertEquals("once", now + 115 * MINUTE to 0, asked() to questions())
  }

  @Test fun `asking by hand leaves the monitoring as it was`() = runBlocking<Unit> {
    at(null)
    val rosario = WeatherPoint(-32.95, -60.67)
    assertTrue(RainNowcastScheduler.setOn(app, true))
    failure = NowcastReply.Failed(NowcastError.SERVER)
    RainNowcastScheduler.tick(app)
    fun kept() = RainNowcastScheduler.state(app).let { listOf(it.error, it.errorAt, it.failures, it.answeredAt, it.nextCheckAt, it.pausedUntil) }
    val before = kept()
    assertEquals(NowcastError.SERVER to 1, before[0] to before[2])
    failure = null
    time = now + MINUTE
    assertNotNull(RainNowcastScheduler.minutes(app, rosario, own = false))
    assertEquals("another city answered", before, kept())
    RainNowcastScheduler.probe(app)
    assertEquals("«Probar» answered", before, kept())
    failure = NowcastReply.Failed(NowcastError.NETWORK)
    RainNowcastScheduler.minutes(app, WeatherPoint(-32.89, -68.85), own = false)
    RainNowcastScheduler.probe(app)
    assertEquals("and failed", before, kept())
    // What is of the key does change.
    failure = NowcastReply.Failed(NowcastError.KEY)
    RainNowcastScheduler.probe(app)
    assertTrue(RainNowcastScheduler.state(app).keyRejected)
    failure = null
    RainNowcastScheduler.probe(app)
    assertEquals(false to before, RainNowcastScheduler.state(app).keyRejected to kept())
  }

  @Test fun `what stops Rainbow does not stop the radar`() = runBlocking<Unit> {
    val alarms = app.getSystemService(android.app.AlarmManager::class.java)
    fun armed() = shadowOf(alarms).scheduledAlarms.firstOrNull { shadowOf(it.operation).savedIntent.action == RainNowcastScheduler.ACTION_TICK }?.triggerAtTime ?: Long.MAX_VALUE
    val said = ArrayList<String>()
    for (blocked in listOf(NowcastReply.Failed(NowcastError.KEY), NowcastReply.Failed(NowcastError.QUOTA, 20 * 24 * 60 * MINUTE), null)) {
      pending(null)
      val looks = ArrayList<Long>()
      RainNowcastScheduler.radarFor = { _, _, _, _ -> looks += time; RadarNote(time, "RMA2", RadarNote.View.DRY, frameAt = time - 12 * MINUTE, quality = RadarQuality.HIGH) }
      rate = 0.0
      failure = blocked
      time = now + 20 * MINUTE
      if (blocked == null) java.io.File(app.noBackupFilesDir, RainNowcastScheduler.STATE_FILE).let { file ->
        val state = NowcastState.decode(file.readText())
        file.writeText(state.copy(usage = state.usage.copy(dayCount = NowcastRules.DAY_MAX)).encode())
      }
      RainNowcastScheduler.tick(app)
      val asked = requests
      val until = time + 2 * 60 * MINUTE
      while (armed() <= until) { time = armed(); RainNowcastScheduler.tick(app) }
      said += "${blocked?.error}: ${looks.size} looks, ${requests - asked} requests, ${looks.zipWithNext().minOfOrNull { (a, b) -> (b - a) / MINUTE }} min"
      failure = null
      rate = 3.0
    }
    // Every ten minutes while the notice was in force, and every twenty after it.
    assertEquals(listOf("KEY", "QUOTA", "null").map { "$it: 8 looks, 0 requests, 10 min" }, said)
  }

  @Test fun `a question at night finds the radar without touching the monitoring, and the network brings back the radar alone`() = runBlocking<Unit> {
    val images = java.io.File(javaClass.getResource("/radar")!!.toURI()).listFiles()!!.filter { it.name.startsWith("RMA2") }.associateBy { it.name.substringAfter('-').substringBefore('.').toLong() }
    val latest = images.keys.max()
    var offline = false
    val asked = java.util.concurrent.atomic.AtomicInteger()
    RainNowcastScheduler.soughtFor = { app, point, save -> SinarameRadar(app.noBackupFilesDir, save, transport = { chain ->
      asked.incrementAndGet()
      if (offline) throw java.io.IOException("sin red")
      val found = images.entries.firstOrNull { RadarSlots.url("RMA2", it.key) == chain.request().url.toString() }?.value?.readBytes()
      okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(if (found == null) 404 else 200).message("x").body(okhttp3.ResponseBody.create(null, found ?: ByteArray(0))).build()
    }, patience = SinarameRadar.Patience.QUESTION).look(point, attentive = true, time) }
    time = latest + 12 * MINUTE
    assertNull("turned off, it looks for nothing", RainNowcastScheduler.seek(app, here))
    RainNowcastScheduler.setHours(app, Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).let { NowcastHours((it.hour + 2) % 24 * 60, (it.hour + 3) % 24 * 60) })
    RainNowcastScheduler.setOn(app, true)
    java.io.File(app.noBackupFilesDir, SinarameRadar.MASKS_DIR).apply { mkdirs() }.resolve("RMA2.mask").writeBytes(RadarClutter(dry = RadarClutter.NEEDED).encode())
    val before = RainNowcastScheduler.state(app)
    val shown = RainNowcastScheduler.pictures(app, here).take(2).toList()
    assertEquals(RadarPicture.SEARCHING, (shown.first() as RadarPicture.Look.Nothing).why)
    assertEquals(latest, (shown.last() as RadarPicture.Look.Seen).picture.frameAt)
    assertEquals("neither a check, nor a notice, nor Rainbow", before, RainNowcastScheduler.state(app).copy(radars = before.radars, radarUse = before.radarUse))
    assertEquals(0 to 0, requests to manager.activeNotifications.size)
    val first = asked.get()
    RainNowcastScheduler.seek(app, here)!!.await()
    assertEquals("whoever asks again at once shares it", first, asked.get())
    // «Actualizar» half an hour later, without a connection: what is here is too old, and why there is no other is said.
    offline = true
    time = latest + 40 * MINUTE
    assertEquals("Sin imagen reciente del radar de Ezeiza. ${RadarError.NETWORK.text}", (RainNowcastScheduler.pictures(app, here).take(2).toList().last() as RadarPicture.Look.Nothing).why)

    // Rainbow's key is rejected and the radar has no connection: the network brings the radar back, and asks nothing of Rainbow.
    RainNowcastScheduler.setHours(app, NowcastHours(0, 0))
    failure = NowcastReply.Failed(NowcastError.KEY)
    RainNowcastScheduler.tick(app)
    val spent = requests
    var looks = 0
    RainNowcastScheduler.radarFor = { _, _, _, _ -> looks++; RadarNote(time, "RMA2", gap = RadarGap.OLD, error = RadarError.NETWORK, errorAt = time) }
    time += 20 * MINUTE
    RainNowcastScheduler.tick(app)
    assertEquals(1, looks)
    assertTrue(app.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs.any { it.id == com.example.phone.JobIds.RAIN_NOWCAST_NETWORK })
    time += 5 * MINUTE
    RainNowcastScheduler.networkBack(app)
    assertEquals("never so soon after the last run", 1, looks)
    time += 5 * MINUTE
    RainNowcastScheduler.networkBack(app)
    assertEquals(2 to spent, looks to requests)
  }
}
