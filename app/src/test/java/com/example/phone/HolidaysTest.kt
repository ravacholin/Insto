package com.example.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HolidaysTest {
  // The shape ArgentinaDatos publishes; one entry of another year, one unknown type and one without a name are left out.
  private val json = """
    [
      {"fecha":"2026-04-02","tipo":"inamovible","nombre":"Día del Veterano y de los Caídos en la Guerra de Malvinas"},
      {"fecha":"2026-04-03","tipo":"inamovible","nombre":"Viernes Santo"},
      {"fecha":"2026-05-25","tipo":"inamovible","nombre":"Día de la Revolución de Mayo"},
      {"fecha":"2026-07-09","tipo":"inamovible","nombre":"Día de la Independencia"},
      {"fecha":"2026-07-10","tipo":"puente","nombre":"Feriado con fines turísticos"},
      {"fecha":"2026-08-17","tipo":"trasladable","nombre":"Paso a la Inmortalidad del General José de San Martín"},
      {"fecha":"2026-11-23","tipo":"trasladable","nombre":"Día de la Soberanía Nacional"},
      {"fecha":"2026-12-08","tipo":"inamovible","nombre":"Inmaculada Concepción de María"},
      {"fecha":"2026-12-25","tipo":"inamovible","nombre":"Navidad"},
      {"fecha":"2027-01-01","tipo":"inamovible","nombre":"Año nuevo"},
      {"fecha":"2026-06-01","tipo":"otro","nombre":"Desconocido"},
      {"fecha":"2026-06-02","tipo":"inamovible","nombre":""}
    ]
  """.trimIndent()
  private val list = Holidays.parse(json, 2026)

  @Test fun parsesTheYearAndItsKinds() {
    assertEquals(9, list.size)
    assertEquals(LocalDate.of(2026, 4, 2), list.first().date)
    assertEquals(Holidays.Kind.BRIDGE, list.first { it.date == LocalDate.of(2026, 7, 10) }.kind)
    assertEquals(Holidays.Kind.TRASLADABLE, list.first { it.name == "Día de la Soberanía Nacional" }.kind)
    assertFalse(Holidays.Kind.BRIDGE.holiday)
    assertEquals(Holidays.Kind.NON_WORKING, Holidays.kind("No laborable"))
    assertEquals(Holidays.Kind.NON_WORKING, Holidays.kind("nolaborable"))
  }

  @Test(expected = Exception::class) fun aBodyThatIsNotAListThrows() {
    Holidays.parse("{\"error\":\"not found\"}", 2026)
  }

  @Test fun nextHolidayCountsTodayAndSkipsThePast() {
    assertEquals("Día de la Soberanía Nacional", Holidays.next(list, LocalDate.of(2026, 11, 10))?.name)
    assertEquals("Navidad", Holidays.next(list, LocalDate.of(2026, 12, 25))?.name)
    assertNull(Holidays.next(list, LocalDate.of(2026, 12, 26)))
  }

  @Test fun remainingSeparatesNonWorkingDays() {
    assertEquals(Holidays.Remaining(6, 1), Holidays.remaining(list, LocalDate.of(2026, 5, 1)))
    assertEquals(Holidays.Remaining(0, 0), Holidays.remaining(list, LocalDate.of(2026, 12, 25)))
  }

  @Test fun longWeekendJoinsHolidaysAndTheWeekend() {
    // Thu 2 + Fri 3 April + the weekend: four days.
    val easter = Holidays.nextLongWeekend(list, LocalDate.of(2026, 3, 20))!!
    assertEquals(LocalDate.of(2026, 4, 2), easter.start)
    assertEquals(LocalDate.of(2026, 4, 5), easter.end)
    assertEquals(4, easter.length)
    // Mon 25 May (Sat 23 – Mon 25).
    val may = Holidays.nextLongWeekend(list, LocalDate.of(2026, 4, 10))!!
    assertEquals(LocalDate.of(2026, 5, 23), may.start)
    assertEquals(3, may.length)
    // Thu 9 July + the bridge on Friday: counted, and said.
    val july = Holidays.nextLongWeekend(list, LocalDate.of(2026, 6, 1))!!
    assertEquals(LocalDate.of(2026, 7, 9), july.start)
    assertEquals(4, july.length)
    assertTrue(july.includesNonWorking)
    // Tue 8 December alone is not a long weekend; Christmas on Friday is.
    assertEquals(LocalDate.of(2026, 12, 25), Holidays.nextLongWeekend(list, LocalDate.of(2026, 12, 1))!!.start)
    // While it lasts, it is still the answer.
    assertEquals(LocalDate.of(2026, 5, 23), Holidays.nextLongWeekend(list, LocalDate.of(2026, 5, 24))!!.start)
  }

  @Test fun noticeTheEveningBeforeWithAnAlarmTomorrow() {
    val evening = LocalDateTime.of(2026, 11, 22, 21, 0)
    val alarm = LocalDateTime.of(2026, 11, 23, 7, 0)
    val notice = Holidays.notice(list, evening, Holidays.DEFAULT_NOTICE_MINUTE, alarm, "")
    assertNotNull(notice)
    assertEquals("Mañana es feriado (Día de la Soberanía Nacional) y tenés una alarma a las 7:00", notice!!.text)
    // Once per holiday.
    assertNull(Holidays.notice(list, evening.plusMinutes(30), Holidays.DEFAULT_NOTICE_MINUTE, alarm, notice.key))
    // Before the time, without an alarm, or with the alarm another day: nothing.
    assertNull(Holidays.notice(list, evening.minusMinutes(1), Holidays.DEFAULT_NOTICE_MINUTE, alarm, ""))
    assertNull(Holidays.notice(list, evening, Holidays.DEFAULT_NOTICE_MINUTE, null, ""))
    assertNull(Holidays.notice(list, evening, Holidays.DEFAULT_NOTICE_MINUTE, alarm.plusDays(1), ""))
    // Not the evening before a holiday.
    assertNull(Holidays.notice(list, evening.minusDays(1), Holidays.DEFAULT_NOTICE_MINUTE, alarm.minusDays(1), ""))
    // A bridge says «día no laborable».
    val bridge = Holidays.notice(list, LocalDateTime.of(2026, 7, 9, 22, 0), 21 * 60, LocalDateTime.of(2026, 7, 10, 6, 30), "")
    assertEquals("Mañana es día no laborable (Feriado con fines turísticos) y tenés una alarma a las 6:30", bridge!!.text)
  }

  @Test fun nextCheckIsTodayOrTomorrowAtTheNoticeTime() {
    assertEquals(LocalDateTime.of(2026, 11, 22, 21, 0), Holidays.nextNoticeCheck(LocalDateTime.of(2026, 11, 22, 9, 0), 21 * 60))
    assertEquals(LocalDateTime.of(2026, 11, 23, 21, 0), Holidays.nextNoticeCheck(LocalDateTime.of(2026, 11, 22, 21, 0), 21 * 60))
  }

  @Test fun refreshWeeklyAndWhenTheYearChanges() {
    val day = 24 * 60 * 60_000L
    assertTrue(Holidays.needsRefresh(0L, 0, 10 * day, 2026))
    assertFalse(Holidays.needsRefresh(10 * day, 2026, 16 * day, 2026))
    assertTrue(Holidays.needsRefresh(10 * day, 2026, 17 * day, 2026))
    assertTrue(Holidays.needsRefresh(10 * day, 2026, 11 * day, 2027))
  }

  @Test fun questionsAreTheWholePhraseOnly() {
    assertEquals(HolidayQuestion.Next, HolidayQuestion.parse("¿Cuándo es el próximo feriado?"))
    assertEquals(HolidayQuestion.Day(1), HolidayQuestion.parse("¿Mañana es feriado?"))
    assertEquals(HolidayQuestion.Day(0), HolidayQuestion.parse("es feriado hoy"))
    assertEquals(HolidayQuestion.Weekday(DayOfWeek.MONDAY), HolidayQuestion.parse("¿El lunes es feriado?"))
    assertEquals(HolidayQuestion.Remaining, HolidayQuestion.parse("¿Cuántos feriados quedan este año?"))
    assertEquals(HolidayQuestion.LongWeekend, HolidayQuestion.parse("¿Cuál es el próximo fin de semana largo?"))
    assertEquals(HolidayQuestion.LongWeekend, HolidayQuestion.parse("cuando es el proximo finde largo"))
    assertNull(HolidayQuestion.parse("poné una alarma para el próximo feriado"))
    assertNull(HolidayQuestion.parse("¿qué tengo mañana?"))
  }

  @Test fun answersSayWhenTheListMayBeIncomplete() {
    val today = LocalDate.of(2026, 11, 22)
    val tomorrow = HolidayAnswers.answer(HolidayQuestion.Day(1), list, today, incomplete = false, source = Holidays.SOURCE)
    assertEquals("Sí, mañana es feriado: Día de la Soberanía Nacional (feriado trasladable).", tomorrow.spoken)
    val offline = HolidayAnswers.answer(HolidayQuestion.Next, list, today, incomplete = true, source = Holidays.SOURCE)
    assertTrue(offline.spoken.endsWith("La lista puede estar incompleta: no pude actualizarla."))
    val bridge = HolidayAnswers.answer(HolidayQuestion.Day(1), list, LocalDate.of(2026, 7, 9), false, Holidays.SOURCE)
    assertTrue(bridge.spoken.startsWith("Mañana no es feriado, pero es día no laborable (puente)"))
    val none = HolidayAnswers.answer(HolidayQuestion.Next, emptyList(), today, true, Holidays.SOURCE)
    assertTrue(none.spoken.startsWith("No tengo la lista de feriados"))
  }
}
