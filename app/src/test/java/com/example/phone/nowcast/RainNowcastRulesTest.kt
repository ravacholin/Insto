package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Reason
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.SmnAlert
import com.example.phone.weather.SmnAlertText
import com.example.phone.weather.WeatherPoint
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RainNowcastRulesTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(hour: Int, minute: Int = 0, day: Int = 29) = LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
  private val now = at(15)
  private val here = NowcastPlace.of(WeatherPoint(-34.60372, -58.38159), home = false)

  /** Four hours minute by minute; [rate] by minute from [from]. */
  private fun slots(from: Long = now, rate: (Int) -> Double?) =
    List(240) { NowcastSlot(from + it * MINUTE, from + (it + 1) * MINUTE, rate(it), null) }
  private fun rainFrom(minute: Int, mm: Double = 0.5) = slots { if (it >= minute) mm else 0.0 }
  private fun reading(slots: List<NowcastSlot>, at: Long = now) = NowcastRules.read(slots, at)!!
  private fun check(state: NowcastState, at: Long, startsAt: Long?, mm: Double = 0.5, place: NowcastPlace = here) = NowcastRules.decide(state,
    reading(slots(at) { if (startsAt != null && at + it * MINUTE >= startsAt) mm else 0.0 }, at), place, at)

  @Test fun `it starts raining with five wet minutes out of eight`() {
    assertEquals(now + 15 * MINUTE, reading(rainFrom(15)).onset!!.at)
    // Four of eight is a passing drop; the real start comes later.
    val drops = reading(slots { if (it in 5..8 || it >= 40) 0.5 else 0.0 })
    assertEquals(now + 40 * MINUTE, drops.onset!!.at)
    assertEquals(now + 5 * MINUTE, reading(slots { if (it in setOf(5, 7, 8, 10, 12)) 0.3 else 0.0 }).onset!!.at)
    assertNull(reading(slots { 0.29 }).onset)
    assertTrue(reading(slots { 0.5 }).raining)
  }

  @Test fun `gaps are not dry minutes`() {
    assertNull(NowcastRules.read(slots { null }, now))
    assertNull(NowcastRules.read(slots { if (it < 40) 0.0 else null }, now))
    assertNull("an old forecast", NowcastRules.read(slots(now - 5 * 60 * MINUTE) { 0.0 }, now))
    assertNotNull(NowcastRules.read(slots { if (it % 10 == 0) null else 0.0 }, now))
  }

  @Test fun `light rain needs the previous check and heavier rain does not`() {
    val first = check(NowcastState(), now, now + 25 * MINUTE)
    assertNull(first.notice)
    val second = check(first.state, now + 10 * MINUTE, now + 27 * MINUTE)
    assertEquals(Reason.CONFIRMED, second.notice!!.reason)
    assertEquals(Reason.STRONG, check(NowcastState(), now, now + 20 * MINUTE, mm = 1.0).notice!!.reason)
    // Too old, or about another start.
    assertNull(check(first.state, now + 16 * MINUTE, now + 30 * MINUTE).notice)
    val far = check(NowcastState(), now, now + 60 * MINUTE).state
    assertNull(check(far, now + 10 * MINUTE, now + 30 * MINUTE).notice)
  }

  @Test fun `the notice is for three to twenty-five minutes ahead and never when it already rains`() {
    for ((minutes, expected) in listOf(2 to false, 3 to true, 25 to true, 26 to false))
      assertEquals("$minutes", expected, check(NowcastState(), now, now + minutes * MINUTE, mm = 2.0).notice != null)
    assertNull(NowcastRules.decide(NowcastState(), reading(slots { if (it == 0 || it >= 10) 2.0 else 0.0 }), here, now).notice)
  }

  @Test fun `light rain seen too late for a second check goes out only if it lasts`() {
    fun late(minutes: Int, wet: Int) = NowcastRules.decide(NowcastState(),
      reading(slots { if (it in minutes until minutes + wet) 0.3 else 0.0 }), here, now).notice?.reason
    assertEquals(Reason.LATE, late(12, 12))
    assertNull(late(12, 11))
    assertNull("there is time for another check", late(13, 20))
    assertNull("too near", late(2, 20))
  }

  @Test fun `rain nobody predicted is one omission and its episode silences the next pause`() {
    fun dry(at: Long, last: Long = 0) = check(NowcastState(lastRunAt = last), at, null).state
    val missed = check(dry(now), now + 20 * MINUTE, now + 20 * MINUTE)
    assertTrue(missed.missed)
    assertNull("its start is not notified", missed.notice)
    val still = check(missed.state, now + 30 * MINUTE, now + 30 * MINUTE)
    assertFalse("once", still.missed)
    val pause = check(still.state, now + 40 * MINUTE, now + 55 * MINUTE, mm = 3.0)
    assertNull("a short pause", pause.notice)
    assertFalse(check(pause.state, now + 55 * MINUTE, now + 55 * MINUTE).missed)

    // Without a check of about now and about here nobody knows when it began: an episode and no omission.
    val moved = NowcastPlace.of(WeatherPoint(here.point.latitude + 0.019, here.point.longitude), home = false)
    for (decision in listOf(check(NowcastState(), now, now), check(dry(now), now + 61 * MINUTE, now + 61 * MINUTE),
      check(dry(now), now + 20 * MINUTE, now + 20 * MINUTE, place = moved))) {
      assertFalse(decision.missed)
      assertTrue(decision.state.episode)
    }
    val warned = check(NowcastState(), now, now + 15 * MINUTE, mm = 2.0).state
    assertFalse("it had been notified", check(warned, now + 20 * MINUTE, now + 20 * MINUTE).missed)
  }

  private fun radar(startsAt: Long?, at: Long = now, view: RadarNote.View = if (startsAt == null) RadarNote.View.DRY else RadarNote.View.ARRIVAL) =
    RadarNote(at, "RMA2", view, startsAt ?: 0L, at - 15 * MINUTE)

  @Test fun `the radar confirms a light rain only when it is allowed to`() {
    val light = reading(rainFrom(20))
    fun notice(radar: RadarNote?, allowed: Boolean = true, reading: NowcastRules.Reading = light) =
      NowcastRules.decide(NowcastState(), reading, here, now, radar, allowed).notice?.reason
    assertEquals(Reason.RADAR, notice(radar(now + 30 * MINUTE)))
    assertNull("in the shadow", notice(radar(now + 30 * MINUTE), allowed = false))
    assertNull("another rain", notice(radar(now + 4 * MINUTE, view = RadarNote.View.DRY)))
    assertNull(notice(radar(now + 4 * MINUTE), reading = reading(rainFrom(25))))
    assertNull("alone it notifies nothing", notice(radar(now + 20 * MINUTE), reading = reading(slots { 0.0 })))
  }

  @Test fun `the radar never stops nor takes back a notice`() {
    for (radar in listOf(null, radar(null), radar(null, view = RadarNote.View.NONE))) for (allowed in listOf(true, false)) {
      val strong = NowcastRules.decide(NowcastState(), reading(rainFrom(20, 2.0)), here, now, radar, allowed)
      assertEquals(Reason.STRONG, strong.notice!!.reason)
      val next = now + 10 * MINUTE
      val after = NowcastRules.decide(strong.state, reading(slots(next) { if (it >= 10) 2.0 else 0.0 }, next), here, next, radar?.copy(at = next), allowed)
      assertNull(after.retract)
      assertNotNull(after.state.live)
    }
  }

  @Test fun `rain only the radar sees is one prediction, and Rainbow's joins it`() {
    val dry = reading(slots { 0.0 })
    val first = NowcastRules.decide(NowcastState(), dry, here, now, radar(now + 30 * MINUTE))
    assertEquals(now + 30 * MINUTE, first.radarOnly!!.startAt)
    assertNull(first.notice)
    assertFalse("it does not silence Rainbow", first.state.episode)
    val next = now + 10 * MINUTE
    val again = NowcastRules.decide(first.state, reading(slots(next) { 0.0 }, next), here, next, radar(now + 30 * MINUTE, next))
    assertNull("one per episode", again.radarOnly)
    val both = check(again.state, now + 20 * MINUTE, now + 40 * MINUTE, mm = 2.0)
    assertEquals("the same record", now, both.notice!!.id)
    assertEquals(now, both.state.live!!.id)
    // The other way round: the radar comes to see a rain Rainbow had notified.
    val warned = check(NowcastState(), now, now + 25 * MINUTE, mm = 2.0)
    val seconded = NowcastRules.decide(warned.state, reading(slots(next) { if (it >= 15) 2.0 else 0.0 }, next), here, next, radar(now + 30 * MINUTE, next))
    assertEquals(now, seconded.seconded)
    assertNull(seconded.radarOnly)
  }

  @Test fun `the state of 1_107_0 is still read`() {
    fun last(extra: String) = NowcastState.decode("""{"last":{"at":5,"lat":-34.6,"lon":-58.4$extra},"episode":true,"drySince":0,
      "attentive":true,"lastRunAt":5,"nextCheckAt":9,"pausedUntil":0,"keyRejected":false,"answeredAt":5,"errorAt":0,
      "day":"2026-12-29","dayCount":3,"month":"2026-12","monthCount":40}""")
    assertEquals(false, last(""","onset":7""").last!!.raining)
    assertNull("it could be raining or dry", last("").last!!.raining)
    assertTrue(last("").episode)
    assertEquals(40, last("").usage.monthCount)
    val full = NowcastRules.decide(NowcastState(), reading(slots { 0.0 }), here, now, radar(now + 30 * MINUTE)).state.heard(radar(now + 30 * MINUTE))
    assertEquals(full, NowcastState.decode(full.encode()))
  }

  @Test fun `moving more than two kilometres leaves no confirmation`() {
    val first = check(NowcastState(), now, now + 25 * MINUTE).state
    fun moved(degrees: Double) = NowcastPlace.of(WeatherPoint(here.point.latitude + degrees, here.point.longitude), home = false)
    assertNotNull(check(first, now + 10 * MINUTE, now + 25 * MINUTE, place = moved(0.017)).notice)
    assertNull(check(first, now + 10 * MINUTE, now + 25 * MINUTE, place = moved(0.019)).notice)
  }

  @Test fun `one notice per episode until sixty dry minutes`() {
    var state = check(NowcastState(), now, now + 15 * MINUTE, mm = 2.0).also { assertNotNull(it.notice) }.state
    state = check(state, now + 10 * MINUTE, now + 25 * MINUTE, mm = 2.0).also { assertNull(it.notice) }.state
    state = check(state, now + 40 * MINUTE, null).state
    // Fifty dry minutes and it is coming back: the same episode, which begins to count again.
    state = check(state, now + 90 * MINUTE, now + 100 * MINUTE, mm = 2.0).also { assertNull(it.notice) }.state
    state = check(state, now + 120 * MINUTE, null).state
    state = check(state, now + 180 * MINUTE, null).state
    assertFalse(state.episode)
    assertNotNull(check(state, now + 190 * MINUTE, now + 205 * MINUTE, mm = 2.0).notice)
  }

  @Test fun `last night's episode does not silence the morning`() {
    val night = check(NowcastState(), at(22, 40, day = 28), at(22, 55, day = 28), mm = 2.0).state
    assertNotNull(check(night, at(7), at(7, 15), mm = 2.0).notice)
  }

  @Test fun `a forecast that goes away takes the notice back once`() {
    val warned = check(NowcastState(), now, now + 20 * MINUTE, mm = 2.0)
    assertNull("it only moved", check(warned.state, now + 10 * MINUTE, now + 35 * MINUTE).retract)
    val gone = check(warned.state, now + 10 * MINUTE, null)
    assertEquals(warned.notice!!.id, gone.retract)
    assertNull(gone.state.live)
    assertNull(check(gone.state, now + 15 * MINUTE, null).retract)
    assertNull("after the start it stays", check(warned.state, now + 21 * MINUTE, null).retract)
    // The rain comes back within the episode: the retracted notice was the only one.
    assertNull(check(gone.state, now + 20 * MINUTE, now + 30 * MINUTE, mm = 2.0).notice)
  }

  @Test fun `the pace follows Rainbow, Open-Meteo and the SMN`() {
    fun pace(minute: Int?, percent: Int? = null, warning: Boolean? = null) =
      NowcastRules.attentive(reading(if (minute == null) slots { 0.0 } else rainFrom(minute)), null, percent, warning, now)
    assertTrue(pace(90))
    assertFalse("the other sources failed", pace(91))
    assertTrue(pace(null, percent = 10))
    assertFalse(pace(null, percent = 9, warning = false))
    assertTrue(pace(null, warning = true))
    val before = NowcastState.Check(now, here.point, now + 50 * MINUTE)
    assertTrue("a failure keeps what was known", NowcastRules.attentive(null, before, null, null, now + 10 * MINUTE))
    assertFalse(NowcastRules.attentive(null, before, null, null, now + 60 * MINUTE))
    assertEquals(now + 10 * MINUTE, NowcastRules.paced(NowcastState(), true, now).nextCheckAt)
    assertEquals(now + 20 * MINUTE, NowcastRules.paced(NowcastState(), false, now).nextCheckAt)
  }

  @Test fun `outside its hours it waits for them`() {
    val hours = NowcastHours()
    assertTrue(hours.open(at(7), zone))
    assertFalse(hours.open(at(23), zone))
    assertEquals(at(7), hours.next(at(3), zone))
    assertEquals(at(7, day = 30), hours.next(at(23), zone))
    val night = NowcastHours(20 * 60, 2 * 60)
    assertTrue(night.open(at(1), zone))
    assertEquals(at(20), night.next(at(15), zone))
    assertTrue(NowcastHours(480, 480).open(at(4), zone))
    assertFalse("never asked at night", NowcastRules.due(NowcastState(), hours, at(4), zone))
    assertTrue(NowcastRules.due(NowcastState(), hours, now, zone))
  }

  @Test fun `one alarm, never less than ten minutes after the last`() {
    val state = NowcastRules.paced(NowcastState(lastRunAt = now), false, now)
    fun alarm(state: NowcastState, question: Long? = null) = NowcastRules.alarmAt(state, NowcastHours(), question, now + MINUTE, zone)
    assertEquals(now + 20 * MINUTE, alarm(state))
    assertEquals(now + 15 * MINUTE, alarm(state, now + 15 * MINUTE))
    assertEquals(now + 10 * MINUTE, alarm(state, now + 2 * MINUTE))
    assertEquals(now + 10 * MINUTE, alarm(state.copy(nextCheckAt = 0)))
    assertNull(alarm(state.copy(keyRejected = true)))
    assertEquals(now + 20 * MINUTE, alarm(state.copy(keyRejected = true), now + 20 * MINUTE))
    val back = state.copy(lastRunAt = now + 600 * MINUTE, nextCheckAt = now + 600 * MINUTE).normalized(now)
    assertEquals("the clock went back", now + 20 * MINUTE, NowcastRules.alarmAt(back, NowcastHours(), null, now, zone))
  }

  @Test fun `the limits are per day and per month`() {
    val today = LocalDate.of(2026, 12, 29)
    val usage = NowcastUsage("2026-12-29", 200, "2026-12", 1_000)
    assertEquals(at(0, day = 30), usage.at(today).blockedUntil(zone))
    assertNull(usage.at(today.plusDays(1)).blockedUntil(zone))
    assertEquals(1_001, usage.at(today.plusDays(1)).plusOne().monthCount)
    assertNull(NowcastUsage("2026-12-29", 199, "2026-12", 8_999).blockedUntil(zone))
    val month = NowcastUsage("2026-12-29", 3, "2026-12", 9_000)
    assertEquals(LocalDate.of(2027, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli(), month.blockedUntil(zone))
    assertEquals(0, month.at(LocalDate.of(2027, 1, 1)).monthCount)
  }

  @Test fun `each failure stops what it should and keeps the last check`() {
    val state = check(NowcastState(), now, now + 60 * MINUTE).state
    fun after(error: NowcastError, wait: Long? = null) = state.failed(NowcastReply.Failed(error, wait), now)
    assertTrue(after(NowcastError.KEY).keyRejected)
    assertEquals(now + 7 * MINUTE, after(NowcastError.QUOTA, 7 * MINUTE).pausedUntil)
    assertEquals(now + 360 * MINUTE, after(NowcastError.QUOTA).pausedUntil)
    assertEquals(now + 360 * MINUTE, after(NowcastError.NO_COVERAGE).pausedUntil)
    for (error in listOf(NowcastError.NETWORK, NowcastError.SERVER, NowcastError.MALFORMED)) after(error).let {
      assertEquals(0L, it.pausedUntil)
      assertFalse(it.keyRejected)
      assertEquals(error, it.error)
      assertEquals(state.last, it.last)
    }
    val paused = after(NowcastError.QUOTA)
    assertEquals(paused, NowcastState.decode(paused.encode()))
    assertEquals(NowcastState(), NowcastState.decode(NowcastState().encode()))
    assertNull(after(NowcastError.KEY).answered(now).error)
  }

  @Test fun `the notice speaks in fives and never of an exact time`() {
    assertEquals("Lluvia probable en unos 15 minutos", NowcastText.title(now + 17 * MINUTE, now))
    assertEquals("Lluvia probable en unos 5 minutos", NowcastText.title(now + 3 * MINUTE, now))
    assertEquals("Moderada · Rainbow Weather", NowcastText.detail(2.5))
    val alert = SmnAlert("1", "tormentas fuertes", null, now, emptyList())
    assertEquals(NowcastText.detail(2.5) + "\n" + SmnAlertText.line(alert), NowcastText.expanded(2.5, alert))
  }

  @Test fun `the settings say which radar and how much it learned`() {
    val note = radar(null).copy(learned = 12)
    assertEquals("En uso: Ezeiza · último cuadro, a las 14:45 · aprendiendo (12 de 36).", NowcastText.radar(note, now, zone))
    assertEquals("En uso: Ezeiza · último cuadro, a las 14:45. Último error, a las 15:00: ${RadarError.NETWORK.text}",
      NowcastText.radar(note.copy(learned = 36, error = RadarError.NETWORK, errorAt = now), now, zone))
    assertTrue(NowcastText.radar(RadarNote(now, null), now, zone).startsWith("Fuera de alcance"))
    // A check without images keeps what was known; the next image clears the error.
    val failed = NowcastState().heard(note).heard(RadarNote(now, "RMA2", error = RadarError.NETWORK, errorAt = now)).radar!!
    assertEquals(12 to note.frameAt, failed.learned to failed.frameAt)
    assertEquals(RadarError.NETWORK, failed.error)
    assertNull(NowcastState().heard(failed).heard(note.copy(frameAt = now)).radar!!.error)
  }
}
