package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.119.0: data older than 30 minutes and a radar of low quality decide nothing. */
class NowcastFreshnessTest {
  private val now = 1_790_000_000_000L
  private val place = NowcastPlace(WeatherPoint(-34.6, -58.38), home = false)
  private fun old(at: Long, minutes: Int) = (at - minutes * MINUTE) / 1_000
  private fun reading(at: Long, startMinute: Int?, rate: Double = 4.0) = NowcastRules.read(List(240) {
    NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (startMinute != null && it >= startMinute) rate else 0.0, null) }, at)!!
  private fun radar(at: Long, startMinute: Int, quality: RadarQuality) = RadarNote(at, "RMA2", RadarNote.View.ARRIVAL, at + startMinute * MINUTE, at - 12 * MINUTE, quality = quality)
  private fun decide(before: NowcastState, at: Long, startMinute: Int?, rate: Double = 4.0, age: Int? = 5, radar: RadarNote? = null, confirms: Boolean = false, rules: RuleSet = RuleSet()) =
    NowcastRules.decide(before, reading(at, startMinute, rate), place, at, radar, confirms, age?.let { old(at, it) }, rules = rules)

  @Test fun `data older than 30 minutes gives, confirms and takes back nothing`() {
    assertNotNull(decide(NowcastState(), now, 20, age = 30).notice)
    assertNotNull("without its age, as always", decide(NowcastState(), now, 20, age = null).notice)
    val stale = decide(NowcastState(), now, 20, age = 31)
    assertFalse(stale.given || stale.askAround)

    // A light rain seen by old data is not confirmed by the next one.
    val light = decide(NowcastState(), now, 24, rate = 0.5, age = 31)
    assertNull(decide(light.state, now + 10 * MINUTE, 14, rate = 0.5).notice)
    assertNotNull(decide(decide(NowcastState(), now, 24, rate = 0.5).state, now + 10 * MINUTE, 14, rate = 0.5).notice)

    // Two checks without the rain of a notice, with old data, leave it there.
    val given = decide(NowcastState(), now, 24).state
    val one = decide(given, now + 8 * MINUTE, null, age = 31)
    val two = decide(one.state, now + 18 * MINUTE, null, age = 35)
    assertEquals(null to null, one.retract to two.retract)
    assertTrue(two.state.warned!!.live)
    // Rain that began, by old data, is not announced either.
    assertNull(decide(decide(NowcastState(), now, null).state, now + 10 * MINUTE, 0, age = 31).late)
  }

  @Test fun `expired wet readings cannot silence a fresh alert or an independent radar`() {
    val old = decide(NowcastState(), now, 0, age = 31)
    assertNull(old.state.last)
    assertFalse(old.missed)
    assertNotNull(decide(old.state, now + 10 * MINUTE, 15).notice)
    val alone = decide(NowcastState(), now, 0, age = 31, radar = radar(now, 20, RadarQuality.HIGH), rules = RuleSet(radarAlerts = true))
    assertEquals(NowcastLog.Reason.ALONE, alone.notice?.reason)
  }

  @Test fun `a radar of low quality confirms, moves and counts nothing`() {
    fun light(quality: RadarQuality) = decide(NowcastState(), now, 20, rate = 1.5, radar = radar(now, 20, quality), confirms = true).notice
    assertEquals(NowcastLog.Reason.RADAR, light(RadarQuality.HIGH)?.reason)
    assertEquals(NowcastLog.Reason.RADAR, light(RadarQuality.MEDIUM)?.reason)
    assertNull(light(RadarQuality.LOW))

    val alone = NowcastRules.unanswered(NowcastState(), radar(now, 20, RadarQuality.HIGH), place, now, RuleSet(radarAlerts = true)).state
    fun moved(quality: RadarQuality) = NowcastRules.unanswered(alone, radar(now + 5 * MINUTE, 20, quality), place, now + 5 * MINUTE, RuleSet(radarAlerts = true)).kept?.startAt
    assertEquals(now + 25 * MINUTE to null, moved(RadarQuality.MEDIUM) to moved(RadarQuality.LOW))

    val given = decide(NowcastState(), now, 20).state
    assertNotNull(decide(given, now + 5 * MINUTE, 15, radar = radar(now + 5 * MINUTE, 15, RadarQuality.MEDIUM)).seconded)
    assertNull(decide(given, now + 5 * MINUTE, 15, radar = radar(now + 5 * MINUTE, 15, RadarQuality.LOW)).seconded)

    // It is recorded all the same, and is no hit of the radar.
    val low = decide(NowcastState(), now, null, radar = radar(now, 20, RadarQuality.LOW))
    assertNotNull(low.radarOnly)
    fun score(quality: RadarQuality?) = NowcastLog(listOf(NowcastLog.Record(1, now, NowcastLog.Kind.RADAR, answer = NowcastLog.Answer.YES, delivery = null,
      radar = NowcastLog.RadarSaid("RMA2", RadarNote.View.ARRIVAL, now, 12, quality)))).radar()
    assertEquals(NowcastLog.Score(1, 1, 1, 1), score(RadarQuality.MEDIUM))
    assertEquals("before 1.118.0 it was not measured", NowcastLog.Score(1, 1, 1, 1), score(null))
    assertEquals(0, score(RadarQuality.LOW).answered)
  }
}
