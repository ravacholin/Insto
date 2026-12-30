package com.example.phone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Calendar

/**
 * 1.114.0: what makes a reminder come back beyond the days of the week: a day of every month, several hours a day and
 * «cada N horas», which is only a way of saying fixed hours. The words, the hours they mean and what Insto does not keep,
 * in one place for the grammar and for what a model proposes. Works on folded text. Pure.
 */
internal object ReminderRhythm {
  /** The ones that split a day in equal parts. */
  val INTERVALS = listOf(1, 2, 3, 4, 6, 8, 12)
  const val EVERY_ALLOWED = "Puede ser cada 1, 2, 3, 4, 6, 8 o 12 horas."
  private val daily = (1..7).toSet()

  private const val END = "(?![a-z0-9])"
  private const val NUMBER = "(?:[0-9]{1,3}|[a-z]+)"
  private const val MONTH = "(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|noviembre|diciembre)"
  private const val DAY = "(?:[0-9]{1,2}|primero|uno|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce|trece|catorce|quince|dieci[a-z]+|veinte|veinti[a-z]+|treinta(?: y uno)?)"
  private const val LAST = "ultimo(?: dia)?|primer dia"
  private const val EACH_MONTH = "(?:de cada mes|de todos los meses|todos los meses)"

  // ---- «Cada 8 horas» ---------------------------------------------------------------------------------------------

  /** «Cada [hours] horas», with the hour it starts at and the one it goes until, empty when a half was not said. */
  class Every(val hours: Int, val from: String?, val until: String?, val range: IntRange)

  private val every = Regex("cada (?:($NUMBER) )?(?:horas?|hs)$END(?! y (?:media|cuarto)$END)")
  private val start = Regex("(?:a partir de|empezando(?: a| desde)?|arrancando(?: a| desde)?|desde) (?:las? )?(${ClockTime.EMBEDDED})")

  /** The interval said at [at], with its hours after it or before it («de 9 a 21 cada 2 horas»). */
  fun every(text: String, at: Int): Every? {
    fun interval(from: Int) = every.matchAt(text, from)?.let { m ->
      val said = m.groupValues[1]
      (if (said.isEmpty()) 1 else PhoneCommandParser.number(said))?.let { it to m.range.last + 1 }
    }
    interval(at)?.let { (hours, end) ->
      val span = span(text, separator(text, end))
      return Every(hours, span?.from, span?.until, at until (span?.end ?: end))
    }
    val span = span(text, at) ?: return null
    return interval(separator(text, span.end))?.let { (hours, end) -> Every(hours, span.from, span.until, at until end) }
  }

  fun findEvery(text: String): Every? = starts(text).firstNotNullOfOrNull { every(text, it) }

  /** The hours at the end of [text], said away from their interval («cada 2 horas tomar agua de 9 a 21»), and where they begin. */
  fun spanAtEnd(text: String): Triple<Int, String, String?>? = starts(text).firstNotNullOfOrNull { at ->
    span(text, at)?.takeIf { it.end == text.length && it.from.isNotEmpty() }?.let { Triple(at, it.from, it.until) } }

  private class Span(val from: String, val until: String?, val end: Int)

  private fun span(text: String, at: Int): Span? {
    if (at >= text.length) return null
    val rest = text.substring(at)
    ClockRange.find(rest)?.takeIf { it.range.first == 0 }?.let { said ->
      // «A las 8» alone does not say it is the beginning.
      if (rest.startsWith("a ") && said.end.isEmpty()) return null
      return Span(said.begin, said.end.ifEmpty { if (said.begin.isEmpty()) "" else null }, at + said.range.last + 1)
    }
    return start.matchAt(text, at)?.let { Span(it.groupValues[1], null, it.range.last + 1) }
  }

  /** The hours of a whole day, every [every] from [from], in the order they come. */
  fun around(from: ClockTime.Exact, every: Int): List<ClockTime.Exact> = List(24 / every) { ClockTime.Exact((from.hour + it * every) % 24, from.minute) }

  /** Every [every] hours from [from] to [until], both included; past midnight when [until] is not after [from]. */
  fun between(from: ClockTime.Exact, until: ClockTime.Exact, every: Int): List<ClockTime.Exact> {
    val length = ((until.hour * 60 + until.minute) - (from.hour * 60 + from.minute)).let { if (it <= 0) it + 1440 else it }
    return (0..length step every * 60).map { ClockTime.Exact((from.hour + it / 60) % 24, from.minute) }.distinct()
  }

  // ---- «El 5 de cada mes» -----------------------------------------------------------------------------------------

  /** A repetition by month; [day] is null when only «todos los meses» was said, and 31 is the last one. */
  class Monthly(val day: Int?, val range: IntRange)

  private val monthly = listOf(
    Regex("(?:el|los|cada)(?: dias?)? ($DAY|$LAST) $EACH_MONTH$END"),
    Regex("(?:todos los meses|cada mes|mensualmente),? (?:el|los)(?: dias?)? ($DAY|$LAST)(?: del mes)?$END(?! de $MONTH| $WEEKDAY)"),
    // «Todos los 5», never «todos los 5 minutos» nor «todos los 5 de enero».
    Regex("todos los(?: dias)? ([0-9]{1,2})(?: de cada mes| del mes)?$END(?! (?:de $MONTH|$WEEKDAY|segundos?|minutos?|horas?|hs|dias?|semanas?|mes(?:es)?|anos?)$END|[:./][0-9])"),
    Regex("todos los meses$END|cada mes$END|mensualmente$END"),
  )
  private val dayReply = Regex("^(?:(?:el|los|todos los)(?: dias?)? |dia )?($DAY|$LAST)(?: (?:de cada mes|del mes))?(?=$|[ ,])")

  fun monthly(text: String, at: Int): Monthly? {
    for (form in monthly) {
      val match = form.matchAt(text, at) ?: continue
      val said = match.groupValues.getOrElse(1) { "" }
      if (said.isEmpty()) return Monthly(null, match.range)
      return dayOf(said)?.let { Monthly(it, match.range) }
    }
    return null
  }

  fun findMonthly(text: String): Monthly? = starts(text).mapNotNull { monthly(text, it) }.toList().let { all -> all.firstOrNull { it.day != null } ?: all.firstOrNull() }

  /** «El 5», «el último día», answering which day of the month; with what else the answer says. */
  fun dayReply(text: String): Pair<Int, String>? = dayReply.find(text)?.let { m -> dayOf(m.groupValues[1])?.let { it to text.substring(m.range.last + 1).trim(' ', ',') } }

  private fun dayOf(said: String): Int? = when (said) {
    "ultimo", "ultimo dia" -> 31
    "primero", "primer dia" -> 1
    else -> PhoneCommandParser.number(said)?.takeIf { it in 1..31 }
  }

  // ---- What Insto does not keep -----------------------------------------------------------------------------------

  private const val WEEKDAY = WeekdayRepetition.WEEKDAY
  /** Repetitions with no hour of the day that stands for them. */
  private val otherRepetition = Regex("(?<![a-z0-9])(?:cada $NUMBER (?:dias|semanas|quincenas|meses|anos)|cada (?:semana|quincena|ano)|todas las semanas|todos los anos|" +
    "semanalmente|quincenalmente|anualmente|(?:un )?(?:dia|semana|mes)(?: si)? por medio|" +
    "(?:el|los|cada) (?:primer(?:o|os)?|segundos?|tercer(?:o|os)?|cuartos?|quintos?|ultimos?) (?:$WEEKDAY|dias? habil(?:es)?)(?: (?:de cada mes|del mes|de todos los meses))?|" +
    "el (?:dia )?$DAY y (?:el )?(?:dia )?$DAY $EACH_MONTH|todos los [0-9]{1,2} de $MONTH|$NUMBER veces (?:por|al|a la) (?:dia|semana|mes))$END")
  private val otherInterval = Regex("(?<![a-z0-9])cada (?:(?:$NUMBER )?(?:minutos?|segundos?)|media hora|cuarto de hora|(?:$NUMBER )?horas? y (?:media|cuarto))$END")
  /** Of one that repeats: until when, since when and the days left out. */
  private val limit = Regex("(?<![a-z0-9])(?:(?:durante|por) (?:(?:los|las) (?:proxim[oa]s )?)?(?:$NUMBER )?(?:dias?|semanas?|mes(?:es)?|anos?)|durante (?:todo )?$MONTH|" +
    "hasta (?:(?:el |la )?(?:dia )?(?:proxim[oa] )?(?:$WEEKDAY|$DAY de $MONTH|[0-9]{1,2}(?:/[0-9]{1,2}(?:/[0-9]{2,4})?)?(?![0-9:.])|manana|pasado manana|$MONTH|fin(?:es)? de (?:mes|ano|semana|$MONTH)|(?:semana|mes|ano) que viene|semana proxima)|que [a-z ]+)|" +
    "(?:desde|a partir de|empezando|arrancando)(?:l)? (?:el |la )?(?:dia )?(?:proxim[oa] )?(?:$WEEKDAY|$DAY de $MONTH|[0-9]{1,2}/[0-9]{1,2}|manana(?! a la(?![a-z]))|pasado manana|$MONTH|(?:semana|mes|ano) que viene|semana proxima)|" +
    "(?:menos|salvo|excepto) (?:el |los |las )?(?:$WEEKDAY(?: y (?:los )?$WEEKDAY)*|fines? de semana|feriados))$END")
  /** Without a repetition, only what surely asks for one. */
  private val singleLimit = Regex("(?<![a-z0-9])durante $NUMBER (?:dias|semanas|meses)$")
  private val repeated = Regex("(?<![a-z0-9])(?:${WeekdayRepetition.PATTERN}|cada (?:$NUMBER )?horas?$END)")

  /** What was said of when to remind that Insto does not keep: where it is and what to answer, with [said] its own words. */
  class Unkept(val range: IntRange, val message: (said: String) -> String)

  fun unkept(text: String): Unkept? {
    otherInterval.find(text)?.let { return Unkept(it.range, ::interval) }
    starts(text).forEach { at -> every(text, at)?.takeIf { it.hours !in INTERVALS }?.let { found ->
      val phrase = every.find(text, at)!!.range
      return Unkept(phrase, ::interval).takeIf { found.range.first <= phrase.first }
    } }
    otherRepetition.find(text)?.let { return Unkept(it.range, ::other) }
    val repeats = repeated.containsMatchIn(text) || findMonthly(text) != null
    return (if (repeats) limit else singleLimit).find(text)?.let { Unkept(it.range, ::other) }
  }

  private fun interval(said: String) = "No puedo repetirlo «$said». $EVERY_ALLOWED No guardé nada."
  private fun other(said: String) = "Un recordatorio no puede guardar «$said». No guardé nada. Pedilo sin esa parte o de otra forma."

  // ---- Hours ------------------------------------------------------------------------------------------------------

  /**
   * Each hour of [said]; [period] goes to those that lack it. «A las 9 y a las 21» is said on the 24-hour dial, so the
   * first one is nine in the morning.
   */
  fun clocks(said: List<String>, period: String? = null): List<ClockTime> {
    val read = said.map { hour -> ClockTime.parse(hour).let { if (it == ClockTime.Ambiguous && period != null) ClockTime.parse(ClockTime.replacePeriod(hour, period)) else it } }
    val dial24 = said.size > 1 && said.zip(read).any { (hour, clock) -> clock is ClockTime.Exact && (clock.hour > 12 || clock.hour == 0) &&
      ClockTime.shape(hour) && ClockTime.periodOf(hour).let { it == null || it == "horas" } && ClockTime.shown(hour)?.first == clock.hour }
    return if (!dial24 || period != null) read else said.zip(read).map { (hour, clock) ->
      if (clock == ClockTime.Ambiguous) ClockTime.shown(hour)!!.let { (h, m) -> ClockTime.Exact(h, m) } else clock }
  }

  /** One that repeats, from its next hour; from [start] when that one is still to come today. */
  fun repeating(text: String, hours: List<ClockTime.Exact>, days: Set<Int>, monthDay: Int?, now: Long, zone: ZoneId, start: ClockTime.Exact? = null): TimeReminderDraft {
    val times = hours.distinct().takeIf { it.size > 1 }.orEmpty()
    val rule = TimeReminder("", text, LocalDate.MIN, hours.first(), if (monthDay == null) days else emptySet(), monthDay = monthDay, times = times)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val first = start?.let { rule.copy(date = today, time = it) }?.takeIf { it.instant(zone) > now && it.instant(zone) in rule.occurrencesOf(today, zone) } ?: rule.next(now, zone)
    return TimeReminderDraft(text, first.date, first.time, rule.days, monthDay, times)
  }

  /** Every day, at [hours]. */
  fun everyDay(text: String, hours: List<ClockTime.Exact>, days: Set<Int>?, now: Calendar, start: ClockTime.Exact?) =
    repeating(text, hours, days ?: daily, null, now.timeInMillis, now.timeZone.toZoneId(), start)

  private fun separator(text: String, at: Int): Int { var end = at; while (end < text.length && text[end] in " ,") end++; return end }
  private fun starts(text: String) = text.indices.asSequence().filter { it == 0 || text[it - 1] in " ,.:;" }
}
