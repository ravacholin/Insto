package com.example.phone.weather

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import com.example.phone.InfoAnswer
import com.example.phone.PercentRange
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import com.example.phone.WeatherLocationCard
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.round

/** Coordinates and resolved targets stay here. Callers receive only a local display and the reading's time. */
internal class DeviceWeatherQueries(
  context: Context,
  private val smn: SmnWeatherService = SmnWeatherService.shared,
  private val clock: () -> Long = System::currentTimeMillis,
  private val policy: WeatherLocationPolicy = WeatherLocationPolicy(),
  fixResolver: WeatherFixResolver? = null,
  private val online: () -> Boolean = { context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null },
) : WeatherQueries {
  private val store by lazy { WeatherLocationStore(context) }
  private val android = AndroidWeatherLocation(context)
  private val fixes = fixResolver ?: WeatherFixResolver(policy, clock, SystemClock::elapsedRealtime, android::permitted, android::last, android::current)
  private val modes = Mutex()
  private val bundledStations by lazy {
    context.assets.open("smn-stations.tsv").bufferedReader().useLines { rows ->
      rows.filterNot { it.startsWith("#") }.map { row ->
        val (name, province, lat, lon) = row.split('\t')
        SmnStation(name, province, WeatherPoint(lat.toDouble(), lon.toDouble()))
      }.toList()
    }
  }

  private data class Target(
    val key: String,
    val label: String,
    val point: WeatherPoint? = null,
    val fix: WeatherFix? = null,
    val note: String? = null,
    val habitual: Boolean = false,
    val locality: SmnLocality? = null,
    val place: String? = null,
  )

  override fun supportsOffline() = true

  override fun needsLocationPermission(command: PhoneCommand.Platform) =
    command.action == PlatformAction.WEATHER_LOCATION &&
      command.argument in setOf("refresh", "adaptive", "travel") && !android.permitted()

  override suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply = answer(command, refresh = false)

  override suspend fun refresh(command: PhoneCommand.Platform): SmnWeatherReply = answer(command, refresh = true)

  private suspend fun answer(command: PhoneCommand.Platform, refresh: Boolean): SmnWeatherReply = withContext(Dispatchers.IO) {
    val control = command.action == PlatformAction.WEATHER_LOCATION
    val operation = command.argument.takeIf { control }
    val state = modes.withLock {
      val now = clock()
      val saved = store.get(JSONObject::modeState)
      val current = saved.effective(now)
      val next = when (operation) {
        "habitual" -> current.select(WeatherLocationMode.HABITUAL)
        "adaptive" -> current.select(WeatherLocationMode.ADAPTIVE)
        "travel" -> current.select(WeatherLocationMode.TRAVEL,
          travelDeadline(command.content, Calendar.getInstance().apply { timeInMillis = now }))
        "end" -> current.endTravel()
        else -> current
      }
      if (next != saved) store.update(next::writeTo)
      next
    }
    if (operation == "status") return@withContext status(state)
    if (operation == "save_home") {
      val name = requireNotNull(command.content)
      val selected = explicitTarget(name)?.takeIf { it.habitual || it.point != null } ?: return@withContext decorate(
        unavailable("No encontré esa localidad del SMN para guardarla como habitual."), state, home(),
      )
      store.update {
        it.put("homeName", name).put("homeLabel", selected.label).put("homePoint", selected.point?.json())
        it.put("homeLocalityId", selected.locality?.id)
      }
      return@withContext decorate(
        SmnWeatherReply("Guardé ${selected.label} como ubicación habitual.", true), state, selected,
      )
    }
    val query = if (control) PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE) else command
    val force = operation == "refresh"
    val target = when {
      query.content != null -> explicitTarget(query.content)
      state.mode == WeatherLocationMode.HABITUAL && !force -> home()
      else -> deviceTarget(force)
    } ?: return@withContext decorate(
      SmnWeatherReply("No pude identificar «${query.content}» como una localidad única del SMN. Probá agregar la provincia.", false),
      state, Target("unresolved", query.content.orEmpty()),
    )
    val result = when {
      !online() -> unavailable("Sin conexión para consultar el SMN.")
      target.habitual -> if (refresh) smn.refresh(query) else smn.answer(query)
      query.action == PlatformAction.WEATHER_RAIN -> rain(target, refresh)
      else -> temperature(target, state, query.argument == WeatherIntentParser.FEELS_LIKE, refresh)
    }
    val key = "${query.action.name}:${query.argument.orEmpty()}:${target.key}"
    if (result.observedAtMillis != null && result.display?.headline != null) saveReading(key, target, result)
    val reply = if (result.observedAtMillis == null) savedReading(key, target) ?: result else result
    val change = when (operation) {
      "habitual", "adaptive", "travel", "end" -> "Modo meteorológico: ${state.mode.label}."
      else -> null
    }
    val display = if (change == null) reply else reply.copy(
      text = "$change ${reply.text}", answered = true,
      display = reply.display ?: InfoAnswer.text("Clima", "$change ${reply.text}"),
    )
    decorate(display, state, target, force)
  }

  private fun defaultHome(note: String? = null) = Target("habitual", "Capital Federal", note = note, habitual = true)

  private fun home(note: String? = null): Target = store.get { json ->
    val name = json.optString("homeName", "capital federal")
    if (name == "capital federal") return@get defaultHome(note)
    val point = json.optJSONObject("homePoint")?.weatherPoint()
    val label = json.optString("homeLabel", name)
    val locality = json.optInt("homeLocalityId").takeIf { it > 0 }?.let { SmnLocality(it, label, "", point) }
    Target("habitual:$name", label, point, note = note, locality = locality, place = name)
  }

  private suspend fun deviceTarget(force: Boolean): Target {
    val resolution = fixes.resolve(force)
    val current = resolution.fix.takeIf { resolution.verified }
    val previous = store.get { json -> json.optJSONObject("fix")?.let { runCatching { it.weatherFix() }.getOrNull() } }
    val fix = current ?: listOfNotNull(resolution.fix, previous).maxByOrNull { it.time }
      ?: return home(if (android.permitted()) "Sin ubicación verificada del teléfono. Uso la ubicación habitual."
        else "Insto no tiene permiso de ubicación. Uso la ubicación habitual.")
    // Kilometre-scale positions are sufficient for selection and independent of Android's precise grant on disk.
    val rounded = fix.copy(point = fix.point.rounded())
    val nearby = bundledStations.minByOrNull { it.point.distanceTo(fix.point) }
      ?.takeIf { it.point.distanceTo(fix.point) <= policy.maxStationDistanceKm }
    val previousLabel = if (current == null && fix == previous) store.get { it.optString("locationLabel") } else ""
    val label = previousLabel.ifBlank {
      nearby?.let { "Zona de ${localityName(it)}" } ?: "Ubicación del teléfono"
    }
    if (current != null && rounded != previous) store.update {
      if (rounded.time >= (it.optJSONObject("fix")?.optLong("time") ?: 0L)) {
        it.put("fix", rounded.json()).put("locationLabel", label)
      }
    }
    val note = when {
      current != null -> null
      fix == previous -> "Ubicación actual sin verificar. Uso la última ubicación meteorológica guardada."
      else -> "Ubicación actual sin verificar. Uso la última ubicación conocida de Android."
    }
    return Target("device", label, fix.point, fix, note)
  }

  private suspend fun explicitTarget(name: String): Target? {
    if (name == "capital federal") return defaultHome().copy(key = "explicit:capital federal")
    val city = localityKey(name.substringBefore(',').trim())
    val province = name.substringAfter(',', "").trim()
    val local = bundledStations.filter {
      (localityKey(it) == city || PhoneCommandParser.normalize(it.name) == city) && matchesProvince(it.province, province)
    }
    val station = local.takeIf { candidates -> candidates.map { it.province }.distinct().size == 1 }
      ?.minByOrNull { if (it.key.endsWith("observatorio")) 0 else 1 }
    val locality = if (station == null) findLocality(city, province) else null
    val key = "explicit:$name"
    val saved = if (locality == null && station == null) store.get { it.optJSONObject("explicit") } else null
    return Target(key, locality?.name ?: station?.let(::localityName)
      ?: saved?.takeIf { it.optString("key") == key }?.optString("label") ?: return null,
      locality?.point ?: station?.point, locality = locality, place = name).also { target ->
      if (locality != null) {
        val value = JSONObject().put("key", key).put("label", target.label)
        if (store.get { it.optJSONObject("explicit")?.toString() } != value.toString())
          store.update { it.put("explicit", value) }
      }
    }
  }

  private fun matchesProvince(actual: String, expected: String) =
    expected.isEmpty() || provinceKey(actual) == provinceKey(expected)

  private fun provinceKey(name: String) = when (val key = PhoneCommandParser.normalize(name).removePrefix("provincia de ")) {
    "ciudad de buenos aires", "ciudad autonoma de buenos aires", "caba" -> "capital federal"
    else -> key
  }

  private fun localityKey(station: SmnStation) = localityKey(station.key.removeSuffix(" observatorio"))

  private fun localityKey(name: String): String = when (val key = PhoneCommandParser.normalize(name)) {
    "buenos aires", "aeroparque buenos aires" -> "capital federal"
    "tucuman" -> "san miguel de tucuman"
    "bariloche" -> "san carlos de bariloche"
    else -> key
  }

  private fun localityName(station: SmnStation): String =
    localityKey(station).split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } +
      station.province.takeIf { it.isNotEmpty() && PhoneCommandParser.normalize(it) != localityKey(station) }
        ?.lowercase()?.split(' ')?.joinToString(" ", prefix = ", ") { it.replaceFirstChar(Char::uppercase) }.orEmpty()

  private suspend fun findLocality(city: String, province: String): SmnLocality? =
    lookup { smn.localities(city) }?.filter {
      localityKey(it.name) == city &&
        matchesProvince(it.province, province)
    }?.distinctBy { it.id }?.singleOrNull()

  private suspend fun temperature(target: Target, state: WeatherModeState, feelsLike: Boolean, refresh: Boolean): SmnWeatherReply {
    val point = target.point ?: return unavailable("No pude verificar las coordenadas de esa localidad en el catálogo del SMN.")
    val rows = lookup { smn.observations(refresh) }
      ?: return unavailable("No pude descargar las observaciones del SMN.")
    val selected = observation(target, state, rows, point)
    if (selected == null) {
      val past = selectStation(bundledStations, point, rows, { it <= clock() }, policy.maxStationDistanceKm)?.second
        ?: return unavailable("No encontré una estación cercana con observaciones del SMN.")
      return historical(SmnWeatherText.temperatureAnswer(past, feelsLike), past.observedAtMillis, past.stationName)
    }
    val row = selected
    val display = SmnWeatherText.temperatureAnswer(row, feelsLike)
    return SmnWeatherReply(display.spoken, true, display, row.observedAtMillis, row.stationName)
  }

  private fun observation(target: Target, state: WeatherModeState, rows: List<SmnCurrentObservation>,
    point: WeatherPoint): SmnCurrentObservation? {
    val usePreviousStation = target.key == "device" && state.mode == WeatherLocationMode.TRAVEL
    val previous = if (usePreviousStation) store.get { it.optJSONObject("station") } else null
    val anchor = previous?.let { runCatching { it.weatherPoint() }.getOrNull() }
    val preferred = bundledStations.firstOrNull {
      previous?.optString("name") == it.name && anchor != null && point.distanceTo(anchor) < policy.stationMoveKm
    }
    val now = clock()
    val selected = selectStation(bundledStations, point, rows, { smn.isCurrentObservation(it, now) },
      policy.maxStationDistanceKm, preferred) ?: return null
    val (station, row) = selected
    if (target.key == "device" && target.note == null && preferred != station && target.fix != null) {
      store.update {
        val rounded = it.optJSONObject("fix")
        if (rounded?.optLong("time") == target.fix.time) {
          it.put("station", JSONObject(rounded.toString()).put("name", station.name).put("reportedName", row.stationName))
        }
      }
    }
    return row
  }

  private suspend fun rain(target: Target, refresh: Boolean): SmnWeatherReply {
    val locality = forecastLocality(target) ?: return unavailable("No pude identificar una localidad del SMN para el pronóstico.")
    val forecast = lookup { smn.forecast(locality.id, refresh) }
      ?: return unavailable("El SMN no devolvió el pronóstico para ${locality.name}.")
    val now = clock()
    if (!freshForecast(forecast, now)) return unavailable("El pronóstico recibido para ${locality.name} no está vigente.")
    val answer = SmnWeatherText.rainAnswer(forecast.locationName ?: locality.name, smn.window(forecast.periods, now), now)
    return SmnWeatherReply(answer.spoken, true, answer, forecast.updatedAtMillis)
  }

  private suspend fun forecastLocality(target: Target): SmnLocality? {
    target.locality?.let { return it }
    val point = target.point ?: return null
    if (target.key == "device") {
      val directory = lookup { smn.mapLocalities() }.orEmpty()
      val locality = directory.mapNotNull { entry -> entry.point?.let { entry to it.distanceTo(point) } }
        .minByOrNull { it.second }
      if (locality != null && locality.second <= policy.maxStationDistanceKm) return locality.first
    }
    val station = bundledStations.minByOrNull { it.point.distanceTo(point) }
      ?.takeIf { it.point.distanceTo(point) <= policy.maxStationDistanceKm } ?: return null
    val name = target.place?.substringBefore(',')?.trim()?.let(::localityKey) ?: localityKey(station)
    if (name == "capital federal") return SmnLocality(SmnWeatherService.DEFAULT_LOCATION_ID, "Capital Federal", "", station.point)
    val province = target.place?.substringAfter(',', "")?.trim()?.takeIf(String::isNotEmpty)
      ?: PhoneCommandParser.normalize(station.province)
    val locality = findLocality(name, province) ?: return null
    if (locality.point != null && point.distanceTo(locality.point) > policy.maxStationDistanceKm) return null
    return locality
  }

  private fun freshForecast(forecast: SmnForecast, now: Long) =
    now - forecast.updatedAtMillis in -15 * 60_000L..SmnWeatherService.MAX_FORECAST_AGE_MILLIS

  // Scheduled conditions may use an already-fresh Android fix. They never start a location request or use old data.
  private fun conditionTarget(state: WeatherModeState): Target? {
    if (state.mode == WeatherLocationMode.HABITUAL) return home()
    val fix = fixes.lastKnown()?.takeIf { clock() - it.time in 0..policy.maxFixAgeMillis } ?: return null
    return Target("device", "", fix.point)
  }

  override suspend fun currentTemperature(): java.math.BigDecimal? = withContext(Dispatchers.IO) {
    if (!online()) return@withContext null
    val state = store.get(JSONObject::modeState).effective(clock())
    val target = conditionTarget(state) ?: return@withContext null
    if (target.habitual) return@withContext smn.currentTemperature()
    val point = target.point ?: return@withContext null
    val rows = lookup { smn.observations() } ?: return@withContext null
    observation(target, state, rows, point)?.temperatureCelsius
  }

  override suspend fun rainChance(): PercentRange? = withContext(Dispatchers.IO) {
    if (!online()) return@withContext null
    val state = store.get(JSONObject::modeState).effective(clock())
    val target = conditionTarget(state) ?: return@withContext null
    if (target.habitual) return@withContext smn.rainChance()
    val locality = forecastLocality(target) ?: return@withContext null
    val forecast = lookup { smn.forecast(locality.id, refresh = false) } ?: return@withContext null
    val now = clock()
    if (!freshForecast(forecast, now)) return@withContext null
    smn.ranges(smn.window(forecast.periods, now))
  }

  private fun status(state: WeatherModeState): SmnWeatherReply {
    val last = store.get { json ->
      json.optJSONObject("fix")?.let { runCatching { it.weatherFix() }.getOrNull() }?.let { fix ->
        Target("device", json.optString("locationLabel", "Ubicación del teléfono"), fix = fix,
          note = "Última ubicación meteorológica guardada. Consultá el clima para verificarla.")
      }
    }
    val target = if (state.mode == WeatherLocationMode.HABITUAL) home()
      else last ?: home("Todavía no hay una ubicación meteorológica del teléfono.")
    val station = when {
      target.habitual -> SmnWeatherService.DEFAULT_STATION
      target.fix != null -> store.get { json ->
        json.optJSONObject("station")?.takeIf { it.weatherPoint().distanceTo(target.fix.point) < policy.stationMoveKm }
          ?.let { it.optString("reportedName", it.optString("name")) }
      }
      else -> null
    }
    return decorate(SmnWeatherReply("El modo meteorológico es ${state.mode.label}. Uso ${target.label}.", true,
      station = station), state, target)
  }

  private fun decorate(reply: SmnWeatherReply, state: WeatherModeState, target: Target, manual: Boolean = false): SmnWeatherReply {
    val now = clock()
    val fix = target.fix
    val location = target.label + (if (fix?.approximate == true) " · aproximada" else "") +
      (fix?.let { " · hace ${age(it.time, now)}" } ?: "")
    val mode = if (manual && state.mode == WeatherLocationMode.HABITUAL && !target.habitual)
      "Habitual · actualización puntual" else state.mode.label
    val observation = reply.observedAtMillis?.let {
      val label = if (reply.station != null) "Medición" else "Dato del tiempo"
      "$label de hace ${age(it, now)}"
    }
    val expires = state.expiresAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
    val text = listOfNotNull(target.note, reply.text).joinToString(" ")
    val display = (reply.display ?: InfoAnswer.text("Clima", reply.text)).copy(
      spoken = text,
      weatherLocation = WeatherLocationCard(mode, location, reply.station, observation, expires, target.note,
        target.key.takeIf { it.startsWith("explicit:") && reply.answered }?.substringAfter(':')),
    )
    return reply.copy(text = text, display = display)
  }

  private fun saveReading(key: String, target: Target, reply: SmnWeatherReply) {
    val display = reply.display ?: return
    val saved = JSONObject().put("time", reply.observedAtMillis).put("headline", display.headline)
      .put("caption", display.caption).put("source", display.source).put("station", reply.station)
    if (target.key == "device") saved.put("area", target.point?.rounded()?.json())
    if (store.get { it.optJSONObject("readings")?.optJSONObject(key)?.toString() } == saved.toString()) return
    store.update { json ->
      val cache = json.optJSONObject("readings") ?: JSONObject()
      if (cache.length() >= 12 && !cache.has(key)) cache.remove(cache.keys().asSequence().minByOrNull {
        cache.optJSONObject(it)?.optLong("time") ?: 0L
      })
      cache.put(key, saved)
      json.put("readings", cache)
    }
  }

  private fun savedReading(key: String, target: Target): SmnWeatherReply? = store.get { json ->
    val value = json.optJSONObject("readings")?.optJSONObject(key) ?: return@get null
    if (target.key == "device") {
      val area = value.optJSONObject("area")?.weatherPoint() ?: return@get null
      if (target.point == null || target.point.distanceTo(area) >= policy.stationMoveKm) return@get null
    }
    val station = value.optString("station").takeIf(String::isNotBlank)
    val display = InfoAnswer(InfoAnswer.Kind.TEXT, "Clima", value.getString("headline"),
      value.optString("caption").takeIf(String::isNotBlank),
      source = value.optString("source").takeIf(String::isNotBlank), spoken = "")
    historical(display, value.getLong("time"), station, saved = true)
  }

  private fun historical(display: InfoAnswer, time: Long, station: String?, saved: Boolean = false): SmnWeatherReply {
    val origin = if (saved) "Último dato guardado" else "Medición anterior del SMN"
    val text = listOfNotNull("$origin, de hace ${age(time, clock())}.",
      station ?: display.caption, display.headline, "La consulta actual no está disponible.").joinToString(" ")
    return SmnWeatherReply(text, true, InfoAnswer.text("Clima · dato anterior", text, display.source), time, station)
  }

  private fun WeatherPoint.rounded() = WeatherPoint(round(latitude * 100) / 100, round(longitude * 100) / 100)

  private fun unavailable(message: String) = SmnWeatherReply(message, false)

  private fun age(time: Long, now: Long): String {
    val minutes = (now - time).coerceAtLeast(0) / 60_000
    return when {
      minutes < 60 -> "$minutes min"
      minutes < 1440 -> "${minutes / 60} h ${minutes % 60} min"
      else -> "${minutes / 1440} d ${minutes / 60 % 24} h"
    }
  }

  private suspend fun <T> lookup(block: suspend () -> T): T? =
    if (!online()) null else try { block() } catch (_: SmnException) { null }

  companion object {
    @Volatile private var shared: DeviceWeatherQueries? = null

    fun of(context: Context): DeviceWeatherQueries = shared ?: synchronized(this) {
      shared ?: DeviceWeatherQueries(context.applicationContext).also { shared = it }
    }
  }
}
