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
    private const val ZONE = "&timezone=America%2FArgentina%2FBuenos_Aires"

    internal fun coordinates(point: WeatherPoint): String {
      require(point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0)
      return "latitude=%.4f&longitude=%.4f".format(java.util.Locale.ROOT, point.latitude, point.longitude)
    }

    fun currentUrl(point: WeatherPoint) = "https://$HOST/v1/forecast?${coordinates(point)}" +
      "&current=temperature_2m,apparent_temperature,weather_code&hourly=precipitation_probability&forecast_hours=6$ZONE"

    fun dailyUrl(point: WeatherPoint) = "https://$HOST/v1/forecast?${coordinates(point)}" +
      "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code&forecast_days=2$ZONE"
  }
}

object OpenMeteoParser {
  private val localTime = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2})")
  private val maxPercent = BigDecimal(100)

  fun parse(text: String): FallbackWeather = try {
    val root = JsonParser.parseString(text) as? JsonObject ?: malformed()
    val current = root.get("current") as? JsonObject ?: malformed()
    val at = instant(current.get("time")) ?: malformed()
    val temperature = temperature(current.get("temperature_2m")) ?: malformed()
    val feels = temperature(current.get("apparent_temperature"))
    val hourly = root.get("hourly") as? JsonObject
    val times = hourly?.get("time") as? JsonArray
    val probabilities = hourly?.get("precipitation_probability") as? JsonArray
    val rain = if (times == null || probabilities == null) emptyList() else
      (0 until minOf(times.size(), probabilities.size())).mapNotNull { i ->
        val time = instant(times[i]) ?: return@mapNotNull null
        val value = number(probabilities[i]) ?: return@mapNotNull null
        if (value.signum() < 0 || value > maxPercent || value.stripTrailingZeros().scale() > 0) return@mapNotNull null
        time to value.toInt()
      }
    FallbackWeather(at, temperature, feels, rain, weatherDescription(current.get("weather_code")))
  } catch (error: JsonParseException) {
    throw SmnException(SmnErrorKind.MALFORMED, "Open-Meteo devolvió datos ilegibles.", error)
  }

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
    (0 until minOf(times.size(), 16)).mapNotNull { i ->
      val date = (times[i] as? JsonPrimitive)?.takeIf { it.isString }?.asString?.let(::date) ?: return@mapNotNull null
      val percent = number(rain?.at(i))?.takeIf { it.signum() >= 0 && it <= maxPercent && it.stripTrailingZeros().scale() <= 0 }?.toInt()
      OpenMeteoDay(date, temperature(max?.at(i)), temperature(min?.at(i)), percent, weatherDescription(codes?.at(i)))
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

  private fun instant(value: JsonElement?): Long? {
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: return null
    val m = localTime.matchEntire(text) ?: return null
    val (y, mo, d, h, mi) = m.destructured
    if (mo.toInt() !in 1..12 || d.toInt() !in 1..31 || h.toInt() !in 0..23 || mi.toInt() !in 0..59) return null
    return SmnDate(y.toInt(), mo.toInt(), d.toInt()).atHour(h.toInt())?.plus(mi.toInt() * 60_000L)
  }
}
