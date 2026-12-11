package com.example.ui.screens

import com.example.phone.DayBriefing
import com.example.phone.InfoAnswer
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InicioCoverTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val date = LocalDate.of(2026, 12, 10)
  private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private fun event(id: Long, title: String, from: String, to: String) =
    DayBriefing.Event(id, title, at(from), at(to))
  private fun sources(vararg events: DayBriefing.Event, alarm: Long? = null) =
    DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(events.toList()), nextAlarm = alarm)

  @Test fun theRestOfThePartOfTheDayIsFreeUntilTheNextEvent() {
    val evening = sources(event(1, "Clase B1", "2026-12-10T20:30", "2026-12-10T22:00"))
    assertEquals(InicioCover.Headline("La tarde está libre.", "Próxima actividad: Clase B1, a las 20:30."),
      InicioCover.headline(evening, date, zone, at("2026-12-10T16:13")))
    val soon = sources(event(1, "Clase B1", "2026-12-10T19:00", "2026-12-10T20:00"))
    assertEquals(InicioCover.Headline("Libre hasta las 19:00.", "Después: Clase B1."),
      InicioCover.headline(soon, date, zone, at("2026-12-10T16:13")))
  }

  @Test fun anEventGoingOnIsTheHeadline() {
    val day = sources(event(1, "Reunión", "2026-12-10T16:00", "2026-12-10T17:00"),
      event(2, "Clase", "2026-12-10T18:00", "2026-12-10T19:00"))
    assertEquals(InicioCover.Headline("En curso: Reunión.", "Hasta las 17:00. Después, Clase a las 18:00."),
      InicioCover.headline(day, date, zone, at("2026-12-10T16:30")))
  }

  @Test fun nothingLeftSaysSoWithTheNextAlarm() {
    val night = sources(alarm = at("2026-12-11T08:20"))
    assertEquals(InicioCover.Headline("La noche está libre.", "Alarma mañana a las 08:20."),
      InicioCover.headline(night, date, zone, at("2026-12-10T22:00")))
    assertEquals(InicioCover.Headline("El resto del día está libre.", "Nada más en el calendario."),
      InicioCover.headline(sources(), date, zone, at("2026-12-10T10:00")))
    assertNull(InicioCover.headline(null, date, zone, at("2026-12-10T10:00")))
  }

  @Test fun rangeAndPlaceAreShort() {
    assertEquals("18° / 28°", InicioCover.range(BigDecimal("18.4"), BigDecimal("27.5")))
    assertEquals("−2° / 9°", InicioCover.range(BigDecimal("-2.2"), BigDecimal("9")))
    assertEquals("Máx 30°", InicioCover.range(null, BigDecimal("30")))
    assertNull(InicioCover.range(null, null))
    assertEquals("Buenos Aires", InicioCover.shortPlace("Ciudad Autónoma de Buenos Aires"))
    assertEquals("Rosario", InicioCover.shortPlace("Rosario, Santa Fe"))
    assertNull(InicioCover.shortPlace(" "))
  }

  @Test fun sourceLineSaysWhereAndWhenOnce() {
    assertEquals("SMN · actualizado 11/12 05:43", InicioCover.sourceLine("SMN", at("2026-12-11T05:43"), zone))
    assertNull(InicioCover.sourceLine(null, null, zone))
  }

  @Test fun tuDiaLeavesTheWeatherToTheCover() {
    val answer = InfoAnswer(InfoAnswer.Kind.TEXT, "Tu día", rows = listOf(
      InfoAnswer.Row("Clima", "19–27 °C hoy"), InfoAnswer.Row(null, "Lluvia probable desde ~16 h"),
      InfoAnswer.Row("Alarma", "Alarma hoy a las 8:20")), spoken = "")
    assertEquals(listOf(null, "Alarma"), InicioCover.tuDia(answer).rows.map { it.lead })
    val onlyWeather = answer.copy(rows = listOf(InfoAnswer.Row("Clima", "19–27 °C hoy")))
    assertEquals(listOf("No tengo nada anotado para hoy."), InicioCover.tuDia(onlyWeather).rows.map { it.text })
  }
}
