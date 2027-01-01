package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the source is asked (1.118.0): the same paces, moved to just after its data is renewed. */
class RainNowcastPaceTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val seven = LocalDateTime.of(2026, 12, 29, 7, 0).atZone(zone).toInstant().toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.604, -58.382), home = false)

  @Test fun `the calm pace comes earlier and the attentive one a little later, never sooner than ten minutes`() {
    val now = seven
    val snapshot = (now - 4 * MINUTE) / 1_000
    fun at(attentive: Boolean, age: Int, lag: Int = 0) =
      (NowcastRules.aligned(now + if (attentive) NowcastRules.ATTENTIVE else NowcastRules.CALM, attentive, (now - age * MINUTE) / 1_000, lag * MINUTE, now) - now) / MINUTE
    assertEquals("renewed every ten from minute 6, read a minute later", 17L, at(false, age = 4))
    assertEquals(20L, at(false, age = 1))
    assertEquals(11L, at(false, age = 0))
    assertEquals(19L, at(false, age = 4, lag = 2))
    assertEquals("the next one is seven minutes later", 10L, at(true, age = 4))
    assertEquals(12L, at(true, age = 9))
    assertEquals(11L, at(true, age = 0))
    assertEquals(10L, at(true, age = 1))
    for (unknown in listOf(null, snapshot - 3_600, snapshot + 3_600)) for (attentive in listOf(true, false))
      assertEquals("$unknown", now + 7, NowcastRules.aligned(now + 7, attentive, unknown, 0L, now))
  }

  /** A day of checks against a source that renews every ten minutes and publishes [lag] later. Returns the checks and the mean age of what they read. */
  private fun day(attentive: Boolean, lag: Long, known: Boolean): Pair<Int, Double> {
    var state = NowcastState()
    var now = seven + 3 * MINUTE
    val ages = ArrayList<Long>()
    while (now < seven + 16 * 60 * MINUTE) {
      val snapshot = Math.floorDiv(now - lag, NowcastRules.RENEWAL) * NowcastRules.RENEWAL
      ages += now - snapshot
      val before = state.last?.snapshot
      state = state.copy(last = NowcastState.Check(now, here.point, null, snapshot = (snapshot / 1_000).takeIf { known }))
      state = NowcastRules.paced(state.dated(state.last!!.snapshot, before, now), attentive, now)
      assertTrue(state.nextCheckAt - now >= NowcastRules.ALARM_GAP)
      // The alarm comes some seconds late.
      now = state.nextCheckAt + 4_000
    }
    return ages.size to ages.drop(6).average() / MINUTE
  }

  @Test fun `aligned checks read newer data and are no more than before`() {
    for (lag in listOf(0L, 150_000L, 6 * MINUTE)) {
      val (before, old) = day(attentive = false, lag = lag, known = false)
      val (after, new) = day(attentive = false, lag = lag, known = true)
      assertTrue("$lag: $before, $after", after <= before + 2)
      assertTrue("$lag: $old, $new", new <= lag / MINUTE.toDouble() + 2.5)
      assertTrue(day(attentive = true, lag = lag, known = true).first <= day(attentive = true, lag = lag, known = false).first)
    }
    assertTrue(day(attentive = true, lag = 0, known = true).first < NowcastRules.DAY_MAX)
  }

  @Test fun `it counts the repeated data and the shortest renewal`() {
    fun NowcastState.check(minute: Int, snapshot: Int, before: Int?) =
      dated((seven + snapshot * MINUTE) / 1_000, before?.let { (seven + it * MINUTE) / 1_000 }, seven + minute * MINUTE)
    val state = NowcastState().check(5, 0, null).check(15, 10, 0).check(16, 10, 10).check(26, 16, 10).dated(null, 3, seven)
    assertEquals(4 to 1, state.usage.let { it.dated to it.repeated })
    assertEquals(6 * MINUTE, state.renewal.fastest)
    assertEquals(state, NowcastState.decode(state.encode()))
    assertEquals("another month", 0 to 0, state.copy(usage = state.usage.copy(month = "2026-11")).usage.at(java.time.LocalDate.of(2026, 12, 1)).let { it.dated to it.repeated })
    assertEquals("a source that stopped says nothing", NowcastState().renewal, NowcastState().check(25, 0, null).renewal)
  }

  @Test fun `a start that jumps, a radar that sees it come and a notice in force are watched closely`() {
    val now = seven
    val previous = NowcastState.Check(now - 20 * MINUTE, here.point, now + 100 * MINUTE, snapshot = 1)
    fun shifted(minutes: Int, snapshot: Long? = 2, place: NowcastPlace = here) = NowcastRules.shifted(previous, NowcastRules.Onset(now + minutes * MINUTE, 1.0, 9), place, now, snapshot)
    assertTrue(shifted(116))
    assertFalse(shifted(115))
    assertFalse("the same data", shifted(150, snapshot = 1))
    assertFalse("another origin", shifted(150, place = here.copy(home = true)))
    assertFalse(NowcastRules.shifted(previous, null, here, now, 2))
    fun attentive(shifted: Boolean = false, radar: RadarNote.View? = null, quality: RadarQuality = RadarQuality.MEDIUM) = NowcastRules.attentive(NowcastRules.Reading(false, null), null, null, null, now,
      radar?.let { RadarNote(now, "RMA2", it, quality = quality) }, shifted)
    assertFalse(attentive())
    assertFalse(attentive(radar = RadarNote.View.DRY))
    assertTrue(attentive(shifted = true))
    assertTrue(attentive(radar = RadarNote.View.ARRIVAL))
    assertFalse(attentive(radar = RadarNote.View.ARRIVAL, quality = RadarQuality.LOW))
  }

  /** [hours] of alarms against Rainbow as [asks] leaves it after each of its checks. Returns the runs and how many asked it. */
  private fun chain(attentive: Boolean, hours: Int = 3, asks: (NowcastState, Long) -> NowcastState): Pair<List<Long>, Int> {
    var state = NowcastState()
    var now = seven + 60 * MINUTE
    var asked = 0
    val runs = ArrayList<Long>()
    while (now < seven + (60 + hours * 60) * MINUTE) {
      val rainbow = NowcastRules.due(state, NowcastHours(), now, zone)
      assertTrue("each run has something to ask", rainbow || NowcastRules.radarDue(state, NowcastHours(), now, zone))
      runs += now
      state = state.copy(lastRunAt = now)
      state = if (rainbow) NowcastRules.paced(asks(state.copy(checkedAt = now), now).also { asked++ }, attentive, now) else NowcastRules.radarPaced(state, attentive, now)
      state = NowcastState.decode(state.encode())
      now = NowcastRules.alarmAt(state, NowcastHours(), null, now, zone)
    }
    return runs to asked
  }

  @Test fun `one alarm serves both sources, six an hour at most`() {
    val states = mapOf<String, (NowcastState, Long) -> NowcastState>(
      "both" to { state, now -> state.copy(last = NowcastState.Check(now, here.point, null, snapshot = Math.floorDiv(now, NowcastRules.RENEWAL) * 600)) },
      "a wait that ends between two checks" to { state, now -> state.failed(NowcastReply.Failed(NowcastError.QUOTA, 33 * MINUTE), now) },
      "a short wait" to { state, now -> state.failed(NowcastReply.Failed(NowcastError.QUOTA, 3 * MINUTE), now) },
      "the key" to { state, now -> state.failed(NowcastReply.Failed(NowcastError.KEY), now) },
      "a month" to { state, now -> state.failed(NowcastReply.Failed(NowcastError.QUOTA, 31 * 24 * 60 * MINUTE), now) })
    for ((name, asks) in states) for (attentive in listOf(true, false)) {
      val (runs, asked) = chain(attentive, asks = asks)
      assertTrue(name, runs.zipWithNext().all { (a, b) -> b - a >= NowcastRules.ALARM_GAP })
      assertTrue("$name: ${runs.size}", runs.size <= 18 && runs.size >= if (attentive) 15 else 9)
      assertEquals(name, when (name) { "the key", "a month" -> 1; "both", "a short wait" -> runs.size; else -> asked }, asked)
    }
    assertEquals("no radar within reach", 60 * MINUTE, NowcastRules.radarPaced(NowcastState(radar = RadarNote(seven, null, gap = RadarGap.OUT_OF_REACH)), false, seven).radarCheckAt - seven)
    assertEquals("the wait of Rainbow is not moved by the radar", 7L, NowcastRules.radarPaced(NowcastState(nextCheckAt = 7), true, seven).nextCheckAt)
  }

  @Test fun `what two forecasts share is compared, and it only counts`() {
    fun slots(from: Int, rate: (Int) -> Double?) = List(240) { NowcastSlot(seven + (from + it) * MINUTE, seven + (from + it + 1) * MINUTE, rate(from + it), null) }
    val rain = { minute: Int -> if (minute in 60..100) 1.5 else 0.0 }
    val print = ForecastPrint.of(slots(3, rain), seven)!!
    assertEquals(true, print.same(slots(14, rain)))
    assertEquals(false, print.same(slots(14) { if (it in 65..100) 1.5 else 0.0 }))
    assertEquals("its rain has gone by: dry and dry proves nothing", null, print.same(slots(110, rain)))
    assertEquals("too little in common", null, print.same(slots(200, rain)))
    assertEquals(print, ForecastPrint.of(print.json()))
    fun NowcastState.check(minute: Int, snapshot: Long, rate: (Int) -> Double?) =
      copy(last = NowcastState.Check(seven + minute * MINUTE, here.point, null, snapshot = snapshot)).printed(this, slots(minute, rate))
    val state = NowcastState().check(0, 1, rain).check(10, 1, rain).check(20, 2, rain).check(30, 2) { 0.7 }.check(40, 3) { 0.9 }
    assertEquals("four compared: one with new data and the same words, one the other way round", Triple(4, 1, 1), state.usage.let { Triple(it.compared, it.changed, it.unchanged) })
    assertEquals(state, NowcastState.decode(state.encode()))
  }

  @Test fun `a radar day counts its images and bytes`() {
    val day = java.time.LocalDate.of(2026, 12, 29)
    val state = (0..8).fold(NowcastState()) { all, i -> all.downloaded(day.plusDays(i.toLong()), 2, 90_000).downloaded(day.plusDays(i.toLong()), 1, 50_000) }
    assertEquals(NowcastState.RadarDay("2027-01-06", 3, 140_000) to 7, state.radarUse.last() to state.radarUse.size)
    assertEquals(state.radarUse, NowcastState.decode(state.encode()).stopped().radarUse)
    assertEquals("without it, as of 1.118.0", 9L, NowcastState.decode("""{"nextCheckAt":9}""").radarCheckAt)
  }
}
