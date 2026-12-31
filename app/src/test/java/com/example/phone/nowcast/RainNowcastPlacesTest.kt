package com.example.phone.nowcast

import com.example.phone.FollowUp
import com.example.phone.FollowUpContext
import com.example.phone.FollowUpResolver
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.HourlyAsk
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The place of each rain (1.118.0): what is kept of one place is not about another. */
class RainNowcastPlacesTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val point = WeatherPoint(-34.604, -58.382)
  /** [km] to the south. */
  private fun away(km: Double, home: Boolean = false) = NowcastPlace.of(WeatherPoint(point.latitude - km / 111.2, point.longitude), home, "otra".takeIf { home })
  private val here = away(0.0)
  private fun reading(at: Long, startsAt: Long?, mm: Double) = NowcastRules.read(List(240) {
    NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (startsAt != null && at + it * MINUTE >= startsAt) mm else 0.0, null) }, at)!!
  /** A check [minute] minutes from now that sees the rain begin at [start]. */
  private fun NowcastState.check(minute: Int, start: Int?, place: NowcastPlace = here, mm: Double = 3.0, radar: RadarNote? = null) = (now + minute * MINUTE).let { at ->
    NowcastRules.decide(this, reading(at, start?.let { now + it * MINUTE }, mm), place, at, radar) }
  private fun back(state: NowcastState) = NowcastState.decode(state.encode()).also { assertEquals(state, it) }

  @Test fun `rain in another city is another rain`() {
    val raining = back(NowcastState().check(0, 0).state)
    assertEquals(point, raining.rainPoint)
    assertNull("the same rain, here", raining.check(20, 35).notice)
    assertNotNull(raining.check(20, 35, away(300.0)).notice)

    val warned = back(NowcastState().check(0, 20).state)
    val there = warned.check(10, 25, away(300.0))
    assertEquals(listOf(now), there.abandoned)
    assertNull(there.retract)
    assertEquals(now + 10 * MINUTE, there.notice!!.id)
    assertNotEquals(warned.episode!!.id, there.state.episode!!.id)
    assertEquals("and with nothing to say there, it is gone all the same", listOf(now) to null, warned.check(10, null, away(300.0)).let { it.abandoned to it.state.warned })
  }

  @Test fun `a walk of three kilometres is under the same rain`() {
    val warned = NowcastState().check(0, 20).state
    val walked = warned.check(10, 22, away(3.0))
    assertEquals(emptyList<Long>() to null, walked.abandoned to walked.notice)
    assertEquals(now + 22 * MINUTE, walked.moved!!.startAt)
    assertEquals(point, walked.state.warned!!.point)
    assertEquals(warned.episode, walked.state.episode)
    val rain = walked.state.check(25, 25, away(3.0))
    assertFalse(rain.missed)
    assertNull(rain.state.check(35, 50, away(3.0)).notice)
    assertTrue("nine and a bit is here, eleven is not", warned.check(10, 20, away(9.5)).abandoned.isEmpty() && warned.check(10, 20, away(11.0)).abandoned.isNotEmpty())
  }

  @Test fun `the other origin only counts from nearby`() {
    val home = away(300.0, home = true)
    val far = NowcastState().check(0, 20, home).state
    assertNotNull(far.check(5, 22).notice)
    assertEquals("and it is left as it was", far.homeWarned, far.check(5, 22).state.homeWarned)
    val near = NowcastState().check(0, 20, away(5.0, home = true)).state
    val phone = near.check(5, 22)
    assertNull(phone.notice)
    assertEquals("one stay for both", near.homeEpisode!!.id, phone.state.episode!!.id)
  }

  @Test fun `a prediction of the radar stays in its place`() {
    val seen = RadarNote(now, "RMA2", RadarNote.View.ARRIVAL, startAt = now + 30 * MINUTE)
    val first = NowcastState().check(0, null, radar = seen)
    assertNotNull(first.radarOnly)
    val there = back(first.state).check(10, null, away(50.0), radar = seen.copy(at = now + 10 * MINUTE))
    assertEquals(listOf(now), there.abandoned)
    assertEquals(now + 10 * MINUTE, there.radarOnly!!.id)
  }

  @Test fun `without Rainbow the radar's prediction is kept, once per rain`() {
    fun state(state: NowcastState, minute: Int, radar: RadarNote?) = (now + minute * MINUTE).let { NowcastRules.unanswered(NowcastRules.arrived(state, here, it).state, radar, here, it) }
    val seen = RadarNote(now, "RMA2", RadarNote.View.ARRIVAL, startAt = now + 30 * MINUTE)
    val (first, rain) = state(NowcastState(), 0, seen)
    assertEquals(NowcastState.RadarRain(now, now + 30 * MINUTE, now, point), rain)
    val (second, again) = state(first, 10, seen)
    assertNull("the same rain", again)
    assertEquals(now + 10 * MINUTE, second.radarRain!!.seenAt)
    assertNull(state(NowcastState(), 0, seen.copy(view = RadarNote.View.DRY)).second)
    assertNull("Rainbow had seen it fall", state(NowcastState().check(-10, -10).state, 0, seen).second)
    // When Rainbow answers again, it is one record.
    assertEquals(now, second.check(20, 35).notice!!.id)
  }

  @Test fun `each source is counted by day, thirty at most`() {
    val day = java.time.LocalDate.of(2026, 12, 29)
    val log = NowcastLog().asked(day, true, null).asked(day, false, true).asked(day, null, false).asked(day, null, null)
    assertEquals(listOf(NowcastLog.SourceDay("2026-12-29", 2, 1, 2, 1)), log.sources)
    assertEquals(log, NowcastLog.decode(log.encode()))
    assertEquals(30, (1..40L).fold(log) { all, n -> all.asked(day.plusDays(n), true, true) }.sources.size)
    fun note(gap: RadarGap?, view: RadarNote.View = RadarNote.View.NONE) = RadarNote(now, "RMA2", view, gap = gap)
    assertEquals(listOf(null, null, false, true, true), listOf(note(RadarGap.LEARNING).available(true), note(RadarGap.OLD).available(false), note(RadarGap.OLD).available(true),
      note(RadarGap.HIDDEN).available(true), note(null, RadarNote.View.DRY).available(false)))
  }

  @Test fun `a known position of fifty-five minutes keeps its age`() {
    val fix = WeatherFix(point, now - 55 * MINUTE, approximate = true)
    val place = NowcastPlace.phone(null, fix, null, now)!!
    assertEquals(fix.time to true, place.positionedAt to place.approximate)
    val last = back(NowcastState().check(0, null, place).state).last!!
    assertEquals(fix.time to true, last.positionedAt to last.approximate)
    assertEquals(fix.time, NowcastPlace.phone(null, null, last, now + 5 * MINUTE)!!.positionedAt)
    assertNull(NowcastPlace.phone(null, null, last, now + 6 * MINUTE))
    assertEquals("verified: its own time too", now - 4 * MINUTE, NowcastPlace.phone(fix.copy(time = now - 4 * MINUTE), fix, null, now)!!.positionedAt)
  }

  @Test fun `a place without coverage does not stop the next city`() {
    val state = back(NowcastState().failed(NowcastReply.Failed(NowcastError.NO_COVERAGE), now, point))
    assertTrue(NowcastRules.due(state, NowcastHours(), now + 20 * MINUTE, zone))
    assertEquals(now + 360 * MINUTE, state.uncoveredUntil(away(24.0).point, now))
    assertNull(state.uncoveredUntil(away(26.0).point, now))
    assertNull(state.uncoveredUntil(point, now + 360 * MINUTE))
    assertEquals("not asking does not put it off", state.uncovered, state.failed(NowcastReply.Failed(NowcastError.NO_COVERAGE), now + 60 * MINUTE, point).uncovered)
    assertEquals(emptyList<Any>(), state.normalized(now + 361 * MINUTE).uncovered)
    val before = NowcastState.decode("""{"pausedUntil":${now + 300 * MINUTE},"pausedBy":"NO_COVERAGE"}""")
    assertEquals(0L to null, before.pausedUntil to before.pausedBy)
    assertEquals(7L, NowcastState.decode("""{"pausedUntil":7,"pausedBy":"QUOTA"}""").pausedUntil)
  }

  @Test fun `the log joins only what happened in the same place, and forgets nothing it asked`() {
    val withdrawn = NowcastLog(listOf(NowcastLog.Record(1, now, withdrawn = true, delivery = NowcastLog.Delivery.RETRACTED, episode = 7)))
    assertEquals(2, withdrawn.detected(now + 5 * MINUTE, false, null, episode = 8).records.size)
    assertEquals(1, withdrawn.detected(now + 5 * MINUTE, false, null, episode = 7).records.size)
    assertEquals("up to 1.117.0", 1, withdrawn.detected(now + 5 * MINUTE, false, null).records.size)
    assertEquals(2, withdrawn.omission(now, episode = 8)!!.omission(now, episode = 7)!!.records.size)

    val gone = NowcastLog(listOf(NowcastLog.Record(1, now + 20 * MINUTE, episode = 7), NowcastLog.Record(2, now, episode = 7, answer = NowcastLog.Answer.YES))).abandoned(1).abandoned(2)
    assertEquals(NowcastLog.Delivery.ABANDONED to NowcastLog.Answer.NONE, gone.records[0].let { it.delivery to it.answer })
    assertNull(gone.records[0].outcome)
    assertEquals("what was answered stays", true, gone.records[1].outcome)
    assertNull(gone.nextQuestion(zone))
    assertEquals(1 to 1, gone.rainbow().let { it.hits to it.answered })
    assertNull(gone.retractedSummary())
    assertEquals(gone, NowcastLog.decode(gone.encode()))
  }

  @Test fun `the place of a notice lasts as long as it can be tapped`() {
    val warned = NowcastState().check(0, 20).state
    assertEquals(NowcastState.Notified(point, home = false), warned.normalized(now + 34 * MINUTE).notified(now))
    val over = warned.normalized(now + 35 * MINUTE)
    assertNull(over.notified(now))
    assertNull(over.warned!!.point)
    assertNull(warned.notified(now + 1))
    // Without its point, it is still known that it was not about there.
    assertNotNull(over.check(36, 55, away(300.0)).notice)
    assertNull(over.check(36, 55).notice)
  }

  @Test fun `the question of a notice carries which one and never where`() {
    val argument = WeatherIntentParser.startHere(1_735_500_000_000)
    assertTrue(WeatherIntentParser.rainHere(argument) && WeatherIntentParser.validRainArgument(argument))
    assertEquals(1_735_500_000_000, WeatherIntentParser.rainNotice(argument))
    assertNull(WeatherIntentParser.rainNotice(WeatherIntentParser.START_HERE))
    assertFalse(WeatherIntentParser.rainHere("start_here:x"))
    assertEquals(HourlyAsk.Start, HourlyAsk.of(argument))
    val asked = PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument = argument)
    val next = FollowUpResolver.resolve("¿Falta mucho para que pare?", FollowUpContext(FollowUpContext.Kind.WEATHER, now, weather = asked), now) as FollowUp.Weather
    assertEquals("${WeatherIntentParser.STOP_HERE}:1735500000000", next.command.argument)
    assertEquals(HourlyAsk.Stop, HourlyAsk.of(next.command.argument))
  }
}
