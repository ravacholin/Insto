package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Avisar cuando esté por parar» (1.120.0): when it goes out, what it says later and how it is measured. JVM only. */
class RainStopTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.604, -58.382), home = false)
  private fun at(minute: Int) = now + minute * MINUTE

  private fun check(before: RainStop?, minute: Int, on: Boolean = true, data: Int? = minute, place: NowcastPlace = here, taken: Boolean = false, stale: Boolean = false, end: RainEnd? = null, rate: (Int) -> Double?): RainStop.Step {
    val slots = List(240) { NowcastSlot(at(minute + it), at(minute + it + 1), rate(minute + it), null) }
    val seen = RainFollow.Seen(at(minute), place, NowcastRules.read(slots, at(minute))!!, slots, RainOutlook.Doubts(stale), data?.let { at(it) / 1_000 }, before = end)
    ended = seen.end.kept
    return RainStop.step(before, seen, on, taken)
  }
  /** What the last check left of the end of the rain. */
  private var ended: RainEnd? = null
  /** What fired, by minute. */
  private fun run(minutes: IntProgression, on: Boolean = true, data: (Int) -> Int? = { it }, rate: (Int) -> Double?): Map<Int, RainStop.Step> {
    var kept: RainStop? = null
    ended = null
    return minutes.associateWith { minute -> check(kept, minute, on, data(minute), end = ended, rate = rate).also { step -> kept = step.stop?.let { RainStop.of(org.json.JSONObject(it.json().toString())) } } }
  }
  private fun Map<Int, RainStop.Step>.fired() = filterValues { it.fires }.keys.toList()
  private fun rain(until: Int, mm: Double = 1.0, back: Int = 999) = { minute: Int -> if (minute < until || minute >= back) mm else 0.0 }

  @Test fun `once per rain, twenty minutes before its end at most`() {
    val checks = run(0..90 step 10, rate = rain(60, back = 130))
    assertEquals(listOf(40), checks.fired())
    val says = checks.getValue(40).says!!
    assertEquals("Para cerca de las 16:00" to "Seco hasta cerca de las 17:10", RainStopText.title(says, at(40), zone) to RainStopText.detail(says, at(40), null, zone))
    assertEquals(at(90), says.until)
    assertEquals("Ya no llueve", RainStopText.title(checks.getValue(60).says!!, at(60), zone))
    assertEquals("turned off", emptyList<Int>(), run(0..90 step 10, on = false, rate = rain(60)).fired())
  }

  @Test fun `it needs a rain, a window after it and two data that agree`() {
    assertEquals("a pause of twenty minutes", emptyList<Int>(), run(0..60 step 10, rate = rain(40, back = 60)).fired())
    assertEquals("a window of forty", listOf(20), run(0..30 step 10, rate = rain(40, back = 80)).fired())
    assertEquals("nothing is known of what comes", emptyList<Int>(), run(0..40 step 10) { if (it < 40) 1.0 else if (it in 95..110) null else 0.0 }.fired())
    assertEquals("the same data again", emptyList<Int>(), run(0..10 step 10, data = { 0 }, rate = rain(25)).fired())
    assertEquals("seen dry by another", listOf(20), run(0..20 step 10, data = { if (it < 20) 0 else 20 }, rate = rain(18, mm = 4.0)).fired())
    assertEquals("the same drizzle looked at twice is one check", emptyList<Int>(), run(0..20 step 10, data = { if (it < 20) 0 else 20 }, rate = rain(18)).fired())
    assertEquals("one check of drizzle", emptyList<Int>(), run(0..10 step 10, rate = rain(6)).fired())
    assertEquals("one check of moderate rain", listOf(10), run(0..10 step 10, rate = rain(6, mm = 4.0)).fired())
    // It said 15:50 and then 15:25: they do not agree, and the next one does.
    var kept = check(null, 0, rate = rain(50, 4.0)).stop
    kept = check(kept, 10, rate = rain(25, 4.0)).also { assertFalse(it.fires) }.stop
    assertTrue(check(kept, 20, rate = rain(25, 4.0)).fires)
  }

  @Test fun `another notice, old data and another city`() {
    val kept = check(check(null, 0, rate = rain(30)).stop, 5, on = false, rate = rain(30)).stop
    assertFalse(check(kept, 15, taken = true, rate = rain(30)).fires)
    assertEquals(kept, check(kept, 15, stale = true, rate = rain(30)).stop)
    assertTrue(check(kept, 15, rate = rain(30)).fires)
    val away = NowcastPlace.of(WeatherPoint(-34.15, -58.38), home = false)
    check(kept, 15, place = away, rate = rain(30)).let { assertTrue(it.left); assertFalse(it.fires) }
    assertEquals("the habitual locality says nothing of where the phone is", kept, check(kept, 15, place = NowcastPlace.of(away.point, home = true), rate = rain(30)).stop)
  }

  @Test fun `an end that moves only changes the words`() {
    var kept: RainStop? = null
    for (minute in 0..20 step 10) kept = check(kept, minute, rate = rain(40)).stop
    assertEquals(at(20), kept?.given?.id)
    val longer = check(kept, 30, rate = rain(90))
    assertFalse(longer.fires)
    assertEquals("Sigue lloviendo, hasta cerca de las 16:30", RainStopText.title(longer.says!!, at(30), zone))
    val again = check(check(longer.stop, 55, rate = rain(90)).stop, 75, rate = rain(90))
    assertFalse("once per rain", again.fires)
    assertEquals("Para cerca de las 16:30", RainStopText.title(again.says!!, at(75), zone))
    assertNull("its time on screen is over", check(check(again.stop, 91, rate = rain(90)).stop, 122, rate = rain(90)).says)
    // Another rain, forty minutes later, has its own.
    val next = check(check(again.stop, 140, rate = rain(160)).stop, 150, rate = rain(160))
    assertTrue(next.fires)
  }

  @Test fun `it is measured apart and by Rainbow alone`() {
    fun record(vararg checks: Pair<Int, Boolean>) = checks.fold(RainStopRecord(at(0), false, 1L, at(15), at(75), NowcastLog.Delivery.POSTED)) { all, (minute, raining) -> all.checked(at(minute), false, 1L, raining) }
    val good = record(10 to true, 20 to false, 40 to false, 60 to false, 80 to true)
    assertEquals(at(20) to true, good.dryAt to good.kept)
    val back = record(20 to false, 40 to true)
    assertEquals(at(40) to false, back.againAt to back.kept)
    val on = record(20 to true, 40 to true)
    assertEquals(false, on.kept)
    assertNull("nobody looked", record(20 to false, 70 to false).kept)
    assertNull("somewhere else", record(20 to false).checked(at(40), false, 2L, false).kept)
    val log = NowcastLog(stops = listOf(good, back, on))
    assertEquals(log, NowcastLog.decode(log.encode()))
    assertEquals("Avisos de que para la lluvia: 3 · se cumplieron 1 de 3 · siguió lloviendo en 1 · volvió a llover antes de lo dicho en 1 · primera consulta seca a 5 min de la hora prevista. " +
      "Según Rainbow, no según vos: no cuenta en los aciertos.", RainStopRecord.summary(log.stops))
    assertEquals("none of it is in the score", NowcastLog().sources() to NowcastLog().omissions(), log.sources() to log.omissions())
  }

  @Test fun `the examples say what a real one would`() {
    fun of(example: NowcastExample) = example.says(now, zone)
    assertEquals("Llueve, hasta cerca de las 15:40" to "Moderada · luego seco hasta cerca de las 16:50", of(NowcastExample.RAINING))
    assertEquals("La lluvia afloja, hasta cerca de las 15:30", of(NowcastExample.EASING)?.first)
    assertEquals("Ya no llueve" to "Seco hasta cerca de las 16:10", of(NowcastExample.DRY))
    assertEquals("Para cerca de las 15:15" to "Seco hasta cerca de las 16:25", of(NowcastExample.STOPS))
    assertNull(of(NowcastExample.BEGINS))
  }

  @Test fun `the example goes through one rain, with the same end in every stage`() {
    val (first, _) = NowcastExample.LIFE.first()
    val rain = RainOutlook.read(first.slots(now, at(15)), now) as RainOutlook.Ahead.Rain
    assertEquals(at(15) to RainOutlook.End.At(at(55)), rain.start to rain.end)
    val said = NowcastExample.LIFE.drop(1).map { (example, minutes) -> example.says(at(minutes), zone) }
    assertEquals(listOf("Llueve, hasta cerca de las 15:55", "La lluvia afloja, hasta cerca de las 15:55", "Ya no llueve"), said.map { it?.first })
    assertTrue("$said", said.all { "hasta cerca de las 17:05" in it!!.second })
    assertEquals("none is left out", NowcastExample.entries.toSet(), NowcastExample.LIFE.map { it.first }.toSet() + NowcastExample.OTHERS)
  }

  @Test fun `the files of before are read`() {
    val state = NowcastState.decode("""{"rainAt":5,"warned":{"id":1,"first":2,"shown":2,"live":true,"retracted":false},"print":null}""")
    assertEquals(1L to null, state.warned?.id to state.stop)
    val log = NowcastLog.decode("""{"records":[{"id":1,"start":2,"kind":"PREDICTION","answer":"YES","rule":5,"delivery":"POSTED"}],"sources":[]}""")
    assertEquals(1 to emptyList<RainStopRecord>(), log.records.size to log.stops)
    val kept = check(check(null, 0, rate = rain(30)).stop, 10, rate = rain(30)).stop
    assertEquals(kept, NowcastState.decode(NowcastState(stop = kept).encode()).stop)
  }

  @Test fun `the same data looked at twice is one check with rain`() {
    val once = check(null, 0, data = 0, rate = rain(60)).stop!!
    val again = check(once, 10, data = 0, rate = rain(60)).stop!!
    assertEquals(1 to false, again.wets to again.enough)
    assertTrue("other data that says the same is another", check(once, 10, data = 10, rate = rain(60)).stop!!.enough)
    assertTrue("without its date each one counts", check(check(null, 0, data = null, rate = rain(60)).stop, 10, data = null, rate = rain(60)).stop!!.enough)
    // The same data with another end shows it, and does not confirm it.
    val agreed = check(check(null, 0, rate = rain(60)).stop, 10, rate = rain(60)).stop!!
    val moved = check(agreed, 15, data = 10, rate = rain(30))
    assertEquals(Triple(at(30), false, false), Triple(moved.stop!!.endAt, moved.stop!!.agreed, moved.fires))
  }

  @Test fun `while it is not known to be over nothing sounds and its notice says so`() {
    val drops = { minute: Int -> if (minute < 30 || minute in 30..90 && minute % 4 == 0) 1.0 else 0.0 }
    assertEquals(emptyList<Int>(), run(0..60 step 10) { if (it < 10) 1.0 else drops(it).takeIf { _ -> it >= 30 } ?: 1.0 }.filterKeys { it >= 30 }.fired())
    var kept: RainStop? = null
    for (minute in 0..20 step 10) kept = check(kept, minute, rate = rain(40)).stop
    val unsure = check(kept, 40, rate = { if (it % 4 == 0) 0.5 else 0.0 })
    assertFalse(unsure.fires)
    assertEquals("Parece que está parando" to "Todavía puede lloviznar", unsure.says!!.let { RainStopText.title(it, at(40), zone) to RainStopText.detail(it, at(40), null, zone) })
    assertEquals("the same notice once it rains again", kept?.given?.id, check(unsure.stop, 50, rate = rain(80)).stop?.given?.id)
    val record = RainStopRecord(at(0), false, 1L, at(15), at(75), NowcastLog.Delivery.POSTED)
    assertEquals(null to at(20), record.checked(at(20), false, 1L, null).let { it.dryAt to it.seenAt })
  }
}
