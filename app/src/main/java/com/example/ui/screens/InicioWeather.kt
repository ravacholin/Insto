package com.example.ui.screens

import com.example.phone.InfoAnswer
import com.example.phone.weather.DayForecast
import com.example.phone.weather.ForecastDay
import com.example.phone.weather.SmnDate
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherLocationStore
import com.example.phone.weather.WeatherSource
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.106.0: the cover's last good reading, kept on disk so Insto Main opens with it, in grey and with its age, before
 * the location or the network answer. Only the cover reads it: it never becomes an answer of the weather queries, so
 * no notice, rule, card or voice uses it.
 *
 * [key] names the mode, the habitual locality and the phone's place it was read for: with any other it is not shown.
 */
internal data class CoverWeather(
  val key: String, val place: String, val temperature: String?, val measuredAt: Long, val days: List<Day>,
) {
  data class Day(val date: SmnDate, val min: BigDecimal?, val max: BigDecimal?, val sky: String?, val rain: Int?, val at: Long)

  /** The current temperature as the cover's own state, or null when it is over twelve hours old. */
  fun current(now: Long): InicioForecast? = temperature?.takeIf { now - measuredAt in 0..MAX_AGE }?.let {
    InicioForecast(SmnWeatherReply("", true, InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Clima", it, spoken = ""),
      observedAtMillis = measuredAt, source = WeatherSource.SAVED, place = place), kept = measuredAt)
  }

  /** The forecast read for exactly [date], or null. */
  fun forecast(date: LocalDate): InicioForecast? = days.firstOrNull { it.date == SmnDate(date.year, date.monthValue, date.dayOfMonth) }?.let {
    InicioForecast(SmnWeatherReply("", true, observedAtMillis = it.at, source = WeatherSource.SAVED, place = place,
      forecast = DayForecast(it.date, WeatherSource.SAVED, place, minCelsius = it.min, maxCelsius = it.max, description = it.sky,
        rainPercent = it.rain, issuedAtMillis = it.at)), kept = it.at)
  }

  fun json(): JSONObject = JSONObject().put("key", key).put("place", place).put("temperature", temperature).put("measuredAt", measuredAt)
    .put("days", JSONArray(days.map { JSONObject().put("date", it.date.toString()).put("min", it.min?.toPlainString()).put("max", it.max?.toPlainString())
      .put("sky", it.sky).put("rain", it.rain).put("at", it.at) }))

  companion object {
    const val FILE = "weather-cover.json"
    const val MAX_AGE = 12 * 3_600_000L

    /**
     * The cover's readings just taken for the place named [label], over what [previous] kept of the same one; null when
     * none is new. A failed or already kept reading is never saved again with a newer time.
     */
    fun of(key: String, label: String, current: InicioForecast, forecasts: List<InicioForecast>, now: Long, previous: CoverWeather? = null): CoverWeather? {
      fun InicioForecast.good() = reply?.takeIf { kept == null && error == null && it.source != WeatherSource.SAVED && it.place == label }
      val reading = current.good()?.takeIf { it.display?.headline != null }
      val days = forecasts.mapNotNull { state ->
        state.good()?.forecast?.let { Day(it.date, it.minCelsius, it.maxCelsius, it.description, it.rainPercent, now) }
      }
      if (reading == null && days.isEmpty()) return null
      val before = previous?.takeIf { it.key == key }
      val all = (days + before?.days.orEmpty()).distinctBy { it.date }.sortedByDescending { it.date }.take(2)
      return if (reading != null) CoverWeather(key, label, reading.display?.headline, reading.observedAtMillis ?: now, all)
        else CoverWeather(key, label, before?.temperature, before?.measuredAt ?: now, all)
    }

    fun read(json: JSONObject, key: String): CoverWeather? = runCatching {
      if (json.optString("key") != key) return null
      val days = json.getJSONArray("days")
      CoverWeather(key, json.getString("place"), json.optString("temperature").ifBlank { null }, json.getLong("measuredAt"),
        List(days.length()) { i ->
          val day = days.getJSONObject(i)
          Day(checkNotNull(ForecastDay.of(day.getString("date"))?.fixed), day.optString("min").toBigDecimalOrNull(), day.optString("max").toBigDecimalOrNull(),
            day.optString("sky").ifBlank { null }, if (day.has("rain")) day.getInt("rain") else null, day.getLong("at"))
        })
    }.getOrNull()

    fun load(store: WeatherLocationStore, key: String): CoverWeather? = store.get { read(it, key) }

    fun save(store: WeatherLocationStore, value: CoverWeather) {
      val next = value.json()
      if (store.get { it.toString() } == next.toString()) return
      store.update { old -> old.keys().asSequence().toList().forEach(old::remove); next.keys().forEach { old.put(it, next.get(it)) } }
    }

    /** «hace 20 min», «hace 3 h». */
    fun age(at: Long, now: Long): String = ((now - at) / 60_000L).coerceAtLeast(1).let { if (it < 60) "hace $it min" else "hace ${it / 60} h" }
  }
}

/**
 * When the cover asks its weather again (1.106.0). A good reading waits [interval]. A failure used to wait as much:
 * now it is asked again as soon as a validated network comes back, once per return, and when the network was fine and
 * the source failed, after 2, 5 and 10 minutes and then at the usual interval. The service's own cooldown still decides
 * whether the SMN is asked at all.
 */
internal class InicioRetry(private val interval: Long) {
  private var failures = 0

  /** How long to wait after a reading that [failed] with the network [online] or not. */
  fun after(failed: Boolean, online: Boolean): Long {
    if (!failed) { failures = 0; return interval }
    if (!online) return interval
    return DELAYS.getOrNull(failures++)?.coerceAtMost(interval) ?: interval
  }

  companion object {
    private val DELAYS = listOf(2, 5, 10).map { it * 60_000L }
  }
}

/**
 * Keeps one reading of the cover up to date until it is cancelled (Insto Main not visible). [latest] is what the cover
 * shows, which a card may have moved meanwhile; [back] counts the returns of a validated network and [pulls] the times
 * the person pulled Hoy down, which asks at once and past the caches.
 */
internal suspend fun keepReading(
  interval: Long, returning: Long, latest: () -> InicioForecast, online: () -> Boolean, back: StateFlow<Int>, pulls: StateFlow<Int>,
  now: () -> Long, ask: suspend (refresh: Boolean) -> InicioForecast,
) {
  val retry = InicioRetry(interval)
  var wait = returning
  var seen = back.value
  var pulled = pulls.value
  while (true) {
    var refresh = false
    while (true) {
      val state = latest()
      if (pulls.value != pulled) { refresh = true; break }
      if (back.value != seen) {
        seen = back.value
        if (state.error != null) break
      }
      val left = state.completedAt?.let { it + wait - now() } ?: 0
      if (left <= 0) break
      val woken = withTimeoutOrNull(left) { combine(back, pulls) { b, p -> b != seen || p != pulled }.first { it } } != null
      // A reading taken from the card meanwhile moves the next one.
      if (!woken && latest().error == null) wait = interval
    }
    // Counted before asking: a network that comes back while a request is failing is still a return.
    seen = back.value
    pulled = pulls.value
    val result = ask(refresh)
    wait = retry.after(result.error != null, online())
  }
}
