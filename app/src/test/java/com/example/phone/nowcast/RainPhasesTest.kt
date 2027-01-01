package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.PlaceClock
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phases of a rain and «Viene más fuerte» (1.118.0). */
class RainPhasesTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.60372, -58.38159), home = false)
  private val clock = PlaceClock(-3 * 3600)

  private fun slots(at: Long, rate: (Int) -> Double?) = List(240) { i -> (at + i * MINUTE).let { NowcastSlot(it, it + MINUTE, rate(((it - now) / MINUTE).toInt()), null) } }
  private fun rain(rate: (Int) -> Double?) = RainOutlook.read(slots(now, rate), now) as RainOutlook.Ahead.Rain
  private fun phases(vararg minutes: Pair<Int, Double?>) =
    RainPhase.of(minutes.flatMap { (n, rate) -> List(n) { NowcastSlot(0, 1, rate, null) } }).joinToString(" ") { "${it.kind.name}:${it.minutes}" }

  @Test fun `each stretch is what its minutes are, and what is not known is never dry`() {
    assertEquals("LIGHT:10 HEAVY:20 PAUSE:8 UNKNOWN:12 MODERATE:15", phases(10 to 1.0, 20 to 12.0, 8 to 0.0, 12 to null, 15 to 4.0))
    assertEquals("a loose minute goes with what is around", "LIGHT:21", phases(10 to 1.0, 1 to 9.0, 10 to 1.0))
    assertEquals("nor when it is short", "LIGHT:10 UNKNOWN:12 LIGHT:10", phases(10 to 1.0, 10 to 0.0, 2 to null, 10 to 1.0))
    val many = phases(*Array(20) { (5 + it) to if (it % 2 == 0) 1.0 else 9.0 }).split(" ")
    assertTrue("$many", many.size in 2..RainPhase.MAX)
    assertEquals("no minute is lost", (5..24).sum(), many.sumOf { it.substringAfter(':').toInt() })
    assertEquals("", phases())
  }

  @Test fun `the strip goes from the start to the end, with its heaviest moment`() {
    val rain = rain { when (it) { in 20 until 30 -> 1.0; in 30 until 45 -> 20.0; in 45 until 60 -> 3.0; else -> 0.0 } }
    val strip = RainOutlook.strip(rain, now, clock)!!
    assertEquals("~15:20" to "~16:00", strip.from to strip.until)
    assertEquals("Desde ~15:20 hasta ~16:00: 10 min débil, 15 min fuerte y 15 min moderada.", strip.spoken)
    assertEquals("~15:30", RainOutlook.strongest(rain, now, clock))
    assertEquals(listOf(0f, 0.25f, 0.625f, 1f), strip.bars().map { it.left } + strip.bars().last().right)
    assertTrue(strip.bars().let { it[1].height > it[2].height && it[2].height > it[0].height })
    val even = rain { if (it in 20 until 50) 1.0 else 0.0 }
    assertEquals(1 to null, RainOutlook.strip(even, now, clock)!!.phases.size to RainOutlook.strongest(even, now, clock))
    val gap = RainStrip(listOf(RainPhase(RainPhase.Kind.UNKNOWN, 5), RainPhase(RainPhase.Kind.PAUSE, 5)), "a", "b").bars()
    assertEquals(listOf(true, false), gap.map { it.outline })
  }

  @Test fun `the closed notice has the confidence only when it fits`() {
    val trust = NowcastConfidence.Trust(NowcastConfidence.HIGH, listOf(NowcastConfidence.Source.RADAR, NowcastConfidence.Source.SMN))
    assertEquals("Fuerte · unos 40 min · 8 mm · confianza alta", NowcastText.brief("Fuerte · unos 40 min · 8 mm", trust))
    val long = "Moderada · al menos 3 h 40 · al menos 11 mm"
    assertEquals(long, NowcastText.brief(long, trust))
    assertEquals("Fuerte", NowcastText.brief("Fuerte", null))
    assertEquals("Más fuerte ~15:40 · Confianza alta" to null, NowcastText.more("~15:40", NowcastConfidence.HIGH) to NowcastText.more(null, null))
    assertEquals("Rainbow Weather, radar SINARAME, SMN", NowcastText.sources(trust))
    for (example in NowcastExample.entries) assertNotNull("$example", RainOutlook.read(example.slots(now, now), now) as? RainOutlook.Ahead.Rain)
    assertTrue(rain { NowcastExample.GAPS.slots(now, now)[it].rate }.phases.map { it.kind }.containsAll(listOf(RainPhase.Kind.UNKNOWN, RainPhase.Kind.PAUSE)))
  }

  // ---- «Viene más fuerte» -------------------------------------------------------------------------------------------------

  private fun check(state: NowcastState, minute: Int, snapshot: Long? = minute.toLong(), place: NowcastPlace = here, rate: (Int) -> Double?): NowcastRules.Decision {
    val at = now + minute * MINUTE
    return NowcastRules.decide(state, NowcastRules.read(slots(at, rate), at)!!, place, at, snapshot = snapshot?.let { now / 1_000 + it })
  }
  /** Announced as heavy, at 8 mm/h, for minute 20. */
  private val announced = check(NowcastState(), 0) { if (it >= 20) 8.0 else 0.0 }
  private fun next(state: NowcastState = announced.state, minute: Int = 10, snapshot: Long? = minute.toLong(), mm: Double, from: Int = 30) =
    check(state, minute, snapshot) { if (it >= from) mm else if (it >= 20) 8.0 else 0.0 }

  @Test fun `much more than the heavy rain announced is announced once more`() {
    assertEquals(8.0, announced.state.fall.told!!, 0.0)
    val worse = next(mm = 16.0)
    assertEquals(now + 30 * MINUTE to 16.0, worse.heavier!!.let { it.startAt to it.heaviest })
    assertEquals(16.0, worse.state.fall.heavy!!.floor!!, 0.0)
    assertEquals(worse.state, NowcastState.decode(worse.state.encode()))
    assertNull("less than twice", next(mm = 15.9).heavier)
    assertNull("the same data", next(snapshot = 0L, mm = 30.0).heavier)
    assertNull("too far", next(mm = 30.0, from = 36).heavier)
    assertNull("too near", next(minute = 18, mm = 30.0, from = 20).heavier)
    assertNull("a loose minute", check(announced.state, 10) { if (it == 30) 60.0 else if (it >= 20) 8.0 else 0.0 }.heavier)
    // After 3 mm/h heavier than that is «fuerte» for the first time, by the usual way.
    val moderate = check(NowcastState(), 0) { if (it >= 20) 3.0 else 0.0 }
    assertEquals(true to null, next(moderate.state, mm = 30.0, from = 20).let { it.kept!!.loud to it.heavier })
    // Once per rain, however much it grows, also while it falls.
    var state = worse.state
    for (minute in 20..70 step 10) check(state, minute) { if (it >= minute + 10) 100.0 else 16.0 }.also { assertNull("$minute", it.heavier); state = it.state }
  }

  @Test fun `it moves, it is taken back by two checks, and it is left behind with its place`() {
    val worse = next(mm = 20.0)
    val id = worse.heavier!!.id
    val moved = next(worse.state, 15, mm = 20.0, from = 34)
    assertEquals(id to now + 34 * MINUTE, moved.heavierKept!!.let { it.id to it.startAt })
    // The heavy rain goes on, but nothing like what was said.
    val doubt = next(worse.state, 15, mm = 8.0)
    assertNull(doubt.heavierRetract)
    assertEquals(id, next(doubt.state, 25, mm = 8.0).heavierRetract)
    val away = NowcastPlace.of(WeatherPoint(-34.92, -57.95), home = false)
    val left = check(worse.state, 15, place = away) { 0.0 }
    assertTrue(id in left.abandoned)
    assertEquals(NowcastState.Fall(), left.state.fall)
  }
}
