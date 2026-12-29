package com.example.phone

import com.example.phone.weather.ForecastDay
import com.example.phone.weather.SmnDate
import java.util.Calendar

/**
 * The days a forecast can be asked for (1.106.0): today, tomorrow, one of the next [ForecastDay.AHEAD] days or the
 * weekend. It reads «el sábado», «el jueves 31», «pasado mañana», «el 2 de enero» or «el finde» with the date grammar of
 * the agenda ([CalendarSelectionParser]). Text folded by [PhoneCommandParser.normalize]; a day further away, or one that
 * contradicts itself («el viernes 31» on a Thursday), is said, never changed for another. Pure.
 */
internal object WeatherDays {
  sealed interface Day {
    /** [argument]: what [PlatformAction.WEATHER_FORECAST] carries. */
    data class At(val argument: String) : Day
    data class Not(val message: String) : Day
  }

  const val TOO_FAR = "Puedo consultar el pronóstico hasta ${ForecastDay.AHEAD} días desde hoy."
  const val OTHER_WEEKEND = "Para el otro fin de semana, preguntame por el sábado o por el domingo."

  private val weekdays = listOf("domingo", "lunes", "martes", "miercoles", "jueves", "viernes", "sabado")
  private val written = listOf("domingo", "lunes", "martes", "miércoles", "jueves", "viernes", "sábado")
  private const val WEEKEND = "(?:(?:el|este) )?(?:proximo )?(?:finde|fin de semana)(?: que viene| proximo)?"
  private val weekday = "(?:${weekdays.joinToString("|")})"
  /** «Jueves 31» and «el 31», without a month. */
  private val numbered = "(?:(?:(?:el|este) )?$weekday (?:el )?|el (?:dia )?)[0-9]{1,2}(?! de |[0-9/])"

  /** A day as it is said, without capturing groups. */
  val PATTERN = "(?:$WEEKEND|$numbered|${CalendarSelectionParser().datePattern})"
  /** With the word that joins it. «En» only with its article: «en 25 de Mayo» is a town. */
  val LINKED = "(?:(?:del?|para|en(?= (?:el|este) )) )?($PATTERN)"

  private val day = Regex("^$LINKED$")
  private val weekend = Regex("^$WEEKEND$")
  private val number = Regex("^(?:($weekday) (?:el )?|(?:dia )?)([0-9]{1,2})$")
  private val inside = Regex("(?<![a-z0-9])$PATTERN(?![a-z0-9/])")
  private val partOfDay = Regex("\\b(?:de|a|por|en) la manana\\b")

  /** The day in [said] and nothing else («para el sabado», «el finde»); null when it is not one. */
  fun parse(said: String, now: Calendar): Day? = day.matchEntire(said)?.let { resolve(it.groupValues[1], now) }

  /** Every day named inside a request. */
  fun named(text: String, now: Calendar): List<Day> =
    inside.findAll(text.replace(partOfDay, " ")).map { resolve(it.value, now) }.toList()

  fun resolve(said: String, now: Calendar): Day {
    val words = said.removePrefix("el ").removePrefix("este ")
    if (weekend.matches(said)) {
      val started = now.get(Calendar.DAY_OF_WEEK) in setOf(Calendar.SATURDAY, Calendar.SUNDAY)
      return if (started && ("proximo" in words || "que viene" in words)) Day.Not(OTHER_WEEKEND) else Day.At(ForecastDay.WEEKEND.argument)
    }
    val grammar = CalendarSelectionParser { now }
    grammar.mismatch(said, now)?.let { return Day.Not(it) }
    val date = number.matchEntire(words)?.let { match ->
      val (name, day) = match.destructured
      val found = next(day.toInt(), now) ?: return Day.Not("Esa fecha no existe. ¿Qué día es?")
      if (name.isNotEmpty() && found.get(Calendar.DAY_OF_WEEK) != weekdays.indexOf(name) + 1)
        return Day.Not("El ${found.get(Calendar.DAY_OF_MONTH)}/${found.get(Calendar.MONTH) + 1} es ${written[found.get(Calendar.DAY_OF_WEEK) - 1]}, " +
          "no ${written[weekdays.indexOf(name)]}. ¿Qué día es?")
      found
    } ?: grammar.date(said, now) ?: return Day.Not(TOO_FAR)
    return at(date, now)
  }

  /** The argument for the day [date]; today and tomorrow keep the names they always had. */
  fun at(date: Calendar, now: Calendar): Day {
    fun day(c: Calendar) = SmnDate(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    val wanted = day(date)
    for (offset in 0..ForecastDay.AHEAD) {
      if (day((now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, offset) }) != wanted) continue
      return Day.At(when (offset) { 0 -> ForecastDay.TODAY.argument; 1 -> ForecastDay.TOMORROW.argument; else -> wanted.toString() })
    }
    return Day.Not(TOO_FAR)
  }

  /** The next day of the month [number], today included. */
  private fun next(number: Int, now: Calendar): Calendar? = (0..62).firstNotNullOfOrNull { offset ->
    (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, offset) }.takeIf { it.get(Calendar.DAY_OF_MONTH) == number }
  }
}
