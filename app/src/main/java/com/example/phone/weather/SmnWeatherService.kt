package com.example.phone.weather

import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PercentRange
import com.example.phone.WeatherConditions
import com.example.phone.WeatherReadings
import com.example.phone.nowcast.RainOutlook
import com.example.phone.nowcast.RainSight
import com.example.runCatchingCancellable
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import com.example.phone.InfoAnswer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What the time of a reply is (1.124.0). Asking just now never makes the data of just now. */
enum class WeatherTime(private val text: String) {
  /** A station measured it then. */
  MEASURED("Medición de hace %s"),
  /** A model's value for that time. */
  ESTIMATED("Estimación del modelo de hace %s"),
  /** The source made it then. */
  ISSUED("Pronóstico de hace %s"),
  /** It was downloaded then, and the source does not say how old it is. */
  QUERIED("Consultado hace %s; la fuente no informa la hora de su pronóstico"),
  ;
  fun said(age: String) = text.format(age)
}

/** Answer for the floating surface. [answered] is false when the SMN could not be consulted. */
data class SmnWeatherReply(
  val text: String,
  val answered: Boolean,
  /** The same answer laid out for the panel (big number, detail, source); null for messages without data. */
  val display: com.example.phone.InfoAnswer? = null,
  val observedAtMillis: Long? = null,
  val station: String? = null,
  /** Which source answered; null for replies that are not a weather reading (mode changes, status). */
  val source: WeatherSource? = null,
  /** The failure of the preferred source, when one failed before another answered (or none did). */
  val error: SmnErrorKind? = null,
  /** The day behind a forecast answer, as the source published it (1.46.0, the rain notice reads it); null otherwise. */
  val forecast: DayForecast? = null,
  /**
   * 1.50.0: short lines other cards repeat (the day's briefing): an SMN warning in force, «Lluvia probable desde ~16 h ·
   * 4 mm · Open-Meteo», gusts. Empty when there is nothing to add.
   */
  val notes: List<String> = emptyList(),
  /**
   * 1.65.0: the hours behind an hourly rain answer (Open-Meteo's, from the same cached download), so Inicio can draw
   * today's rain without asking again. Empty for every other answer.
   */
  val hours: List<OpenMeteoHour> = emptyList(),
  /** 1.105.0: the current reading behind a temperature answer, as published; [WeatherCard] and the cover draw it. */
  val reading: CurrentReading? = null,
  /** 1.105.0: the place asked, named the same way in every answer (never the station's or the forecast's own name). */
  val place: String? = null,
  /** 1.105.0: the rows a warning, Open-Meteo's hours and its gusts add to a rain or forecast answer. */
  val extras: List<InfoAnswer.Row> = emptyList(),
  /** 1.106.0: the days of a weekend answer; null where no source published that day. Empty for every other answer. */
  val weekend: List<Pair<SmnDate, DayForecast?>> = emptyList(),
  /** What [observedAtMillis] is (1.124.0); null when it goes without saying: a [station]'s measurement or a saved reading. */
  val time: WeatherTime? = null,
)

/** A current reading as published. [feelsCelsius] and [description] are null when the source gives none. */
data class CurrentReading(val celsius: BigDecimal, val feelsCelsius: BigDecimal?, val description: String?)

/**
 * Boundary used by the view model; tests replace it. The structured readings of [WeatherReadings] (numbers, not the
 * reply text) are what Instinct's weather conditions use; a replacement that does not provide them reads as
 * unavailable, so a condition never runs on made-up data.
 */
fun interface WeatherQueries : WeatherReadings {
  suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply

  suspend fun refresh(command: PhoneCommand.Platform): SmnWeatherReply = answer(command)

  /**
   * 1.105.0: what the panel shows for [command]. A general question (temperature, rain, forecast) gives the one weather
   * card ([WeatherCard]): first with what was asked and, if the rest of the day is still on its way, once more complete,
   * with the same sentence. Any other question gives its own answer, once.
   */
  fun cards(command: PhoneCommand.Platform, refresh: Boolean = false): Flow<SmnWeatherReply> =
    flow { emit(if (refresh) refresh(command) else answer(command)) }

  fun supportsOffline(): Boolean = false
  fun needsLocationPermission(command: PhoneCommand.Platform): Boolean = false
}

/**
 * Where a query applies, whatever chose it (saved locality, explicit place, the phone's position). [label] names it in
 * answers, [stationName] is the `tiepre` row to read (exactly as published), [localityId] the ws1 locality and [point]
 * the coordinates for the backups. Every place goes through the same path.
 */
data class WeatherPlace(
  val label: String,
  val point: WeatherPoint?,
  val stationName: String? = null,
  val localityId: Int? = null,
  /** 1.50.0: outside Argentina Open-Meteo is the main source; the SMN is neither asked nor named. */
  val abroad: Boolean = false,
  /** 1.105.0: [label] names it in every answer, whatever name the forecast's own locality has. */
  val own: Boolean = false,
)

/** Waits of the forecast query: ws1 is shown only if it answers within [officialMillis]; nothing after [totalMillis]. */
data class ForecastTiming(val officialMillis: Long = 2_500, val totalMillis: Long = 6_000)

/**
 * On-demand SMN queries: no disk cache, no polling, no workers and nothing at startup.
 * Network and parsing run on [io]; concurrent identical requests share one download.
 */
class SmnWeatherService(
  transport: SmnTransport = OkHttpSmnTransport,
  private val clock: () -> Long = System::currentTimeMillis,
  io: CoroutineDispatcher = Dispatchers.IO,
  /** Answers when the SMN is down or has no current data; null disables it. */
  private val fallback: WeatherFallback? = OpenMeteoFallback(transport),
  private val timing: ForecastTiming = ForecastTiming(),
) {
  private val cooldown = SmnCooldown(clock)
  private val openData = SmnOpenDataClient(transport, cooldown)
  private val forecasts = SmnForecastClient(transport, SmnTokenProvider(transport, cooldown, clock), cooldown)
  private val model = SmnModelForecastClient(transport, cooldown)
  private val geocoder = OpenMeteoGeocoder(transport)
  private val alertFeed = SmnAlertClient(transport, cooldown)
  private val scope = CoroutineScope(SupervisorJob() + io)
  private val lock = Mutex()
  private val cache = HashMap<String, Pair<Any?, Long>>()
  private val inflight = HashMap<String, Deferred<Any?>>()
  private class ForecastRequest(val result: Deferred<SmnForecast>, var readers: Int = 0)
  private val forecastsInFlight = HashMap<Int, ForecastRequest>()
  /**
   * 1.105.0: the last official forecast of each place and when it was downloaded. ws1 answers late now and then; without
   * this, the same day jumped between the SMN's numbers and the model's from one question to the next.
   */
  private val officialByPlace = java.util.concurrent.ConcurrentHashMap<String, Pair<SmnForecast, Long>>()

  suspend fun temperature(place: WeatherPlace, feelsLikeOnly: Boolean, refresh: Boolean = false): SmnWeatherReply {
    if (place.abroad) return backupTemperature(place, feelsLikeOnly, refresh, null, primary = true)
      ?: failure(SmnWeatherText.openMeteoFailure, SmnErrorKind.UNAVAILABLE)
    val station = place.stationName
      ?: return backupTemperature(place, feelsLikeOnly, refresh, null) ?: failure(SmnWeatherText.temperatureFailure, null)
    val row = try {
      stationObservation(station, refresh)
    } catch (error: SmnException) {
      return backupTemperature(place, feelsLikeOnly, refresh, error.kind) ?: failure(SmnWeatherText.temperatureFailure, error.kind)
    } ?: return backupTemperature(place, feelsLikeOnly, refresh, SmnErrorKind.UNAVAILABLE)
      ?: failure(SmnWeatherText.missingStation(station), SmnErrorKind.UNAVAILABLE)
    val now = clock()
    return when {
      isCurrentObservation(row.observedAtMillis, now) -> {
        val backup = if (row.description == null && place.point != null) backupObservation(place.point, refresh) else null
        val answer = SmnWeatherText.temperatureAnswer(row, feelsLikeOnly, backup)
        SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = row.observedAtMillis,
          station = row.stationName, source = WeatherSource.SMN, reading = CurrentReading(row.temperatureCelsius,
            (row.feelsLike as? FeelsLike.Value)?.celsius, row.description ?: backup?.description))
      }
      row.observedAtMillis > now -> backupTemperature(place, feelsLikeOnly, refresh, SmnErrorKind.MALFORMED)
        ?: failure(SmnWeatherText.futureObservation(row.stationName), SmnErrorKind.MALFORMED)
      else -> backupTemperature(place, feelsLikeOnly, refresh, SmnErrorKind.UNAVAILABLE)
        ?: SmnWeatherReply(SmnWeatherText.staleObservation(row.stationName), answered = true,
          source = WeatherSource.NONE, error = SmnErrorKind.UNAVAILABLE)
    }
  }

  suspend fun rain(place: WeatherPlace, refresh: Boolean = false): SmnWeatherReply {
    if (place.abroad) return backupRain(place, refresh, null, primary = true) ?: failure(SmnWeatherText.openMeteoFailure, SmnErrorKind.UNAVAILABLE)
    val id = place.localityId ?: return backupRain(place, refresh, null) ?: failure(SmnWeatherText.rainFailure, null)
    val forecast = try {
      forecast(id, refresh)
    } catch (error: SmnException) {
      // The same official forecast today's card keeps, so the rain does not change source on its own.
      officialByPlace[placeKey(place)]?.takeIf { (_, at) -> clock() - at <= OFFICIAL_KEPT_MILLIS }?.first
        ?: return backupRain(place, refresh, error.kind) ?: failure(SmnWeatherText.rainFailure, error.kind)
    }
    val now = clock()
    val location = if (place.own) place.label else forecast.locationName ?: "la localidad $id del SMN"
    if (!fresh(forecast, now))
      return backupRain(place, refresh, SmnErrorKind.UNAVAILABLE) ?: failure(SmnWeatherText.staleForecast(location), SmnErrorKind.UNAVAILABLE)
    return SmnWeatherText.rainAnswer(location, window(forecast.periods, now), now).let {
      SmnWeatherReply(it.spoken, answered = true, display = it, observedAtMillis = forecast.updatedAtMillis, source = WeatherSource.SMN, time = WeatherTime.ISSUED)
    }
  }

  /**
   * The forecast of one [day] (today, tomorrow or, 1.106.0, a date up to [ForecastDay.AHEAD] days ahead). ws1 and the model file are requested together (ws1 not at all while its cooldown
   * is active); ws1 is preferred if it answers within [ForecastTiming.officialMillis], else its request is cancelled
   * and the model is shown. Open-Meteo is asked only if neither covers the day. Nothing is waited for past
   * [ForecastTiming.totalMillis]. [catalog] maps model stations to coordinates.
   */
  internal suspend fun forecastDay(
    place: WeatherPlace,
    day: ForecastDay,
    catalog: List<SmnStation>,
    refresh: Boolean = false,
    /** Finds the ws1 locality when [place] has none; it runs inside the ws1 request and its time limit. */
    resolveLocality: (suspend () -> Int?)? = null,
  ): SmnWeatherReply {
    val started = System.nanoTime()
    fun remaining() = (timing.totalMillis - (System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)
    val now = clock()
    val date = day.date(now)
    val errors = LinkedHashMap<WeatherSource, SmnErrorKind>()
    val blocked = cooldown.active(SmnHosts.API) ?: cooldown.active(SmnHosts.PORTAL)
    val official = if (place.abroad || place.localityId == null && resolveLocality == null) null
      else if (blocked != null) { errors[WeatherSource.SMN] = blocked; null }
      // In the service scope, so cancelling it never waits for a transport that is slow to stop.
      else scope.async {
        // Cancelación: se conserva como falla. Es lo último del trabajo; relanzarla cancelaría a quien solo lo espera.
        runCatching {
          val id = place.localityId ?: resolveLocality?.invoke()
            ?: throw SmnException(SmnErrorKind.UNAVAILABLE, "Sin localidad del SMN para el pronóstico.")
          forecast(id, refresh).also { officialByPlace[placeKey(place)] = it to clock() }
        }
      }
    // Cancelación: como falla, por lo mismo.
    val modelFile = if (place.abroad) null else scope.async { runCatching { modelForecast(refresh) } }
    try {
      var chosen: DayForecast? = null
      if (official != null) {
        val result = withTimeoutOrNull(timing.officialMillis.coerceAtMost(remaining())) { official.await() }
        if (result == null) {
          official.cancel()
          errors[WeatherSource.SMN] = SmnErrorKind.TIMEOUT
        } else {
          result.exceptionOrNull()?.let { errors[WeatherSource.SMN] = kindOf(it) }
          chosen = result.getOrNull()?.let { officialDay(it, place, date, now) }
          if (chosen == null && result.isSuccess) errors[WeatherSource.SMN] = SmnErrorKind.UNAVAILABLE
        }
      }
      if (chosen == null && !place.abroad) chosen = officialByPlace[placeKey(place)]
        ?.takeIf { (_, at) -> now - at <= OFFICIAL_KEPT_MILLIS }?.let { officialDay(it.first, place, date, now) }
      if (chosen == null && modelFile != null) {
        val result = withTimeoutOrNull(remaining()) { modelFile.await() }
        if (result == null) errors[WeatherSource.SMN_MODEL] = SmnErrorKind.TIMEOUT
        else result.exceptionOrNull()?.let { errors[WeatherSource.SMN_MODEL] = kindOf(it) }
        chosen = result?.getOrNull()?.let { modelDay(it, place, catalog, date, now) }
        if (chosen == null && result?.isSuccess == true) errors[WeatherSource.SMN_MODEL] = SmnErrorKind.UNAVAILABLE
      }
      if (chosen == null && place.point != null && fallback != null) {
        val result = withTimeoutOrNull(remaining()) {
          runCatchingCancellable { daily(place.point, refresh) }
        }
        if (result == null) errors[WeatherSource.OPEN_METEO] = SmnErrorKind.TIMEOUT
        else result.exceptionOrNull()?.let { errors[WeatherSource.OPEN_METEO] = kindOf(it) }
        // 1.50.0: «today» is the place's own date (Open-Meteo's offset), not Buenos Aires's.
        val days = result?.getOrNull()
        val local = days?.firstOrNull()?.utcOffsetSeconds?.let { day.date(now, PlaceClock(it)) } ?: date
        chosen = days?.firstOrNull { it.date == local }?.let { openMeteo ->
          DayForecast(local, WeatherSource.OPEN_METEO, place.label,
            minCelsius = openMeteo.minCelsius, maxCelsius = openMeteo.maxCelsius, description = openMeteo.description,
            rainPercent = openMeteo.rainPercent, issuedAtMillis = openMeteo.fetchedAtMillis.takeIf { it > 0 } ?: now, primary = place.abroad)
        }?.takeIf { it.minCelsius != null || it.maxCelsius != null || it.rainPercent != null }
      }
      val error = errors.values.firstOrNull()
      val shown = chosen ?: return failure(SmnWeatherText.forecastFailure(day), error ?: SmnErrorKind.UNAVAILABLE)
      val answer = SmnWeatherText.forecastAnswer(shown, day, now)
      return SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = shown.issuedAtMillis,
        source = shown.source, error = error.takeIf { shown.source != WeatherSource.SMN && !place.abroad }, forecast = shown, time = shown.time)
    } finally {
      official?.cancel()
      modelFile?.cancel()
    }
  }

  // ---- 1.50.0: rain hour by hour, SMN warnings and wind ----------------------------------------------------------

  /** Open-Meteo's hours at [point]: the same request and the same cache entry as the backup reading. */
  suspend fun hourly(point: WeatherPoint, refresh: Boolean = false): FallbackWeather? = backupResult(point, refresh).getOrNull()

  /**
   * «¿A qué hora empieza a llover?» and the rest of [HourlyAsk] but the warnings. Open-Meteo, always named. 1.111.0: the
   * start and the end also ask [minutes], Rainbow's next four hours, at the same time ([RainOutlook]); null when it has
   * nothing to say. [named]: a place said by name.
   */
  suspend fun hourlyRain(place: WeatherPlace, ask: HourlyAsk, refresh: Boolean = false, named: Boolean = false,
    /** What the start and the end were answered with (1.126.0), to answer again without asking anyone. */
    keep: (RainMoment) -> Unit = {},
    minutes: (suspend () -> RainOutlook.Minutes?)? = null): SmnWeatherReply {
    val point = place.point ?: return failure(SmnWeatherText.noCoordinates(place.label), null)
    if (ask == HourlyAsk.Start || ask == HourlyAsk.Stop) return rainMoment(place, point, ask == HourlyAsk.Stop, refresh, named, keep, minutes)
    val result = backupResult(point, refresh)
    val weather = result.getOrElse { return failure(SmnWeatherText.openMeteoFailure, kindOf(it)) }
    val answer = HourlyRain.answer(ask, weather, place.label, clock())
    return SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = weather.fetchedAtMillis,
      source = WeatherSource.OPEN_METEO, hours = weather.hours, time = WeatherTime.QUERIED)
  }

  private suspend fun rainMoment(place: WeatherPlace, point: WeatherPoint, stop: Boolean, refresh: Boolean, named: Boolean, keep: (RainMoment) -> Unit,
    minutes: (suspend () -> RainOutlook.Minutes?)?): SmnWeatherReply = coroutineScope {
    val started = System.nanoTime()
    val hours = async { backupResult(point, refresh) }
    val near = minutes?.let { runCatchingCancellable { it() }.getOrNull() }
    val ahead = near?.let { RainOutlook.read(it.slots, clock()) }
    // With Rainbow's answer in hand, a slow Open-Meteo is not waited for longer than a forecast is.
    val result = if (ahead == null) hours.await() else {
      val left = (timing.totalMillis - (System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)
      withTimeoutOrNull(left) { hours.await() } ?: Result.failure(SmnException(SmnErrorKind.TIMEOUT, "Open-Meteo tardó demasiado."))
    }
    hours.cancel()
    val weather = result.getOrNull()
    val now = clock()
    val days = if (weather == null || !RainOutlook.needsDays(ahead, weather, now)) null
      else withTimeoutOrNull(EXTRAS_MILLIS) { runCatchingCancellable { daily(point, refresh) }.getOrNull() }
    RainMoment(place, stop, named, near, weather, days, result.exceptionOrNull()?.let(::kindOf)).also(keep).reply(now)
  }

  /** What «¿Cuándo llueve?» and «¿Cuándo para?» are answered with. [near]: Rainbow's minutes; null when it did not answer. */
  inner class RainMoment(private val place: WeatherPlace, private val stop: Boolean, private val named: Boolean, val near: RainOutlook.Minutes?,
    private val weather: FallbackWeather?, private val days: List<OpenMeteoDay>?, private val error: SmnErrorKind?) {
    /** Open-Meteo's chance of rain, by the start of each hour. */
    val hourly: Map<Long, Int> get() = weather?.hours.orEmpty().mapNotNull { hour -> hour.probability?.let { hour.atMillis to it } }.toMap()

    /** The answer at [now]. [minutes]: [near], as the radar leaves it; [sight]: that radar, for when there is no [near]. */
    fun reply(now: Long, minutes: RainOutlook.Minutes? = near, sight: RainSight? = null): SmnWeatherReply {
      val ahead = minutes?.let { RainOutlook.read(it.slots, now) }
      // Abroad, only Open-Meteo says what time it is there.
      if (weather == null && (ahead == null || place.abroad)) {
        val alone = sight?.takeUnless { place.abroad }?.let { RainOutlook.byRadar(stop, it, place.label, now) } ?: return failure(SmnWeatherText.openMeteoFailure, error)
        return SmnWeatherReply(alone.spoken, answered = true, display = alone)
      }
      val answer = if (ahead != null) RainOutlook.answer(stop, minutes, ahead, weather, days, place.label, named, now)
        else RainOutlook.answer(stop, weather!!, days, place.label, now, sight)
      return SmnWeatherReply(answer.spoken, answered = true, display = answer,
        // Rainbow says from when its data is; when it does not, and for Open-Meteo, there is only when it was asked.
        observedAtMillis = if (ahead != null) minutes.snapshot?.times(1_000) ?: minutes.fetchedAt else weather!!.fetchedAtMillis,
        source = WeatherSource.OPEN_METEO.takeIf { weather != null }, hours = weather?.hours.orEmpty(),
        time = if (ahead != null && minutes.snapshot != null) WeatherTime.ISSUED else WeatherTime.QUERIED)
    }
  }

  private suspend fun daily(point: WeatherPoint, refresh: Boolean): List<OpenMeteoDay>? =
    cached("daily:${pointKey(point)}", { it + FALLBACK_TTL_MILLIS }, refresh) { fallback?.daily(point)?.let { days -> clock().let { now -> days.map { it.copy(fetchedAtMillis = now) } } } }

  /** The SMN warnings in force at [point]; a failure stays a failure, never «none». Cached ten minutes. */
  suspend fun alerts(point: WeatherPoint, refresh: Boolean = false): AlertCheck = try {
    AlertCheck.Checked(SmnAlerts.active(cached("smn-alerts", { it + ALERTS_TTL_MILLIS }, refresh) { alertFeed.alerts() }, point, clock()))
  } catch (error: CancellationException) {
    throw error
  } catch (error: Exception) {
    AlertCheck.Failed(kindOf(error))
  }

  /**
   * «¿Hay alerta?» / «¿Hay tormentas?». The SMN's warnings decide; for storms Open-Meteo may add its thunderstorm hours,
   * which never replace or contradict a warning. Abroad there are no official warnings to ask.
   */
  suspend fun alertReply(place: WeatherPlace, storms: Boolean, refresh: Boolean = false): SmnWeatherReply {
    val point = place.point ?: return failure(SmnWeatherText.noCoordinates(place.label), null)
    val now = clock()
    val model = if (storms) backupResult(point, refresh).getOrNull()?.let { SmnWeatherText.stormHours(it, now) } else null
    val check = if (place.abroad) null else alerts(point, refresh)
    val active = (check as? AlertCheck.Checked)?.active.orEmpty()
    val (official, source) = when (check) {
      null -> SmnAlertText.ABROAD to (if (model != null) WeatherSource.OPEN_METEO else WeatherSource.NONE)
      is AlertCheck.Failed -> SmnAlertText.FAILED to (if (model != null) WeatherSource.OPEN_METEO else WeatherSource.NONE)
      is AlertCheck.Checked -> (if (active.isEmpty()) SmnAlertText.none(place.label) else SmnAlertText.active(active, place.label)) to WeatherSource.SMN
    }
    // A warning in force is never followed by a model saying there will be no storm.
    val extra = model?.takeIf { active.isEmpty() || it.second }?.first
    val text = listOfNotNull(official, extra).joinToString(" ")
    val rows = active.map { InfoAnswer.Row("Aviso", it.event.replaceFirstChar(Char::uppercase),
      listOfNotNull("emitido a las ${SmnWeatherText.clock(it.issuedAtMillis)}", it.areas).joinToString(" · ")) } +
      listOfNotNull(extra?.let { InfoAnswer.Row("Open-Meteo", it) })
    val display = InfoAnswer(InfoAnswer.Kind.TEXT, if (storms) "¿Hay tormentas?" else "Alertas del SMN",
      if (active.isNotEmpty()) "Aviso vigente" else null, "en ${place.label}",
      rows.ifEmpty { listOf(InfoAnswer.Row(null, official)) },
      if (place.abroad) "Open-Meteo" else "SMN · avisos a corto plazo" + (if (extra != null) " · Open-Meteo (modelo)" else ""), text,
      weatherCondition = if (active.isNotEmpty() || model?.second == true) InfoAnswer.WeatherCondition.THUNDERSTORM else null)
    return SmnWeatherReply(text, answered = check !is AlertCheck.Failed || extra != null, display = display,
      observedAtMillis = null, source = source, error = (check as? AlertCheck.Failed)?.kind)
  }

  /**
   * What the rain and forecast cards add (1.50.0): the SMN warnings in force (Argentina only), Open-Meteo's rain hour
   * by hour and its gusts over [from, until). Each part waits at most [EXTRAS_MILLIS]; whatever does not arrive is
   * left out, never replaced by «none».
   */
  suspend fun extras(place: WeatherPlace, from: Long, until: Long, rain: Boolean, gusts: Boolean): Extras = coroutineScope {
    val point = place.point ?: return@coroutineScope Extras()
    val warnings = if (place.abroad) null else async { withTimeoutOrNull(EXTRAS_MILLIS) { alerts(point) } }
    val hours = if (fallback == null) null else async { withTimeoutOrNull(EXTRAS_MILLIS) { hourly(point) } }
    val active = (warnings?.await() as? AlertCheck.Checked)?.active.orEmpty()
    val weather = hours?.await()
    val now = clock()
    val local = PlaceClock(weather?.utcOffsetSeconds)
    Extras(active,
      weather?.takeIf { rain }?.let { HourlyRain.summary(it, maxOf(now, from), until, today = from <= now) },
      weather?.takeIf { gusts }?.let { HourlyRain.gusts(it.hours, maxOf(now, from), until, now, local) })
  }

  data class Extras(val alerts: List<SmnAlert> = emptyList(), val rain: String? = null, val gusts: String? = null)

  private fun placeKey(place: WeatherPlace) = "${place.label}@${place.point?.let(::pointKey)}"

  private fun officialDay(forecast: SmnForecast, place: WeatherPlace, date: SmnDate, now: Long): DayForecast? {
    if (!fresh(forecast, now)) return null
    val day = forecast.days.firstOrNull { it.date == date } ?: return null
    val slots = day.slots.filter { slot -> date.atHour(slot.period.endHour)?.let { it > now } ?: false }.map { slot ->
      DaySlot(slot.period, slot.temperatureCelsius, slot.temperatureCelsius, slot.description, slot.probability,
        note = listOfNotNull(slot.wind?.let { "Viento $it" }, slot.humidity?.let { "humedad $it %" })
          .joinToString(" · ").takeIf(String::isNotEmpty))
    }
    if (day.minCelsius == null && day.maxCelsius == null && slots.none { it.minCelsius != null }) return null
    // The sky of the part of the day that is current (today) or the afternoon (tomorrow), else the first published one.
    val sky = slots.firstOrNull { it.description != null && it.period == SmnPeriod.AFTERNOON && date != SmnDate.of(now) }?.description
      ?: slots.firstOrNull { it.description != null }?.description
    return DayForecast(date, WeatherSource.SMN, if (place.own) place.label else forecast.locationName ?: place.label,
      minCelsius = day.minCelsius, maxCelsius = day.maxCelsius, description = sky,
      slots = slots, issuedAtMillis = forecast.updatedAtMillis)
  }

  private fun modelDay(forecast: SmnModelForecast, place: WeatherPlace, catalog: List<SmnStation>, date: SmnDate, now: Long): DayForecast? {
    val point = place.point ?: return null
    val issued = forecast.issuedAtMillis
    if (issued != null && now - issued > MAX_MODEL_AGE_MILLIS) return null
    val (name, station) = SmnModelForecastParser.nearest(forecast, catalog, point, MAX_MODEL_STATION_KM) ?: return null
    val samples = forecast.stations[name] ?: return null
    // The file's last day may be cut short: a few hours are not that day's minimum and maximum.
    if (date > ForecastDay.TOMORROW.date(now) && samples.count { SmnDate.of(it.atMillis) == date } < FULL_DAY_SAMPLES) return null
    return SmnModelForecastParser.day(samples, date, now, place.label, issued ?: now)?.copy(station = displayName(station.name))
  }

  private fun displayName(name: String) = name.lowercase(java.util.Locale.ROOT).split(' ')
    .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

  private fun kindOf(error: Throwable): SmnErrorKind = when (error) {
    is SmnException -> error.kind
    is CancellationException -> SmnErrorKind.TIMEOUT
    else -> SmnErrorKind.NETWORK
  }

  private fun failure(text: String, error: SmnErrorKind?) =
    SmnWeatherReply(text, answered = false, source = WeatherSource.NONE, error = error)

  /** The current temperature at [place]: the SMN row when fresh, else the backup when fresh, else null. Never a forecast. */
  suspend fun currentTemperature(place: WeatherPlace): BigDecimal? {
    val row = place.stationName?.let { station -> try { stationObservation(station) } catch (_: SmnException) { null } }
    if (row != null && isCurrentObservation(row.observedAtMillis, clock())) return row.temperatureCelsius
    return place.point?.let { backupObservation(it) }?.temperatureCelsius
  }

  /**
   * Precipitation probability over the same six-hour window as [rain], as the highest published block. A fresh SMN
   * forecast with a missing probability is unavailable (null), never zero; the fallback is used only when the SMN
   * does not answer, as for the reply.
   */
  suspend fun rainChance(place: WeatherPlace): PercentRange? {
    val forecast = place.localityId?.let { id -> try { forecast(id, refresh = false) } catch (_: SmnException) { null } }
    val now = clock()
    if (forecast != null && fresh(forecast, now)) return ranges(window(forecast.periods, now))
    val weather = place.point?.let { backup(it) } ?: return null
    val highest = upcomingRain(weather, clock()).maxOfOrNull { it.second } ?: return null
    return PercentRange(highest, highest)
  }

  private suspend fun stationObservation(station: String, refresh: Boolean = false): SmnCurrentObservation? {
    val wanted = PhoneCommandParser.normalize(station)
    return observations(refresh).let { observations ->
      val rows = observations.filter { PhoneCommandParser.normalize(it.stationName) == wanted }
      val cutoff = clock() + FUTURE_TOLERANCE_MILLIS
      rows.filter { it.observedAtMillis <= cutoff }.maxByOrNull { it.observedAtMillis }
        ?: rows.maxByOrNull { it.observedAtMillis }
    }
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

  /** 1.106.0: Open-Meteo's places with that name, for a city the SMN does not have. */
  internal suspend fun cities(name: String, country: String?): List<WeatherCity> =
    cached("cities:$name|${country.orEmpty()}", { it + DIRECTORY_TTL_MILLIS }) { geocoder.search(name, country) }

  /**
   * A locality response contains several days. Inicio, the pill and overlapping refreshes share one download.
   * A caller can stop waiting independently. The last reader leaving cancels the transport.
   */
  internal suspend fun forecast(id: Int, refresh: Boolean): SmnForecast {
    val key = "forecast:$id"
    val request = lock.withLock {
      forecastsInFlight.getOrPut(id) {
        if (refresh) cache.remove(key) else cachedValue<SmnForecast>(key)?.let { return it }
        ForecastRequest(scope.async(start = CoroutineStart.LAZY) {
          val value = forecasts.forecast(id)
          lock.withLock { store(key, value, clock() + FORECAST_TTL_MILLIS) }
          value
        })
      }.also { it.readers++ }
    }
    try {
      return request.result.await()
    } finally {
      withContext(NonCancellable) {
        lock.withLock {
          if (--request.readers == 0) {
            forecastsInFlight.remove(id)
            request.result.cancel()
          }
        }
      }
    }
  }

  /** `pron5d`: one file for every station, kept in memory for 30 minutes. */
  internal suspend fun modelForecast(refresh: Boolean = false): SmnModelForecast =
    cached("pron5d", { it + MODEL_TTL_MILLIS }, refresh) { model.forecast() }

  /** An `updated` older than 24 hours is not reported. */
  private fun fresh(forecast: SmnForecast, now: Long) = now - forecast.updatedAtMillis <= MAX_FORECAST_AGE_MILLIS

  internal fun isCurrentObservation(observedAt: Long, now: Long): Boolean =
    now in (observedAt - FUTURE_TOLERANCE_MILLIS)..(observedAt + MAX_OBSERVATION_AGE_MILLIS)

  internal fun ranges(blocks: List<SmnRainPeriod>): PercentRange? {
    val ranges = blocks.map { when (val probability = it.probability) {
      is RainProbability.Range -> probability.min to probability.max
      is RainProbability.Exact -> probability.value to probability.value
      RainProbability.Missing -> return null
    } }
    if (ranges.isEmpty()) return null
    return PercentRange(ranges.maxOf { it.first }, ranges.maxOf { it.second })
  }

  private fun pointKey(point: WeatherPoint) = "%.2f,%.2f".format(java.util.Locale.ROOT, point.latitude, point.longitude)

  private suspend fun backup(point: WeatherPoint, refresh: Boolean = false, maxAge: Long = HOURLY_TTL_MILLIS): FallbackWeather? =
    backupResult(point, refresh, maxAge).getOrNull()

  /**
   * One Open-Meteo request per point serves the current reading and the hours (1.50.0). The entry is kept for
   * [HOURLY_TTL_MILLIS]; a current reading asks again once it is older than [maxAge] ([FALLBACK_TTL_MILLIS]).
   */
  private suspend fun backupResult(point: WeatherPoint, refresh: Boolean = false, maxAge: Long = HOURLY_TTL_MILLIS): Result<FallbackWeather> {
    val source = fallback ?: return Result.failure(SmnException(SmnErrorKind.UNAVAILABLE, "Sin fuente de respaldo."))
    val key = "fallback:${pointKey(point)}"
    suspend fun load(again: Boolean) = cached(key, { it + HOURLY_TTL_MILLIS }, again) { source.weather(point).copy(fetchedAtMillis = clock()) }
    return try {
      val value = load(refresh)
      Result.success(if (!refresh && clock() - value.fetchedAtMillis > maxAge) load(true) else value)
    } catch (error: SmnException) { Result.failure(error) }
  }

  private suspend fun backupObservation(point: WeatherPoint, refresh: Boolean = false): FallbackWeather? =
    backup(point, refresh, FALLBACK_TTL_MILLIS)?.takeIf { isCurrentObservation(it.observedAtMillis, clock()) }

  private suspend fun backupTemperature(place: WeatherPlace, feelsLikeOnly: Boolean, refresh: Boolean, error: SmnErrorKind?,
    primary: Boolean = false): SmnWeatherReply? =
    place.point?.let { backupObservation(it, refresh) }?.let {
      SmnWeatherText.fallbackTemperatureAnswer(it, feelsLikeOnly, place.label, primary).let { answer ->
        SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = it.observedAtMillis,
          source = WeatherSource.OPEN_METEO, error = error,
          reading = CurrentReading(it.temperatureCelsius, it.feelsLikeCelsius, it.description), time = WeatherTime.ESTIMATED)
      }
    }

  private suspend fun backupRain(place: WeatherPlace, refresh: Boolean, error: SmnErrorKind?, primary: Boolean = false): SmnWeatherReply? =
    place.point?.let { backup(it, refresh) }?.let { weather ->
      val upcoming = weather.copy(rain = upcomingRain(weather, clock()))
      SmnWeatherText.fallbackRainAnswer(upcoming, place.label, primary).let {
        SmnWeatherReply(it.spoken, answered = true, display = it, observedAtMillis = weather.fetchedAtMillis.takeIf { at -> at > 0 } ?: weather.observedAtMillis,
          source = WeatherSource.OPEN_METEO, error = error, time = WeatherTime.QUERIED)
      }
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
  private fun <T> cachedValue(key: String): T? {
    val (value, until) = cache[key] ?: return null
    if (until > clock()) return value as T
    cache.remove(key)
    return null
  }

  private fun store(key: String, value: Any?, until: Long) {
    val now = clock()
    cache.entries.removeAll { it.value.second <= now }
    if (cache.size >= MAX_CACHE_ENTRIES) cache.remove(cache.minByOrNull { it.value.second }?.key)
    cache[key] = value to until
  }

  @Suppress("UNCHECKED_CAST")
  private suspend fun <T> cached(key: String, expiry: (Long) -> Long, refresh: Boolean = false, fetch: suspend () -> T): T {
    val pending = lock.withLock {
      if (refresh) cache.remove(key) else cachedValue<T>(key)?.let { return it }
      inflight[key] ?: scope.async {
        try {
          val value = fetch()
          lock.withLock { store(key, value, expiry(clock())) }
          value
        } finally {
          lock.withLock { inflight.remove(key) }
        }
      }.also { inflight[key] = it }
    }
    return pending.await() as T
  }

  companion object {
    internal const val OBSERVATION_TTL_MILLIS = 5 * 60_000L
    internal const val FORECAST_TTL_MILLIS = 15 * 60_000L
    internal const val FALLBACK_TTL_MILLIS = 10 * 60_000L
    /** 1.50.0: Open-Meteo's hours, under the same per-point key. */
    internal const val HOURLY_TTL_MILLIS = 30 * 60_000L
    /** 1.50.0: the SMN's short-term warnings change by the hour. */
    internal const val ALERTS_TTL_MILLIS = 10 * 60_000L
    internal const val EXTRAS_MILLIS = 2_500L
    internal const val MODEL_TTL_MILLIS = 30 * 60_000L
    internal const val MAX_OBSERVATION_AGE_MILLIS = 3 * 60 * 60_000L
    internal const val MAX_FORECAST_AGE_MILLIS = 24 * 60 * 60_000L
    /** The model file is daily; one older than two days is not shown. */
    internal const val MAX_MODEL_AGE_MILLIS = 48 * 60 * 60_000L
    internal const val MAX_MODEL_STATION_KM = 150.0
    /** Of the eight three-hour samples of a day, how many make it a whole one. */
    private const val FULL_DAY_SAMPLES = 7
    internal const val RAIN_WINDOW_MILLIS = WeatherConditions.RAIN_WINDOW_MILLIS
    /** 1.105.0: how long an official forecast is preferred to the model while ws1 does not answer (it is issued twice a day). */
    internal const val OFFICIAL_KEPT_MILLIS = 6 * 60 * 60_000L
    private const val MAX_CACHE_ENTRIES = 64
    private const val DIRECTORY_TTL_MILLIS = 24 * 60 * 60_000L
    private const val FUTURE_TOLERANCE_MILLIS = 15 * 60_000L

    /** Process-wide, so the cache and the cooldown survive closing the floating panel. */
    val shared: SmnWeatherService by lazy { SmnWeatherService() }
  }
}
