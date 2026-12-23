package com.example.phone

import java.time.LocalDate
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.94.0: reminders at a time, read with a fixed clock: Tuesday 22/12/2026, 10:00 in Buenos Aires. */
class TimeReminderParserTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private var clock = at(2026, 12, 22, 10, 0)
  private val parser = TimeReminderParser { clock.clone() as Calendar }

  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Calendar =
    Calendar.getInstance(zone, Locale.ROOT).apply { clear(); set(year, month - 1, day, hour, minute) }

  private fun draft(text: String, date: String, hour: Int, minute: Int = 0, days: Set<Int> = emptySet()) =
    TimeReminderRequest.Create(TimeReminderDraft(text, LocalDate.parse(date), ClockTime.Exact(hour, minute), days))

  /** Every case is read before failing. */
  private fun reads(vararg cases: Pair<String, TimeReminderRequest?>) {
    val wrong = cases.mapNotNull { (text, expected) -> parser.parse(text).takeIf { it != expected }?.let { "$text -> $it" }
      ?: "$text -> null".takeIf { expected != null && parser.parse(text) == null } }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  private fun asks(text: String): TimeReminderQuestion {
    val read = parser.parse(text)
    assertTrue("$text -> $read", read is TimeReminderRequest.Ask)
    return (read as TimeReminderRequest.Ask).question
  }

  @Test fun theMomentGoesBeforeOrAfterTheText() = reads(
    "Recordame a las 8 de la noche sacar la basura" to draft("sacar la basura", "2026-12-22", 20),
    "recordame sacar la basura a las 20:00" to draft("sacar la basura", "2026-12-22", 20),
    "Recordame sacar la basura mañana a las 20:00" to draft("sacar la basura", "2026-12-23", 20),
    "recordame el lunes a las 9 de la mañana pagar el alquiler" to draft("pagar el alquiler", "2026-12-28", 9),
    "recordame el 15 de enero a las 10 de la mañana renovar el carnet" to draft("renovar el carnet", "2027-01-15", 10),
    "Avisame a las 8 de la noche que saque la basura" to draft("saque la basura", "2026-12-22", 20),
    "haceme acordar mañana a las 9 de la mañana de llamar a Juan" to draft("llamar a Juan", "2026-12-23", 9),
    "mañana a las 9 de la mañana recordame llamar a Juan" to draft("llamar a Juan", "2026-12-23", 9),
    "recordame mañana sacar la basura a las 20:00" to draft("sacar la basura", "2026-12-23", 20),
    "recordame esta noche a las 9 sacar la basura" to draft("sacar la basura", "2026-12-22", 21),
  )

  @Test fun repetitionsStartAtTheNextTime() = reads(
    "Recordame todos los días a las 9 de la mañana tomar agua" to draft("tomar agua", "2026-12-23", 9, days = (1..7).toSet()),
    "Recordame de lunes a viernes a las 11 de la mañana tomar agua" to draft("tomar agua", "2026-12-22", 11, days = (2..6).toSet()),
    "recordame tomar agua todos los días a las 21:00" to draft("tomar agua", "2026-12-22", 21, days = (1..7).toSet()),
  )

  @Test fun anHourAlreadyPastIsTomorrowOnlyWhenNobodySaidTheDay() {
    reads("recordame a las 9 de la mañana llamar a Ana" to draft("llamar a Ana", "2026-12-23", 9),
      "recordame el martes a las 9 de la mañana llamar a Ana" to draft("llamar a Ana", "2026-12-29", 9))
    assertTrue(parser.parse("recordame hoy a las 9 de la mañana llamar a Ana") is TimeReminderRequest.Unclear)
  }

  @Test fun theYearTurns() {
    clock = at(2026, 12, 31, 22, 0)
    reads("recordame a las 8 de la mañana brindar" to draft("brindar", "2027-01-01", 8),
      "recordame mañana a las 13:00 almorzar" to draft("almorzar", "2027-01-01", 13),
      "recordame el 1 de enero a las 9 de la mañana descansar" to draft("descansar", "2027-01-01", 9))
    assertEquals("Te aviso «brindar» mañana, vie 1/1/2027, a las 08:00.",
      TimeReminderDraft("brindar", LocalDate.parse("2027-01-01"), ClockTime.Exact(8, 0)).confirmation(clock.timeInMillis, zone))
  }

  @Test fun onlyWhatIsMissingIsAsked() {
    assertEquals(TimeReminderParser.ASK_WHEN, asks("Recordame comprar pan").prompt)
    assertEquals(draft("comprar pan", "2026-12-23", 9), parser.reply(asks("Recordame comprar pan"), "mañana a las 9 de la mañana"))

    val hour = asks("recordame mañana sacar la basura")
    assertEquals(TimeReminderParser.ASK_HOUR, hour.prompt)
    assertEquals(draft("sacar la basura", "2026-12-23", 20), parser.reply(hour, "a las 20:00"))

    val period = asks("recordame el lunes a las 8 pagar el alquiler")
    assertEquals(CalendarRequestParser.PERIOD_PROMPT, period.prompt)
    assertEquals(draft("pagar el alquiler", "2026-12-28", 20), parser.reply(period, "de la noche"))
    assertEquals(draft("pagar el alquiler", "2026-12-28", 8), parser.reply(period, "a la mañana"))

    // Two steps: the day, then the period, without losing the text.
    val next = parser.reply(asks("Recordame comprar pan"), "mañana a las 8") as TimeReminderRequest.Ask
    assertEquals(draft("comprar pan", "2026-12-23", 8), parser.reply(next.question, "de la mañana"))
  }

  @Test fun anAnswerAboutSomethingElseIsANewRequest() {
    val question = asks("Recordame comprar pan")
    assertNull(parser.reply(question, "prendé la linterna"))
    assertEquals(TimeReminderRequest.Reroute("recordame en 10 minutos comprar pan"), parser.reply(question, "en 10 minutos"))
    assertEquals(TimeReminderRequest.Reroute("recordame comprar pan cuando llegue a casa"), parser.reply(question, "cuando llegue a casa"))
  }

  @Test fun whatIsNotAReminderGoesOnAsBefore() = reads(
    "Avisame a las 8 cómo salió Boca" to null,
    "avisame a las 8 de la noche qué pasó con Boca" to null,
    "avisame mañana a las 9 de la mañana si llueve" to null,
    "avisame en 10 minutos" to null,
    "recordame en 10 minutos sacar la pizza" to null,
    "recordame la dirección de Juan" to null,
    "recordame qué tengo mañana" to null,
    "poné una alarma a las 8 de la noche" to null,
    "agendá dentista mañana a las 17:30" to null,
  )

  @Test fun theTextIsOnlyText() = reads(
    "recordame a las 8 de la noche llamar a Juan y apagar la linterna" to draft("llamar a Juan y apagar la linterna", "2026-12-22", 20),
    "recordame hoy a las 20:00 preparar la clase del lunes" to draft("preparar la clase del lunes", "2026-12-22", 20),
    "recordame hoy a las 20:00 mandar un mensaje a Ana" to draft("mandar un mensaje a Ana", "2026-12-22", 20),
  )

  @Test fun whatInstoCannotKeepIsSaidAndNotSaved() {
    for (text in listOf("recordame cada 2 horas tomar agua", "recordame a las 8 de la noche", "recordame el 31 de febrero a las 20:00 pagar"))
      parser.parse(text).let { assertTrue("$text -> $it", it is TimeReminderRequest.Unclear) }
  }

  @Test fun theConfirmationSaysTextDayAndHour() {
    fun said(text: String) = (parser.parse(text) as TimeReminderRequest.Create).draft.confirmation(clock.timeInMillis, zone)
    assertEquals("Te aviso «sacar la basura» hoy, mar 22/12, a las 20:00.", said("recordame a las 8 de la noche sacar la basura"))
    assertEquals("Te aviso «pagar» el lun 28/12 a las 09:00.", said("recordame el lunes a las 9 de la mañana pagar"))
    assertEquals("Te aviso «tomar agua» de lunes a viernes a las 09:00. El primero es mañana, mié 23/12.",
      said("recordame de lunes a viernes a las 9 de la mañana tomar agua"))
  }
}
