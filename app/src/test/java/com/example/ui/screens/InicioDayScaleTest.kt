package com.example.ui.screens

import com.example.phone.DayBriefing
import com.example.phone.weather.OpenMeteoHour
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InicioDayScaleTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val day = LocalDate.of(2026, 12, 10)
  private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private fun hour(text: String, percent: Int?, mm: String? = null) =
    OpenMeteoHour(at(text), percent, mm?.let(::BigDecimal), null, null, null)

  @Test fun theDayIsMidnightToMidnight() {
    assertEquals(0f, InicioDayScale.fraction(at("2026-12-10T00:00"), day, zone), 0.0001f)
    assertEquals(0.5f, InicioDayScale.fraction(at("2026-12-10T12:00"), day, zone), 0.0001f)
    assertEquals(0.75f, InicioDayScale.fraction(at("2026-12-10T18:00"), day, zone), 0.0001f)
    assertEquals(1f, InicioDayScale.fraction(at("2026-12-11T03:00"), day, zone), 0.0001f)
    val ticks = InicioDayScale.ticks(day, zone)
    assertEquals(24, ticks.size)
    assertEquals(listOf("00", "06", "12", "18"), ticks.mapNotNull { it.label })
    assertEquals(4, ticks.count { it.major })
  }

  @Test fun aClockChangeDayHasItsRealHours() {
    val madrid = ZoneId.of("Europe/Madrid")
    // The last Sunday of March 2027 has 23 hours in Madrid; its hours still fill the rule.
    val ticks = InicioDayScale.ticks(LocalDate.of(2027, 3, 28), madrid)
    assertEquals(23, ticks.size)
    assertEquals(listOf("00", "06", "12", "18"), ticks.mapNotNull { it.label })
  }

  @Test fun theRuleDrawsTodaysEventsAlarmAndTimers() {
    val now = at("2026-12-10T12:00")
    val events = listOf(
      DayBriefing.Event(1, "Dentista", at("2026-12-10T18:00"), at("2026-12-10T19:00")),
      DayBriefing.Event(2, "Ayer", at("2026-12-09T10:00"), at("2026-12-09T11:00")),
      DayBriefing.Event(3, "Feriado", LocalDate.of(2026, 12, 10).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        LocalDate.of(2026, 12, 11).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), allDay = true),
    )
    val ruler = InicioDayScale.build(day, zone, now, events, alarm = at("2026-12-10T21:30"),
      timers = listOf(at("2026-12-10T12:10"), at("2026-12-10T11:00")))
    assertEquals(0.5f, ruler.now, 0.0001f)
    assertEquals(listOf(InicioDayScale.Span(0.75f, 19f / 24f)), ruler.events)
    assertEquals(21.5f / 24f, ruler.alarm!!, 0.0001f)
    assertEquals(1, ruler.timers.size)
    // An alarm tomorrow is not on today's rule.
    assertNull(InicioDayScale.build(day, zone, now, emptyList(), at("2026-12-11T07:30"), emptyList()).alarm)
  }

  @Test fun theSummaryIsOneSentence() {
    val now = at("2026-12-10T12:00")
    val events = listOf(
      DayBriefing.Event(1, "A", at("2026-12-10T09:00"), at("2026-12-10T10:00")),
      DayBriefing.Event(2, "B", at("2026-12-10T18:00"), at("2026-12-10T19:00")),
      DayBriefing.Event(3, "C", at("2026-12-10T20:00"), at("2026-12-10T21:00")),
      DayBriefing.Event(4, "Mañana", at("2026-12-11T09:00"), at("2026-12-11T10:00")),
    )
    assertEquals("3 eventos hoy, el próximo a las 18:00; alarma 21:30",
      InicioDayScale.summary(day, zone, now, events, at("2026-12-10T21:30"), emptyList()))
    assertEquals("Sin eventos hoy; 2 temporizadores, el primero termina a las 12:10",
      InicioDayScale.summary(day, zone, now, emptyList(), null, listOf(at("2026-12-10T12:25"), at("2026-12-10T12:10"))))
    // Without the calendar there is nothing to say about it.
    assertEquals("temporizador hasta las 12:10",
      InicioDayScale.summary(day, zone, now, null, null, listOf(at("2026-12-10T12:10"))))
    assertEquals("Son las 12:00", InicioDayScale.summary(day, zone, now, null, null, emptyList()))
  }

  @Test fun rainIsDrawnOnlyWhenItIsLikelyToday() {
    val dry = (0 until 24).map { hour("2026-12-10T%02d:00".format(it), 10) }
    assertTrue(InicioDayScale.rain(dry, day, zone).isEmpty())
    assertNull(InicioDayScale.rainSummary(dry, day, zone))
    val wet = dry.mapIndexed { i, h -> if (i in 15..17) h.copy(probability = 80) else h }
    val bars = InicioDayScale.rain(wet, day, zone)
    assertEquals(24, bars.size)
    assertEquals(0.8f, bars[15].height, 0.0001f)
    assertEquals(15f / 24f, bars[15].start, 0.0001f)
    assertEquals(16f / 24f, bars[15].end, 0.0001f)
    assertEquals("Lluvia probable entre las 15 y las 18", InicioDayScale.rainSummary(wet, day, zone))
  }

  @Test fun rainHeightFallsBackToMillimetresAndSkipsMissingHours() {
    val hours = listOf(
      hour("2026-12-10T10:00", null, "7.6"),
      hour("2026-12-10T11:00", null, null),
      hour("2026-12-10T23:00", 60),
      hour("2026-12-11T00:00", 90),
    )
    val bars = InicioDayScale.rain(hours, day, zone)
    assertEquals(2, bars.size)
    assertEquals(1f, bars[0].height, 0.0001f)
    assertEquals("Lluvia probable entre las 10 y las 24", InicioDayScale.rainSummary(hours, day, zone))
  }
}
