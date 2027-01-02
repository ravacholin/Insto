package com.example.phone.weather

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.math.BigDecimal

/** Current values and the next hours from the backup source. Times are epoch millis. */
data class FallbackWeather(
  val observedAtMillis: Long,
  val temperatureCelsius: BigDecimal,
  val feelsLikeCelsius: BigDecimal?,
  /** Published hourly precipitation probabilities in response order. Missing or invalid hours are omitted. */
  val rain: List<Pair<Long, Int>>,
  val description: String? = null,
  /** 1.50.0: every published hour (up to 48), each value checked on its own; a missing value is null, never zero. */
  val hours: List<OpenMeteoHour> = emptyList(),
  /** The place's offset from UTC as Open-Meteo published it (`timezone=auto`); null for data built without it. */
  val utcOffsetSeconds: Int? = null,
  /** The place's IANA zone as Open-Meteo published it («America/Argentina/Cordoba», «Europe/Madrid»). */
  val timezone: String? = null,
  /** When this answer was downloaded (the service sets it), so a cached copy is never shown as a fresher reading. */
  val fetchedAtMillis: Long = 0,
)

/**
 * One hour of Open-Meteo's model (1.50.0). [atMillis] is the start of the hour. Probability (%), amount (mm, the hour's
 * total) and wind are separate values and each may be missing: null is «no data», never zero. Model estimates, never
 * measurements.
 */
data class OpenMeteoHour(
  val atMillis: Long,
  val probability: Int?,
  val millimetres: BigDecimal?,
  val code: Int?,
  val windKmh: BigDecimal?,
  val gustKmh: BigDecimal?,
)

/** Backup source for readings the SMN does not provide, at the coordinates of the place asked. Tests replace it. */
interface WeatherFallback {
  suspend fun weather(point: WeatherPoint): FallbackWeather

  /** Daily values for today and tomorrow; null when this source has no daily forecast. */
  suspend fun daily(point: WeatherPoint): List<OpenMeteoDay>? = null
}

/** One day of Open-Meteo's daily forecast. Missing values are null, never zero. */
data class OpenMeteoDay(
  val date: SmnDate,
  val maxCelsius: BigDecimal?,
  val minCelsius: BigDecimal?,
  val rainPercent: Int?,
  val description: String?,
  /** The place's offset from UTC (`timezone=auto`), to know which local date is «today» there. */
  val utcOffsetSeconds: Int? = null,
  /** When it was downloaded (the service sets it). Open-Meteo does not say when it made the forecast. */
  val fetchedAtMillis: Long = 0,
)

/**
 * Open-Meteo: free, no key, no account, JSON over HTTPS. One GET with the coordinates of the place asked (the saved
 * locality, an explicit one, or the phone's own position in Adaptativo and Viaje). The answer always names Open-Meteo.
 */
class OpenMeteoFallback(private val transport: SmnTransport) : WeatherFallback {
  override suspend fun weather(point: WeatherPoint): FallbackWeather =
    OpenMeteoParser.parse(get(currentUrl(point)))

  override suspend fun daily(point: WeatherPoint): List<OpenMeteoDay> = OpenMeteoParser.daily(get(dailyUrl(point)))

  private suspend fun get(url: String): String {
    val response = transport.get(url, mapOf("Accept" to "application/json", "Cache-Control" to "no-cache"), MAX_BYTES)
    if (response.code == 429) throw SmnException(SmnErrorKind.RATE_LIMITED, "Open-Meteo limitó las consultas.")
    if (response.code != 200) throw SmnException(SmnErrorKind.UNAVAILABLE, "Open-Meteo respondió con el estado ${response.code}.")
    return String(response.body, Charsets.UTF_8)
  }

  companion object {
    const val HOST = "api.open-meteo.com"
    const val MAX_BYTES = 32 * 1024
    /** 1.50.0: the place's own zone; the answer says which ([FallbackWeather.utcOffsetSeconds]). */
    private const val ZONE = "&timezone=auto"
    /** The hours one request brings: enough for «esta noche» and «mañana a la noche». */
    const val FORECAST_HOURS = 48

    internal fun coordinates(point: WeatherPoint): String {
      require(point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0)
      return "latitude=%.4f&longitude=%.4f".format(java.util.Locale.ROOT, point.latitude, point.longitude)
    }

    fun currentUrl(point: WeatherPoint) = "https://$HOST/v1/forecast?${coordinates(point)}" +
      "&current=temperature_2m,apparent_temperature,weather_code" +
      "&hourly=precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m" +
      "&forecast_hours=$FORECAST_HOURS$ZONE"

    fun dailyUrl(point: WeatherPoint) = "https://$HOST/v1/forecast?${coordinates(point)}" +
      "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code&forecast_days=${ForecastDay.AHEAD + 1}$ZONE"
  }
}

object OpenMeteoParser {
  private val localTime = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2})")
  private val maxPercent = BigDecimal(100)

  fun parse(text: String): FallbackWeather = try {
    val root = JsonParser.parseString(text) as? JsonObject ?: malformed()
    // With `timezone=auto` the times are the place's local time: without its offset they cannot be read.
    val offset = offset(root) ?: malformed()
    val zone = (root.get("timezone") as? JsonPrimitive)?.takeIf { it.isString }?.asString?.take(64)
    val current = root.get("current") as? JsonObject ?: malformed()
    val at = instant(current.get("time"), offset) ?: malformed()
    val temperature = temperature(current.get("temperature_2m")) ?: malformed()
    val feels = temperature(current.get("apparent_temperature"))
    val hours = hours(root.get("hourly") as? JsonObject, offset)
    val rain = hours.mapNotNull { hour -> hour.probability?.let { hour.atMillis to it } }
    FallbackWeather(at, temperature, feels, rain, weatherDescription(current.get("weather_code")), hours, offset, zone)
  } catch (error: JsonParseException) {
    throw SmnException(SmnErrorKind.MALFORMED, "Open-Meteo devolvió datos ilegibles.", error)
  }

  /** `hourly` arrays, index by index. An hour without a valid time is skipped; each value is checked on its own. */
  private fun hours(hourly: JsonObject?, offset: Int): List<OpenMeteoHour> {
    val times = hourly?.get("time") as? JsonArray ?: return emptyList()
    fun column(name: String) = hourly.get(name) as? JsonArray
    val probability = column("precipitation_probability")
    val amount = column("precipitation")
    val codes = column("weather_code")
    val wind = column("wind_speed_10m")
    val gusts = column("wind_gusts_10m")
    return (0 until minOf(times.size(), MAX_HOURS)).mapNotNull { i ->
      val time = instant(times[i], offset) ?: return@mapNotNull null
      OpenMeteoHour(time, percent(probability?.at(i)), bounded(amount?.at(i), MAX_MM_PER_HOUR),
        (codes?.at(i) as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toIntOrNull()?.takeIf { it in 0..99 },
        bounded(wind?.at(i), MAX_KMH), bounded(gusts?.at(i), MAX_KMH))
    }
  }

  private const val MAX_HOURS = 72
  private val MAX_MM_PER_HOUR = BigDecimal(500)
  private val MAX_KMH = BigDecimal(400)

  private fun percent(value: JsonElement?): Int? = number(value)
    ?.takeIf { it.signum() >= 0 && it <= maxPercent && it.stripTrailingZeros().scale() <= 0 }?.toInt()

  /** A non-negative published value below [max]; anything else is missing, never zero. */
  private fun bounded(value: JsonElement?, max: BigDecimal): BigDecimal? = number(value)?.takeIf { it.signum() >= 0 && it < max }

  /** `utc_offset_seconds`, a whole number of seconds within ±18 h. */
  internal fun offset(root: JsonObject): Int? = number(root.get("utc_offset_seconds"))
    ?.takeIf { it.stripTrailingZeros().scale() <= 0 && it.abs() <= BigDecimal(18 * 3600) }?.toInt()

  /** `daily` arrays, index by index. A day without a valid date is skipped; each value is checked on its own. */
  fun daily(text: String): List<OpenMeteoDay> = try {
    val root = JsonParser.parseString(text) as? JsonObject ?: malformed()
    val daily = root.get("daily") as? JsonObject ?: malformed()
    val times = daily.get("time") as? JsonArray ?: malformed()
    fun column(name: String) = daily.get(name) as? JsonArray
    val max = column("temperature_2m_max")
    val min = column("temperature_2m_min")
    val rain = column("precipitation_probability_max")
    val codes = column("weather_code")
    val offset = offset(root)
    (0 until minOf(times.size(), 16)).mapNotNull { i ->
      val date = (times[i] as? JsonPrimitive)?.takeIf { it.isString }?.asString?.let(::date) ?: return@mapNotNull null
      OpenMeteoDay(date, temperature(max?.at(i)), temperature(min?.at(i)), percent(rain?.at(i)), weatherDescription(codes?.at(i)), offset)
    }
  } catch (error: JsonParseException) {
    throw SmnException(SmnErrorKind.MALFORMED, "Open-Meteo devolvió datos ilegibles.", error)
  }

  private fun JsonArray.at(index: Int): JsonElement? = if (index < size()) get(index) else null

  private val isoDay = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")

  private fun date(text: String): SmnDate? {
    val (y, m, d) = isoDay.matchEntire(text)?.destructured ?: return null
    return runCatching { SmnDate(y.toInt(), m.toInt(), d.toInt()).takeIf { it.atHour(0) != null } }.getOrNull()
  }

  // WMO codes published by Open-Meteo. Unknown and non-integer values carry no condition.
  internal fun weatherDescription(value: JsonElement?): String? {
    val code = (value as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toIntOrNull()
    return when (code) {
      0 -> "Despejado"
      1 -> "Mayormente despejado"
      2 -> "Parcialmente nublado"
      3 -> "Cubierto"
      45, 48 -> "Niebla"
      51, 53, 55, 56, 57 -> "Llovizna"
      61, 63, 65, 66, 67 -> "Lluvia"
      71, 73, 75, 77, 85, 86 -> "Nieve"
      80, 81, 82 -> "Chaparrones"
      95, 96, 99 -> "Tormenta eléctrica"
      else -> null
    }
  }

  private fun malformed(): Nothing = throw SmnException(SmnErrorKind.MALFORMED, "Open-Meteo devolvió datos incompletos.")

  private fun number(value: JsonElement?): BigDecimal? = (value as? JsonPrimitive)
    ?.takeIf { it.isNumber }?.asString?.toBigDecimalOrNull()

  private fun temperature(value: JsonElement?): BigDecimal? = number(value)
    ?.takeIf { it > BigDecimal(-90) && it < BigDecimal(70) }

  /** A local «2026-11-20T15:00» at [offsetSeconds] from UTC, as epoch millis; null for an impossible date. */
  internal fun instant(value: JsonElement?, offsetSeconds: Int): Long? {
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: return null
    val m = localTime.matchEntire(text) ?: return null
    val (y, mo, d, h, mi) = m.destructured
    if (mo.toInt() !in 1..12 || d.toInt() !in 1..31 || h.toInt() !in 0..23 || mi.toInt() !in 0..59) return null
    val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.ROOT)
    return try {
      utc.apply { isLenient = false; clear(); set(y.toInt(), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt()) }.timeInMillis -
        offsetSeconds * 1000L
    } catch (_: IllegalArgumentException) { null }
  }
}
