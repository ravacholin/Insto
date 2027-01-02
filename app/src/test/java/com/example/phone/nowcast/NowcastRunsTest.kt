package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRun.Kind
import com.example.phone.nowcast.NowcastRun.Outcome
import com.example.phone.nowcast.NowcastRun.Trigger
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.125.0: what each run leaves written, and what is told of it. JVM only. */
class NowcastRunsTest {
  @get:Rule val folder = TemporaryFolder()
  private val now = 1_798_900_000_000L
  private val day = 24 * 60 * MINUTE
  private var clock = 0L
  private val dns = NowcastFault(NowcastCause.DNS)
  private fun run(at: Long, outcome: Outcome, kind: Kind = Kind.RAINBOW, trigger: Trigger = Trigger.ALARM) =
    NowcastRun(at, trigger, sources = listOf(NowcastRun.Source(kind, 0, 100, outcome, dns.takeIf { outcome == Outcome.FAILED }, dataAt = at.takeIf { outcome.answered })), ended = 200, end = NowcastRun.End.ASKED)

  @Test fun `91 minutes late say where they were lost`() {
    val fired = NowcastRun(now, Trigger.ALARM, plannedAt = now - 91 * MINUTE - 2_000, dueAt = now - 91 * MINUTE - 2_000, receivedAt = now - 2_000, waited = 2_000, ended = 8_000, end = NowcastRun.End.ASKED)
    assertEquals(Triple(91 * MINUTE, 91 * MINUTE, 0L), Triple(fired.late, fired.firing, fired.rearmed))
    // Set again when the process started: the alarm itself was on time.
    val again = fired.copy(plannedAt = now - 2_000, armed = NowcastRun.Arm.START)
    assertEquals(Triple(91 * MINUTE, 0L, 91 * MINUTE), Triple(again.late, again.firing, again.rearmed))
    val exported = NowcastExport.json(NowcastRecording(), emptyList(), "1", now = now, runs = listOf(again)).getJSONArray("runs").getJSONObject(0)
    assertEquals(listOf(91 * MINUTE, 0L, 2_000L), listOf("rearmed", "firing", "waited").map(exported::getLong))
    assertEquals("START", exported.getString("armedBy"))
  }

  @Test fun `seven days are kept, what was there before comes in once, and a damaged day takes only itself`() {
    val store = NowcastRunStore(folder.root)
    val old = listOf(NowcastState.Run(now - day - MINUTE, now - day, now - day + 9_000, NowcastState.Run.Result.ERROR), NowcastState.Run(0, now - 2 * day))
    store.put(run(now, Outcome.CURRENT), now) { old }
    assertEquals(listOf(Trigger.LEGACY, Trigger.LEGACY, Trigger.ALARM), store.runs(now).map { it.trigger })
    assertEquals(listOf(null, NowcastRun.End.FAILED, NowcastRun.End.ASKED), store.runs(now).map { it.end })
    assertEquals(MINUTE, store.runs(now)[1].late)
    store.put(run(now, Outcome.FAILED), now) { error("only once") }
    assertEquals("the same run, rewritten", 3, store.runs(now).size)
    assertEquals(run(now, Outcome.FAILED), store.runs(now).last())
    File(folder.root, NowcastRunStore.DIR).listFiles()!!.single { it.name.startsWith("${(now - day) / day}.") }.writeText("{")
    assertEquals(2, store.runs(now).size)
    val later = now + 6 * day + 60 * MINUTE
    store.put(run(later, Outcome.CURRENT), later)
    assertEquals(listOf(now, later), store.runs(later).map { it.startedAt })
    for (i in 1..NowcastRunStore.DAY_MAX) store.put(run(later + i, Outcome.CURRENT), later + i)
    assertTrue(store.runs(later + 1_000).size <= NowcastRunStore.DAY_MAX + 1)
  }

  @Test fun `a full record comes back the same`() {
    val full = NowcastRun(now, Trigger.ALARM, now - 9, now - 99, NowcastRun.Arm.NETWORK, true, now - 5, 5, 1_000, 900, NowcastRun.Place.PHONE, 30,
      listOf(NowcastRun.Source(Kind.RADAR, 30, 700, Outcome.OLD, NowcastFault(NowcastCause.EXPIRED), now - MINUTE, "OLD"), NowcastRun.Source(Kind.RAINBOW, 30)), 800, 900, NowcastRun.End.CUT, NowcastFault(NowcastCause.RUN_TIMEOUT),
      NowcastRun.Device(true, false, false, true, NowcastRun.Network.MOBILE, false, false, true, 30, true), windowed = true)
    assertEquals(full, NowcastRun.of(JSONObject(full.json().toString())))
    assertTrue(full.device!!.asleep)
    assertFalse(full.device.copy(exempt = true).asleep)
  }

  @Test fun `answering is not bringing good data, skipping is no failure, and asking by hand hides nothing`() {
    val runs = listOf(run(now - 2 * day, Outcome.CURRENT), run(now - 50 * MINUTE, Outcome.OLD), run(now - 40 * MINUTE, Outcome.FAILED), run(now - 30 * MINUTE, Outcome.SKIPPED), run(now - 20 * MINUTE, Outcome.FAILED),
      run(now - MINUTE, Outcome.CURRENT, trigger = Trigger.MANUAL), run(now - MINUTE, Outcome.CURRENT, Kind.RADAR))
    val rainbow = NowcastMeasure.of(runs, Kind.RAINBOW, now)!!
    assertEquals(NowcastMeasure.Share(3, 1, 0) to NowcastMeasure.Share(4, 2, 1), rainbow.day to rainbow.week)
    assertEquals(2 to dns, rainbow.inRow to rainbow.failure)
    assertEquals(0, NowcastMeasure.of(runs, Kind.RADAR, now)!!.inRow)
    val status = NowcastStatus.of(NowcastStatus.Input(com.example.speech.StoredKey.Status.PRESENT, true, NowcastState(error = NowcastError.NETWORK, errorAt = now - 20 * MINUTE, manualAt = now - MINUTE), NowcastHours(0, 0), NoticeGate.OPEN,
      now = now, zone = ZoneOffset.UTC, runs = runs))
    assertEquals(com.example.phone.HealthCode.NETWORK, status.code)
    assertTrue(status.line(NowcastStatus.Line.TRIED)!!, "no respondió" in status.line(NowcastStatus.Line.TRIED)!!)
    assertTrue("2 seguidos" in status.line(NowcastStatus.Line.FAILED)!! && "DNS" in status.line(NowcastStatus.Line.FAILED)!!)
    assertEquals("24 h: 1 de 3 (0 con datos vigentes) · 7 días: 2 de 4 (1 con datos vigentes)", status.line(NowcastStatus.Line.SHARE))
    assertTrue("No cuenta" in status.line(NowcastStatus.Line.MANUAL)!!)
  }

  @Test fun `only data known to be current counts as current, and stopping is no failure`() {
    val all = Outcome.entries.mapIndexed { i, outcome -> run(now - (i + 1) * MINUTE, outcome) }
    val health = NowcastMeasure.of(all, Kind.RAINBOW, now)!!
    assertEquals(NowcastMeasure.Share(asked = 6, answered = 3, current = 1), health.day)
    val trace = NowcastTrace(NowcastRun(now, Trigger.ALARM)) { clock }
    trace.asks(Kind.RAINBOW)
    trace.heard(Kind.RAINBOW, Outcome.UNDATED)
    trace.judged(Kind.RAINBOW, Outcome.CURRENT, now - MINUTE, repeated = true)
    val ended = trace.finish(NowcastRun.End.ASKED)
    assertEquals("repeated data may still be current", Outcome.CURRENT to true, ended.sources.single().let { it.outcome to it.repeated })
    assertEquals(ended, NowcastRun.of(org.json.JSONObject(ended.json().toString())))
  }

  @Test fun `there is always something to export, and it never says who or where`() {
    val dir = File(folder.root, NowcastRecorder.DIR).apply { mkdirs() }
    File(dir, "recent.json.gz").writeText("roto")
    File(dir, "$now.episode.json.gz").writeText("roto")
    val recorder = NowcastRecorder(folder.root)
    assertEquals(2, recorder.damaged())
    val state = NowcastState(last = NowcastState.Check(now, WeatherPoint(-34.612, -58.377), null), error = NowcastError.NETWORK, warned = NowcastState.Warned(now, now, unposted = NowcastState.Waiting(null, "Villa Secreta")),
      radar = RadarNote(now, "RMA2", error = RadarError.NETWORK, errorAt = now))
    val runs = List(3) { run(now - it * MINUTE, Outcome.FAILED) }
    val file = NowcastExport.json(recorder.recording(), recorder.episodes(), "1.125.0", state, now, runs, NowcastMeasure.summary(runs, state, true, "NETWORK", now), recorder.damaged(), listOf("state"))
    assertEquals(listOf(NowcastExport.FORMAT, 0, 3, 2), listOf(file.getInt("format"), file.getJSONArray("episodes").length(), file.getJSONArray("runs").length(), file.getInt("damagedRecordings")))
    assertEquals("DNS", file.getJSONArray("runs").getJSONObject(0).getJSONArray("sources").getJSONObject(0).getJSONObject("fault").getString("cause"))
    assertEquals(3, file.getJSONObject("status").getJSONObject("rainbow").getInt("failuresInRow"))
    for (secret in listOf("34.6", "58.3", "Secreta", "RMA2", "$now".take(7))) assertFalse(secret, secret in file.toString())
    assertEquals("nothing at all", 0, NowcastExport.json(NowcastRecording(), emptyList(), "1").getJSONArray("runs").length())
  }

  @Test fun `what is cut keeps what it was waiting on, and what had ended keeps its answer`() {
    val trace = NowcastTrace(NowcastRun(now, Trigger.ALARM, receivedAt = now - 1_000, waited = 1_000)) { clock }
    val exchange = com.example.phone.ProviderHttp.Exchange().apply { failurePhase = com.example.phone.HealthCode.TLS }
    trace.asks(Kind.RADAR, exchange)
    trace.asks(Kind.RAINBOW)
    clock = 6_000
    trace.heard(Kind.RAINBOW, Outcome.CURRENT)
    trace.saved()
    clock = 15_000
    val run = trace.finish(NowcastRun.End.CUT, NowcastCause.RUN_TIMEOUT)
    assertEquals(NowcastFault(NowcastCause.RUN_TIMEOUT, phase = NowcastFault.Phase.TLS), run.source(Kind.RADAR)!!.fault)
    assertEquals(Outcome.CURRENT to true, run.source(Kind.RAINBOW)!!.let { it.outcome to run.inside(it) })
    assertEquals(false to true, run.inside(run.source(Kind.RADAR)!!) to run.savedInside)
    trace.heard(Kind.RADAR, Outcome.CURRENT)
    assertEquals("what arrives later is of nobody", run, trace.now)
  }

  @Test fun `asleep, position, sources and saving fit in what Android gives`() = runBlocking<Unit> {
    clock = 500
    val window = NowcastWindow(0) { clock }
    assertEquals(7_000L, window.room(7_000, 3_000))
    // The position took its three seconds.
    clock = 3_500
    assertEquals(NowcastWindow.MILLIS, clock + window.room(7_000, 3_000) + NowcastWindow.SAVES)
    val patience = SinarameRadar.Patience.ALARM.within(window.room(7_000, 3_000))
    assertTrue(patience.total == 5_500L && patience.download < patience.total && patience.call <= patience.download)
    assertTrue("never more than usual", SinarameRadar.Patience.ALARM.within(9_000) === SinarameRadar.Patience.ALARM)
    clock = 20_000
    assertEquals("nothing is made up once it is over", 0L to 0L, window.left() to window.room(7_000, 3_000))
    clock = 8_500
    assertEquals("too little to try", 0L, window.room(7_000, 800))
    assertFalse(SinarameRadar.Patience.ALARM.fits(window.left()))
    // Awake there is more, and what it waited in the queue is spent too.
    assertEquals(5_500L, NowcastWindow(0, RainNowcastReceiver.WORK_MILLIS) { clock }.room(7_000, 800))
  }

  @Test fun `the network brings back each source on its own, once`() {
    val hours = NowcastHours(0, 0)
    fun back(state: NowcastState) = NowcastRules.networkBack(state, hours, now, ZoneOffset.UTC)
    val later = now + 9 * MINUTE
    val offline = RadarNote(now - MINUTE, "RMA2", gap = RadarGap.OLD, error = RadarError.TIMEOUT, errorAt = now - MINUTE)
    val both = NowcastState(lastRunAt = now - MINUTE, nextCheckAt = later, radarCheckAt = later, error = NowcastError.NETWORK, radar = offline)
    assertEquals(now to now, back(both)!!.let { it.nextCheckAt to it.radarCheckAt })
    assertEquals("the alarm waits for its turn", now + 9 * MINUTE, NowcastRules.alarmAt(back(both)!!, hours, null, now, ZoneOffset.UTC))
    assertNull("it comes and goes", back(back(both)!!))
    assertEquals(now to later, back(both.copy(radar = offline.copy(error = null)))!!.let { it.nextCheckAt to it.radarCheckAt })
    assertEquals(later to now, back(both.copy(error = null))!!.let { it.nextCheckAt to it.radarCheckAt })
    assertEquals("Rainbow's key was rejected", later to now, back(both.copy(keyRejected = true))!!.let { it.nextCheckAt to it.radarCheckAt })
    assertNull("an old error of the radar", back(both.copy(error = NowcastError.SERVER, radar = offline.copy(at = now))))
    assertNull(NowcastRules.networkBack(both, NowcastHours(7 * 60, 7 * 60 + 1), now - now % day, ZoneOffset.UTC))
  }
}
