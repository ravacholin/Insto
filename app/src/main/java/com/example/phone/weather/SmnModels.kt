package com.example.phone.weather

import java.math.BigDecimal
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * SMN publishes local Argentine time without an offset. java.time needs API 26 (minSdk is 24 and the
 * project has no desugaring), so instants are epoch millis interpreted with this zone.
 */
internal val SMN_ZONE: TimeZone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")

internal fun smnCalendar(millis: Long? = null): Calendar = Calendar.getInstance(SMN_ZONE, Locale.ROOT).apply {
  if (millis != null) timeInMillis = millis
}

/** Local calendar date in the SMN zone. */
data class SmnDate(val year: Int, val month: Int, val day: Int) : Comparable<SmnDate> {
  init { require(month in 1..12 && day in 1..31) }
  override fun compareTo(other: SmnDate): Int = compareValuesBy(this, other, SmnDate::year, SmnDate::month, SmnDate::day)
  override fun toString(): String = "%04d-%02d-%02d".format(Locale.ROOT, year, month, day)

  /** [Calendar.DAY_OF_WEEK] of this date. */
  fun weekday(): Int = atHour(12)?.let { smnCalendar(it).get(Calendar.DAY_OF_WEEK) } ?: Calendar.SUNDAY

  /** Epoch millis of [hour]:00 on this date, or null if the calendar rejects it (for example 31 of a short month). */
  fun atHour(hour: Int): Long? = try {
    smnCalendar().apply {
      isLenient = false
      clear()
      set(year, month - 1, day, 0, 0, 0)
      timeInMillis // validates
      add(Calendar.HOUR_OF_DAY, hour)
    }.timeInMillis
  } catch (_: IllegalArgumentException) { null }

  companion object {
    fun of(millis: Long): SmnDate = smnCalendar(millis).let {
      SmnDate(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
    }
  }
}

/** Feels-like as published: a number, the literal «No se calcula», or absent/invalid. */
sealed interface FeelsLike {
  data class Value(val celsius: BigDecimal) : FeelsLike
  data object NotCalculated : FeelsLike
  data object Missing : FeelsLike
}

/** One row of the SMN «Estado del tiempo presente» file: a station, not a locality. */
data class SmnCurrentObservation(
  val stationName: String,
  /** Local date and hour of the row, interpreted in [SMN_ZONE]. */
  val observedAtMillis: Long,
  /** Published precision is kept (for example «27.6» or «24»). */
  val temperatureCelsius: BigDecimal,
  val feelsLike: FeelsLike,
  val description: String? = null,
)

enum class SmnPeriod(val key: String, val startHour: Int, val endHour: Int) {
  EARLY_MORNING("early_morning", 0, 6),
  MORNING("morning", 6, 12),
  AFTERNOON("afternoon", 12, 18),
  NIGHT("night", 18, 24),
}

sealed interface RainProbability {
  /** Published as `rain_prob_range: [min, max]` with min < max. */
  data class Range(val min: Int, val max: Int) : RainProbability
  /** Published as a range with min == max. */
  data class Exact(val value: Int) : RainProbability
  /** Absent, null or not a valid percentage. Never treated as zero. */
  data object Missing : RainProbability
}

data class SmnRainPeriod(
  val date: SmnDate,
  val period: SmnPeriod,
  val startMillis: Long,
  val endMillis: Long,
  val probability: RainProbability,
  /** The original `rain_prob_range` JSON, kept as published; null if absent. */
  val originalRange: String?,
)

data class SmnForecast(
  val locationId: Int,
  /** As published in `location`; null when the response did not name it. */
  val locationName: String?,
  val updatedAtMillis: Long,
  val periods: List<SmnRainPeriod>,
  /** Daily extremes and per-period details, as published. Missing values stay null, never zero. */
  val days: List<SmnForecastDay> = emptyList(),
)

/** One published block of a forecast day: every field is optional because the ws1 shape is not verified. */
data class SmnForecastSlot(
  val period: SmnPeriod,
  val temperatureCelsius: BigDecimal?,
  val description: String?,
  val probability: RainProbability,
  /** «Norte 23–31 km/h» as published (direction and speed range); null when absent. */
  val wind: String?,
  val humidity: Int?,
)

data class SmnForecastDay(
  val date: SmnDate,
  val minCelsius: BigDecimal?,
  val maxCelsius: BigDecimal?,
  val slots: List<SmnForecastSlot>,
)

/** Which source answered a weather query, for the card and the Centro de salud. */
enum class WeatherSource(val id: String, val label: String) {
  SMN("smn", "SMN"),
  SMN_MODEL("smn_model", "Modelo del SMN"),
  OPEN_METEO("open_meteo", "Open-Meteo"),
  SAVED("saved", "Dato guardado"),
  NONE("none", "Ninguna"),
  ;

  companion object {
    fun of(id: String?): WeatherSource? = entries.firstOrNull { it.id == id }
  }
}

/**
 * The day a forecast is asked for: today, tomorrow or, since 1.106.0, a date or the weekend. [argument] is what the
 * command carries and what was stored before: «today», «tomorrow», «weekend» or the date as yyyy-MM-dd.
 */
@ConsistentCopyVisibility
data class ForecastDay private constructor(val argument: String) {
  /** The day itself when it was asked by its date; null for today, tomorrow and the weekend, which depend on when. */
  val fixed: SmnDate? = iso.matchEntire(argument)?.destructured?.let { (year, month, day) -> SmnDate(year.toInt(), month.toInt(), day.toInt()) }

  /** «hoy», «mañana», «el sábado 2/1», «el fin de semana». */
  val label: String get() = when {
    this == TODAY -> "hoy"
    this == TOMORROW -> "mañana"
    fixed != null -> "el ${SmnWeatherText.dayName(fixed, long = true)}"
    else -> "el fin de semana"
  }

  /** [label] after «pronóstico»: «de hoy», «del sábado 2/1». */
  val of: String get() = if (label.startsWith("el ")) "d$label" else "de $label"

  /** The days it covers, seen from the place's own [clock]. The weekend said on Saturday includes today; on Sunday it is today alone. */
  fun dates(now: Long, clock: PlaceClock = PlaceClock(null)): List<SmnDate> {
    fun ahead(days: Int) = clock.date(clock.midnight(now, days) + 12 * 3_600_000L)
    return when {
      fixed != null -> listOf(fixed)
      this == TODAY -> listOf(ahead(0))
      this == TOMORROW -> listOf(ahead(1))
      else -> (0..6).map(::ahead).filter { it.weekday() == Calendar.SATURDAY || it.weekday() == Calendar.SUNDAY }
        .let { days -> if (days.first().weekday() == Calendar.SUNDAY) days.take(1) else days }
    }
  }

  fun date(now: Long, clock: PlaceClock = PlaceClock(null)): SmnDate = dates(now, clock).first()

  companion object {
    private val iso = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")
    /** How many days after today a forecast is asked for: what Open-Meteo's daily request brings. */
    const val AHEAD = 7
    val TODAY = ForecastDay("today")
    val TOMORROW = ForecastDay("tomorrow")
    val WEEKEND = ForecastDay("weekend")

    fun of(date: SmnDate) = ForecastDay(date.toString())
    fun of(argument: String?): ForecastDay? = when (argument) {
      TODAY.argument -> TODAY
      TOMORROW.argument -> TOMORROW
      WEEKEND.argument -> WEEKEND
      else -> argument?.takeIf(iso::matches)?.let { runCatching { ForecastDay(it) }.getOrNull() }?.takeIf { it.fixed!!.atHour(0) != null }
    }
  }
}

/**
 * A day as one source published it, already reduced to what the card shows. [slots] carry only the published blocks;
 * for the model they are 3-hour samples grouped by part of the day. Nothing is filled in.
 */
data class DayForecast(
  val date: SmnDate,
  val source: WeatherSource,
  /** The place asked, as the card names it (the SMN's own locality name when ws1 publishes one). */
  val place: String,
  /** The model station used for [place], as the catalog names it; null for other sources. */
  val station: String? = null,
  val minCelsius: BigDecimal?,
  val maxCelsius: BigDecimal?,
  val description: String? = null,
  /** Daily maximum probability (Open-Meteo) or null. */
  val rainPercent: Int? = null,
  /** Accumulated millimetres (model) or null. */
  val rainMillimetres: BigDecimal? = null,
  val slots: List<DaySlot> = emptyList(),
  /** When the source issued the data (ws1 `updated`, model file date, Open-Meteo download). */
  val issuedAtMillis: Long,
  /** 1.50.0: Open-Meteo as the main source (abroad), not as the SMN's backup. */
  val primary: Boolean = false,
) {
  val time: WeatherTime get() = if (source == WeatherSource.OPEN_METEO) WeatherTime.QUERIED else WeatherTime.ISSUED
}

data class DaySlot(
  val period: SmnPeriod,
  /** One value (ws1) or the lowest and highest 3-hour samples (model). */
  val minCelsius: BigDecimal?,
  val maxCelsius: BigDecimal?,
  val description: String? = null,
  val probability: RainProbability = RainProbability.Missing,
  val rainMillimetres: BigDecimal? = null,
  val note: String? = null,
)
