package com.example.phone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.TimeZone

/**
 * All-day events (1.114.0). Android's calendar keeps them from midnight to midnight in UTC, with an exclusive end: the day
 * after the last one. In Buenos Aires that midnight is 21:00 of the day before, so their millis never mean anything in
 * the phone's zone. The only place that turns days into those millis and back. Pure.
 */
internal object AllDay {
  private const val DAY_MILLIS = 86_400_000L
  private val names = listOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom")

  fun event(title: String, first: LocalDate, last: LocalDate, description: String? = null): PhoneCommand.CalendarEvent {
    require(!last.isBefore(first))
    return PhoneCommand.CalendarEvent(title, millis(first), millis(last.plusDays(1)), description, allDay = true)
  }

  fun first(event: PhoneCommand.CalendarEvent): LocalDate = day(event.beginMillis)

  /** Included. */
  fun last(event: PhoneCommand.CalendarEvent): LocalDate = day(event.endMillis).minusDays(1)

  /** Whether these are the millis of whole days, as the calendar keeps them. */
  fun whole(begin: Long, end: Long): Boolean = begin % DAY_MILLIS == 0L && end % DAY_MILLIS == 0L && end > begin

  /** Whether it is too late to prepare [event]: its hour passed or, for whole days, its last day did. */
  fun passed(event: PhoneCommand.CalendarEvent, now: Long, zone: TimeZone = TimeZone.getDefault()): Boolean =
    if (event.allDay) last(event).isBefore(Instant.ofEpochMilli(now).atZone(zone.toZoneId()).toLocalDate()) else event.beginMillis <= now

  /** «dom 10/1 al jue 14/1 · todo el día», with the year only when it is a year or more ahead of [today]. */
  fun shown(event: PhoneCommand.CalendarEvent, today: LocalDate = LocalDate.now()): String =
    "${days(first(event), last(event), today)} · todo el día"

  fun days(first: LocalDate, last: LocalDate, today: LocalDate): String {
    val year = !last.isBefore(today.plusYears(1)) || first.isBefore(today.minusYears(1))
    fun name(day: LocalDate) = "${names[day.dayOfWeek.value - 1]} ${day.dayOfMonth}/${day.monthValue}" + if (year) "/${day.year}" else ""
    return if (first == last) name(first) else "${name(first)} al ${name(last)}"
  }

  private fun millis(day: LocalDate): Long = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
  private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
}

/**
 * The days of an event said as days: «del 10 al 14 de enero», «desde el 10 hasta el 14», «todo el día». Works on
 * normalized text without quotes. Pure.
 */
internal class EventDays(private val now: () -> Calendar) {
  /** Where a range is said, with its two days, or what to ask because it cannot be used. */
  class Range(val range: IntRange, val first: LocalDate?, val last: LocalDate?, val problem: String?)

  private val dates = CalendarSelectionParser(now)

  fun today(): LocalDate = now().let { Instant.ofEpochMilli(it.timeInMillis).atZone(it.timeZone.toZoneId()).toLocalDate() }

  /** A date the calendar grammar reads («el 3 de febrero», «mañana»), as a day. */
  fun day(text: String): LocalDate? = dates.date(text)?.let { LocalDate.parse(CalendarSelection.iso(it)) }

  fun range(text: String): Range? {
    val match = said.find(text) ?: return null
    val begin = Said.of(match.groupValues[1]) ?: return null
    val end = Said.of(match.groupValues[2]) ?: return null
    return when (val resolved = resolve(begin, end)) {
      is Days -> Range(match.range, resolved.first, resolved.last, mismatch(begin, resolved.first) ?: mismatch(end, resolved.last))
      is Problem -> Range(match.range, null, null, resolved.prompt)
    }
  }

  /** «Enero», answering which month «del 10 al 14» is of. */
  fun month(text: String): Boolean = Regex("(?:(?:de|en) )?(?:$MONTH)(?: (?:de|del) [0-9]{4})?").matches(text)

  private sealed interface Resolved
  private class Days(val first: LocalDate, val last: LocalDate) : Resolved
  private class Problem(val prompt: String) : Resolved

  private fun resolve(first: Said, last: Said): Resolved {
    val today = today()
    if (first.day == null || last.day == null) {
      // A weekday or «mañana» at one end; the other one is the next day after it, or the last one before it.
      val begin = first.relative?.let { relative(it, today) }
        ?: (if (first.month != null) first.after(today) else return Problem(ASK_MONTH)) ?: return Problem(NO_SUCH_DAY)
      val end = last.relative?.let { relative(it, begin, inclusive = first.relative != it) }
        ?: last.after(begin) ?: return Problem(NO_SUCH_DAY)
      return if (end.isBefore(begin)) Problem(BACKWARDS) else Days(begin, end)
    }
    val month = last.month ?: first.month ?: return Problem(ASK_MONTH)
    val begin = first.copy(month = first.month ?: month)
    val end = last.copy(month = month)
    if (!begin.exists() || !end.exists()) return Problem(NO_SUCH_DAY)
    if (begin.year != null && end.year != null) {
      val days = Days(begin.at(begin.year) ?: return Problem(NO_SUCH_DAY), end.at(end.year) ?: return Problem(NO_SUCH_DAY))
      return if (days.last.isBefore(days.first)) Problem(BACKWARDS) else days
    }
    val days = if (begin.year != null) begin.at(begin.year)?.let { from -> end.after(from)?.let { Days(from, it) } }
      else (if (end.year != null) end.at(end.year) else end.after(today))?.let { to -> begin.before(to)?.let { Days(it, to) } }
    days ?: return Problem(NO_SUCH_DAY)
    // A year nobody said never turns «del 14 al 10» into eleven months.
    return if (days.first.year != days.last.year && ChronoUnit.DAYS.between(days.first, days.last) >= HALF_YEAR) Problem(BACKWARDS) else days
  }

  /** A day by its name from [from] on; [inclusive]: that day may be the answer. */
  private fun relative(name: String, from: LocalDate, inclusive: Boolean = true): LocalDate = when (name) {
    "hoy" -> today()
    "manana" -> today().plusDays(1)
    "pasado manana" -> today().plusDays(2)
    else -> {
      val wanted = weekdays.indexOf(name) + 1
      generateSequence(if (inclusive) from else from.plusDays(1)) { it.plusDays(1) }.first { it.dayOfWeek.value == wanted }
    }
  }

  private fun mismatch(said: Said, day: LocalDate): String? {
    val wanted = said.weekday?.let { weekdays.indexOf(it) + 1 } ?: return null
    if (day.dayOfWeek.value == wanted) return null
    return "El ${day.dayOfMonth}/${day.monthValue}/${day.year} es ${shown[day.dayOfWeek.value - 1]}, no ${shown[wanted - 1]}. $WHICH"
  }

  /** One end as said: a [relative] day («mañana», «lunes») or a number with what was said of it. */
  private data class Said(val relative: String?, val weekday: String?, val day: Int?, val month: Int?, val year: Int?) {
    fun exists() = at(2000) != null
    fun at(year: Int): LocalDate? = runCatching { LocalDate.of(year, month!!, day!!) }.getOrNull()

    /** The first one from [from] on, that day included; a month nobody said is the one that comes next. */
    fun after(from: LocalDate): LocalDate? = when {
      year != null -> at(year)
      month != null -> at(from.year)?.takeUnless { it.isBefore(from) } ?: at(from.year + 1)
      else -> generateSequence(from) { it.plusDays(1) }.take(62).firstOrNull { it.dayOfMonth == day }
    }

    fun before(until: LocalDate): LocalDate? = at(until.year)?.takeUnless { it.isAfter(until) } ?: at(until.year - 1)

    companion object {
      fun of(text: String): Said? {
        val match = parts.matchEntire(text) ?: return null
        val (relative, weekday, day, number, year, month, monthYear) = match.destructured
        if (relative.isNotEmpty()) return Said(relative, null, null, null, null)
        return Said(null, weekday.ifEmpty { null }, if (day.startsWith("primero")) 1 else day.trimEnd('º', '°').toInt(),
          number.toIntOrNull() ?: months.indexOf(month).takeIf { it >= 0 }?.plus(1), year.ifEmpty { monthYear }.toIntOrNull())
      }
    }
  }

  companion object {
    private const val WHICH = "¿De qué día a qué día? Por ejemplo, del 10 al 14 de enero."
    const val ASK_MONTH = "¿De qué mes? Por ejemplo, del 10 al 14 de enero."
    const val BACKWARDS = "El último día tiene que ser después del primero. $WHICH"
    const val NO_SUCH_DAY = "Uno de esos días no existe. $WHICH"
    private const val HALF_YEAR = 183L
    private val weekdays = listOf("lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo")
    private val shown = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")
    private val months = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
    private const val MONTH = "enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|noviembre|diciembre"
    private const val WEEKDAY = "(?:lunes|martes|miercoles|jueves|viernes|sabado|domingo)"
    private const val NUMBER = "(?:[0-9]{1,2}[º°]?|primero)"
    private const val NUMBERED = "(?:$WEEKDAY,? (?:el )?)?$NUMBER(?:/[0-9]{1,2}(?:/[0-9]{4})?| de (?:$MONTH)(?: del? [0-9]{4})?)?"
    /** «Pasado mañana», «el lunes», «el lunes 10», «10/1», «10 de enero de 2027». */
    private const val DAY = "(?:hoy|pasado manana|manana|$NUMBERED|$WEEKDAY)"
    private const val WITH_MONTH = "(?:$WEEKDAY,? (?:el )?)?$NUMBER(?:/[0-9]{1,2}| de (?:$MONTH))"
    /** «De 10 a 14» are hours; only with its month («de 10 a 14 de enero») are they days. */
    private val said = Regex("(?<![a-z0-9])(?:del |desde (?:el )?|de (?=hoy |manana |pasado )|de (?=$NUMBER(?: de (?:$MONTH))? a $WITH_MONTH))" +
      "($DAY),? (?:al |hasta (?:el )?|a (?=manana|pasado|$WITH_MONTH))($DAY)(?![a-z0-9:/]|\\.[0-9]| de la )(?: inclusive\\b)?")
    private val parts = Regex("(?:(hoy|manana|pasado manana|$WEEKDAY)|(?:($WEEKDAY),? (?:el )?)?($NUMBER)(?:/([0-9]{1,2})(?:/([0-9]{4}))?| de ($MONTH)(?: del? ([0-9]{4}))?)?)")
    private val wholeDay = Regex("(?<![a-z0-9])(?:(?:durante |por |de )?todo el dia|(?:durante |por )?el dia (?:entero|completo)|(?:de )?dia (?:entero|completo))(?![a-z0-9])")

    /** «Todo el día». Never «todos los días», which repeats. */
    fun wholeDay(text: String): MatchResult? = wholeDay.find(text)

    /**
     * What takes whole days unless an hour is said: a closed list, by the first word of the title. Any other title
     * without an hour is asked.
     */
    private val listed = Regex("^(?:(?:el|la|las|los|un|una|unas|mi|mis) )?(?:evento (?:de )?)?(?:cumpleanos|aniversario|feriado|vacaciones|viaje|rodaje|festival)(?![a-z0-9])")
    fun listed(title: String): Boolean = listed.containsMatchIn(FoldedRequest.of(title.trim('"', '“', '”', '«', '»', ' ')).text)
  }
}
