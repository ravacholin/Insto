package com.example.phone

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * The panel's card for a holiday question (1.58.0), pure. [incomplete]: the list could not be refreshed (or never
 * was): the answer says so instead of passing for complete.
 */
object HolidayAnswers {
  const val LABEL = "Feriados"
  private const val INCOMPLETE = "La lista puede estar incompleta: no pude actualizarla."

  fun answer(question: HolidayQuestion, list: List<Holidays.Holiday>, today: LocalDate, incomplete: Boolean, source: String): InfoAnswer {
    if (list.isEmpty()) return InfoAnswer.text(LABEL, "No tengo la lista de feriados: no pude descargarla. Probá de nuevo con conexión.",
      source = Holidays.SOURCE)
    return when (question) {
      HolidayQuestion.Next -> next(list, today, incomplete, source)
      is HolidayQuestion.Day -> day(list, today.plusDays(question.offset.toLong()), today, incomplete, source)
      is HolidayQuestion.Weekday -> day(list, today.with(TemporalAdjusters.next(question.day)), today, incomplete, source)
      HolidayQuestion.Remaining -> remaining(list, today, incomplete, source)
      HolidayQuestion.LongWeekend -> longWeekend(list, today, incomplete, source)
    }
  }

  private fun spoken(text: String, incomplete: Boolean) = if (incomplete) "$text $INCOMPLETE" else text
  private fun cap(text: String) = text.replaceFirstChar { it.uppercase() }
  private fun what(h: Holidays.Holiday) = "${h.name} (${h.kind.label})"

  private fun next(list: List<Holidays.Holiday>, today: LocalDate, incomplete: Boolean, source: String): InfoAnswer {
    val holiday = list.filter { it.kind.holiday && !it.date.isBefore(today) }.minByOrNull { it.date }
    val before = list.filter { !it.kind.holiday && !it.date.isBefore(today) && (holiday == null || it.date.isBefore(holiday.date)) }
      .minByOrNull { it.date }
    if (holiday == null) return InfoAnswer.text(LABEL, spoken("No quedan feriados en la lista de este año.", incomplete), source)
    val days = ChronoUnit.DAYS.between(today, holiday.date)
    val text = "El próximo feriado es ${Holidays.relative(holiday.date, today)}: ${what(holiday)}." +
      (before?.let { " Antes, ${Holidays.relative(it.date, today)} es ${it.kind.label}: ${it.name}." } ?: "")
    return InfoAnswer(InfoAnswer.Kind.TEXT, "Próximo feriado", headline = cap(Holidays.relative(holiday.date, today).removePrefix("el ")),
      caption = what(holiday),
      rows = listOfNotNull(
        if (days > 1) InfoAnswer.Row(null, "Faltan $days días") else null,
        before?.let { InfoAnswer.Row(cap(Holidays.day(it.date)), it.name, it.kind.label) },
      ), source = source, spoken = spoken(text, incomplete))
  }

  private fun day(list: List<Holidays.Holiday>, date: LocalDate, today: LocalDate, incomplete: Boolean, source: String): InfoAnswer {
    val unknown = incomplete || list.none { it.date.year == date.year }
    val entries = Holidays.on(list, date)
    val holiday = entries.firstOrNull { it.kind.holiday }
    val other = entries.firstOrNull { !it.kind.holiday }
    val whenText = Holidays.relative(date, today)
    val text = when {
      holiday != null -> "Sí, ${whenText} es feriado: ${what(holiday)}."
      other != null -> "${cap(whenText)} no es feriado, pero es ${other.kind.label}: ${other.name}."
      else -> "No, ${whenText} no es feriado."
    }
    val shown = holiday ?: other
    return InfoAnswer(InfoAnswer.Kind.TEXT, LABEL, headline = if (holiday != null) "Feriado" else if (other != null) "No laborable" else "No es feriado",
      caption = cap(Holidays.day(date)) + (shown?.let { " · ${it.name}" } ?: ""),
      rows = shown?.let { listOf(InfoAnswer.Row(null, it.kind.label)) }.orEmpty(),
      source = source, spoken = spoken(text, unknown))
  }

  private fun remaining(list: List<Holidays.Holiday>, today: LocalDate, incomplete: Boolean, source: String): InfoAnswer {
    val left = Holidays.remaining(list, today)
    val text = when (left.holidays) {
      0 -> "No quedan feriados este año."
      1 -> "Queda un feriado este año."
      else -> "Quedan ${left.holidays} feriados este año."
    }.let { base ->
      when (left.nonWorking) {
        0 -> base
        1 -> base.removeSuffix(".") + ", y un día no laborable."
        else -> base.removeSuffix(".") + ", y ${left.nonWorking} días no laborables."
      }
    }
    val rows = list.filter { it.date.year == today.year && it.date.isAfter(today) }
      .map { InfoAnswer.Row(cap(Holidays.day(it.date)), it.name, it.kind.label) }
    return InfoAnswer(InfoAnswer.Kind.TEXT, "Feriados que quedan", headline = left.holidays.toString(),
      caption = if (left.nonWorking > 0) "y ${left.nonWorking} no laborable" + (if (left.nonWorking > 1) "s" else "") else "en ${today.year}",
      rows = rows, source = source, spoken = spoken(text, incomplete || list.none { it.date.year == today.year }))
  }

  private fun longWeekend(list: List<Holidays.Holiday>, today: LocalDate, incomplete: Boolean, source: String): InfoAnswer {
    val weekend = Holidays.nextLongWeekend(list, today)
      ?: return InfoAnswer.text(LABEL, spoken("No encuentro otro fin de semana largo en la lista.", incomplete), source)
    val range = if (weekend.start.month == weekend.end.month)
      "del ${Holidays.weekday(weekend.start)} ${weekend.start.dayOfMonth} al ${Holidays.day(weekend.end)}"
    else "del ${Holidays.day(weekend.start)} al ${Holidays.day(weekend.end)}"
    val reasons = weekend.days.joinToString(" y ") { it.name }
    val started = !weekend.start.isAfter(today)
    val text = (if (started) "Estás en un fin de semana largo: " else "El próximo fin de semana largo es ") +
      "$range, ${weekend.length} días, por $reasons." +
      (if (weekend.includesNonWorking) " Incluye un día no laborable: no todos lo tienen libre." else "")
    return InfoAnswer(InfoAnswer.Kind.TEXT, "Fin de semana largo", headline = "${weekend.length} días", caption = range,
      rows = weekend.days.map { InfoAnswer.Row(cap(Holidays.day(it.date)), it.name, it.kind.label) },
      source = source, spoken = spoken(text, incomplete))
  }
}
