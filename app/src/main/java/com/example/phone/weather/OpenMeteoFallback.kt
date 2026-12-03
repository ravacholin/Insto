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

/** Backup source for readings the SMN does not provide. Tests replace it. */
fun interface WeatherFallback {
  suspend fun weather(): FallbackWeather
}

/**
 * Open-Meteo: free, no key, no account, JSON over HTTPS. One GET with fixed coordinates (Capital Federal); no
 * GPS. The answer always names Open-Meteo when it uses these data.
 */
class OpenMeteoFallback(private val transport: SmnTransport) : WeatherFallback {
  override suspend fun weather(): FallbackWeather {
    val response = transport.get(URL, mapOf("Accept" to "application/json", "Cache-Control" to "no-cache"), MAX_BYTES)
    if (response.code != 200) throw SmnException(SmnErrorKind.UNAVAILABLE, "Open-Meteo respondió con el estado ${response.code}.")
    return OpenMeteoParser.parse(String(response.body, Charsets.UTF_8))
  }

  companion object {
    const val HOST = "api.open-meteo.com"
    const val LATITUDE = "-34.6037"
    const val LONGITUDE = "-58.3816"
    const val URL = "https://$HOST/v1/forecast?latitude=$LATITUDE&longitude=$LONGITUDE" +
      "&current=temperature_2m,apparent_temperature,weather_code&hourly=precipitation_probability&forecast_hours=6" +
      "&timezone=America%2FArgentina%2FBuenos_Aires"
    const val MAX_BYTES = 32 * 1024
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

  // WMO codes published by Open-Meteo. Unknown and non-integer values carry no condition.
  private fun weatherDescription(value: JsonElement?): String? {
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
