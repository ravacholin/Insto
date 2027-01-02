package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Reason
import com.example.phone.nowcast.NowcastRules.Cause
import com.example.phone.nowcast.NowcastRules.Gap
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.NowcastRules.Why
import com.example.phone.weather.HourlyRain.Intensity
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.116.0: the storms the rule lost, and what is said and kept of each one. */
class RainNowcastStormsTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.60372, -58.38159), home = false)

  /** Four hours from [at]; [rate] by minute from 15:00. [late]: seconds the source's minutes are behind the phone's clock. */
  private fun slots(at: Long, late: Int = 0, rate: (Int) -> Double?) = List(240) { i ->
    val begin = at + i * MINUTE - late * 1_000L
    NowcastSlot(begin, begin + MINUTE, rate(((begin + late * 1_000L - now) / MINUTE).toInt()), null)
  }
  private fun check(state: NowcastState, minute: Int, snapshot: Long? = null, place: NowcastPlace = here, late: Int = 0, answered: Set<Long> = emptySet(),
    rate: (Int) -> Double?): NowcastRules.Decision {
    val at = now + minute * MINUTE
    return NowcastRules.decide(state, NowcastRules.read(slots(at, late, rate), at)!!, place, at, snapshot = snapshot?.let { now / 1_000 + (it - 1) * 300 } ?: (at / 1_000 - 601), answered = answered)
  }
  private fun dry(minute: Int = 0, state: NowcastState = NowcastState()) = check(state, minute) { 0.0 }.state

  // ---- The seven cases that failed up to 1.115.0 ----------------------------------------------------------------------

  @Test fun `A - light rain that turns heavy an hour later is notified once`() {
    var state = NowcastState()
    val given = (0..60 step 10).mapNotNull { minute -> check(state, minute) { if (it < 60) 0.4 else 25.0 }.also { state = it.state }.heavier }
    assertEquals(listOf(now + 60 * MINUTE), given.map { it.startAt })
    assertEquals(now + 40 * MINUTE, given.single().id)
  }

  @Test fun `B - a storm after a drizzle is another rain`() {
    fun after(drizzle: Double, mm: Double) =
      check(check(NowcastState(), 5) { if (it < 13) drizzle else 0.0 }.state, 15) { if (it >= 40) mm else 0.0 }.let { it.notice?.reason to it.state.consults.last().why }
    assertEquals(Reason.STRONG to null, after(0.4, 25.0))
    assertEquals(Reason.STRONG to null, after(0.4, 3.0))
    assertEquals("light after light", null to Why.SAME_RAIN, after(0.4, 0.5))
    assertEquals("it was not only light", null to Why.SAME_RAIN, after(3.0, 25.0))
  }

  @Test fun `C - a cell that appears on top is notified when it begins`() {
    val decision = check(dry(), 10) { if (it >= 12) 10.0 else 0.0 }
    assertTrue(decision.missed)
    assertEquals(now + 12 * MINUTE, decision.late?.startAt)
  }

  @Test fun `D - a light notice that turns heavy sounds again`() {
    val light = check(check(NowcastState(), 0) { if (it >= 30) 0.5 else 0.0 }.state, 10) { if (it >= 30) 0.5 else 0.0 }
    assertNotNull(light.notice)
    assertEquals(true, check(light.state, 20) { if (it >= 30) 10.0 else 0.0 }.moved?.loud)
  }

  @Test fun `E - there is no lead that is neither now nor soon`() {
    for (minute in 11..14) for (late in 0..59) {
      val decision = check(dry(), 10, late = late) { if (it >= minute) 10.0 else 0.0 }
      assertTrue("$minute, $late s", (decision.notice != null) != (decision.late != null))
      assertEquals("$minute, $late s", decision.late != null, decision.missed)
    }
  }

  @Test fun `F - heavy rain after a notice taken back is an omission with its late notice`() {
    val given = check(NowcastState(), 0) { if (it >= 25) 3.0 else 0.0 }
    val gone = check(dry(5, given.state), 15) { 0.0 }
    assertEquals(now, gone.retract)
    val begins = check(gone.state, 25) { 10.0 }
    assertTrue(begins.missed)
    assertNotNull(begins.late)
  }

  @Test fun `G - a notice silenced by a scene is shown when it ends, if the rain has not come`() {
    val given = check(NowcastState(), 0) { if (it >= 25) 3.0 else 0.0 }.state
    val waiting = given.copy(warned = given.warned!!.copy(waiting = NowcastState.Waiting("unos 40 min · 2 mm", null)))
    val (after, shown) = waiting.release(now + 10 * MINUTE) ?: error("it was never shown")
    assertEquals(now + 25 * MINUTE to "unos 40 min · 2 mm", shown.shownAt to shown.waiting?.lasts)
    assertNull("once", after.release(now + 10 * MINUTE))
    assertNull("its time has passed", waiting.release(now + 25 * MINUTE))
    assertNull("it already rains", check(waiting, 10) { 3.0 }.state.release(now + 10 * MINUTE))
  }

  // ---- «Se larga fuerte» ----------------------------------------------------------------------------------------------

  /** Light rain now, heavy from [minute] (from 15:00) for [length]. */
  private fun grows(minute: Int, length: Int = 200, mm: Double = 25.0): (Int) -> Double? = { if (it in minute until minute + length) mm else 0.4 }

  @Test fun `it takes heavy rain that lasts, and not one already seen or announced`() {
    fun heavier(state: NowcastState = NowcastState(), rate: (Int) -> Double?) = check(state, 0, rate = rate).heavier
    assertNotNull(heavier(rate = grows(20)))
    assertNotNull("three of five", heavier { if (it in setOf(20, 22, 24)) 7.6 else 0.4 })
    assertNull(heavier { if (it in setOf(20, 22)) 25.0 else 0.4 })
    assertNull("moderate", heavier(rate = grows(20, mm = 7.5)))
    assertNull("too far", heavier(rate = grows(26)))
    assertNull("it has already been heavy", heavier { if (it < 3 || it >= 20) 25.0 else 0.4 })
    val told = NowcastState.Warned(1, now - 20 * MINUTE, live = false, heaviest = 25.0)
    assertNull(heavier(NowcastState(warned = told), grows(20)))
    assertNotNull("sixty minutes after the start announced", heavier(NowcastState(warned = told.copy(shownAt = now - 60 * MINUTE)), grows(20)))
    assertNotNull("it was taken back", heavier(NowcastState(warned = told.copy(retracted = true)), grows(20)))
    assertNotNull("it had said moderate", heavier(NowcastState(warned = told.copy(heaviest = 3.0)), grows(20)))
    // Forty minutes without rain and it is another one.
    val before = NowcastState(rainAt = now - 39 * MINUTE, fall = NowcastState.Fall(peak = 25.0))
    assertNull(heavier(before, grows(20)))
    assertNotNull(heavier(before.copy(rainAt = now - 40 * MINUTE), grows(20)))
  }

  @Test fun `it moves in silence, ends when the heavy rain begins and is not repeated`() {
    val given = check(NowcastState(), 0, rate = grows(20))
    assertEquals(NowcastRules.Alert(now, now + 20 * MINUTE, 25.0), given.heavier)
    assertNull("the usual notice is over while it rains", given.state.warned)
    val moved = check(given.state, 10, rate = grows(35))
    assertEquals(NowcastRules.Moved(now, now + 35 * MINUTE, 25.0), moved.heavierKept)
    assertNull(moved.heavier)
    val begins = check(moved.state, 34, rate = grows(35))
    assertFalse(begins.state.fall.heavy!!.live)
    assertNull(begins.heavierKept ?: begins.heavier)
    assertNull("a second downpour of the same rain", check(begins.state, 50, rate = grows(70)).heavier)
    // A quarter of an hour after the time it shows it is over, and for an hour nothing else is said.
    val late = check(given.state, 35, rate = grows(500))
    assertFalse(late.state.fall.heavy!!.live && late.state.fall.heavy.alive(now + 35 * MINUTE))
    assertNull(check(late.state, 40, rate = grows(60)).heavier)
    // The rain stops for a while with the storm still coming: it has already been said.
    val pause = check(given.state, 10) { if (it >= 25) 25.0 else 0.0 }
    assertNull(pause.notice)
    assertEquals(now + 25 * MINUTE, pause.heavierKept?.startAt)
  }

  @Test fun `two checks in a row without it take it back, and then it needs two to come again`() {
    val given = check(NowcastState(), 0, snapshot = 1, rate = grows(25)).state
    val once = check(given, 5, snapshot = 2, rate = { 0.4 })
    assertNull(once.heavierRetract)
    assertNull("the same data", check(once.state, 10, snapshot = 2, rate = { 0.4 }).heavierRetract)
    val gone = check(once.state, 10, snapshot = 3, rate = { 0.4 })
    assertEquals(now, gone.heavierRetract)
    assertNull("once", check(gone.state, 15, snapshot = 4, rate = { 0.4 }).heavierRetract)
    val back = check(gone.state, 20, snapshot = 4, rate = grows(40))
    assertNull(back.heavier)
    assertNull(check(back.state, 30, snapshot = 4, rate = grows(40)).heavier)
    assertEquals(now + 30 * MINUTE, check(back.state, 30, snapshot = 5, rate = grows(40)).heavier?.id)
    assertEquals("farther than half an hour is not the same", now + 5 * MINUTE, check(given, 5, snapshot = 2, rate = grows(56)).state.fall.heavy!!.doubt?.at)
  }

  @Test fun `whatever the pace, a storm is said once and nothing is said twice`() {
    for (drizzle in listOf(0, 20, 45)) for (pause in listOf(0, 10, 30)) for (phase in 0..19) {
      var state = NowcastState()
      val said = ArrayList<Long>()
      var minute = phase
      val storm = 60 + drizzle + pause
      while (minute < storm + 60) {
        val decision = check(state, minute) { if (it >= storm && it < storm + 45) 25.0 else if (it in 60 until 60 + drizzle) 0.4 else 0.0 }
        listOfNotNull(decision.notice?.takeIf { NowcastRules.level(it.heaviest) == Intensity.HEAVY }?.startAt, decision.moved?.takeIf { it.loud }?.startAt,
          decision.late?.startAt, decision.heavier?.startAt).forEach { said += it }
        assertNull(decision.retract ?: decision.heavierRetract)
        state = NowcastState.decode(decision.state.encode()).also { assertEquals(decision.state, it) }
        minute += 10
      }
      // What a notice announced holds for an hour after its start: past it, the same storm may be said once more.
      assertTrue("drizzle of $drizzle, pause of $pause, phase $phase: $said", said.size == 1 || said.size == 2 && said[1] - said[0] >= 60 * MINUTE)
    }
  }

  // ---- «Está empezando a llover» --------------------------------------------------------------------------------------

  @Test fun `it says that it begins only when a check of just before was dry, and once`() {
    val begins = check(dry(), 10) { 3.0 }
    assertNotNull(begins.late)
    val next = check(begins.state, 20) { 3.0 }
    assertNull(next.late)
    assertFalse(next.missed)
    val light = check(dry(), 10) { 2.4 }
    assertTrue("an omission without a notice", light.missed && light.late == null)
    assertTrue("nobody knows when it began", check(dry(), 26) { 3.0 }.let { it.missed && it.late == null })
    assertNull(check(NowcastState(), 10) { 3.0 }.late)
    val away = NowcastPlace.of(WeatherPoint(here.point.latitude + 0.019, here.point.longitude), home = false)
    assertNull(check(dry(), 10, place = away) { 3.0 }.late)
    // A notice that announced it covers it; the same rain after a pause is not another.
    val given = check(NowcastState(), 0) { if (it >= 15) 3.0 else 0.0 }.state
    assertNull(check(given, 15) { 3.0 }.late)
    assertNull(check(dry(30, next.state), 40) { 3.0 }.late)
    assertNotNull("but a downpour is", check(dry(30, next.state), 40) { 25.0 }.let { it.late })
  }

  // ---- From light to heavy --------------------------------------------------------------------------------------------

  @Test fun `heavy, light and heavy again sounds once`() {
    fun rain(minute: Int, state: NowcastState, mm: Double, snapshot: Long? = null) = check(state, minute, snapshot) { if (it >= 45) mm else 0.0 }
    val given = rain(20, NowcastState(), 3.0, 1)
    assertEquals("the same data says nothing new", false, rain(25, given.state, 10.0, 1).moved?.loud)
    assertEquals("new data does", true, rain(30, rain(25, given.state, 10.0, 1).state, 10.0, 2).moved?.loud)
    val heavy = rain(25, given.state, 10.0, 2)
    assertEquals(true, heavy.moved?.loud)
    val light = rain(30, heavy.state, 1.0, 3)
    assertEquals(false, light.moved?.loud)
    assertEquals(Intensity.HEAVY, light.state.warned!!.loudest)
    assertEquals(false, rain(35, NowcastState.decode(light.state.encode()), 10.0, 4).moved?.loud)
    assertEquals("from light to moderate, in silence", false, rain(25, given.state.copy(warned = given.state.warned!!.copy(heaviest = 1.0)), 5.0, 2).moved?.loud)
    // It begins, and heavy, before another check could say so.
    val begins = rain(45, given.state, 10.0, 5)
    assertEquals(NowcastRules.Moved(given.notice!!.id, now + 45 * MINUTE, 10.0, loud = true), begins.moved)
    assertNull(begins.late ?: begins.heavier)
  }

  // ---- How long and how much ------------------------------------------------------------------------------------------

  @Test fun `the detail says how long and how much, and never a zero for what is missing`() {
    fun lasts(rate: (Int) -> Double?) = RainOutlook.lasts(RainOutlook.read(slots(now, rate = rate), now) as RainOutlook.Ahead.Rain)?.replace('\u00a0', ' ')
    fun rain(minutes: Int, mm: Double = 12.0) = lasts { if (it in 20 until 20 + minutes) mm else 0.0 }
    assertEquals("unos 40 min · 8 mm", rain(40))
    assertEquals("unos 55 min · 11 mm", rain(57))
    assertEquals("alrededor de 1 h · 12 mm", rain(58))
    assertEquals("alrededor de 1 h 20 · 16 mm", rain(82))
    assertEquals("unos 10 min", rain(10, 0.5))
    assertEquals("al menos 3 h 40 · al menos 44 mm", lasts { if (it >= 20) 12.0 else 0.0 })
    assertEquals("a hole in the middle", null, lasts { if (it in 40..45) null else if (it >= 20) 12.0 else 0.0 })
    assertEquals("the data ends just after it begins", "al menos 2 mm", lasts { if (it >= 230) 12.0 else 0.0 })
    val heavy = RainOutlook.read(slots(now, rate = grows(20, 40)).map { if (it.beginMillis >= now + 60 * MINUTE) it.copy(rate = 0.0) else it }, now + 20 * MINUTE)
    assertEquals("from when it turns heavy", "unos 40 min · 17 mm", RainOutlook.lasts(heavy as RainOutlook.Ahead.Rain)?.replace('\u00a0', ' '))
    assertEquals("Se larga fuerte cerca de las 15:40", NowcastText.heavier(now + 40 * MINUTE, zone))
  }

  // ---- Why each rain was missed -----------------------------------------------------------------------------------------

  private fun cause(state: NowcastState, minute: Int, last: NowcastState.Check? = state.last, noted: Boolean = false, hours: NowcastHours = NowcastHours()) =
    NowcastRules.cause(state, last, now + minute * MINUTE, home = false, noted = noted, hours, zone)
  /** The cause of the rain a check marks at [minute], after [before]. */
  private fun missed(before: NowcastState, minute: Int, rate: (Int) -> Double? = { 3.0 }) =
    check(before, minute, rate = rate).also { assertTrue(it.missed) }.let { cause(it.state, minute, before.last) }
  private fun failed(state: NowcastState, minute: Int, error: NowcastError) = state.consulted(NowcastState.Consult(now + minute * MINUTE, null, error))

  @Test fun `each cause of an omission`() {
    val gone = check(dry(5, check(NowcastState(), 0) { if (it >= 25) 3.0 else 0.0 }.state), 15) { 0.0 }.state
    assertEquals(Cause(Cause.Kind.RETRACTED), missed(gone, 25))
    assertEquals(Cause(Cause.Kind.RULE, why = Why.UNCONFIRMED), missed(check(NowcastState(), 0) { if (it >= 20) 0.5 else 0.0 }.state, 10))
    assertEquals(Cause(Cause.Kind.RULE, why = Why.TOO_FAR), missed(check(NowcastState(), 0) { if (it >= 35) 3.0 else 0.0 }.state, 20))
    assertEquals("more than twenty minutes away is another rain", Cause(Cause.Kind.UNSEEN), missed(check(NowcastState(), 0) { if (it >= 41) 3.0 else 0.0 }.state, 20))
    assertEquals(Cause(Cause.Kind.NEAR), missed(dry(), 10) { if (it >= 12) 3.0 else 0.0 })
    assertEquals(Cause(Cause.Kind.UNSEEN), missed(dry(), 25))
    assertEquals(Cause(Cause.Kind.NO_CHECK, gap = Gap.ASLEEP), missed(dry(), 26))
    for ((error, gap) in listOf(NowcastError.NETWORK to Gap.NETWORK, NowcastError.CAP to Gap.QUOTA, NowcastError.KEY to Gap.KEY, NowcastError.SERVER to Gap.SOURCE))
      assertEquals(Cause(Cause.Kind.NO_CHECK, gap = gap), missed(failed(dry(), 20, error), 30))
    assertNull("a state of 1.115.0 does not say", missed(dry().copy(consults = emptyList()), 10))
  }

  @Test fun `what the person notes has its cause too`() {
    assertEquals(Cause(Cause.Kind.UNSEEN), cause(dry(), 5, noted = true))
    val night = NowcastHours(16 * 60, 23 * 60)
    assertEquals(Cause(Cause.Kind.NO_CHECK, gap = Gap.HOURS), cause(NowcastState(), 5, noted = true, hours = night))
    assertEquals(Cause(Cause.Kind.NO_CHECK, gap = Gap.KEY), cause(dry().copy(keyRejected = true), 30, noted = true))
    assertEquals("nobody had asked yet", Cause(Cause.Kind.NO_CHECK), cause(NowcastState(), 5, noted = true))
    val warned = check(NowcastState(), 0) { if (it >= 15) 3.0 else 0.0 }.state
    assertNull("there was a notice", cause(warned, 15, noted = true))
    val long = (0..100 step 10).fold(NowcastState()) { state, minute -> check(state, minute) { 0.5 }.state }
    assertNull("it began before what is kept", cause(long, 101, noted = true))
    assertEquals(10, long.consults.size)
    assertEquals("Anotado. Rainbow no la veía.", NowcastText.noted(Cause(Cause.Kind.UNSEEN)))
    assertEquals("Anotado. No hubo una consulta en los 25 minutos anteriores (sin conexión).", NowcastText.noted(Cause(Cause.Kind.NO_CHECK, gap = Gap.NETWORK)))
    assertEquals("Anotado. Rainbow la preveía, pero la regla la frenó: débil, sin confirmar.", NowcastText.noted(Cause(Cause.Kind.RULE, Why.UNCONFIRMED)))
  }

  @Test fun `the summary counts the omissions by cause, and the heavier ones apart`() {
    fun omission(i: Int, cause: Cause?) = NowcastLog.Record(now + i, now + i * 60 * MINUTE, NowcastLog.Kind.MANUAL, answer = NowcastLog.Answer.NONE, cause = cause)
    val five = NowcastLog(listOf(Cause(Cause.Kind.UNSEEN), Cause(Cause.Kind.UNSEEN), Cause(Cause.Kind.UNSEEN), Cause(Cause.Kind.RULE, Why.UNCONFIRMED), Cause(Cause.Kind.NO_CHECK))
      .mapIndexed(::omission))
    assertEquals("Omisiones: 5 · Rainbow no la vio en 3 · la regla frenó 1 (débil, sin confirmar) · sin consulta en 1", five.causes())
    assertNull(NowcastLog().causes())
    assertEquals("Omisiones: 1 · causa desconocida en 1", NowcastLog(listOf(omission(0, null))).causes())
    // The same check may detect a rain and give «Se larga fuerte»: two records that do not touch each other.
    val both = NowcastLog().detected(now, false, null, Cause(Cause.Kind.NEAR), late = true).heavier(now, now + 20 * MINUTE, 25.0, false, NowcastLog.Delivery.POSTED)
      .heavierMoved(now, now + 25 * MINUTE).heavierRetracted(now)
    assertEquals(listOf(now, now + 25 * MINUTE), both.records.map { it.expectedAt })
    assertFalse(both.records.first().takenBack)
    assertEquals("Intensificaciones: 1 aviso · 1 retirado", both.heavierSummary())
    assertEquals(1, both.due(now + 100 * MINUTE, zone).size)
    val answered = both.answered(now, NowcastLog.Answer.YES)
    assertEquals("neither a hit nor foreseen", "todavía sin respuestas · previó 0 de 1 lluvia · 1 sin prever", answered.rainbow().text())
    assertEquals("Omisiones: 1 · apareció con menos de 3 minutos en 1 · avisadas al empezar: 1", answered.causes())
    assertNull(answered.retractedSummary())
    assertEquals(answered, NowcastLog.decode(answered.encode()))
  }

  @Test fun `a rain whose notice was taken back is one record`() {
    val taken = NowcastLog().predicted(NowcastLog.Record(now, now + 25 * MINUTE, reason = Reason.STRONG)).retracted(now)
    val found = taken.detected(now + 25 * MINUTE, false, null, Cause(Cause.Kind.RETRACTED), late = true)
    val noted = taken.omission(now + 25 * MINUTE, null, Cause(Cause.Kind.RETRACTED))!!
    assertEquals(listOf(NowcastLog.Kind.DETECTED, NowcastLog.Kind.MANUAL), listOf(found, noted).map { it.records.single().kind })
    assertEquals("1 aviso retirado · llovió en 1", noted.retractedSummary())
    assertTrue("another notice has its own", now in found.answered())
  }

  @Test fun `the files of 1_115_0 are still read`() {
    val state = NowcastState.decode("""{"last":{"at":$now,"lat":-34.604,"lon":-58.382,"onset":${now + 20 * MINUTE},"raining":false,"home":false,"positionedAt":$now},"rainAt":5,
      "warned":{"id":$now,"first":${now + 20 * MINUTE},"shown":${now + 20 * MINUTE},"live":true,"retracted":false,"home":false,"heaviest":3},"homeRainAt":0,"checkedAt":$now,
      "failures":0,"attentive":true,"lastRunAt":$now,"nextCheckAt":${now + 10 * MINUTE},"day":"2026-12-29","dayCount":3,"month":"2026-12","monthCount":40}""")
    assertEquals(NowcastState.Fall() to emptyList<NowcastState.Consult>(), state.fall to state.consults)
    assertEquals(Intensity.MODERATE, state.warned!!.loudest)
    assertEquals(true, check(state, 10) { if (it >= 20) 10.0 else 0.0 }.moved?.loud)
    val log = NowcastLog.decode("""{"records":[{"id":1,"start":1,"kind":"DETECTED","peak":0,"home":false,"notice":"NOT_SHOWN","askedAt":9,"answer":"YES","rule":2,"withdrawn":false}]}""")
    assertEquals(null to false, log.records.single().let { it.cause to it.late })
    assertEquals("Con las reglas anteriores (1 registro): todavía sin respuestas · previó 0 de 1 lluvia · 1 sin prever", log.earlier())
    assertNull("counted from zero", log.causes())
  }
}
