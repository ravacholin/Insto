package com.example.phone

/**
 * The repetition of a calendar event (1.97.0). The days are read by [WeekdayRepetition], like those of an alarm or a
 * reminder; here is only what an event adds: which repetitions it cannot keep, so that a single event never takes
 * their place, and its rule for the calendar. Works on normalized text without quotes. Pure.
 */
internal object EventRepetition {
  const val UNSUPPORTED = "Insto prepara eventos que se repiten ciertos días de la semana («todos los martes», «los lunes y miércoles», " +
    "«todos los días»), sin fecha de fin, sin excepciones y sin saltear semanas o meses. No preparé nada. Podés cargar esa repetición en tu Calendario."

  const val WITH_DATE = "Dijiste una fecha y también días que se repiten. No preparé nada: pedilo solo con los días («todos los lunes a las 17») " +
    "o solo con la fecha."

  private const val DAY = WeekdayRepetition.WEEKDAY
  private const val ORDINAL = "(?:primer|segund|tercer|cuart|ultim)[a-z]*"
  /** «Cada dos semanas», «todos los meses», «martes por medio», «el primer lunes de cada mes», «todos los 15». */
  private val other = Regex("(?<![a-z0-9])(?:cada (?:[a-z0-9]+ )?(?:semanas?|quincenas?|mes(?:es)?|bimestres?|trimestres?|anos?|horas?|minutos?)|" +
    "cada (?!$DAY)[a-z0-9]+ (?:dias|dia(?= de por)|$DAY)|cada otro dia|cada $ORDINAL (?:$DAY|dia)|" +
    "tod[oa]s l[oa]s (?:[a-z]+ )?(?:semanas|quincenas|meses|anos|horas|mananas|tardes|noches)|(?:todos )?los (?:$ORDINAL $DAY|dias [0-9]{1,2})|todos los [0-9]{1,2}|" +
    "(?:$DAY|dia|semana|mes) (?:de )?por medio|(?:una vez|[a-z0-9]+ veces) (?:por|a la|al) (?:dia|semana|mes|ano)|" +
    "a diario|diariamente|semanalmente|quincenalmente|mensualmente|anualmente)(?![a-z0-9])")
  /** What limits days that repeat: an end, a start, an exception. */
  private val limit = Regex("(?<![a-z0-9])(?:(?:hasta|desde|a partir de) (?!las? |(?:el )?mediodia|(?:la )?medianoche|[0-9]{1,2}(?![0-9/]| de (?!la )))|" +
    "(?:menos|salvo|excepto) (?:l[oa]s?|el|en|cuando|si|feriados?|$DAY)(?![a-z0-9])|" +
    "(?:por|durante) (?:[a-z0-9]+ )?(?:semanas?|mes(?:es)?|anos?)(?![a-z0-9]))")

  fun unsupported(text: String): Boolean =
    other.containsMatchIn(text) || find(text) != null && limit.containsMatchIn(text)

  /** The days an event repeats on, where they are said. «El lunes y martes» are two dates, not a repetition. */
  fun find(text: String): MatchResult? = WeekdayRepetition.inEvent(text)

  /** Monday first, as a week is said and as the rule lists them. */
  fun sorted(days: Collection<Int>): List<Int> = days.distinct().sortedBy { (it + 5) % 7 }

  /** CalendarContract's RRULE. */
  fun rule(days: List<Int>): String = "FREQ=WEEKLY;BYDAY=" + sorted(days).joinToString(",") { codes[it - 1] }

  private val codes = listOf("SU", "MO", "TU", "WE", "TH", "FR", "SA")

  /** The first occurrence after [now], at the event's own hour; null when that hour does not exist that day. */
  fun next(event: PhoneCommand.CalendarEvent, now: Long, zone: java.util.TimeZone): PhoneCommand.CalendarEvent? {
    val begin = java.util.Calendar.getInstance(zone).apply { timeInMillis = event.beginMillis }
    val time = ClockTime.Exact(begin.get(java.util.Calendar.HOUR_OF_DAY), begin.get(java.util.Calendar.MINUTE))
    val day = first(event.days, time, java.util.Calendar.getInstance(zone).apply { timeInMillis = now })
    val start = time.onDate(day) ?: return null
    return event.copy(beginMillis = start, endMillis = Math.addExact(start, event.endMillis - event.beginMillis))
  }

  /** The next of [days] whose [time] is still to come. */
  fun first(days: Collection<Int>, time: ClockTime.Exact, now: java.util.Calendar): java.util.Calendar =
    CalendarSelection.day(TimeReminder("", "", java.time.LocalDate.MIN, time, days.toSet())
      .next(now.timeInMillis, now.timeZone.toZoneId()).date.toString(), now)

  /** Whether [millis] falls on one of [days]. */
  fun fallsOn(days: Collection<Int>, millis: Long, zone: java.util.TimeZone): Boolean =
    java.util.Calendar.getInstance(zone).apply { timeInMillis = millis }.get(java.util.Calendar.DAY_OF_WEEK) in days

  /** Why a single date is not taken for an event that repeats: it would lose the repetition, or move its days. */
  fun otherDay(days: List<Int>): String =
    "El evento se repite ${TimeReminderText.repetition(days.toSet())}. Elegí una fecha que caiga en esos días, o pedilo de nuevo con otros."
}
