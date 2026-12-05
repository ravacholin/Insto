package com.example.phone.weather

import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PlatformAction
import com.example.phone.PercentRange
import com.example.phone.WeatherConditions
import com.example.phone.WeatherIntentParser
import com.example.phone.WeatherReadings
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Answer for the floating surface. [answered] is false when the SMN could not be consulted. */
data class SmnWeatherReply(
  val text: String,
  val answered: Boolean,
  /** The same answer laid out for the panel (big number, detail, source); null for messages without data. */
  val display: com.example.phone.InfoAnswer? = null,
  val observedAtMillis: Long? = null,
  val station: String? = null,
)

/**
 * Boundary used by the view model; tests replace it. The structured readings of [WeatherReadings] (numbers, not the
 * reply text) are what Instinct's weather conditions use; a replacement that does not provide them reads as
 * unavailable, so a condition never runs on made-up data.
 */
fun interface WeatherQueries : WeatherReadings {
  suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply

  suspend fun refresh(command: PhoneCommand.Platform): SmnWeatherReply = answer(command)

  fun supportsOffline(): Boolean = false
  fun needsLocationPermission(command: PhoneCommand.Platform): Boolean = false
}

/**
 * On-demand SMN queries: no disk cache, no polling, no workers and nothing at startup.
 * Network and parsing run on [io]; concurrent identical requests share one download.
 */
class SmnWeatherService(
  transport: SmnTransport = OkHttpSmnTransport,
  private val clock: () -> Long = System::currentTimeMillis,
  io: CoroutineDispatcher = Dispatchers.IO,
  /** Station name exactly as it appears in `tiepre`. */
  val stationName: String = DEFAULT_STATION,
  /** `smn_id_interno` of «Capital Federal» in the SMN locality list. */
  val locationId: Int = DEFAULT_LOCATION_ID,
  /** Answers when the SMN is down or has no current data; null disables it. */
  private val fallback: WeatherFallback? = OpenMeteoFallback(transport),
) : WeatherQueries {
  private val cooldown = SmnCooldown(clock)
  private val openData = SmnOpenDataClient(transport, cooldown)
  private val forecasts = SmnForecastClient(transport, SmnTokenProvider(transport, cooldown, clock), cooldown)
  private val wantedStation = PhoneCommandParser.normalize(stationName)
  private val scope = CoroutineScope(SupervisorJob() + io)
  private val lock = Mutex()
  private val cache = HashMap<String, Pair<Any?, Long>>()
  private val inflight = HashMap<String, Deferred<Any?>>()

  override suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply = answer(command, refresh = false)

  override suspend fun refresh(command: PhoneCommand.Platform): SmnWeatherReply = answer(command, refresh = true)

  private suspend fun answer(command: PhoneCommand.Platform, refresh: Boolean): SmnWeatherReply = when (command.action) {
    PlatformAction.WEATHER_TEMPERATURE -> temperature(command.argument == WeatherIntentParser.FEELS_LIKE, refresh)
    PlatformAction.WEATHER_RAIN -> rain(refresh)
    else -> throw IllegalArgumentException("No es una consulta del SMN")
  }

  suspend fun temperature(feelsLikeOnly: Boolean, refresh: Boolean = false): SmnWeatherReply {
    val row = try {
      stationObservation(refresh)
    } catch (error: SmnException) {
      return backupTemperature(feelsLikeOnly, refresh) ?: SmnWeatherReply(SmnWeatherText.temperatureFailure, answered = false)
    } ?: return backupTemperature(feelsLikeOnly, refresh) ?: SmnWeatherReply(SmnWeatherText.missingStation(stationName), answered = false)
    val now = clock()
    return when {
      isCurrentObservation(row.observedAtMillis, now) -> {
        val backup = if (row.description == null && wantedStation == PhoneCommandParser.normalize(DEFAULT_STATION))
          backupObservation(refresh) else null
        val answer = SmnWeatherText.temperatureAnswer(row, feelsLikeOnly, backup)
        SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = row.observedAtMillis, station = row.stationName)
      }
      row.observedAtMillis > now -> backupTemperature(feelsLikeOnly, refresh)
        ?: SmnWeatherReply(SmnWeatherText.futureObservation(row.stationName), answered = false)
      else -> backupTemperature(feelsLikeOnly, refresh)
        ?: SmnWeatherReply(SmnWeatherText.staleObservation(row.stationName), answered = true)
    }
  }

  suspend fun rain(refresh: Boolean = false): SmnWeatherReply {
    val forecast = try {
      cached("forecast:$locationId", { it + FORECAST_TTL_MILLIS }, refresh) { forecasts.forecast(locationId) }
    } catch (error: SmnException) {
      return backupRain(refresh) ?: SmnWeatherReply(SmnWeatherText.rainFailure, answered = false)
    }
    val now = clock()
    val location = forecast.locationName ?: "la localidad $locationId del SMN"
    if (now - forecast.updatedAtMillis > MAX_FORECAST_AGE_MILLIS)
      return backupRain(refresh) ?: SmnWeatherReply(SmnWeatherText.staleForecast(location), answered = false)
    return SmnWeatherText.rainAnswer(location, window(forecast.periods, now), now).let { SmnWeatherReply(it.spoken, answered = true, display = it, observedAtMillis = forecast.updatedAtMillis) }
  }

  /**
   * The current temperature as a number: the SMN observation when it is fresh, else the fallback when fresh, else
   * null. Never the feels-like and never a forecast value.
   */
  override suspend fun currentTemperature(): BigDecimal? {
    val row = try { stationObservation() } catch (_: SmnException) { null }
    if (row != null && isCurrentObservation(row.observedAtMillis, clock())) return row.temperatureCelsius
    return backupObservation()?.temperatureCelsius
  }

  private suspend fun stationObservation(refresh: Boolean = false): SmnCurrentObservation? =
    observations(refresh).let { observations ->
      val rows = observations.filter { PhoneCommandParser.normalize(it.stationName) == wantedStation }
      val cutoff = clock() + FUTURE_TOLERANCE_MILLIS
      rows.filter { it.observedAtMillis <= cutoff }.maxByOrNull { it.observedAtMillis }
        ?: rows.maxByOrNull { it.observedAtMillis }
    }

  internal suspend fun observations(refresh: Boolean = false): List<SmnCurrentObservation> =
    cached("tiepre", ::observationExpiry, refresh) { openData.observations() }

  internal suspend fun mapLocalities(): List<SmnLocality> =
    cached("locality-map", { it + DIRECTORY_TTL_MILLIS }) {
      SmnDirectory.localities(forecasts.json("https://${SmnHosts.API}/v1/weather/location/zoom/2"), fromMap = true)
    }

  internal suspend fun localities(name: String): List<SmnLocality> =
    cached("localities:$name", { it + DIRECTORY_TTL_MILLIS }) {
      val encoded = java.net.URLEncoder.encode(name, "UTF-8")
      SmnDirectory.localities(forecasts.json("https://${SmnHosts.API}/v1/georef/location/search?name=$encoded"))
    }

  internal suspend fun forecast(id: Int, refresh: Boolean): SmnForecast =
    cached("forecast:$id", { it + FORECAST_TTL_MILLIS }, refresh) { forecasts.forecast(id) }

  internal fun isCurrentObservation(observedAt: Long, now: Long): Boolean =
    now in (observedAt - FUTURE_TOLERANCE_MILLIS)..(observedAt + MAX_OBSERVATION_AGE_MILLIS)

  /**
   * Precipitation probability over the same six-hour window as [rain], as the highest published block. A fresh SMN
   * forecast with a missing probability is unavailable (null), never zero; the fallback is used only when the SMN
   * does not answer, as for the reply.
   */
  override suspend fun rainChance(): PercentRange? {
    val forecast = try { cached("forecast:$locationId", { it + FORECAST_TTL_MILLIS }) { forecasts.forecast(locationId) } }
      catch (_: SmnException) { null }
    val now = clock()
    if (forecast != null && now - forecast.updatedAtMillis <= MAX_FORECAST_AGE_MILLIS) {
      return ranges(window(forecast.periods, now))
    }
    val weather = backup() ?: return null
    val highest = upcomingRain(weather, clock()).maxOfOrNull { it.second } ?: return null
    return PercentRange(highest, highest)
  }

  internal fun ranges(blocks: List<SmnRainPeriod>): PercentRange? {
    val ranges = blocks.map { when (val probability = it.probability) {
      is RainProbability.Range -> probability.min to probability.max
      is RainProbability.Exact -> probability.value to probability.value
      RainProbability.Missing -> return null
    } }
    if (ranges.isEmpty()) return null
    return PercentRange(ranges.maxOf { it.first }, ranges.maxOf { it.second })
  }

  private suspend fun backup(refresh: Boolean = false): FallbackWeather? {
    val source = fallback ?: return null
    return try {
      cached("fallback", { it + FALLBACK_TTL_MILLIS }, refresh) { source.weather() }
    } catch (_: SmnException) { null }
  }

  private suspend fun backupObservation(refresh: Boolean = false): FallbackWeather? = backup(refresh)
    ?.takeIf { isCurrentObservation(it.observedAtMillis, clock()) }

  private suspend fun backupTemperature(feelsLikeOnly: Boolean, refresh: Boolean): SmnWeatherReply? = backupObservation(refresh)
    ?.let { SmnWeatherText.fallbackTemperatureAnswer(it, feelsLikeOnly).let { answer -> SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = it.observedAtMillis) } }

  private suspend fun backupRain(refresh: Boolean): SmnWeatherReply? = backup(refresh)?.let { weather ->
    val upcoming = weather.copy(rain = upcomingRain(weather, clock()))
    SmnWeatherText.fallbackRainAnswer(upcoming).let { SmnWeatherReply(it.spoken, answered = true, display = it, observedAtMillis = weather.observedAtMillis) }
  }

  private fun upcomingRain(weather: FallbackWeather, now: Long): List<Pair<Long, Int>> =
    weather.rain.filter { (hour, percent) ->
      percent in 0..100 && hour + 3_600_000L > now && hour < now + RAIN_WINDOW_MILLIS
    }

  /** Published blocks overlapping [now, now + 6 h), in order, at most two. Finished blocks are dropped. */
  internal fun window(periods: List<SmnRainPeriod>, now: Long): List<SmnRainPeriod> =
    periods.filter { it.endMillis > now && it.startMillis < now + RAIN_WINDOW_MILLIS }
      .sortedBy { it.startMillis }.distinctBy { it.startMillis }.take(2)

  /** Five minutes, but never past the next full hour: a newer hourly file may be published then. */
  private fun observationExpiry(fetchedAt: Long): Long {
    val nextHour = smnCalendar(fetchedAt).apply {
      set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
      add(java.util.Calendar.HOUR_OF_DAY, 1)
    }.timeInMillis
    return minOf(fetchedAt + OBSERVATION_TTL_MILLIS, nextHour)
  }

  @Suppress("UNCHECKED_CAST")
  private suspend fun <T> cached(key: String, expiry: (Long) -> Long, refresh: Boolean = false, fetch: suspend () -> T): T {
    val pending = lock.withLock {
      if (refresh) cache.remove(key)
      else cache[key]?.let { (value, until) -> if (until > clock()) return value as T else cache.remove(key) }
      inflight[key] ?: scope.async {
        try {
          val value = fetch()
          lock.withLock {
            val now = clock()
            cache.entries.removeAll { it.value.second <= now }
            if (cache.size >= MAX_CACHE_ENTRIES) cache.remove(cache.minByOrNull { it.value.second }?.key)
            cache[key] = value to expiry(now)
          }
          value
        } finally {
          lock.withLock { inflight.remove(key) }
        }
      }.also { inflight[key] = it }
    }
    return pending.await() as T
  }

  /** Clears the in-memory cache; the cooldown is kept. */
  suspend fun clearCache() = lock.withLock { cache.clear() }

  companion object {
    const val DEFAULT_STATION = "Buenos Aires"
    const val DEFAULT_LOCATION_ID = 4864
    internal const val OBSERVATION_TTL_MILLIS = 5 * 60_000L
    internal const val FORECAST_TTL_MILLIS = 15 * 60_000L
    internal const val FALLBACK_TTL_MILLIS = 10 * 60_000L
    internal const val MAX_OBSERVATION_AGE_MILLIS = 3 * 60 * 60_000L
    internal const val MAX_FORECAST_AGE_MILLIS = 24 * 60 * 60_000L
    internal const val RAIN_WINDOW_MILLIS = WeatherConditions.RAIN_WINDOW_MILLIS
    private const val MAX_CACHE_ENTRIES = 64
    private const val DIRECTORY_TTL_MILLIS = 24 * 60 * 60_000L
    private const val FUTURE_TOLERANCE_MILLIS = 15 * 60_000L

    /** Process-wide, so the cache and the cooldown survive closing the floating panel. */
    val shared: SmnWeatherService by lazy { SmnWeatherService() }
  }
}
