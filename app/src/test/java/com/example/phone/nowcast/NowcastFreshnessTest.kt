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

  /** The case of the owner: at 15:00, data of 14:20 with rain now; at 15:10, fresh data with rain at 15:25. */
  @Test fun `rain seen only by old data does not silence the notice of the real one`() {
    val old = decide(NowcastState(), now, 0, age = 40)
    assertFalse(old.given || old.missed)
    assertNotNull(decide(old.state, now + 10 * MINUTE, 15).notice)
  }

  @Test fun `old data changes nothing that is kept of the rain`() {
    fun NowcastState.rain() = listOf(last, rainAt, warned, fall, print)
    val dry = decide(NowcastState(), now, null).state
    val given = decide(NowcastState(), now, 20).state
    val raining = decide(given, now + 20 * MINUTE, 0).state
    for (before in listOf(NowcastState(), dry, given, raining)) for (startMinute in listOf(null, 0, 15)) {
      val after = decide(before, now + 25 * MINUTE, startMinute, rate = 9.0, age = 31)
      assertEquals("$startMinute", before.rain(), after.state.rain())
      assertFalse(after.given || after.missed || after.retract != null || after.kept != null)
    }
    // Neither does it make the next rain a missed one, nor hide that one was missed.
    assertTrue(decide(decide(dry, now + 10 * MINUTE, 0, age = 45).state, now + 20 * MINUTE, 0).missed)
  }

  @Test fun `a rain missed with nothing but old data around it is not one Rainbow did not see`() {
    var state = decide(NowcastState(), now, null, age = 40).state
    state = decide(state, now + 10 * MINUTE, null, age = 50).state
    val hours = NowcastHours(7 * 60, 23 * 60)
    val cause = NowcastRules.cause(state, state.last, now + 15 * MINUTE, home = false, noted = true, hours, java.time.ZoneOffset.UTC)
    assertEquals(NowcastRules.Cause(NowcastRules.Cause.Kind.NO_DATA), cause)
    assertEquals("Omisiones: 1 · sin datos útiles en 1", NowcastLog().omission(now + 15 * MINUTE, null, cause)!!.causes())
    // With one good check among them, it is Rainbow that did not see it.
    state = decide(state, now + 12 * MINUTE, null).state
    assertEquals(NowcastRules.Cause.Kind.UNSEEN, NowcastRules.cause(state, state.last, now + 15 * MINUTE, home = false, noted = true, hours, java.time.ZoneOffset.UTC)?.kind)
  }

  private fun frame(minute: Int, startMinute: Int?, age: Int? = 5, radar: RadarNote? = null, edit: (NowcastFrame) -> NowcastFrame = { it }) = (now + minute * MINUTE).let { at ->
    edit(NowcastFrame(at, slots = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (startMinute != null && minute + it in startMinute until startMinute + 40) 4.0 else 0.0, null) },
      snapshot = age?.let { old(at, it) }, radar = radar)) }

  @Test fun `the replay and the shadow leave the old data out as the real checks do`() {
    val frames = listOf(frame(0, 0, age = 40), frame(10, 25), frame(25, 25), frame(40, 25))
    val episode = NowcastEpisode(now, now + 90 * MINUTE, frames)
    for (rule in listOf(NowcastRule.CURRENT, NowcastRule.LOCAL)) assertEquals("$rule", listOf(now + 10 * MINUTE), NowcastReplay.run(episode, rule).map { it.at })
    assertEquals(NowcastReplay.run(episode, NowcastRule.CURRENT), NowcastReplay.run(NowcastEpisode.decode(episode.encode()), NowcastRule.CURRENT))
    assertEquals("the only dry check was with old data: no beginning was seen", emptyList<Any>(), NowcastReplay.rains(NowcastEpisode(now, now + 90 * MINUTE, listOf(frame(0, null, age = 40)) + frames.drop(2))))
    assertEquals("and that is no dry hour", 0L, NowcastRecording().plus(frame(0, null, age = 40), false).first.plus(frame(10, null), false).first.dryMillis)
  }

  @Test fun `the radar goes on with old data as it does without an answer`() {
    val on = RuleSet(radarAlerts = true)
    fun run(before: NowcastState, minute: Int, startMinute: Int, reading: NowcastRules.Reading?) = (now + minute * MINUTE).let { at ->
      NowcastStep.run(before, NowcastInput(at, place, reading, NowcastReply.Failed(NowcastError.SERVER).takeIf { reading == null }, old(at, 50), radar = radar(at, startMinute, RadarQuality.HIGH)),
        radarConfirms = false, rules = on) }
    val first = run(NowcastState(), 0, 20, reading(now, 0))
    assertEquals(run(NowcastState(), 0, 20, null).decision.notice, first.decision.notice)
    assertEquals(NowcastLog.Reason.ALONE, first.decision.notice?.reason)
    assertEquals("the same one, moved", now to now + 24 * MINUTE, run(first.state, 10, 14, reading(now + 10 * MINUTE, null)).decision.kept?.let { it.id to it.startAt })
    assertEquals("it did answer", now to null, first.state.answeredAt to first.state.error)
    assertEquals(old(now, 50), NowcastState.decode(first.state.encode()).data)
  }
}
