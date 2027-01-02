package com.example.phone.weather

import com.example.phone.InfoAnswer
import com.example.phone.WeatherIntentParser
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * What an hourly rain question asks (1.50.0), from the argument of [com.example.phone.PlatformAction.WEATHER_RAIN].
 * Null argument: the classic six-hour question, answered by the SMN as before.
 */
sealed interface HourlyAsk {
  data object Start : HourlyAsk
  data object Stop : HourlyAsk
  data object Amount : HourlyAsk
  data object Laundry : HourlyAsk
  data object Table : HourlyAsk
  data object Alerts : HourlyAsk
  data object Storms : HourlyAsk
  data class Next(val hours: Int) : HourlyAsk
  /** A part of today ([dayOffset] 0) or tomorrow (1). */
  data class Part(val dayOffset: Int, val part: DayPart) : HourlyAsk

  companion object {
    private val next = Regex("next:([0-9]{1,2})")

    fun of(argument: String?): HourlyAsk? = when (if (WeatherIntentParser.rainHere(argument)) argument!!.substringBefore(':') else argument) {
      null -> null
      "start", "start_here" -> Start
      "stop", "stop_here" -> Stop
      "amount" -> Amount
      "laundry" -> Laundry
      "hourly" -> Table
      "alerts" -> Alerts
      "storms" -> Storms
      else -> next.matchEntire(argument!!)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1..12 }?.let(::Next)
        ?: DayPart.entries.firstNotNullOfOrNull { part ->
          when (argument) {
            part.key -> Part(0, part)
            "tomorrow_${part.key}" -> Part(1, part)
            else -> null
          }
        }
    }
  }
}

/** Local hours of each part of the day; the night runs into the next morning. */
enum class DayPart(val key: String, val startHour: Int, val endHour: Int, val label: String) {
  MORNING("morning", 6, 12, "mañana"),
  AFTERNOON("afternoon", 12, 19, "tarde"),
  NIGHT("night", 19, 30, "noche"),
}

/**
 * Clock of the place asked: Open-Meteo's offset when it published one (travel abroad), else the SMN's zone. Every hour
 * an hourly answer shows goes through it, so a trip to Madrid reads Madrid's hours.
 */
class PlaceClock(private val offsetSeconds: Int?) {
  private fun calendar(millis: Long): Calendar =
    if (offsetSeconds == null) smnCalendar(millis)
    else Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT).apply { timeInMillis = millis + offsetSeconds * 1000L }

  fun hour(millis: Long): Int = calendar(millis).get(Calendar.HOUR_OF_DAY)
  fun clock(millis: Long): String = calendar(millis).let {
    "%02d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE))
  }

  /** The local calendar date of [millis] at this place. */
  fun date(millis: Long): SmnDate = calendar(millis).let {
    SmnDate(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
  }

  /** Local midnight of the day [millis] falls on, plus [days], as epoch millis. */
  fun midnight(millis: Long, days: Int = 0): Long {
    val local = calendar(millis).apply {
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
      add(Calendar.DAY_OF_MONTH, days)
    }
    return if (offsetSeconds == null) local.timeInMillis else local.timeInMillis - offsetSeconds * 1000L
  }

  /** Days from [now]'s local date to [millis]'s. */
  fun dayOffset(now: Long, millis: Long): Int = Math.round((midnight(millis) - midnight(now)) / 86_400_000.0).toInt()
}

/**
 * The hourly rain answers (1.50.0), from Open-Meteo's hours: start and end of the rain, the next hours, a part of the
 * day, the amount, the laundry rule and the table. Pure and deterministic. Probability (%), amount (mm) and intensity
 * are always told apart; start and end are approximate («alrededor de las 16», «entre las 15 y las 17»), never
 * exact; a missing value is never zero; and the answer says it is Open-Meteo's model, never a measurement.
 */
object HourlyRain {
  private const val HOUR = 3_600_000L
  /** A probability from which an hour counts as rainy. */
  const val RAIN_PERCENT = 50
  /** With some probability, a modelled amount from which an hour counts as rainy. */
  val RAIN_MM: BigDecimal = BigDecimal("0.2")
  const val RAIN_MM_MIN_PERCENT = 30
  /** Below this the start or end is «alrededor de»; with less certainty it is a two-hour span. */
  const val SURE_PERCENT = 70
  /** Gusts from this speed are mentioned (configurable here; 50 km/h by default). */
  @JvmField var gustKmh: Int = 50
  /** How far ahead «¿a qué hora empieza…?» and «¿cuándo para…?» look. */
  const val HORIZON_HOURS = 48
  const val LAUNDRY_HOURS = 6
  const val TABLE_HOURS = 12
  const val AMOUNT_HOURS = 24
  /** Upper bounds of light and moderate rain, mm in one hour (the usual 2,5 and 7,6 mm/h). */
  private val LIGHT = BigDecimal("2.5")
  private val MODERATE = BigDecimal("7.6")

  /** True, false, or null when the hour has neither a probability nor an amount. */
  fun wet(hour: OpenMeteoHour): Boolean? {
    val p = hour.probability
    val mm = hour.millimetres
    if (p == null && mm == null) return null
    if (p != null && p >= RAIN_PERCENT) return true
    if (mm != null && mm >= RAIN_MM && (p == null || p >= RAIN_MM_MIN_PERCENT)) return true
    return false
  }

  /** Hours overlapping [from, until), in order. */
  fun window(hours: List<OpenMeteoHour>, from: Long, until: Long): List<OpenMeteoHour> =
    hours.filter { it.atMillis + HOUR > from && it.atMillis < until }.sortedBy { it.atMillis }

  /** What a window reached: highest probability, total and highest hourly amount, highest gust, hours without data. */
  data class Totals(
    val hours: Int,
    val maxPercent: Int?,
    val millimetres: BigDecimal?,
    val peakMillimetres: BigDecimal?,
    val maxGustKmh: BigDecimal?,
    val gustAtMillis: Long?,
    val missingPercent: Int,
    val missingMillimetres: Int,
    val wet: Boolean,
  )

  fun totals(window: List<OpenMeteoHour>): Totals {
    val amounts = window.mapNotNull { it.millimetres }
    val gust = window.filter { it.gustKmh != null }.maxByOrNull { it.gustKmh!! }
    return Totals(window.size, window.mapNotNull { it.probability }.maxOrNull(),
      amounts.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO, BigDecimal::add),
      amounts.maxOrNull(), gust?.gustKmh, gust?.atMillis,
      window.count { it.probability == null }, window.count { it.millimetres == null }, window.any { wet(it) == true })
  }

  /** A rainy spell: [start] is the first rainy hour; [end] the first dry one after it (null past the data). */
  data class Spell(val start: OpenMeteoHour, val end: OpenMeteoHour?, val ongoing: Boolean, val millimetres: BigDecimal?,
    val maxPercent: Int?, val lastWet: OpenMeteoHour)

  /** The rain in progress at [now] or the next one within [HORIZON_HOURS]; null when none is probable. */
  fun spell(hours: List<OpenMeteoHour>, now: Long): Spell? {
    val ahead = window(hours, now, now + HORIZON_HOURS * HOUR)
    val first = ahead.indexOfFirst { wet(it) == true }.takeIf { it >= 0 } ?: return null
    val after = ahead.drop(first)
    val endIndex = after.indexOfFirst { wet(it) == false }.takeIf { it >= 0 }
    val run = if (endIndex == null) after.takeWhile { wet(it) != false } else after.take(endIndex)
    val wetRun = run.filter { wet(it) == true }
    return Spell(ahead[first], endIndex?.let { after[it] }, ongoing = ahead[first].atMillis <= now,
      run.mapNotNull { it.millimetres }.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO, BigDecimal::add),
      run.mapNotNull { it.probability }.maxOrNull(), wetRun.last())
  }

  // ---- Words ------------------------------------------------------------------------------------------------------

  private fun number(value: BigDecimal): String {
    val shown = if (value < BigDecimal.TEN) value.setScale(1, RoundingMode.HALF_UP) else value.setScale(0, RoundingMode.HALF_UP)
    return shown.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString().replace('.', ',')
  }

  fun mm(value: BigDecimal) = "${number(value)}${InfoAnswer.NBSP}mm"
  private fun kmh(value: BigDecimal) = "${value.setScale(0, RoundingMode.HALF_UP).toPlainString()}${InfoAnswer.NBSP}km/h"

  /** «las 16», «la 1», «las 0»; with «mañana» or the date when it is not today. */
  internal fun at(millis: Long, now: Long, clock: PlaceClock): String {
    val hour = clock.hour(millis)
    val name = if (hour == 1) "la 1" else "las $hour"
    return when (clock.dayOffset(now, millis)) {
      0 -> name
      1 -> "mañana a $name"
      else -> clock.date(millis).let { "el ${it.day}/${it.month} a $name" }
    }
  }

  /** «alrededor de las 16» when the hour is sure, else «entre las 15 y las 17» (never an exact minute). */
  internal fun around(hour: OpenMeteoHour, sure: Boolean, now: Long, clock: PlaceClock): String =
    if (sure) "alrededor de ${at(hour.atMillis, now, clock)}"
    else {
      val from = at(hour.atMillis - HOUR, now, clock)
      val to = clock.hour(hour.atMillis + HOUR).let { if (it == 1) "la 1" else "las $it" }
      "entre $from y $to"
    }

  /** «~16 h», for the cards. */
  internal fun short(millis: Long, now: Long, clock: PlaceClock): String =
    (if (clock.dayOffset(now, millis) == 1) "mañana " else "") + "~${clock.hour(millis)}${InfoAnswer.NBSP}h"

  enum class Intensity(val word: String) { LIGHT("débil"), MODERATE("moderada"), HEAVY("fuerte") }

  fun intensityOf(peak: BigDecimal): Intensity = when {
    peak < LIGHT -> Intensity.LIGHT
    peak < MODERATE -> Intensity.MODERATE
    else -> Intensity.HEAVY
  }

  fun intensity(peak: BigDecimal): String = intensityOf(peak).word

  private fun percentText(value: Int) = "$value${InfoAnswer.NBSP}%"

  /** «hasta 60 % de probabilidad» / «sin dato de probabilidad». */
  private fun chance(totals: Totals) = totals.maxPercent?.let { "probabilidad de lluvia de hasta ${percentText(it)}" }
    ?: "sin dato de probabilidad de lluvia"

  /** «4 mm en total» / «al menos 4 mm (faltan datos de 2 horas)» / «sin dato de milímetros». */
  private fun amount(totals: Totals): String {
    val total = totals.millimetres ?: return "sin dato de milímetros"
    if (totals.missingMillimetres > 0) return "al menos ${mm(total)} (faltan datos de ${totals.missingMillimetres} h)"
    return if (total.signum() == 0) "0${InfoAnswer.NBSP}mm" else "${mm(total)} en total"
  }

  private const val SOURCE = "Open-Meteo · pronóstico por hora (modelo, no medición)"
  private fun sourceLine(weather: FallbackWeather) = SOURCE + asked(weather)
  /** « · consultado a las 14:10»: Open-Meteo does not say when its model ran, and the time it was asked is not that (1.124.0). */
  internal fun asked(weather: FallbackWeather, before: String = " · ") =
    if (weather.fetchedAtMillis <= 0) "" else "${before}consultado a las ${PlaceClock(weather.utcOffsetSeconds).clock(weather.fetchedAtMillis)}"

  /**
   * One line for other cards: «Lluvia probable desde ~16 h · 4 mm». [now] is where the look starts ([today] false: the
   * start of another day). Null when no rain is probable before [until].
   */
  fun summary(weather: FallbackWeather, now: Long, until: Long = now + AMOUNT_HOURS * HOUR, today: Boolean = true): String? {
    val clock = PlaceClock(weather.utcOffsetSeconds)
    val spell = spell(window(weather.hours, now, until), now) ?: return null
    val total = spell.millimetres?.takeIf { it.signum() > 0 }?.let { " · ${mm(it)}" } ?: ""
    return if (spell.ongoing) (if (today) "Lluvia probable ahora" else "Lluvia probable desde temprano") +
      (spell.end?.let { ", hasta ${short(it.atMillis, now, clock)}" } ?: "") + total
      else "Lluvia probable desde ${short(spell.start.atMillis, now, clock)}$total"
  }

  /** [summary] as a sentence part: «lluvia probable desde las 16, 4 milímetros». */
  fun spoken(summary: String): String = summary.replace(Regex("~([0-9]{1,2})${InfoAnswer.NBSP}h"), "las $1")
    .replace("mañana las", "mañana a las").replace(" · ", ", ").replace("${InfoAnswer.NBSP}mm", " milímetros")
    .replaceFirstChar(Char::lowercase)

  /** «Ráfagas de hasta 62 km/h alrededor de las 17.» when the window reaches [gustKmh]; else null. */
  fun gusts(hours: List<OpenMeteoHour>, from: Long, until: Long, now: Long, clock: PlaceClock): String? {
    val totals = totals(window(hours, from, until))
    val gust = totals.maxGustKmh?.takeIf { it >= BigDecimal(gustKmh) } ?: return null
    return "Ráfagas de hasta ${kmh(gust)} alrededor de ${at(totals.gustAtMillis!!, now, clock)}."
  }

  // ---- Answers ----------------------------------------------------------------------------------------------------

  /** The answer to [ask] at [place] from [weather]; Alerts and Storms are not answered here. */
  fun answer(ask: HourlyAsk, weather: FallbackWeather, place: String, now: Long): InfoAnswer {
    val clock = PlaceClock(weather.utcOffsetSeconds)
    val hours = weather.hours
    if (window(hours, now, now + HORIZON_HOURS * HOUR).none { wet(it) != null })
      return plain("Lluvia por hora", "Open-Meteo no publicó datos de lluvia por hora para $place en este momento.", weather)
    return when (ask) {
      HourlyAsk.Start -> start(hours, place, now, clock, weather)
      HourlyAsk.Stop -> stop(hours, place, now, clock, weather)
      HourlyAsk.Amount -> amountAnswer(hours, place, now, clock, weather)
      HourlyAsk.Laundry -> laundry(hours, place, now, clock, weather)
      HourlyAsk.Table -> table(hours, place, now, clock, weather)
      is HourlyAsk.Next -> span(hours, place, now, now + ask.hours * HOUR, nextName(ask.hours), clock, weather, now)
      is HourlyAsk.Part -> part(ask, hours, place, now, clock, weather)
      HourlyAsk.Alerts, HourlyAsk.Storms -> error("Las alertas no son del pronóstico por hora")
    }
  }

  private fun plain(label: String, text: String, weather: FallbackWeather) =
    InfoAnswer(InfoAnswer.Kind.RAIN, label, rows = listOf(InfoAnswer.Row(null, text)), source = sourceLine(weather), spoken = text)

  private fun nextName(hours: Int) = when (hours) {
    1 -> "la próxima hora"
    2 -> "las próximas dos horas"
    3 -> "las próximas tres horas"
    else -> "las próximas $hours horas"
  }

  private fun start(hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock, weather: FallbackWeather): InfoAnswer {
    val spell = spell(hours, now) ?: return dry(hours, place, now, clock, weather, "¿Cuándo llueve?")
    val probability = spell.maxPercent?.let { " (probabilidad de hasta ${percentText(it)})" } ?: ""
    val total = spell.millimetres?.takeIf { it.signum() > 0 }?.let { ", unos ${mm(it)} en total" } ?: ""
    val text = if (spell.ongoing) "Según Open-Meteo, es probable que ya esté lloviendo en $place$probability$total." +
      (spell.end?.let { " Pararía ${around(it, (it.probability ?: 0) < RAIN_MM_MIN_PERCENT, now, clock)}." } ?: "")
      else "Según Open-Meteo, en $place la lluvia probable empieza ${around(spell.start, (spell.start.probability ?: 0) >= SURE_PERCENT, now, clock)}$probability$total."
    val headline = if (spell.ongoing) "ahora" else short(spell.start.atMillis, now, clock)
    return InfoAnswer(InfoAnswer.Kind.RAIN, "¿Cuándo llueve?", headline, "en $place", spellRows(spell, now, clock),
      sourceLine(weather), text, weatherCondition = InfoAnswer.WeatherCondition.RAIN)
  }

  private fun stop(hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock, weather: FallbackWeather): InfoAnswer {
    val spell = spell(hours, now) ?: return dry(hours, place, now, clock, weather, "¿Cuándo para?")
    val end = spell.end
    val until = if (end == null) "sigue más allá de los datos publicados (${HORIZON_HOURS} horas)"
      else "pararía ${around(end, (end.probability ?: 0) < RAIN_MM_MIN_PERCENT, now, clock)}"
    val text = if (spell.ongoing) "Según Open-Meteo, en $place la lluvia probable $until."
      else "Según Open-Meteo, en $place ahora no es probable que llueva. La próxima lluvia probable empieza " +
        "${around(spell.start, (spell.start.probability ?: 0) >= SURE_PERCENT, now, clock)} y $until."
    val headline = end?.let { short(it.atMillis, now, clock) }
    return InfoAnswer(InfoAnswer.Kind.RAIN, "¿Cuándo para?", headline, "en $place", spellRows(spell, now, clock),
      sourceLine(weather), text, weatherCondition = InfoAnswer.WeatherCondition.RAIN)
  }

  internal fun spellRows(spell: Spell, now: Long, clock: PlaceClock): List<InfoAnswer.Row> = listOfNotNull(
    InfoAnswer.Row("Desde", if (spell.ongoing) "ahora" else short(spell.start.atMillis, now, clock)),
    InfoAnswer.Row("Hasta", spell.end?.let { short(it.atMillis, now, clock) } ?: "más allá de $HORIZON_HOURS h"),
    spell.maxPercent?.let { InfoAnswer.Row("Probabilidad", "hasta ${percentText(it)}") },
    spell.millimetres?.let { InfoAnswer.Row("Cantidad", mm(it)) },
  )

  /** No rainy hour ahead. */
  private fun dry(hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock, weather: FallbackWeather,
    label: String): InfoAnswer {
    val ahead = window(hours, now, now + HORIZON_HOURS * HOUR)
    val totals = totals(ahead)
    val span = "hasta ${at(ahead.last().atMillis + HOUR, now, clock)}"
    val gaps = if (ahead.any { wet(it) == null }) " en las horas con datos" else ""
    val text = "Según Open-Meteo, no es probable que llueva en $place $span$gaps" +
      (totals.maxPercent?.let { " (probabilidad máxima: ${percentText(it)})" } ?: "") + "."
    return InfoAnswer(InfoAnswer.Kind.RAIN, label, "sin lluvia", "en $place, $span",
      listOfNotNull(totals.maxPercent?.let { InfoAnswer.Row("Probabilidad máxima", percentText(it)) }),
      sourceLine(weather), text)
  }

  private fun verdict(totals: Totals): String = when {
    totals.wet -> "es probable que llueva"
    totals.maxPercent != null && totals.maxPercent < 20 && totals.missingPercent == 0 -> "no se espera lluvia"
    totals.maxPercent == null -> "no hay datos suficientes para decir si llueve"
    else -> "es poco probable que llueva"
  }

  /** The next hours or a part of the day. */
  private fun span(hours: List<OpenMeteoHour>, place: String, from: Long, until: Long, name: String, clock: PlaceClock,
    weather: FallbackWeather, now: Long): InfoAnswer {
    val shown = window(hours, from, until)
    if (shown.isEmpty()) return plain("Lluvia", "Open-Meteo no publicó datos por hora para $name en $place.", weather)
    val totals = totals(shown)
    val peak = totals.peakMillimetres?.takeIf { totals.wet && it.signum() > 0 }?.let { ", intensidad ${intensity(it)}" } ?: ""
    val start = spell(shown, from)?.takeIf { !it.ongoing }?.let { " Empezaría ${around(it.start, (it.start.probability ?: 0) >= SURE_PERCENT, now, clock)}." } ?: ""
    val text = "Según Open-Meteo, en $place, para $name ${verdict(totals)}: ${chance(totals)}, ${amount(totals)}$peak.$start" +
      (gusts(hours, from, until, now, clock)?.let { " $it" } ?: "")
    val rows = listOfNotNull(
      InfoAnswer.Row("Cantidad", amount(totals)),
      totals.peakMillimetres?.takeIf { totals.wet && it.signum() > 0 }?.let { InfoAnswer.Row("Intensidad", "${intensity(it)} · hasta ${mm(it)} en una hora") },
      gusts(hours, from, until, now, clock)?.let { InfoAnswer.Row("Viento", it.trimEnd('.')) },
    )
    return InfoAnswer(InfoAnswer.Kind.RAIN, "Lluvia", totals.maxPercent?.let { "hasta ${percentText(it)}" }, "$name · $place", rows,
      sourceLine(weather), text, weatherCondition = if (totals.wet) InfoAnswer.WeatherCondition.RAIN else null)
  }

  private fun part(ask: HourlyAsk.Part, hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock,
    weather: FallbackWeather): InfoAnswer {
    val midnight = clock.midnight(now, ask.dayOffset)
    val from = midnight + ask.part.startHour * HOUR
    val until = midnight + ask.part.endHour * HOUR
    val name = (if (ask.dayOffset == 0) (if (ask.part == DayPart.MORNING) "esta mañana" else "esta ${ask.part.label}")
      else "mañana a la ${ask.part.label}") + " (${ask.part.startHour} a ${ask.part.endHour % 24} h)"
    if (until <= now) return plain("Lluvia", "${name.replaceFirstChar(Char::uppercase)} ya pasó. Preguntame por las próximas horas.", weather)
    return span(hours, place, maxOf(from, now), until, name, clock, weather, now)
  }

  private fun amountAnswer(hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock, weather: FallbackWeather): InfoAnswer {
    val shown = window(hours, now, now + AMOUNT_HOURS * HOUR)
    val totals = totals(shown)
    val total = totals.millimetres
    val text = when {
      total == null -> "Open-Meteo no publicó milímetros para $place en las próximas $AMOUNT_HOURS horas."
      total.signum() == 0 && totals.missingMillimetres == 0 ->
        "Según Open-Meteo, en $place no se esperan milímetros en las próximas $AMOUNT_HOURS horas" +
          (totals.maxPercent?.let { " (probabilidad de lluvia de hasta ${percentText(it)})" } ?: "") + "."
      else -> "Según Open-Meteo, en $place se esperan ${amount(totals)} en las próximas $AMOUNT_HOURS horas" +
        (totals.peakMillimetres?.takeIf { it.signum() > 0 }?.let { ", con intensidad ${intensity(it)} (hasta ${mm(it)} en una hora)" } ?: "") +
        (totals.maxPercent?.let { "; la probabilidad llega a ${percentText(it)}" } ?: "") + "."
    }
    val rows = listOfNotNull(
      totals.maxPercent?.let { InfoAnswer.Row("Probabilidad", "hasta ${percentText(it)}") },
      totals.peakMillimetres?.takeIf { it.signum() > 0 }?.let { InfoAnswer.Row("Intensidad", "${intensity(it)} · hasta ${mm(it)} en una hora") },
    )
    return InfoAnswer(InfoAnswer.Kind.RAIN, "¿Cuánto llueve?", total?.let(::mm), "próximas $AMOUNT_HOURS h · $place", rows,
      sourceLine(weather), text)
  }

  /** The laundry rule's verdict, for the card and for tests. */
  enum class Laundry { YES, RISKY, NO_RAIN, NO_WIND, UNKNOWN }

  /**
   * «¿Puedo tender la ropa?»: the next [LAUNDRY_HOURS] hours. Rain probable or measurable millimetres: no. Gusts from
   * [gustKmh]: no. Everything low and every hour with data: yes. Otherwise a risk, or unknown without data.
   */
  fun laundryVerdict(totals: Totals): Laundry {
    val mm = totals.millimetres
    return when {
      totals.wet || (totals.maxPercent ?: 0) >= 40 || (mm != null && mm >= RAIN_MM) -> Laundry.NO_RAIN
      totals.maxGustKmh != null && totals.maxGustKmh >= BigDecimal(gustKmh) -> Laundry.NO_WIND
      totals.maxPercent == null && mm == null -> Laundry.UNKNOWN
      (totals.maxPercent ?: 100) < 20 && (mm == null || mm.signum() == 0) && totals.missingPercent == 0 &&
        totals.maxGustKmh != null -> Laundry.YES
      else -> Laundry.RISKY
    }
  }

  private fun laundry(hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock, weather: FallbackWeather): InfoAnswer {
    val shown = window(hours, now, now + LAUNDRY_HOURS * HOUR)
    val totals = totals(shown)
    val chance = totals.maxPercent?.let { "la probabilidad de lluvia llega a ${percentText(it)}" } ?: "no hay dato de probabilidad"
    val millimetres = totals.millimetres?.let { if (it.signum() == 0) "no se esperan milímetros" else "se esperan ${mm(it)}" }
      ?: "no hay dato de milímetros"
    val wind = totals.maxGustKmh?.let { "ráfagas de hasta ${kmh(it)}" } ?: "sin dato de ráfagas"
    val window = "en las próximas $LAUNDRY_HOURS horas"
    val (headline, text) = when (laundryVerdict(totals)) {
      Laundry.NO_RAIN -> "Mejor no" to "Mejor no: $window $chance y $millimetres."
      Laundry.NO_WIND -> "Mejor no" to "Mejor no por el viento: $window hay $wind, aunque $chance."
      Laundry.YES -> "Sí" to "Sí: $window $chance, $millimetres y hay $wind."
      Laundry.RISKY -> "Con riesgo" to "Con riesgo: $window $chance y $millimetres" +
        (if (totals.missingPercent > 0) "; faltan datos de ${totals.missingPercent} h" else "") + "."
      Laundry.UNKNOWN -> null to "No lo puedo decir: Open-Meteo no publicó probabilidad ni milímetros para $window."
    }
    val spoken = "Según Open-Meteo, en $place, ${text.replaceFirstChar(Char::lowercase)}"
    val rows = listOf(InfoAnswer.Row("Lluvia", "${totals.maxPercent?.let { "hasta ${percentText(it)}" } ?: "sin dato"} · ${totals.millimetres?.let(::mm) ?: "sin dato de mm"}"),
      InfoAnswer.Row("Ráfagas", totals.maxGustKmh?.let { "hasta ${kmh(it)}" } ?: "sin dato"))
    return InfoAnswer(InfoAnswer.Kind.RAIN, "¿Tender la ropa?", headline, "próximas $LAUNDRY_HOURS h · $place", rows,
      sourceLine(weather), spoken)
  }

  private fun table(hours: List<OpenMeteoHour>, place: String, now: Long, clock: PlaceClock, weather: FallbackWeather): InfoAnswer {
    val shown = window(hours, now, now + TABLE_HOURS * HOUR)
    val rows = shown.map { hour ->
      val parts = listOf(hour.probability?.let(::percentText) ?: "sin dato de %", hour.millimetres?.let(::mm) ?: "sin dato de mm") +
        listOfNotNull(hour.gustKmh?.takeIf { it >= BigDecimal(gustKmh) }?.let { "ráfagas ${kmh(it)}" })
      InfoAnswer.Row("${if (clock.dayOffset(now, hour.atMillis) == 1) "mañ. " else ""}${clock.hour(hour.atMillis)}${InfoAnswer.NBSP}h",
        parts.joinToString(" · "))
    }
    val head = summary(weather, now, now + TABLE_HOURS * HOUR) ?: "Sin lluvia probable en las próximas $TABLE_HOURS horas"
    val spoken = "Según Open-Meteo, en $place: ${spoken(head)}." +
      (gusts(hours, now, now + TABLE_HOURS * HOUR, now, clock)?.let { " $it" } ?: "")
    return InfoAnswer(InfoAnswer.Kind.RAIN, "Pronóstico por hora", null, "$head · $place", rows, sourceLine(weather), spoken)
  }
}
