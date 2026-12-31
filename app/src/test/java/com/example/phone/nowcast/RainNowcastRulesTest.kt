package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Reason
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.HourlyRain.Intensity
import com.example.phone.weather.SmnAlert
import com.example.phone.weather.SmnAlertText
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherLocationPolicy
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
  private fun check(state: NowcastState, at: Long, startsAt: Long?, mm: Double = 0.5, place: NowcastPlace = here, snapshot: Long? = null) = NowcastRules.decide(state,
    reading(slots(at) { if (startsAt != null && at + it * MINUTE >= startsAt) mm else 0.0 }, at), place, at, snapshot = snapshot)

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
    assertEquals(Reason.STRONG, check(NowcastState(), now, now + 20 * MINUTE, mm = 2.5).notice!!.reason)
    // Too old, or about another start.
    assertNotNull(check(first.state, now + 20 * MINUTE, now + 30 * MINUTE).notice)
    assertNull(check(first.state, now + 26 * MINUTE, now + 39 * MINUTE).notice)
    val far = check(NowcastState(), now, now + 60 * MINUTE).state
    assertNull(check(far, now + 10 * MINUTE, now + 30 * MINUTE).notice)
  }

  @Test fun `the notice is for three to twenty-five minutes ahead and never when it already rains`() {
    for ((minutes, expected) in listOf(2 to false, 3 to true, 25 to true, 26 to false))
      assertEquals("$minutes", expected, check(NowcastState(), now, now + minutes * MINUTE, mm = 3.0).notice != null)
    assertNull(NowcastRules.decide(NowcastState(), reading(slots { if (it < 6 || it >= 15) 3.0 else 0.0 }), here, now).notice)
  }

  @Test fun `a loose wet minute is not rain`() {
    val dry = check(NowcastState(), now - 20 * MINUTE, null).state
    for (minute in 0..2) {
      val loose = NowcastRules.decide(dry, reading(slots { if (it == minute || it >= 50) 0.3 else 0.0 }), here, now)
      assertFalse(loose.missed)
      assertEquals(0L, loose.state.rainAt)
      assertEquals(Reason.CONFIRMED, check(loose.state, now + 25 * MINUTE, now + 50 * MINUTE).notice!!.reason)
    }
    for ((from, raining) in listOf(0 to true, 2 to true, 3 to false)) assertEquals("$from", raining, reading(rainFrom(from)).raining)
  }

  @Test fun `a failed check in between does not stop the confirmation`() {
    val first = check(NowcastState(), now, now + 40 * MINUTE).state
    val failed = NowcastRules.paced(first.failed(NowcastReply.Failed(NowcastError.SERVER), now + 10 * MINUTE), true, now + 10 * MINUTE)
    assertEquals(Reason.CONFIRMED, check(failed, now + 20 * MINUTE, now + 40 * MINUTE).notice!!.reason)
  }

  @Test fun `from one to two and a half millimetres the points around decide`() {
    fun decide(minute: Int, mm: Double, around: NowcastRules.Around?, state: NowcastState = NowcastState(), wet: Int = 200, radar: RadarNote? = null) =
      NowcastRules.decide(state, reading(slots { if (it in minute until minute + wet) mm else 0.0 }), here, now, radar, true, around = around)
    fun points(count: Int) = NowcastRules.Around.Points(count)
    assertTrue(decide(20, 1.0, null).let { it.askAround && it.notice == null })
    assertEquals(Reason.AROUND to 3, decide(20, 2.4, points(3)).notice!!.let { it.reason to it.around })
    val apart = decide(20, 2.4, points(2))
    assertNull("it waits for the next check", apart.notice)
    assertFalse(apart.askAround)
    assertEquals("a failure costs no notice", Reason.STRONG, decide(20, 1.0, NowcastRules.Around.Failed).notice!!.reason)
    // Without time for another check, the rule of the late ones.
    assertNull(decide(12, 1.0, points(1), wet = 11).notice)
    val late = decide(12, 1.0, null, wet = 12)
    assertEquals("nobody is asked for what goes out anyway", Reason.LATE to false, late.notice!!.reason to late.askAround)
    // Only for what they can decide.
    for (decision in listOf(decide(20, 2.5, null), decide(20, 0.9, null), decide(26, 1.0, null), decide(2, 1.0, null),
      decide(20, 1.0, null, NowcastState(rainAt = now - 10 * MINUTE)), decide(20, 1.0, null, check(NowcastState(), now - 10 * MINUTE, now + 20 * MINUTE).state),
      decide(20, 1.0, null, radar = radar(now + 25 * MINUTE)))) assertFalse(decision.askAround)
    val back = NowcastState(warned = NowcastState.Warned(1, now - 10 * MINUTE, now - 30 * MINUTE, live = false, retracted = true))
    assertFalse("after a notice taken back only the second check counts", decide(20, 1.0, null, back).askAround)
  }

  @Test fun `three of the five points agree, and fewer than three answers are none`() {
    val onset = reading(rainFrom(20)).onset!!
    fun around(vararg starts: Int?) = NowcastRules.around(onset, starts.map { it?.let { minute -> reading(rainFrom(minute)) } })
    assertEquals(NowcastRules.Around.Points(3), around(5, 35, 36, 100))
    assertEquals(NowcastRules.Around.Points(1), around(4, 36, 100, null))
    assertEquals(NowcastRules.Around.Failed, around(20, 20, null, null))
    assertEquals(NowcastRules.Around.Points(4), NowcastRules.around(onset, listOf(20, 20, 20).map { reading(rainFrom(it)) } + reading(slots { 0.0 })))
    for (point in NowcastRules.surroundings(here.point)) assertEquals(2.5, point.distanceTo(here.point), 0.1)
    assertTrue(NowcastUsage(dayCount = 160, monthCount = 8_000).roomAround())
    assertFalse(NowcastUsage(dayCount = 161).roomAround())
    assertFalse(NowcastUsage(monthCount = 8_001).roomAround())
  }

  @Test fun `light rain seen too late for a second check goes out only if it lasts`() {
    fun late(minutes: Int, wet: Int) = NowcastRules.decide(NowcastState(),
      reading(slots { if (it in minutes until minutes + wet) 0.3 else 0.0 }), here, now).notice?.reason
    assertEquals(Reason.LATE, late(12, 12))
    assertNull(late(12, 11))
    assertNull("there is time for another check", late(13, 20))
    assertNull("too near", late(2, 20))
  }

  @Test fun `rain nobody predicted is one omission and silences a short pause`() {
    fun dry(at: Long) = check(NowcastState(), at, null).state
    val missed = check(dry(now), now + 20 * MINUTE, now + 20 * MINUTE)
    assertTrue(missed.missed)
    assertNull("light: its start is not notified", missed.notice ?: missed.late)
    val still = check(missed.state, now + 30 * MINUTE, now + 30 * MINUTE, mm = 3.0)
    assertFalse("once", still.missed)
    val pause = check(still.state, now + 40 * MINUTE, now + 55 * MINUTE, mm = 3.0)
    assertNull("a short pause", pause.notice)
    assertFalse(check(pause.state, now + 55 * MINUTE, now + 55 * MINUTE).missed)
    assertNotNull("forty minutes later it is another rain", check(still.state, now + 50 * MINUTE, now + 70 * MINUTE, mm = 3.0).notice)

    // Without a check of about now and about here nobody knows when it began: no omission.
    val moved = NowcastPlace.of(WeatherPoint(here.point.latitude + 0.019, here.point.longitude), home = false)
    for (decision in listOf(check(NowcastState(), now, now), check(dry(now), now + 61 * MINUTE, now + 61 * MINUTE),
      check(dry(now), now + 20 * MINUTE, now + 20 * MINUTE, place = moved))) {
      assertFalse(decision.missed)
      assertEquals(decision.state.last!!.at, decision.state.rainAt)
    }
    val warned = check(NowcastState(), now, now + 15 * MINUTE, mm = 3.0).state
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
      val strong = NowcastRules.decide(NowcastState(), reading(rainFrom(20, 3.0)), here, now, radar, allowed)
      assertEquals(Reason.STRONG, strong.notice!!.reason)
      val next = now + 10 * MINUTE
      val after = NowcastRules.decide(strong.state, reading(slots(next) { if (it >= 10) 3.0 else 0.0 }, next), here, next, radar?.copy(at = next), allowed)
      assertNull(after.retract)
      assertTrue(after.state.warned!!.live)
    }
  }

  @Test fun `rain only the radar sees is one prediction, and Rainbow's joins it`() {
    val dry = reading(slots { 0.0 })
    val first = NowcastRules.decide(NowcastState(), dry, here, now, radar(now + 30 * MINUTE))
    assertEquals(now + 30 * MINUTE, first.radarOnly!!.startAt)
    assertNull(first.notice)
    assertNull("it does not silence Rainbow", first.state.warned)
    val next = now + 10 * MINUTE
    val again = NowcastRules.decide(first.state, reading(slots(next) { 0.0 }, next), here, next, radar(now + 30 * MINUTE, next))
    assertNull("one per episode", again.radarOnly)
    val both = check(again.state, now + 20 * MINUTE, now + 40 * MINUTE, mm = 3.0)
    assertEquals("the same record", now, both.notice!!.id)
    assertEquals(now, both.state.warned!!.id)
    assertNull("joined once", both.state.radarRain!!.id)
    // The other way round: the radar comes to see a rain Rainbow had notified.
    val warned = check(NowcastState(), now, now + 25 * MINUTE, mm = 3.0)
    val seconded = NowcastRules.decide(warned.state, reading(slots(next) { if (it >= 15) 3.0 else 0.0 }, next), here, next, radar(now + 30 * MINUTE, next))
    assertEquals(now, seconded.seconded)
    assertNull(seconded.radarOnly)
  }

  @Test fun `the states of 1_107_0 and 1_109_0 are still read`() {
    fun last(extra: String, more: String = "") = NowcastState.decode("""{"last":{"at":5,"lat":-34.6,"lon":-58.4$extra},"episode":true,"drySince":3,
      "attentive":true,"lastRunAt":5,"nextCheckAt":9,"pausedUntil":0,"keyRejected":false,"answeredAt":5,"errorAt":0,
      "day":"2026-12-29","dayCount":3,"month":"2026-12","monthCount":40$more}""")
    assertEquals(false, last(""","onset":7""").last!!.raining)
    assertNull("it could be raining or dry", last("").last!!.raining)
    assertEquals(40, last("").usage.monthCount)
    assertEquals("the old episode says nothing", 0L to null, last("").let { it.rainAt to it.warned })
    assertEquals(5L, last(""","raining":true""").rainAt)
    val live = last(""","onset":7,"raining":false""", ""","live":{"id":4,"start":7},"radarRain":{"start":8,"seen":5}""")
    assertEquals(NowcastState.Warned(4, 7, 7, live = true, retracted = false), live.warned)
    assertEquals(8L, live.radarRain!!.startAt)
    val full = NowcastRules.decide(NowcastState(rainAt = 3, warned = NowcastState.Warned(1, 2, 3, live = false, retracted = true)),
      reading(slots { 0.0 }), here, now, radar(now + 30 * MINUTE)).state.heard(radar(now + 30 * MINUTE))
    assertEquals(full, NowcastState.decode(full.encode()))
  }

  @Test fun `a clock that goes back leaves no time in the future`() {
    val rain = check(NowcastState(), now, now).state
    val warned = check(NowcastState(), now, now + 20 * MINUTE, mm = 3.0).state
    assertEquals(0L, rain.normalized(now - MINUTE).rainAt)
    assertNull(warned.normalized(now - MINUTE).warned)
    assertEquals(warned.warned, warned.normalized(now).warned)
  }

  @Test fun `moving more than two kilometres leaves no confirmation`() {
    val first = check(NowcastState(), now, now + 25 * MINUTE).state
    fun moved(degrees: Double) = NowcastPlace.of(WeatherPoint(here.point.latitude + degrees, here.point.longitude), home = false)
    assertNotNull(check(first, now + 10 * MINUTE, now + 25 * MINUTE, place = moved(0.017)).notice)
    assertNull(check(first, now + 10 * MINUTE, now + 25 * MINUTE, place = moved(0.019)).notice)
  }

  /** Checks at the pace the rules set, starting [phase] minutes in, over rain in [wet] (minutes from now). Returns the starts notified. */
  private fun notices(phase: Int, until: Int, mm: Double = 0.5, omission: Boolean = false, wet: (Int) -> Boolean): List<Long> {
    var state = NowcastState()
    var minute = phase
    val starts = ArrayList<Long>()
    while (minute < until) {
      val at = now + minute * MINUTE
      val reading = reading(slots(at) { if (wet(minute + it)) mm else 0.0 }, at)
      val decision = NowcastRules.decide(state, reading, here, at)
      if (!omission) assertFalse(decision.missed)
      assertNull(decision.retract)
      decision.notice?.let { starts += (it.startAt - now) / MINUTE }
      state = decision.state
      minute += if (NowcastRules.attentive(reading, null, null, null, at)) 10 else 20
    }
    return starts
  }

  @Test fun `a second rain has its notice and a pause does not`() {
    for (length in listOf(20, 45)) for (pause in 5..240) for (phase in 0..19) {
      if (pause in 21..34) continue
      val second = 60 + length + pause
      val expected = if (pause >= 35) listOf(60L, second.toLong()) else listOf(60L)
      assertEquals("rain of $length, pause of $pause, phase $phase", expected,
        // After a short pause there is no second notice, and the record may say so.
        notices(phase, second + 40, omission = pause < 35) { it in 60 until 60 + length || it in second until second + 30 })
    }
  }

  @Test fun `a start that slips is one notice brought up to date`() {
    val starts = listOf(20, 28, 38, 45, 50)
    var state = NowcastState()
    val decisions = starts.mapIndexed { i, start -> check(state, now + i * 10 * MINUTE, now + start * MINUTE, mm = 3.0).also { state = it.state } }
    assertEquals(listOf(now), decisions.mapNotNull { it.notice?.id })
    assertEquals(starts.drop(1).map { now + it * MINUTE }, decisions.mapNotNull { it.moved?.startAt })
    assertTrue(decisions.all { it.retract == null })
    assertEquals(NowcastState.Warned(now, now + 20 * MINUTE, now + 50 * MINUTE, heaviest = 3.0), state.warned)
    // It ends with the rain, or a quarter of an hour after the time it shows.
    assertFalse(check(state, now + 50 * MINUTE, now + 50 * MINUTE).state.warned!!.live)
    assertTrue(check(state, now + 64 * MINUTE, null).state.warned!!.live)
    assertFalse(check(state, now + 65 * MINUTE, null).state.warned!!.live)
    assertNull(check(state, now + 65 * MINUTE, now + 70 * MINUTE, mm = 3.0).moved)
  }

  @Test fun `a rain that grows is said by its heaviest hour, and the notice changes its words without a new start`() {
    fun growing(from: Long, at: Long, mm: (Int) -> Double) = NowcastRules.read(slots(at) { (((at - from) / MINUTE).toInt() + it).let { m -> if (m < 0) 0.0 else mm(m) } }, at)!!
    val start = now + 20 * MINUTE
    val onset = growing(start, now) { if (it < 10) 1.0 else 20.0 }.onset!!
    assertEquals(1.0 to 20.0, onset.peak to onset.heaviest)
    assertTrue("the rule still looks at its first minutes", NowcastRules.decide(NowcastState(), growing(start, now) { if (it < 10) 1.0 else 20.0 }, here, now).askAround)
    assertEquals(Intensity.HEAVY, NowcastRules.level(onset.heaviest))
    // Another rain after a dry quarter of an hour, or more than an hour later, is not this one's.
    assertEquals(1.0, growing(start, now) { if (it < 10) 1.0 else if (it < 25) 0.0 else 20.0 }.onset!!.heaviest, 0.0)
    assertEquals(20.0, growing(start, now) { if (it < 10) 1.0 else if (it < 24) 0.0 else 20.0 }.onset!!.heaviest, 0.0)
    assertEquals(1.0, growing(start, now) { if (it < 60) 1.0 else 20.0 }.onset!!.heaviest, 0.0)

    val given = NowcastRules.decide(NowcastState(), growing(start, now) { 3.0 }, here, now)
    assertEquals(3.0, given.notice!!.heaviest, 0.0)
    val next = now + 10 * MINUTE
    fun again(state: NowcastState = given.state, mm: Double) = NowcastRules.decide(state, growing(start, next) { mm }, here, next).moved
    assertNull("still moderate", again(mm = 7.0))
    assertEquals(NowcastRules.Moved(now, start, 8.0, loud = true), again(mm = 8.0))
    val old = given.state.copy(warned = given.state.warned!!.copy(heaviest = null))
    assertEquals("1.111.0 did not keep what it said", NowcastRules.Moved(now, start, 3.0), again(old, 3.0))
  }

  @Test fun `last night's notice does not silence the morning`() {
    val night = check(NowcastState(), at(22, 40, day = 28), at(22, 55, day = 28), mm = 3.0).state
    assertNotNull(check(night, at(7), at(7, 15), mm = 3.0).notice)
  }

  @Test fun `one dry check does not take a notice back and two in a row do`() {
    val warned = check(NowcastState(), now, now + 25 * MINUTE, mm = 3.0)
    val once = check(warned.state, now + 5 * MINUTE, null)
    assertNull(once.retract)
    assertNull(once.moved)
    assertTrue(once.state.warned!!.live)
    assertEquals(once.state, NowcastState.decode(once.state.encode()))
    assertEquals(warned.notice!!.id, check(once.state, now + 15 * MINUTE, null).retract)
    assertEquals("put off for long is the same", warned.notice!!.id, check(once.state, now + 15 * MINUTE, now + 60 * MINUTE).retract)
    // A failure in between is no check: it neither counts nor clears the doubt.
    val failed = once.state.failed(NowcastReply.Failed(NowcastError.NETWORK), now + 10 * MINUTE)
    assertEquals(warned.notice!!.id, check(failed, now + 20 * MINUTE, null).retract)
    // The rain comes back: the doubt is over.
    val back = check(once.state, now + 10 * MINUTE, now + 25 * MINUTE, mm = 3.0)
    assertNull(back.state.warned!!.doubt)
    assertNull(check(back.state, now + 20 * MINUTE, null).retract)
    // Two that are far apart are not in a row.
    val far = warned.state.copy(warned = warned.state.warned!!.copy(shownAt = now + 50 * MINUTE))
    assertNull(check(check(far, now + 5 * MINUTE, null).state, now + 31 * MINUTE, null).retract)
  }

  @Test fun `the same data asked twice neither confirms a rain nor takes a notice back`() {
    val first = check(NowcastState(), now, now + 25 * MINUTE, snapshot = 1).state
    val repeated = check(first, now + 10 * MINUTE, now + 25 * MINUTE, snapshot = 1)
    assertNull(repeated.notice)
    assertEquals("the next data does", Reason.CONFIRMED, check(repeated.state, now + 15 * MINUTE, now + 25 * MINUTE, snapshot = 2).notice!!.reason)
    for (other in listOf(null, 2L)) assertEquals(Reason.CONFIRMED, check(first, now + 10 * MINUTE, now + 25 * MINUTE, snapshot = other).notice!!.reason)

    val warned = check(NowcastState(), now, now + 25 * MINUTE, mm = 3.0, snapshot = 1).state
    assertNull("not even a doubt", check(warned, now + 5 * MINUTE, null, snapshot = 1).state.warned!!.doubt)
    val dry = check(warned, now + 5 * MINUTE, null, snapshot = 2).state
    val same = check(dry, now + 10 * MINUTE, null, snapshot = 2)
    assertNull(same.retract)
    assertEquals(NowcastState.Doubt(now + 5 * MINUTE, 2), same.state.warned!!.doubt)
    assertEquals(same.state, NowcastState.decode(same.state.encode()))
    assertEquals(now, check(same.state, now + 20 * MINUTE, null, snapshot = 3).retract)
    assertEquals("without it the control is off", now, check(same.state, now + 20 * MINUTE, null).retract)
  }

  @Test fun `a rain notified again after a notice taken back is the same record`() {
    val given = check(NowcastState(), now, now + 25 * MINUTE, mm = 3.0)
    val gone = check(check(given.state, now + 5 * MINUTE, null).state, now + 15 * MINUTE, null)
    val back = check(gone.state, now + 25 * MINUTE, now + 45 * MINUTE, mm = 3.0)
    val again = check(back.state, now + 35 * MINUTE, now + 45 * MINUTE, mm = 3.0).notice!!
    assertEquals(now, again.id)
    fun record(notice: NowcastRules.Notice) = NowcastLog.Record(notice.id, notice.startAt, reason = notice.reason)
    val log = NowcastLog().predicted(record(given.notice!!)).retracted(gone.retract!!).predicted(record(again))
    val only = log.records.single()
    assertEquals("measured by its first start", now + 25 * MINUTE to now + 45 * MINUTE, only.startAt to only.expectedAt)
    assertFalse(only.takenBack)
    // With its outcome known, or forty minutes away, it is another.
    val answered = NowcastRules.decide(back.state, reading(slots(now + 35 * MINUTE) { if (it >= 10) 3.0 else 0.0 }, now + 35 * MINUTE), here, now + 35 * MINUTE,
      answered = setOf(now))
    assertEquals(now + 35 * MINUTE, answered.notice!!.id)
    val far = check(check(gone.state, now + 40 * MINUTE, now + 65 * MINUTE).state, now + 50 * MINUTE, now + 65 * MINUTE).notice!!
    assertEquals(now + 50 * MINUTE, far.id)
  }

  @Test fun `the state of 1_111_0 is still read`() {
    val state = NowcastState.decode("""{"last":{"at":$now,"lat":-34.604,"lon":-58.382,"onset":${now + 20 * MINUTE},"raining":false},"rainAt":5,
      "warned":{"id":$now,"first":${now + 20 * MINUTE},"shown":${now + 22 * MINUTE},"live":true,"retracted":false},"attentive":true,"lastRunAt":$now,
      "nextCheckAt":${now + 10 * MINUTE},"pausedUntil":0,"keyRejected":false,"answeredAt":$now,"errorAt":0,"day":"2026-12-29","dayCount":3,"month":"2026-12","monthCount":40}""")
    assertNull("it did not say whose place it was", state.last!!.home)
    assertEquals(5L to 5L, state.rainAt to state.homeRainAt)
    assertEquals(NowcastState.Warned(now, now + 20 * MINUTE, now + 22 * MINUTE), state.warned)
    assertEquals(now, state.checkedAt)
    assertEquals(state, NowcastState.decode(state.encode()))
    val once = check(state, now + 5 * MINUTE, null)
    assertNull(once.retract)
    assertEquals(now, check(once.state, now + 15 * MINUTE, null).retract)
  }

  @Test fun `what an alarm waits for fits in its time`() {
    val waits = WeatherLocationPolicy().fixTimeoutMillis + RainNowcastScheduler.ASK_MILLIS + RainNowcastScheduler.AROUND_MILLIS
    assertTrue("$waits", waits + 1_500 <= RainNowcastReceiver.WORK_MILLIS)
  }

  @Test fun `a forecast that goes away takes the notice back once`() {
    val warned = check(NowcastState(), now, now + 20 * MINUTE, mm = 3.0)
    assertNull("it only moved", check(warned.state, now + 10 * MINUTE, now + 50 * MINUTE).retract)
    val gone = check(check(warned.state, now + 5 * MINUTE, null).state, now + 10 * MINUTE, null)
    assertEquals(warned.notice!!.id, gone.retract)
    assertTrue(gone.state.warned!!.retracted)
    assertNull(check(gone.state, now + 15 * MINUTE, null).retract)
    assertNull("after the start it stays", check(warned.state, now + 21 * MINUTE, null).retract)
    // The rain comes back: only a second check brings another notice, until an hour after the first start.
    val back = check(gone.state, now + 20 * MINUTE, now + 35 * MINUTE, mm = 3.0)
    assertNull(back.notice)
    assertEquals(Reason.CONFIRMED, check(back.state, now + 30 * MINUTE, now + 35 * MINUTE, mm = 3.0).notice!!.reason)
    assertNull(check(gone.state, now + 79 * MINUTE, now + 95 * MINUTE, mm = 3.0).notice)
    assertEquals(Reason.STRONG, check(gone.state, now + 80 * MINUTE, now + 95 * MINUTE, mm = 3.0).notice!!.reason)
  }

  @Test fun `rain put off for more than half an hour is taken back and notified again`() {
    var state = NowcastState()
    val decisions = listOf(0, 10, 20, 30, 40).map { minute ->
      check(state, now + minute * MINUTE, now + (if (minute == 0) 25 else 65) * MINUTE, mm = 3.0).also { state = it.state }
    }
    assertEquals("the second check without it", listOf(null, null, now), decisions.take(3).map { it.retract })
    assertEquals(listOf(0, 4), decisions.indices.filter { decisions[it].notice != null })
    assertEquals(Reason.CONFIRMED, decisions[4].notice!!.reason)
  }

  @Test fun `a forecast that comes and goes gives one notice in its first hour`() {
    var state = NowcastState()
    val given = (0 until 60 step 10).count { minute ->
      check(state, now + minute * MINUTE, if (minute % 20 == 0) now + (minute + 20) * MINUTE else null, mm = 3.0).also { state = it.state }.notice != null
    }
    assertEquals(1, given)
  }

  @Test fun `rain at the time of a notice taken back is an omission`() {
    val gone = check(check(check(NowcastState(), now, now + 20 * MINUTE, mm = 3.0).state, now + 5 * MINUTE, null).state, now + 10 * MINUTE, null).state
    assertTrue("nobody was told in the end (1.116.0)", check(gone, now + 20 * MINUTE, now + 20 * MINUTE).missed)
    assertTrue("nor an hour later", check(check(gone, now + 50 * MINUTE, null).state, now + 60 * MINUTE, now + 60 * MINUTE).missed)
  }

  private val home = NowcastPlace.of(WeatherPoint(-34.6, -58.4), home = true, "Capital Federal")

  @Test fun `the habitual locality does not touch a notice given for the phone's position`() {
    val warned = check(NowcastState(), now, now + 20 * MINUTE, mm = 3.0).state
    val dry = check(warned, now + 5 * MINUTE, null, place = home)
    val again = check(dry.state, now + 10 * MINUTE, null, place = home)
    for (decision in listOf(dry, again, check(warned, now + 5 * MINUTE, now + 35 * MINUTE, mm = 3.0, place = home))) {
      assertNull(decision.retract)
      assertNull(decision.moved)
      assertNull("the same rain", decision.notice)
      assertEquals(warned.warned, decision.state.warned)
    }
    // Nor does it confirm, see the rain or begin an omission for the other.
    val first = check(NowcastState(), now, now + 25 * MINUTE).state
    assertNull(check(first, now + 10 * MINUTE, now + 25 * MINUTE, place = home).notice)
    val raining = check(check(NowcastState(), now, null).state, now + 10 * MINUTE, now + 10 * MINUTE, place = home)
    assertFalse(raining.missed)
    assertEquals(0L to now + 10 * MINUTE, raining.state.rainAt to raining.state.homeRainAt)
    assertNotNull(check(raining.state, now + 20 * MINUTE, now + 35 * MINUTE, mm = 3.0).notice)
    val own = check(raining.state, now + 50 * MINUTE, now + 65 * MINUTE, mm = 3.0, place = home)
    assertTrue(own.state.homeWarned!!.home)
    assertNull(own.state.warned)
    assertEquals(own.state, NowcastState.decode(own.state.encode()))
  }

  @Test fun `rain in another city is not the same episode even at the same time`() {
    val away = NowcastPlace.of(WeatherPoint(-38.34, -57.96), home = false)
    val awayHome = away.copy(home = true)
    val first = check(NowcastState(), now, now + 20 * MINUTE, mm = 3.0).state
    val moved = check(first, now + 5 * MINUTE, now + 20 * MINUTE, mm = 3.0, place = away)
    assertNotNull(moved.notice)
    assertEquals(listOf(first.warned!!.id), moved.leftPlace)
    assertNull(moved.retract)
    assertNotNull(check(first, now + 5 * MINUTE, now + 20 * MINUTE, mm = 3.0, place = awayHome).notice)
    assertEquals(moved.state, NowcastState.decode(moved.state.encode()))
  }

  @Test fun `an old fix does not become young when consulted`() {
    val fix = WeatherFix(here.point, now - 50 * MINUTE, approximate = true)
    val place = NowcastPlace.phone(null, fix, null, now)!!
    val state = check(NowcastState(), now, null, place = place).state
    assertEquals(fix.time, state.last!!.positionedAt)
    assertNull(NowcastPlace.phone(null, fix, state.last, now + 11 * MINUTE))
  }

  @Test fun `the phone's place is kept for an hour before the habitual locality`() {
    val fix = WeatherPoint(-34.61, -58.41)
    val old = WeatherPoint(-34.62, -58.42)
    val last = check(NowcastState(), now, null).state.last!!
    fun place(verified: WeatherPoint? = null, age: Int = 61, check: NowcastState.Check? = last, at: Long = now + 60 * MINUTE) =
      NowcastPlace.phone(verified, WeatherFix(old, at - age * MINUTE, approximate = true), check, at)
    assertEquals(fix, place(verified = fix)!!.point)
    assertEquals(old, place(age = 60)!!.point)
    assertEquals(last.point, place()!!.point)
    assertNull("an hour after the check", place(at = now + 61 * MINUTE))
    assertNull(place(check = last.copy(home = true)))
    assertNull("1.111.0 did not say whose it was", place(check = last.copy(home = null)))
    // Using it again does not make it younger.
    val again = check(NowcastState(last = last), now + 50 * MINUTE, null, place = place(at = now + 50 * MINUTE)!!).state.last!!
    assertEquals(now, again.positionedAt)
    assertNull(place(check = again, at = now + 61 * MINUTE))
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

  @Test fun `a question due just before the night wakes the phone once, at seven`() {
    val last = at(22, 50)
    val state = NowcastRules.paced(NowcastState(lastRunAt = last, checkedAt = last), true, last)
    val question = at(22, 55)
    val alarm = NowcastRules.alarmAt(state, NowcastHours(), question, last + MINUTE, zone)
    assertEquals(at(7, day = 30), alarm)
    val run = alarm!!
    assertTrue(NowcastRules.due(state, NowcastHours(), run, zone, question = true))
    // Already late, or with checks through the night: the question still waits.
    assertEquals(at(7, day = 30), NowcastRules.alarmAt(state.copy(keyRejected = true), NowcastHours(), question, at(23, 30), zone))
    assertEquals(at(7), NowcastRules.alarmAt(state.copy(keyRejected = true, lastRunAt = at(3)), NowcastHours(), question - 24 * 60 * MINUTE, at(3), zone))
    assertEquals(at(23), NowcastRules.alarmAt(state, NowcastHours(0, 0), question, last + MINUTE, zone))
  }

  @Test fun `a run for a question makes the check that was about to come`() {
    fun due(next: Int, last: Int, question: Boolean = true, state: NowcastState = NowcastState()) =
      NowcastRules.due(state.copy(nextCheckAt = now + next * MINUTE, checkedAt = now - last * MINUTE), NowcastHours(), now, zone, question)
    assertTrue(due(next = 10, last = 10))
    assertFalse(due(next = 11, last = 10))
    assertFalse(due(next = 5, last = 9))
    assertFalse("an early run", due(next = 5, last = 15, question = false))
    assertFalse(due(next = 5, last = 15, state = NowcastState(pausedUntil = now + 5 * MINUTE)))
    assertFalse(due(next = 5, last = 15, state = NowcastState(keyRejected = true)))
  }

  @Test fun `three failures in a row are tried again in ten minutes and a notice in force keeps that pace`() {
    fun next(state: NowcastState) = (state.nextCheckAt - now) / MINUTE
    for (error in listOf(NowcastError.NETWORK, NowcastError.SERVER, NowcastError.MALFORMED)) {
      val states = generateSequence(NowcastState()) { NowcastRules.pacedAfter(error, it.failed(NowcastReply.Failed(error), now), false, now) }.drop(1).take(4).toList()
      assertEquals(listOf(10L, 10L, 10L, 20L), states.map(::next))
      assertEquals(10L, next(NowcastRules.pacedAfter(error, states.last().answered(now), false, now)))
      assertEquals(states.last(), NowcastState.decode(states.last().encode()))
    }
    assertEquals(20L, next(NowcastRules.pacedAfter(NowcastError.NO_PLACE, NowcastState(), false, now)))
    val warned = NowcastState.Warned(1, now - 14 * MINUTE)
    assertEquals(10L, next(NowcastRules.paced(NowcastState(warned = warned), false, now)))
    assertEquals(10L, next(NowcastRules.paced(NowcastState(homeWarned = warned.copy(home = true)), false, now)))
    assertEquals(20L, next(NowcastRules.paced(NowcastState(warned = warned.copy(shownAt = now - 15 * MINUTE)), false, now)))
  }

  @Test fun `the limits are per day and per month`() {
    val today = LocalDate.of(2026, 12, 29)
    val usage = NowcastUsage("2026-12-29", 200, "2026-12", 1_000)
    assertEquals(at(0, day = 30), usage.at(today).blockedUntil(zone))
    assertNull(usage.at(today.plusDays(1)).blockedUntil(zone))
    assertEquals(1_001, usage.at(today.plusDays(1)).plus(1).monthCount)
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

  @Test fun `the notice says a time in fives, and the place only when it is not the phone's`() {
    assertEquals("Lluvia probable cerca de las 15:15", NowcastText.title(now + 17 * MINUTE, zone))
    assertEquals("Lluvia probable cerca de las 15:20", NowcastText.title(now + 18 * MINUTE, zone))
    assertEquals("Lluvia probable cerca de la 1:00", NowcastText.title(at(0, 58), zone))
    assertEquals("Moderada · unos 40 min", NowcastText.detail(Intensity.MODERATE, "unos 40 min", null))
    val home = NowcastText.detail(Intensity.LIGHT, null, "Capital Federal")
    assertEquals("Débil · en Capital Federal, tu localidad habitual", home)
    assertEquals(listOf("Rainbow Weather", "Capital Federal · Rainbow Weather"), listOf(null, "Capital Federal").map(NowcastText::source))
    val alert = SmnAlert("1", "tormentas fuertes", null, now, emptyList())
    assertEquals(home + "\n" + SmnAlertText.line(alert), NowcastText.expanded(home, alert))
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
