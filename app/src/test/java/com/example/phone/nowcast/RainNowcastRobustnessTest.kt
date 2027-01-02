package com.example.phone.nowcast

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.phone.DurableFiles
import com.example.phone.nowcast.NowcastRun.Kind
import com.example.phone.nowcast.NowcastRun.Outcome
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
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

/** 1.125.0: an alarm from when it is set until what it leaves written, with the phone asleep and the network coming and going. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RainNowcastRobustnessTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private val real = with(RainNowcastScheduler) { listOf(clock, sourceFor, signalsFor, radarFor, stationFor, fixFor, deviceFor, elapsed) }
  private val realKey = RainNowcastSettings.readKey
  private var time = now
  private var requests = 0
  private var reply: suspend () -> NowcastReply = { dry() }
  private val asleep = NowcastRun.Device(idle = true, network = NowcastRun.Network.MOBILE, validated = true, exempt = false)
  private val offline = NowcastReply.Failed(NowcastError.NETWORK).because(NowcastFault(NowcastCause.DNS))

  private fun dry() = NowcastReply.Forecast(List(240) { NowcastSlot(time + it * MINUTE, time + (it + 1) * MINUTE, 0.0, "rain") })

  @Before fun setUp() {
    RainNowcastScheduler.clock = { time }
    RainNowcastScheduler.fixFor = { WeatherFix(WeatherPoint(-34.6, -58.38), time, approximate = false) }
    RainNowcastSettings.readKey = { "clave" }
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> null }
    RainNowcastScheduler.stationFor = { _, _ -> null }
    RainNowcastScheduler.deviceFor = { asleep.copy(idle = false) }
    RainNowcastScheduler.sourceFor = { object : RainNowcastSource {
      override val name = "prueba"
      override suspend fun snapshot() = time / 1_000 - 300
      override suspend fun forecast(point: WeatherPoint): NowcastReply { requests++; return reply() }
    } }
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    RainNowcastScheduler.setHours(app, NowcastHours(0, 0))
    assertTrue(RainNowcastScheduler.setOn(app, true))
  }

  @Suppress("UNCHECKED_CAST")
  @After fun tearDown() {
    DurableFiles.beforeCommit = null
    RainNowcastScheduler.setOn(app, false)
    with(RainNowcastScheduler) {
      clock = real[0] as () -> Long
      sourceFor = real[1] as (android.content.Context) -> RainNowcastSource
      signalsFor = real[2] as suspend (NowcastPlace) -> RainNowcastScheduler.Signals
      radarFor = real[3] as suspend (android.content.Context, NowcastPlace, Boolean, (() -> Unit) -> Boolean) -> RadarNote?
      stationFor = real[4] as suspend (android.content.Context, WeatherPoint) -> StationRain?
      fixFor = real[5] as (android.content.Context) -> WeatherFix?
      deviceFor = real[6] as (android.content.Context) -> NowcastRun.Device
      elapsed = real[7] as () -> Long
    }
    RainNowcastSettings.readKey = realKey
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  private fun alarm() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
  /** Android delivers the alarm there is, [late] after its time. */
  private suspend fun fires(late: Long = 0L) {
    val alarm = alarm()
    time = alarm.triggerAtMs + late
    RainNowcastScheduler.tick(app, RainNowcastScheduler.Start.of(shadowOf(alarm.operation).savedIntent as Intent))
  }
  private fun last() = RainNowcastScheduler.runs(app).last()

  @Test fun `91 minutes late are measured from what the alarm says, and nothing is lost of the run`() = runBlocking<Unit> {
    fires(late = 91 * MINUTE)
    val run = last()
    assertEquals(NowcastRun.Trigger.ALARM to 91 * MINUTE, run.trigger to run.firing)
    assertEquals(Triple(NowcastRun.End.ASKED, Outcome.CURRENT, 1), Triple(run.end, run.source(Kind.RAINBOW)?.outcome, requests))
    assertEquals("once in the quota", 1, RainNowcastScheduler.state(app).usage.dayCount)
    assertNotNull(run.saved)
    assertTrue("the reminders are not judged by this", com.example.phone.Punctuality.read(app).isEmpty())
    // Nobody ran for 91 minutes and the process starts: what was late is setting the alarm again.
    time += 91 * MINUTE
    RainNowcastScheduler.rearm(app, NowcastRun.Arm.START)
    fires()
    assertEquals(NowcastRun.Arm.START to 0L, last().armed to last().firing)
    assertTrue("${last().rearmed}", last().rearmed!! >= 70 * MINUTE)
  }

  @Test fun `asleep, a secondary source that never answers neither holds nor loses what matters`() = runBlocking<Unit> {
    RainNowcastScheduler.deviceFor = { asleep }
    RainNowcastScheduler.signalsFor = { awaitCancellation() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> RadarNote(time, "RMA2", RadarNote.View.DRY, frameAt = time, quality = RadarQuality.HIGH) }
    withTimeoutOrNull(3_000) { fires() }
    val run = last()
    assertEquals(listOf(true, true, NowcastRun.End.CUT), listOf(run.windowed, run.savedInside, run.end))
    assertEquals(listOf(Outcome.CURRENT, Outcome.CURRENT, Outcome.CANCELLED), listOf(Kind.RAINBOW, Kind.RADAR, Kind.SIGNALS).map { run.source(it)?.outcome })
    assertEquals(time to null, RainNowcastScheduler.state(app).let { it.answeredAt to it.error })
    assertEquals(time, RainNowcastScheduler.state(app).radarAnsweredAt)
    // Late and with something to say: the pace hears of it after.
    RainNowcastScheduler.signalsFor = { delay(1_500); RainNowcastScheduler.Signals(percent = 90) }
    fires()
    assertTrue(RainNowcastScheduler.state(app).attentive)
    assertEquals(NowcastRun.End.ASKED, last().end)
  }

  @Test fun `what has no time is not asked, and a slow radar holds nothing`() = runBlocking<Unit> {
    val alarm = alarm()
    time = alarm.triggerAtMs
    // It waited in the queue for as long as there was.
    val intent = shadowOf(alarm.operation).savedIntent as Intent
    val start = RainNowcastScheduler.elapsed.let { real -> RainNowcastScheduler.elapsed = { real() - 14_500 }; RainNowcastScheduler.Start.of(intent).also { RainNowcastScheduler.elapsed = real } }
    RainNowcastScheduler.tick(app, start)
    assertEquals(0 to 0, requests to RainNowcastScheduler.state(app).usage.dayCount)
    assertEquals(List(3) { Outcome.SKIPPED to NowcastWindow.NO_TIME }, listOf(Kind.RAINBOW, Kind.RADAR, Kind.SIGNALS).map { kind -> last().source(kind)!!.let { it.outcome to it.why } })
    assertEquals("nobody failed", 0 to null, RainNowcastScheduler.state(app).let { it.failures to it.error })
    assertTrue(app.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs.isEmpty())
    assertTrue(alarm().triggerAtMs > time)

    // Rainbow's answer is on disk before the radar says anything, and then the radar is added to the same check.
    var saved: Long? = null
    RainNowcastScheduler.radarFor = { _, _, _, _ ->
      delay(1_600)
      saved = RainNowcastScheduler.state(app).answeredAt
      RadarNote(time, "RMA2", RadarNote.View.ARRIVAL, time + 15 * MINUTE, time, quality = RadarQuality.HIGH)
    }
    fires()
    assertEquals(time, saved)
    val state = RainNowcastScheduler.state(app)
    assertEquals(RadarNote.View.ARRIVAL to true, state.radar?.view to state.attentive)
    assertEquals("one check", 1, state.consults.count { it.at == time })
    assertEquals(NowcastLog.Kind.RADAR, RainNowcastScheduler.log(app).records.single().kind)
  }

  @Test fun `each source fails on its own`() = runBlocking<Unit> {
    reply = { offline }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> RadarNote(time, "RMA2", RadarNote.View.DRY, frameAt = time, quality = RadarQuality.HIGH) }
    fires()
    assertEquals(NowcastFault(NowcastCause.DNS) to Outcome.CURRENT, last().source(Kind.RAINBOW)?.fault to last().source(Kind.RADAR)?.outcome)
    reply = { dry() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> RadarNote(time, "RMA2", gap = RadarGap.OLD, error = RadarError.NETWORK, errorAt = time, fault = NowcastFault(NowcastCause.TLS)) }
    fires()
    assertEquals(Outcome.CURRENT to NowcastCause.TLS, last().source(Kind.RAINBOW)?.outcome to last().source(Kind.RADAR)?.fault?.cause)
    // By hand it works: it is told apart and the monitoring's failures stay.
    reply = { offline }
    fires()
    reply = { dry() }
    RainNowcastScheduler.probe(app)
    val status = RainNowcastScheduler.status(app)
    assertTrue("no respondió" in status.line(NowcastStatus.Line.TRIED)!!)
    assertNotNull(status.line(NowcastStatus.Line.MANUAL))
    assertEquals(NowcastError.NETWORK, RainNowcastScheduler.state(app).error)
    assertEquals(requests, RainNowcastScheduler.state(app).usage.dayCount)
  }

  @Test fun `the network back before the ten minutes moves the alarm, after them runs once, and coming and going changes nothing`() = runBlocking<Unit> {
    // Past the three quick tries, the next check is twenty minutes away.
    reply = { offline }
    repeat(5) { fires() }
    val failed = time
    assertTrue(alarm().triggerAtMs > failed + 10 * MINUTE)
    time = failed + 4 * MINUTE
    val asked = requests
    repeat(3) { RainNowcastScheduler.online(app); time += 1_000 }
    assertEquals("the first moment allowed", failed + 10 * MINUTE to asked, alarm().triggerAtMs to requests)
    // The job and the alarm come together.
    reply = { delay(200); dry() }
    val alarm = alarm()
    time = alarm.triggerAtMs
    val start = RainNowcastScheduler.Start.of(shadowOf(alarm.operation).savedIntent as Intent)
    val both = listOf(launch { RainNowcastScheduler.tick(app, start) }, launch { RainNowcastScheduler.networkBack(app) })
    both.forEach { it.join() }
    assertEquals(asked + 1, requests)
    assertEquals(NowcastRun.Arm.NETWORK, RainNowcastScheduler.runs(app).last { it.trigger == NowcastRun.Trigger.ALARM && it.end == NowcastRun.End.ASKED }.armed)
    // It answered: the network says nothing new.
    val next = alarm().triggerAtMs
    RainNowcastScheduler.online(app)
    assertEquals(next, alarm().triggerAtMs)
    // Long after the last run, five seconds from now and only once.
    reply = { offline }
    repeat(5) { fires() }
    time += 15 * MINUTE
    val at = time + 5_000
    repeat(3) { RainNowcastScheduler.online(app); time += 1_000 }
    assertEquals(at, alarm().triggerAtMs)
  }

  @Test fun `the network that comes back in the middle of a run is not lost`() = runBlocking<Unit> {
    reply = { offline }
    repeat(5) { fires() }
    val waiting = CompletableDeferred<Unit>()
    reply = { waiting.await(); offline }
    val run = launch { fires() }
    while (requests < 6) delay(10)
    RainNowcastScheduler.online(app)
    waiting.complete(Unit)
    run.join()
    assertEquals(time + 10 * MINUTE, alarm().triggerAtMs)
  }

  @Test fun `a process that dies leaves its run without an end, and a disk that fails leaves the next alarm`() = runBlocking<Unit> {
    var seen: NowcastRun? = null
    reply = { seen = last(); dry() }
    fires()
    assertNull("already written while it asked", seen!!.ended)
    DurableFiles.beforeCommit = { throw IOException("sin espacio") }
    val failed = runCatching { fires() }
    DurableFiles.beforeCommit = null
    assertTrue(failed.isFailure)
    assertEquals(time + 10 * MINUTE, alarm().triggerAtMs)
    fires()
    assertEquals(NowcastRun.End.ASKED, last().end)
  }

  @Test fun `the diagnosis is there without rain, with everything failing and with the recordings broken`() = runBlocking<Unit> {
    fun diagnosis() = JSONObject(RainNowcastScheduler.diagnosis(app, "1").text)
    assertEquals("just turned on", 0, diagnosis().getJSONArray("runs").length())
    reply = { offline }
    repeat(2) { fires() }
    val dir = File(app.noBackupFilesDir, NowcastRecorder.DIR).apply { mkdirs() }
    File(dir, "recent.json.gz").writeText("roto")
    val file = diagnosis()
    assertEquals(listOf(2, 1, 2), listOf(file.getJSONArray("runs").length(), file.getInt("damagedRecordings"), file.getJSONObject("status").getJSONObject("rainbow").getInt("failuresInRow")))
    File(app.noBackupFilesDir, RainNowcastScheduler.STATE_FILE).writeText("{")
    assertEquals(NowcastExport.FORMAT, diagnosis().getInt("format"))
    for (secret in listOf("clave", "34.6", "58.38", "RMA")) assertTrue(secret, secret !in diagnosis().toString())
  }
}
