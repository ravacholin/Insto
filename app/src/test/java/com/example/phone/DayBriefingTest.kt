package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «¿Cómo viene el día?» (1.39.0): the phrases and the card, from simulated sources. JVM only. */
class DayBriefingTest {
  private val zone = TimeZone.getTimeZone("UTC")
  private fun at(day: Int, hour: Int, minute: Int = 0) =
    Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, day, hour, minute) }.timeInMillis
  private fun event(id: Long, title: String, day: Int, hour: Int, hours: Int = 1) =
    DayBriefing.Event(id, title, at(day, hour), at(day, hour + hours))

  @Test fun `the phrases, and the agenda query stays as it was`() {
    listOf("¿Cómo viene el día?", "Resumen del día", "¿Qué me espera hoy?", "che, cómo viene el día").forEach {
      assertEquals(it, BriefingDay.TODAY, DayBriefingParser.parse(it))
    }
    listOf("¿Cómo viene mañana?", "Resumen de mañana").forEach { assertEquals(it, BriefingDay.TOMORROW, DayBriefingParser.parse(it)) }
    listOf("¿Qué tengo hoy?", "Qué tengo mañana", "cómo viene el partido", "no me digas cómo viene el día")
      .forEach { assertNull(it, DayBriefingParser.parse(it)) }
  }

  @Test fun `the parts the person hides are left out of Mi dia`() {
    val now = at(7, 8)
    val sources = DayBriefing.Sources(
      weather = "Máxima 28 °C", weatherNotes = listOf("Alerta amarilla por tormentas"),
      agenda = DayBriefing.Agenda.Events(listOf(event(1, "Dentista", 7, 10))),
      nextAlarm = at(7, 9, 30),
      reminders = listOf("Sacar la ropa"))
    val all = DayBriefing.build(BriefingDay.TODAY, now, zone, sources)
    assertEquals(listOf("Clima", null, "10:00", "Alarma", "Recordatorios"), all.rows.map { it.lead })
    val some = DayBriefing.build(BriefingDay.TODAY, now, zone, sources,
      DayBriefing.Part.entries.toSet() - DayBriefing.Part.WEATHER_NOTES - DayBriefing.Part.AGENDA - DayBriefing.Part.ALARM)
    assertEquals(listOf("Clima", "Recordatorios"), some.rows.map { it.lead })
    assertFalse(some.spoken, some.spoken.contains("Dentista"))
    val none = DayBriefing.build(BriefingDay.TODAY, now, zone, sources, emptySet())
    assertEquals("No tengo nada anotado para hoy.", none.spoken)
  }

  @Test fun `every section from the sources, empty ones left out`() {
    val now = at(7, 8)
    val card = DayBriefing.build(BriefingDay.TODAY, now, zone, DayBriefing.Sources(
      weather = "Máxima 28 °C",
      agenda = DayBriefing.Agenda.Events(listOf(event(1, "Dentista", 7, 10), event(2, "Clase", 8, 9))),
      nextAlarm = at(7, 9, 30),
      running = listOf(DayBriefing.Running("Temporizador 10 min", at(7, 8, 10), timer = true)),
      reminders = listOf("Sacar la ropa · la próxima vez que llegues a casa")))
    assertEquals(DayBriefing.LABEL_TODAY, card.label)
    assertEquals(listOf("Clima", "10:00", "Alarma", "En curso", "Recordatorios"), card.rows.map { it.lead })
    assertTrue(card.rows.all { it.action != null })
    assertTrue(card.spoken, card.spoken.contains("Dentista a las 10:00"))
    val empty = DayBriefing.build(BriefingDay.TODAY, now, zone, DayBriefing.Sources())
    assertEquals(listOf("No tengo nada anotado para hoy."), empty.rows.map { it.text })
  }

  @Test fun `five events at most, then y N mas`() {
    val events = (0 until 7).map { event(it.toLong(), "E$it", 7, 9 + it) }
    val card = DayBriefing.build(BriefingDay.TODAY, at(7, 8), zone, DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(events)))
    assertEquals(6, card.rows.size)
    assertEquals("y 2 más", card.rows.last().text)
  }

  @Test fun `without the calendar permission it says so`() {
    val card = DayBriefing.build(BriefingDay.TODAY, at(7, 8), zone, DayBriefing.Sources(agenda = DayBriefing.Agenda.NoAccess))
    assertEquals(DayBriefing.NO_CALENDAR, card.rows.single().text)
    assertTrue(card.rows.single().action != null)
  }

  @Test fun `the weather notes open the forecast like the weather line`() {
    val card = DayBriefing.build(BriefingDay.TODAY, at(7, 8), zone, DayBriefing.Sources(
      weather = "Máxima 28 °C", weatherNotes = listOf("Alerta amarilla por tormentas · SMN")))
    assertEquals(2, card.rows.size)
    assertEquals(card.rows.first().action, card.rows.last().action)
    assertTrue(card.rows.last().action != null)
  }

  @Test fun `after 18 the rest of the day and tomorrow's first item`() {
    val events = listOf(event(1, "Almuerzo", 7, 13), event(2, "Cena", 7, 21), event(3, "Clase", 8, 9))
    val evening = DayBriefing.build(BriefingDay.TODAY, at(7, 18, 30), zone, DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(events)))
    assertEquals(listOf("Cena", "Clase a las 9:00"), evening.rows.map { it.text })
    assertEquals("Mañana", evening.rows.last().lead)
    val afternoon = DayBriefing.build(BriefingDay.TODAY, at(7, 17, 59), zone, DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(events)))
    assertEquals(listOf("Almuerzo", "Cena"), afternoon.rows.map { it.text })
    val tomorrow = DayBriefing.build(BriefingDay.TOMORROW, at(7, 20), zone, DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(events)))
    assertEquals(listOf("Clase"), tomorrow.rows.map { it.text })
    assertFalse(tomorrow.rows.any { it.lead == "Mañana" })
  }

  @Test fun `all-day events follow their calendar dates west of UTC`() {
    val buenosAires = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
    val today = DayBriefing.Event(1, "Entrega", at(7, 0), at(8, 0), allDay = true)
    val tomorrow = DayBriefing.Event(2, "Último día de clases", at(8, 0), at(9, 0), allDay = true)
    val sources = DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(listOf(today, tomorrow)))

    val afternoon = DayBriefing.build(BriefingDay.TODAY, at(7, 19), buenosAires, sources)
    assertEquals(listOf("Entrega"), afternoon.rows.map { it.text })
    val evening = DayBriefing.build(BriefingDay.TODAY, at(8, 1), buenosAires, sources)
    assertEquals(listOf("Todo el día", "Mañana"), evening.rows.map { it.lead })
    assertEquals(listOf("Entrega", "Último día de clases"), evening.rows.map { it.text })
    val next = DayBriefing.build(BriefingDay.TOMORROW, at(8, 1), buenosAires, sources)
    assertEquals(listOf("Último día de clases"), next.rows.map { it.text })
    assertEquals(InfoAction.OpenEvent("Abrir", tomorrow.id, tomorrow.begin, tomorrow.end), next.rows.single().action)
  }

  @Test fun `an all-day event ends on its exclusive date east of UTC`() {
    val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
    val event = DayBriefing.Event(1, "Visita", at(6, 0), at(8, 0), allDay = true)
    val sources = DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(listOf(event)))
    assertEquals("Visita", DayBriefing.build(BriefingDay.TODAY, at(7, 5), tokyo, sources).rows.single().text)
    assertEquals("No tengo nada anotado para hoy.",
      DayBriefing.build(BriefingDay.TODAY, at(8, 5), tokyo, sources).rows.single().text)
  }

  @Test fun `timers come from Insto's own clock and end`() {
    val now = at(7, 8)
    val clock = com.example.clock.ClockNow(elapsed = 1_000_000L, wall = now, boot = 3)
    fun timer(id: String, label: String, left: Long, state: com.example.clock.LocalTimerState) =
      com.example.clock.LocalTimer(id, label, 600_000L, state, clock.elapsed + left, now + left, left, 3)
    val timers = DayBriefing.timers(listOf(
      timer("a", "", 300_000L, com.example.clock.LocalTimerState.RUNNING),
      timer("b", "pasta", 120_000L, com.example.clock.LocalTimerState.PAUSED),
      timer("c", "", 0L, com.example.clock.LocalTimerState.RINGING)), clock)
    val running = DayBriefing.running(timers, ModeKind.DND to at(7, 9), now)
    assertEquals(listOf("Temporizador 10 min", "No molestar", "Temporizador «pasta»"), running.map { it.label })
    assertEquals(now + 300_000L, running.first().until)
    assertEquals(120_000L, running.last().paused)
    assertEquals("a", running.first().id)
  }
}
