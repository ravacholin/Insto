package com.example.phone.weather

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import com.example.phone.InfoAnswer
import com.example.phone.PercentRange
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PlatformAction
import com.example.phone.WeatherDays
import com.example.phone.WeatherIntentParser
import com.example.phone.WeatherLocationCard
import com.example.phone.nowcast.NowcastRules
import com.example.phone.nowcast.NowcastState
import com.example.phone.nowcast.RadarAsk
import com.example.phone.nowcast.RainNowcastScheduler
import com.example.phone.nowcast.RainOutlook
import com.example.phone.nowcast.RainSighted
import com.example.phone.nowcast.StationRain
import com.example.runCatchingCancellable
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.math.round

/**
 * Resolves where a weather query applies (the saved locality, an explicit one or the phone's position) and answers it
 * through one path for every place: the same sources, backups and texts. Capital Federal is only the initial value
 * of the saved locality. Callers receive a local display, the reading's time and which source answered.
 */
internal class DeviceWeatherQueries(
  context: Context,
  private val smn: SmnWeatherService = SmnWeatherService.shared,
  private val clock: () -> Long = System::currentTimeMillis,
  private val policy: WeatherLocationPolicy = WeatherLocationPolicy(),
  fixResolver: WeatherFixResolver? = null,
  /** 1.111.0: Rainbow's next hours at a point, for «¿Cuándo llueve?»; whether it is the person's own place, and whether the rain notice was tapped (1.112.0). */
  private val minutes: suspend (WeatherPoint, own: Boolean, tapped: Boolean, refresh: Boolean) -> RainOutlook.Minutes? =
    { point, own, tapped, refresh -> RainNowcastScheduler.minutes(context, point, own, tapped, refresh) },
  /** 1.124.0: begins to look for the radar around a point, at the same time as the rest; the card waits for it, and the answer does not. */
  private val radar: (WeatherPoint) -> Unit = { RainNowcastScheduler.seek(context, it) },
  /** 1.126.0: an answer already given, with the radar as it is now or, with [wait], once it was looked for. */
  private val sighted: suspend (WeatherPoint, RainOutlook.Minutes?, Map<Long, Int>, wait: Boolean) -> RainSighted? =
    { point, minutes, hourly, wait -> RainNowcastScheduler.sighted(context, point, minutes, hourly, wait) },
  /** 1.118.0: where a rain notice was given for, while it is kept. */
  private val noticeOf: (Long) -> NowcastState.Notified? = { RainNowcastScheduler.notified(context, it) },
  private val online: () -> Boolean = { context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null },
) : WeatherQueries {
  private val store by lazy { WeatherLocationStore(context) }
  private val android = AndroidWeatherLocation(context)
  private val fixes = fixResolver ?: WeatherFixResolver(policy, clock, SystemClock::elapsedRealtime, android::permitted, android::last, android::current)
  private val modes = Mutex()
  private val devicePlace = Mutex()
  /** Open-Meteo's zone per point: a failed request must not send the same foreign place back to the SMN. */
  private val zones = java.util.concurrent.ConcurrentHashMap<WeatherPoint, String>()
  private val locationChanges = MutableStateFlow(0L)
  val locationUpdates = locationChanges.asStateFlow()

  /**
   * 1.105.0: every current reading of the person's own place, with the question it answers, whoever asked it (the card,
   * Insto Main, «Mi día»). The cover follows them, so it never shows an older number than the card just did.
   */
  private val readings = MutableSharedFlow<Pair<PhoneCommand.Platform, SmnWeatherReply>>(extraBufferCapacity = 16,
    onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val answers = readings.asSharedFlow()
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
    val locality: SmnLocality? = null,
    val place: String? = null,
    /** 1.106.0: the ISO country of a named city found by Open-Meteo; null for the phone's position and the SMN's places. */
    val country: String? = null,
    /** 1.111.0: where the phone really is, when it was verified; [point] is the saved one the cards share. */
    val exact: WeatherPoint? = null,
  ) {
    val device get() = key == "device"
    val foreign get() = country != null && country != WeatherCities.ARGENTINA
  }

  override fun supportsOffline() = true

  override fun needsLocationPermission(command: PhoneCommand.Platform) =
    command.action == PlatformAction.WEATHER_LOCATION &&
      command.argument in setOf("refresh", "adaptive", "travel") && !android.permitted()

  override suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply = answer(command, refresh = false)

  override suspend fun refresh(command: PhoneCommand.Platform): SmnWeatherReply = answer(command, refresh = true)

  /**
   * Today's and tomorrow's card. The day's readings are asked together and share the service's downloads and caches. The
   * first card waits for what was asked and the current temperature; the rest completes it when it arrives. Another
   * day's card (1.106.0) waits only for that day.
   */
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  override fun cards(command: PhoneCommand.Platform, refresh: Boolean): Flow<SmnWeatherReply> = flow {
    val control = command.action == PlatformAction.WEATHER_LOCATION
    if (!control && !WeatherCard.covers(command)) {
      rainCards(command, refresh)
      return@flow
    }
    // A change of mode or «actualizar ubicación» answers with the temperature of the place it leaves in use.
    val changed = if (control) answer(command, refresh) else null
    if (changed != null && changed.reading == null) {
      emit(changed)
      return@flow
    }
    // A location order's content is a duration or a day, never a place.
    val place = command.content.takeUnless { control }
    val otherDay = command.action == PlatformAction.WEATHER_FORECAST && command.argument != WeatherIntentParser.TODAY
    coroutineScope {
      fun part(asked: PhoneCommand.Platform, again: Boolean = refresh) = async { runCatchingCancellable { answer(asked, again) }.getOrNull() }
      val temperature = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, content = place)
      val todays = WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY, place)
      val tomorrows = WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW, place)
      val now = if (control) null else part(temperature)
      val today = part(todays)
      // Another day's card has no row for tomorrow.
      val tomorrow = if (otherDay && command != tomorrows) null else part(tomorrows)
      val asked = when (command) {
        temperature -> now
        todays -> today
        tomorrows -> tomorrow
        else -> if (control) null else part(command)
      }
      val reply = changed ?: asked?.await() ?: unavailable("No pude consultar el clima. Probá de nuevo en unos minutos.")
      if (!otherDay) now?.await()
      suspend fun rest() {
        now?.await()
        today.await()
        tomorrow?.await()
      }
      val whole = !otherDay && withTimeoutOrNull(CARD_GRACE_MILLIS) { rest() } != null
      fun <T> kotlinx.coroutines.Deferred<T>.arrived(): T? = takeIf { it.isCompleted }?.getCompleted()
      val early = WeatherCard.Parts(changed ?: now?.arrived(), today.arrived(), tomorrow?.arrived())
      emit(WeatherCard.build(command, reply, early))
      if (!WeatherCard.usable(reply)) {
        listOf(now, today, tomorrow).forEach { it?.cancel() }
        return@coroutineScope
      }
      if (!whole) rest()
      // The rain is asked apart only when today's forecast does not carry it, from what the service already has.
      val rain = if (otherDay || !WeatherCard.needsRain(today.await())) null
        else part(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, content = place), again = false).await()
      val complete = WeatherCard.Parts(changed ?: now?.await(), today.await(), tomorrow?.await(), rain)
      if (complete != early) emit(WeatherCard.build(command, reply, complete))
    }
  }

  /** What an answer about the start or the end of the rain needs to be completed: where, with what, and how its card is dressed. */
  private class Sighting(val point: WeatherPoint, val moment: SmnWeatherService.RainMoment, val dress: (SmnWeatherReply) -> SmnWeatherReply)

  /**
   * «¿Cuándo llueve?» and «¿Cuándo para?» (1.126.0): first what there is, without waiting for the radar; then the same card with what the radar
   * says, if it changes anything; and once more without it when its image is too old. Nobody else is asked again. Without any other source, the
   * radar is waited for, because there is nothing to show before it. The rest of the questions have one answer.
   */
  private suspend fun FlowCollector<SmnWeatherReply>.rainCards(command: PhoneCommand.Platform, refresh: Boolean) {
    var sighting: Sighting? = null
    val first = answer(command, refresh) { sighting = it }
    val rain = sighting ?: return emit(first)
    if (first.answered) emit(first)
    var said = RainSighted(0L, rain.moment.near, null)
    suspend fun again(wait: Boolean): RainSighted? = runCatchingCancellable { sighted(rain.point, rain.moment.near, rain.moment.hourly, wait) }.getOrNull()
      ?.takeIf { next -> (next.minutes != said.minutes || rain.moment.near == null && next.sight != said.sight).also { said = next } }
    var seen = again(wait = true)
    var shown = first.answered
    while (true) {
      if (seen != null) rain.moment.reply(seen.at, seen.minutes, seen.sight).takeIf { it.answered || shown }?.let { emit(rain.dress(it)); shown = true }
      if (!shown) return emit(first)
      val ends = said.sight?.endsAt ?: return
      delay((ends - clock()).coerceAtLeast(SIGHT_LEAST_MILLIS))
      seen = again(wait = false)
    }
  }

  private suspend fun answer(command: PhoneCommand.Platform, refresh: Boolean, sighting: (Sighting) -> Unit = {}): SmnWeatherReply = withContext(Dispatchers.IO) {
    val control = command.action == PlatformAction.WEATHER_LOCATION
    val operation = command.argument.takeIf { control }
    var switched = false
    val state = modes.withLock {
      val now = clock()
      val saved = store.get(JSONObject::modeState)
      val current = saved.effective(now)
      val next = when (operation) {
        "habitual" -> current.select(WeatherLocationMode.HABITUAL)
        // 1.105.0: in Habitual it used to read the phone's position for that card alone: the card said one place and the
        // cover another. Asking for the phone's position now follows it everywhere, until «Habitual» is chosen again.
        "refresh" -> if (current.mode == WeatherLocationMode.HABITUAL && fixes.allowed()) current.select(WeatherLocationMode.ADAPTIVE) else current
        "adaptive" -> current.select(WeatherLocationMode.ADAPTIVE)
        "travel" -> current.select(WeatherLocationMode.TRAVEL,
          travelDeadline(command.content, Calendar.getInstance().apply { timeInMillis = now }))
        "end" -> current.endTravel()
        else -> current
      }
      switched = next.mode != current.mode
      if (next != saved) {
        store.update(next::writeTo)
        locationChanges.update { it + 1 }
      }
      next
    }
    if (operation == "status") return@withContext status(state)
    if (operation == "save_home") {
      val selected = storeHome(requireNotNull(command.content)) ?: return@withContext decorate(
        unavailable("No encontré esa localidad del SMN para guardarla como habitual. Tiene que ser de Argentina."), state, home(),
      )
      return@withContext decorate(
        SmnWeatherReply("Guardé ${selected.label} como ubicación habitual.", true), state, selected,
      )
    }
    val query = if (control) PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE) else command
    val force = operation == "refresh"
    val here = query.action == PlatformAction.WEATHER_RAIN && WeatherIntentParser.rainHere(query.argument)
    val target = when {
      query.content != null -> when (val named = named(query.content)) {
        is Named.Place -> named.target
        is Named.Unknown -> return@withContext decorate(SmnWeatherReply(named.message, false, error = named.error), state,
          Target("unresolved", query.content))
      }
      // From the rain notice: where it was given for, whatever the mode.
      here -> noticeTarget(WeatherIntentParser.rainNotice(query.argument),
        deviceTarget(force, keep = state.mode != WeatherLocationMode.HABITUAL).takeIf { it.exact != null })
      state.mode == WeatherLocationMode.HABITUAL -> home()
      else -> deviceTarget(force)
    }
    val location = locationChanges.value
    val day = ForecastDay.of(query.argument).takeIf { query.action == PlatformAction.WEATHER_FORECAST }
    // 1.50.0: rain hour by hour and the SMN warnings, by the argument of the rain query.
    val ask = HourlyAsk.of(query.argument).takeIf { query.action == PlatformAction.WEATHER_RAIN }
    val online = online()
    val abroad = online && abroad(target)
    val asked = day?.fixed
    // Which day is «today» depends on the place: in Tokyo it may already be tomorrow.
    val places = PlaceClock(if (abroad && target.point != null && day != null) smn.hourly(target.point)?.utcOffsetSeconds else null)
    val today = ForecastDay.TODAY.date(clock(), places)
    val lastDay = places.let { it.date(it.midnight(clock(), ForecastDay.AHEAD) + 12 * 3_600_000L) }
    val result = when {
      !online -> unavailable("Sin conexión para consultar el clima.", SmnErrorKind.NETWORK)
      ask == HourlyAsk.Alerts || ask == HourlyAsk.Storms -> smn.alertReply(place(target, abroad), ask == HourlyAsk.Storms, refresh)
      ask != null -> {
        // The radar, only around the person's own place or the one of the notice.
        val around = (target.exact ?: target.point).takeIf { query.content == null && (ask == HourlyAsk.Start || ask == HourlyAsk.Stop) }
        val askedAt = clock()
        around?.let(radar)
        // The same one in every version of the card: its picture is not begun again.
        val picture = around?.let { RadarAsk(it, askedAt) }
        fun drawn(reply: SmnWeatherReply) = reply.copy(display = reply.display?.copy(radar = picture))
        drawn(smn.hourlyRain(place(target, abroad), ask, refresh, named = query.content != null,
          keep = { moment -> around?.let { sighting(Sighting(it, moment) { reply -> decorate(drawn(reply), state, target) }) } }) {
          (target.exact ?: target.point)?.let { minutes(it, query.content == null, here, refresh) }
        })
      }
      // A command kept from another day (the history, «otra vez»).
      asked != null && asked !in today..lastDay ->
        unavailable(if (asked < today) "Ese día ya pasó. ${WeatherIntentParser.FORECAST_SCOPE}" else WeatherDays.TOO_FAR)
      day == ForecastDay.WEEKEND -> weekend(target, refresh, abroad)
      day != null -> withExtras(forecast(target, day, refresh, abroad), target, abroad, day)
      query.action == PlatformAction.WEATHER_RAIN -> withExtras(rain(target, refresh, abroad), target, abroad, null)
      else -> temperature(target, state, query.argument == WeatherIntentParser.FEELS_LIKE, refresh, abroad)
    }
    // A forecast is saved per date: tomorrow's saved forecast is never shown as today's. Hourly answers and warnings
    // are never saved: an old one could show a rain already past or a warning no longer in force.
    val key = "${query.action.name}:${day?.date(clock(), places) ?: query.argument.orEmpty()}:${target.key}"
    if (ask == null && result.observedAtMillis != null && result.display?.headline != null) saveReading(key, target, result)
    val reply = if (ask == null && result.observedAtMillis == null) savedReading(key, target)?.copy(error = result.error) ?: result else result
    recordSource(query, reply)
    val change = when (operation) {
      "habitual", "adaptive", "travel", "end" -> "Modo meteorológico: ${state.mode.label}."
      "refresh" -> "Modo meteorológico: ${state.mode.label}.".takeIf { switched }
      else -> null
    }
    val display = if (change == null) reply else reply.copy(
      text = "$change ${reply.text}", answered = true,
      display = reply.display ?: InfoAnswer.text("Clima", "$change ${reply.text}"),
    )
    decorate(display, state, target).also {
      // Only the person's own place, and only if it is still the same one.
      if (query.content == null && !here && WeatherCard.usable(it) && location == locationChanges.value) readings.tryEmit(query to it)
    }
  }

  /**
   * For Ajustes and the voice order: resolves [name] («córdoba, córdoba») like an explicit place (station catalog,
   * then the SMN localities) and saves it as the habitual locality. Returns the resolved name, or null.
   */
  suspend fun saveHome(name: String): String? = storeHome(name)?.label

  private suspend fun storeHome(name: String): Target? = withContext(Dispatchers.IO) {
    if (name == WeatherIntentParser.HOME) return@withContext null
    val selected = explicitTarget(name, localities(name))?.takeIf { it.point != null || it.locality != null } ?: return@withContext null
    store.update {
      it.put("homeName", name).put("homeLabel", selected.label).put("homePoint", selected.point?.json())
      it.put("homeLocalityId", selected.locality?.id)
    }
    // 1.105.0: Insto Main kept the previous city until its next reading.
    locationChanges.update { it + 1 }
    selected
  }

  /** For Ajustes: the current mode (after any expired Viaje) and the saved locality's name. No network. */
  fun settings(): Pair<WeatherLocationMode, String> =
    store.get(JSONObject::modeState).effective(clock()).mode to home().label

  /** 1.107.0: the saved locality's name and coordinates, for «Lluvia inminente» without the phone's position. No network. */
  fun homePlace(): Pair<String, WeatherPoint>? = home().let { home -> home.point?.let { home.label to it } }

  /**
   * 1.112.0: whether it rained at the SMN station nearest to [point], for the measurements of «Lluvia inminente», from the
   * same file and cache as the temperature. Null: none near, or its description says nothing of the rain. Throws when the
   * SMN does not answer.
   */
  suspend fun stationRain(point: WeatherPoint): StationRain? =
    selectStation(bundledStations, point, smn.observations(), { true }, StationRain.REACH_KM)
      ?.let { (station, row) -> StationRain.wet(row.description)?.let { StationRain(row.observedAtMillis, it, kotlin.math.round(station.point.distanceTo(point)).toInt()) } }

  /**
   * 1.106.0: what the cover's kept reading depends on (the mode, the habitual locality and the phone's last weather
   * place) and that place's name, as the answers write it. From what is saved: neither a location request nor network.
   */
  fun coverPlace(): Pair<String, String> {
    val mode = store.get(JSONObject::modeState).effective(clock()).mode
    val home = home()
    val fix = if (mode == WeatherLocationMode.HABITUAL) null else store.get { json ->
      json.optJSONObject("fix")?.let { fix -> "${fix.optDouble("lat")},${fix.optDouble("lon")}" to PlaceNames.written(json.optString("locationLabel")) } }
    return "${mode.name}|${home.key}|${fix?.first.orEmpty()}" to (fix?.second ?: home.label)
  }

  /** For Ajustes: changes the mode without a weather query. Viaje stays on until it is turned off. */
  suspend fun setMode(mode: WeatherLocationMode) = withContext(Dispatchers.IO) {
    modes.withLock {
      val saved = store.get(JSONObject::modeState)
      val next = saved.effective(clock()).select(mode)
      if (next != saved) {
        store.update(next::writeTo)
        locationChanges.update { it + 1 }
      }
    }
  }

  /** The last weather answer's source and failure, for the Centro de salud. Counts go to [LocalCounters]. */
  private fun recordSource(query: PhoneCommand.Platform, reply: SmnWeatherReply) {
    val source = reply.source ?: return
    com.example.phone.LocalCounters.add(WeatherSourceLog.counter(source))
    val last = WeatherSourceLog.Last(source, reply.error, WeatherSourceLog.action(query), clock())
    store.update { it.put(WeatherSourceLog.KEY, last.json()) }
  }

  /**
   * The saved locality. Before anything was saved it is Capital Federal, resolved from the station catalog like any
   * other place (no special path). A locality saved by an earlier version without coordinates is resolved again.
   */
  private fun home(note: String? = null): Target = store.get { json ->
    val name = json.optString("homeName").takeIf(String::isNotBlank) ?: return@get null
    val point = json.optJSONObject("homePoint")?.weatherPoint()
    val label = PlaceNames.written(json.optString("homeLabel", name))
    val locality = json.optInt("homeLocalityId").takeIf { it > 0 }?.let { SmnLocality(it, label, "", point) }
    if (point == null && locality == null) return@get null
    Target("habitual:$name", label, point, note = note, locality = locality, place = name)
  } ?: store.get { it.optString("homeName").takeIf(String::isNotBlank) }?.let { catalogTarget(it) }
      ?.copy(key = "habitual:" + store.get { it.optString("homeName") }, note = note)
    ?: catalogTarget(INITIAL_HOME)!!.copy(key = "habitual:$INITIAL_HOME", note = note)

  /**
   * The phone's place, one for every reading (1.105.0): the position, its name and the point the sources are asked for
   * are the saved ones until the phone moves [WeatherLocationPolicy.placeMoveKm] away. Then they change together and
   * Insto Main asks everything again ([locationUpdates]). Before, each reading resolved and named its own. Without
   * [keep] nothing is saved: a question in Habitual does not change the place of the others.
   */
  private suspend fun deviceTarget(force: Boolean, keep: Boolean = true): Target = devicePlace.withLock {
    val resolution = fixes.resolve(force)
    val current = resolution.fix.takeIf { resolution.verified }
    val previous = store.get { json -> json.optJSONObject("fix")?.let { runCatching { it.weatherFix() }.getOrNull() } }
    val fix = current ?: listOfNotNull(resolution.fix, previous).maxByOrNull { it.time }
      ?: return@withLock home(if (android.permitted()) "Sin ubicación verificada del teléfono. Uso la ubicación habitual."
        else "Insto no tiene permiso de ubicación. Uso la ubicación habitual.")
    val moved = previous == null || previous.point.distanceTo(fix.point) >= policy.placeMoveKm
    // Kilometre-scale positions are sufficient for selection and independent of Android's precise grant on disk.
    val anchor = fix.copy(point = if (moved) fix.point.rounded() else previous!!.point)
    val saved = if (moved) "" else store.get { it.optString("locationLabel") }.orEmpty()
    val label = saved.takeIf(String::isNotBlank)?.let(PlaceNames::written)
      ?: bundledStations.minByOrNull { it.point.distanceTo(anchor.point) }
        ?.takeIf { it.point.distanceTo(anchor.point) <= policy.maxStationDistanceKm }?.let { "Zona de ${localityName(it)}" }
      ?: "Ubicación del teléfono"
    if (keep && anchor != previous) store.update { it.put("fix", anchor.json()).put("locationLabel", label) }
    if (keep && moved) locationChanges.update { it + 1 }
    val note = when {
      current != null -> null
      fix == previous -> "Ubicación actual sin verificar. Uso la última ubicación meteorológica guardada."
      else -> "Ubicación actual sin verificar. Uso la última ubicación conocida de Android."
    }
    Target("device", label, anchor.point, anchor, note, exact = resolution.position)
  }

  /**
   * 1.118.0: the place of the rain notice [id], also when the phone is already somewhere else, and then it says so. When
   * it is not kept any more, where the phone is, and that is said too. [now]: where the phone is, when it could be verified.
   */
  private fun noticeTarget(id: Long?, now: Target?): Target {
    val current = now ?: home()
    val given = (id ?: return current).let(noticeOf) ?: return current.copy(note = listOfNotNull(current.note, NOTICE_FORGOTTEN).joinToString(" "))
    if (now?.exact != null && now.exact.distanceTo(given.point) <= NowcastRules.CONFIRM_KM) return now
    val home = home().takeIf { given.home && it.point != null && it.point.distanceTo(given.point) <= NowcastRules.CONFIRM_KM }
    val note = if (now == null) NOTICE_PLACE else NOTICE_ELSEWHERE
    if (home != null) return home.copy(note = note)
    val label = bundledStations.minByOrNull { it.point.distanceTo(given.point) }?.takeIf { it.point.distanceTo(given.point) <= policy.maxStationDistanceKm }
      ?.let { "Zona de ${localityName(it)}" } ?: "el lugar del aviso"
    return Target("notice", label, given.point, note = note, exact = given.point)
  }

  /** A place in the bundled station catalog only: never a network request. */
  private fun catalogStation(name: String): SmnStation? {
    val city = localityKey(name.substringBefore(',').trim())
    val province = name.substringAfter(',', "").trim()
    val local = bundledStations.filter {
      (localityKey(it) == city || PhoneCommandParser.normalize(it.name) == city) && matchesProvince(it.province, province)
    }
    // The observatory first, then a city station over an airport one (Buenos Aires over Aeroparque).
    return local.takeIf { candidates -> candidates.map { it.province }.distinct().size == 1 }
      ?.minByOrNull { when {
        it.key.endsWith("observatorio") -> 0
        PhoneCommandParser.normalize(it.name).split(' ').none { word -> word.startsWith("aero") } -> 1
        else -> 2
      } }
  }

  private fun catalogTarget(name: String): Target? =
    catalogStation(name)?.let { Target("explicit:$name", localityName(it), it.point, place = name) }

  /** 1.106.0: what a place said by name turned out to be. */
  private sealed interface Named {
    class Place(val target: Target) : Named
    class Unknown(val message: String, val error: SmnErrorKind? = null) : Named
  }

  /**
   * 1.106.0: the SMN's places first, as always; a name it does not have is looked for abroad, once: the city found is
   * kept with its coordinates. «Córdoba» is Argentina's and «Córdoba, España» never is.
   */
  private suspend fun named(name: String): Named {
    // «En casa», in any mode, is the saved locality.
    if (name == WeatherIntentParser.HOME) return Named.Place(home())
    val said = WeatherCities.said(name)
    // «Rosario, Argentina» says no province.
    val local = if (said.country == WeatherCities.ARGENTINA) said.city else name
    val matches = if (said.abroad) emptyList() else localities(local)
    if (!said.abroad) {
      explicitTarget(local, matches)?.let { return Named.Place(it) }
      if (matches.orEmpty().size > 1)
        return Named.Unknown("No pude identificar «${PlaceNames.written(name)}» como una localidad única del SMN. Probá agregar la provincia.")
    }
    savedCity(name)?.let { return Named.Place(it) }
    if (!online()) return Named.Unknown("No hay conexión para buscar «${PlaceNames.written(name)}».", SmnErrorKind.NETWORK)
    return try {
      var asked = said
      var pick = city(asked)
      if (pick == WeatherCities.Pick.None && said.country == null && said.region == null) WeatherCities.withoutComma(name)?.let {
        asked = it
        pick = city(it)
      }
      when (val found = pick) {
        is WeatherCities.Pick.One -> {
          val target = Target("explicit:$name", found.city.label, found.city.point, place = name, country = found.city.countryCode)
          // Without the SMN's answer this may be one of its places: not kept, so it is asked again.
          if (matches != null) saveCity(name, target)
          Named.Place(target)
        }
        is WeatherCities.Pick.Several -> Named.Unknown(if (found.sameCountry)
          "Hay más de una ciudad llamada ${found.example.name} en ${found.example.country}. Decime también la provincia o el estado" +
            (found.example.region?.let { ", por ejemplo «${found.example.name}, ${it.substringAfter(" de ")}»" } ?: "") + "."
          else "Hay más de una ciudad llamada ${found.example.name}. Decime también el país, por ejemplo «${found.example.name}, ${found.example.country}».")
        WeatherCities.Pick.None -> Named.Unknown(if (WeatherCities.country(asked.city) != null && asked.country == null)
          "Decime una ciudad de ${WeatherCities.countryName(WeatherCities.country(asked.city)!!)}."
          else "No encontré «${PlaceNames.written(name)}». Fijate cómo se escribe o agregá la provincia o el país.")
      }
    } catch (error: SmnException) {
      if (error.kind == SmnErrorKind.NETWORK) Named.Unknown("No hay conexión para buscar «${PlaceNames.written(name)}».", error.kind)
      else Named.Unknown("No pude buscar «${PlaceNames.written(name)}» en este momento. Probá de nuevo en unos minutos.", error.kind)
    }
  }

  private suspend fun city(said: WeatherCities.Said): WeatherCities.Pick =
    WeatherCities.pick(said, smn.cities(WeatherCities.query(said), said.country))

  private fun savedCity(name: String): Target? = store.get { json ->
    json.optJSONObject("cities")?.optJSONObject(name)?.let {
      Target("explicit:$name", it.optString("label"), it.weatherPoint(), place = name, country = it.optString("country"))
    }
  }

  private fun saveCity(name: String, target: Target) = store.update { json ->
    val cities = json.optJSONObject("cities") ?: JSONObject()
    if (cities.length() >= MAX_CITIES) cities.keys().asSequence().minByOrNull { cities.optJSONObject(it)?.optLong("time") ?: 0L }?.let(cities::remove)
    cities.put(name, target.point!!.json().put("label", target.label).put("country", target.country).put("time", clock()))
    json.put("cities", cities)
  }

  /** The SMN's localities called [name], unless its station catalog has it; null when the SMN could not be asked. */
  private suspend fun localities(name: String): List<SmnLocality>? = if (catalogStation(name) != null) emptyList()
    else localityMatches(localityKey(name.substringBefore(',').trim()), name.substringAfter(',', "").trim())

  private suspend fun explicitTarget(name: String, matches: List<SmnLocality>?): Target? {
    val station = catalogStation(name)
    val locality = matches?.singleOrNull()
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

  private fun localityName(station: SmnStation): String = PlaceNames.written(listOfNotNull(localityKey(station),
    station.province.takeIf { it.isNotEmpty() && PhoneCommandParser.normalize(it) != localityKey(station) }).joinToString(", "))

  private suspend fun findLocality(city: String, province: String): SmnLocality? = localityMatches(city, province)?.singleOrNull()

  private suspend fun localityMatches(city: String, province: String): List<SmnLocality>? =
    lookup { smn.localities(city) }?.filter {
      localityKey(it.name) == city &&
        matchesProvince(it.province, province)
    }?.distinctBy { it.id }

  /**
   * 1.50.0: the phone's position outside Argentina makes Open-Meteo the main source. A place near an SMN station is
   * Argentina; one outside Argentina's bounding box is not; in between (borders, remote areas) Open-Meteo's own zone
   * decides, from the same cached request. Saved places are always Argentina; a named one
   * is where it was found (1.106.0).
   */
  private suspend fun abroad(target: Target): Boolean {
    if (!target.device) return target.foreign
    val point = target.point ?: return false
    if (bundledStations.any { it.point.distanceTo(point) <= WeatherRegion.NEAR_STATION_KM }) return false
    if (!WeatherRegion.inBox(point)) return true
    val zone = zones[point] ?: smn.hourly(point)?.timezone?.also { zones[point] = it } ?: return false
    return !WeatherRegion.argentineZone(zone)
  }

  private fun place(target: Target, abroad: Boolean) =
    WeatherPlace(target.label, target.point, localityId = target.locality?.id, abroad = abroad, own = true)

  /**
   * The rain and forecast cards with what 1.50.0 adds: an SMN warning in force first, then Open-Meteo's rain hour by
   * hour («Lluvia probable desde ~16 h · 4 mm») and, for the forecast, its gusts. Only for an answer with data.
   * Beyond tomorrow (1.106.0) neither says anything: the hours reach two days and a warning is for the next hours.
   */
  private suspend fun withExtras(reply: SmnWeatherReply, target: Target, abroad: Boolean, day: ForecastDay?): SmnWeatherReply {
    if (!reply.answered || reply.source == WeatherSource.NONE) return reply
    val now = clock()
    val offset = if (abroad && target.point != null) smn.hourly(target.point)?.utcOffsetSeconds else null
    val places = PlaceClock(offset)
    val ahead = when (day?.date(now, places)) { null, ForecastDay.TODAY.date(now, places) -> 0; ForecastDay.TOMORROW.date(now, places) -> 1; else -> return reply }
    val from = if (ahead == 1) places.midnight(now, 1) else now
    val until = if (day == null) now + 6 * 3_600_000L else places.midnight(now, ahead + 1)
    val extras = smn.extras(place(target, abroad), from, until, rain = true, gusts = day != null)
    if (extras.alerts.isEmpty() && extras.rain == null && extras.gusts == null) return reply
    val warning = extras.alerts.firstOrNull()
    val rows = listOfNotNull(
      warning?.let { InfoAnswer.Row(WeatherCard.WARNING, it.event.replaceFirstChar(Char::uppercase), "emitido a las ${SmnWeatherText.clock(it.issuedAtMillis)}") },
      extras.rain?.let { InfoAnswer.Row("Por hora", it, "según Open-Meteo") },
      extras.gusts?.let { InfoAnswer.Row("Viento", it.trimEnd('.'), "según Open-Meteo") },
    )
    val text = listOfNotNull(warning?.let { SmnAlertText.active(extras.alerts, target.label) }, reply.text,
      extras.rain?.let { "Por hora, según Open-Meteo: ${HourlyRain.spoken(it)}." },
      extras.gusts?.let { "Según Open-Meteo: ${it.replaceFirstChar(Char::lowercase)}" }).joinToString(" ")
    val display = reply.display?.let { answer ->
      answer.copy(rows = rows.take(if (warning != null) 1 else 0) + answer.rows + rows.drop(if (warning != null) 1 else 0), spoken = text,
        weatherCondition = if (warning != null) InfoAnswer.WeatherCondition.THUNDERSTORM else answer.weatherCondition)
    }
    val notes = listOfNotNull(warning?.let { SmnAlertText.line(it) }, extras.rain?.let { "$it · Open-Meteo" },
      extras.gusts?.trimEnd('.')?.let { "$it · Open-Meteo" })
    return reply.copy(text = text, display = display, notes = notes, extras = rows)
  }

  private suspend fun temperature(target: Target, state: WeatherModeState, feelsLike: Boolean, refresh: Boolean,
    abroad: Boolean = false): SmnWeatherReply {
    val point = target.point ?: return unavailable("No pude verificar las coordenadas de esa localidad en el catálogo del SMN.")
    if (abroad) return smn.temperature(WeatherPlace(target.label, point, abroad = true), feelsLike, refresh)
    var failed: SmnErrorKind? = null
    val rows = try { smn.observations(refresh) } catch (error: SmnException) { failed = error.kind; null }
    val selected = rows?.let { observation(target, state, it, point) }
    // The chosen station's row, or the backup at the place's coordinates when no station has a current reading.
    val reply = smn.temperature(WeatherPlace(target.label, point, selected?.stationName), feelsLike)
    if (reply.source != WeatherSource.NONE || rows == null) return reply.copy(error = reply.error ?: failed)
    val past = selectStation(bundledStations, point, rows, { it <= clock() }, policy.maxStationDistanceKm)?.second
      ?: return unavailable("No encontré una estación cercana con observaciones del SMN.", reply.error)
    return historical(SmnWeatherText.temperatureAnswer(past, feelsLike), past.observedAtMillis, past.stationName)
      .copy(source = WeatherSource.SAVED, error = reply.error ?: SmnErrorKind.UNAVAILABLE)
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

  private suspend fun rain(target: Target, refresh: Boolean, abroad: Boolean = false): SmnWeatherReply {
    if (abroad) return smn.rain(place(target, true), refresh)
    val locality = forecastLocality(target)
    return smn.rain(place(target, false).copy(localityId = locality?.id), refresh)
  }

  /** The locality lookup (which may ask ws1) runs inside the forecast's own ws1 request, within its time limit. */
  private suspend fun forecast(target: Target, day: ForecastDay, refresh: Boolean, abroad: Boolean = false): SmnWeatherReply {
    val place = place(target, abroad)
    if (abroad) return smn.forecastDay(place, day, bundledStations, refresh)
    return smn.forecastDay(place, day, bundledStations, refresh) { forecastLocality(target)?.id }
  }

  /** 1.106.0: Saturday and Sunday, each from the first source that covers it, on the downloads and caches of any day. */
  private suspend fun weekend(target: Target, refresh: Boolean, abroad: Boolean): SmnWeatherReply = coroutineScope {
    val offset = if (abroad && target.point != null) smn.hourly(target.point)?.utcOffsetSeconds else null
    val dates = ForecastDay.WEEKEND.dates(clock(), PlaceClock(offset))
    val replies = dates.map { date -> async { forecast(target, ForecastDay.of(date), refresh, abroad) } }.awaitAll()
    val days = dates.zip(replies.map { it.forecast })
    val shown = replies.firstOrNull { it.forecast != null }
      ?: return@coroutineScope unavailable(SmnWeatherText.forecastFailure(ForecastDay.WEEKEND), replies.firstNotNullOfOrNull { it.error })
    val answer = SmnWeatherText.weekendAnswer(target.label, days)
    val oldest = days.mapNotNull { it.second }.minBy { it.issuedAtMillis }
    SmnWeatherReply(answer.spoken, answered = true, display = answer, observedAtMillis = oldest.issuedAtMillis, time = oldest.time,
      source = shown.source, error = replies.firstNotNullOfOrNull { it.error }, weekend = days)
  }

  private suspend fun forecastLocality(target: Target): SmnLocality? {
    target.locality?.let { return it }
    val point = target.point ?: return null
    if (target.device) {
      val directory = lookup { smn.mapLocalities() }.orEmpty()
      val locality = directory.mapNotNull { entry -> entry.point?.let { entry to it.distanceTo(point) } }
        .minByOrNull { it.second }
      if (locality != null && locality.second <= policy.maxStationDistanceKm) return locality.first
    }
    val station = bundledStations.minByOrNull { it.point.distanceTo(point) }
      ?.takeIf { it.point.distanceTo(point) <= policy.maxStationDistanceKm } ?: return null
    val name = target.place?.substringBefore(',')?.trim()?.let(::localityKey) ?: localityKey(station)
    KNOWN_LOCALITIES[name]?.let { return SmnLocality(it, localityName(station), "", station.point) }
    val province = target.place?.substringAfter(',', "")?.trim()?.takeIf(String::isNotEmpty)
      ?: PhoneCommandParser.normalize(station.province)
    val locality = findLocality(name, province) ?: return null
    if (locality.point != null && point.distanceTo(locality.point) > policy.maxStationDistanceKm) return null
    return locality
  }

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
    val point = target.point ?: return@withContext null
    val station = lookup { smn.observations() }?.let { observation(target, state, it, point) }?.stationName
    smn.currentTemperature(WeatherPlace(target.label, point, station))
  }

  override suspend fun rainChance(): PercentRange? = withContext(Dispatchers.IO) {
    if (!online()) return@withContext null
    val state = store.get(JSONObject::modeState).effective(clock())
    val target = conditionTarget(state) ?: return@withContext null
    smn.rainChance(WeatherPlace(target.label, target.point, localityId = forecastLocality(target)?.id))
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
      target.fix != null -> store.get { json ->
        json.optJSONObject("station")?.takeIf { it.weatherPoint().distanceTo(target.fix.point) < policy.stationMoveKm }
          ?.let { it.optString("reportedName", it.optString("name")) }
      }
      else -> null
    }
    return decorate(SmnWeatherReply("El modo meteorológico es ${state.mode.label}. Uso ${target.label}.", true,
      station = station), state, target)
  }

  private fun decorate(reply: SmnWeatherReply, state: WeatherModeState, target: Target): SmnWeatherReply {
    val now = clock()
    val fix = target.fix
    val location = target.label + (if (fix?.approximate == true) " · aproximada" else "") +
      (fix?.let { " · hace ${age(it.time, now)}" } ?: "")
    val mode = state.mode.label
    val observation = reply.observedAtMillis?.let {
      (reply.time ?: WeatherTime.MEASURED.takeIf { reply.station != null })?.said(age(it, now)) ?: "Dato del tiempo de hace ${age(it, now)}"
    }
    val expires = state.expiresAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
    val text = listOfNotNull(target.note, reply.text).joinToString(" ")
    val display = (reply.display ?: InfoAnswer.text("Clima", reply.text)).copy(
      spoken = text,
      weatherLocation = WeatherLocationCard(mode, location, reply.station, observation, expires, target.note,
        target.key.takeIf { it.startsWith("explicit:") && reply.answered && target.country == null }?.substringAfter(':')),
    )
    return reply.copy(text = text, display = display, place = target.label)
  }

  private fun saveReading(key: String, target: Target, reply: SmnWeatherReply) {
    val display = reply.display ?: return
    val saved = JSONObject().put("time", reply.observedAtMillis).put("headline", display.headline)
      .put("caption", display.caption).put("source", display.source).put("station", reply.station)
    if (target.device) saved.put("area", target.point?.rounded()?.json())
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
    if (target.device) {
      val area = value.optJSONObject("area")?.weatherPoint() ?: return@get null
      if (target.point == null || target.point.distanceTo(area) >= policy.stationMoveKm) return@get null
    }
    val station = value.optString("station").takeIf(String::isNotBlank)
    val display = InfoAnswer(InfoAnswer.Kind.TEXT, "Clima", value.getString("headline"),
      value.optString("caption").takeIf(String::isNotBlank),
      source = value.optString("source").takeIf(String::isNotBlank), spoken = "")
    historical(display, value.getLong("time"), station, saved = true).copy(source = WeatherSource.SAVED)
  }

  private fun historical(display: InfoAnswer, time: Long, station: String?, saved: Boolean = false): SmnWeatherReply {
    val origin = if (saved) "Último dato guardado" else "Medición anterior del SMN"
    val text = listOfNotNull("$origin, de hace ${age(time, clock())}.",
      station ?: display.caption, display.headline, "La consulta actual no está disponible.").joinToString(" ")
    return SmnWeatherReply(text, true, InfoAnswer.text("Clima · dato anterior", text, display.source), time, station)
  }

  private fun WeatherPoint.rounded() = WeatherPoint(round(latitude * 100) / 100, round(longitude * 100) / 100)

  private fun unavailable(message: String, error: SmnErrorKind? = null) =
    SmnWeatherReply(message, false, source = WeatherSource.NONE, error = error)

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
    /** The habitual locality until another one is saved. */
    const val INITIAL_HOME = "capital federal"

    const val NOTICE_PLACE = "Esto es del lugar del aviso."
    const val NOTICE_ELSEWHERE = "Esto es del lugar del aviso, no de donde estás ahora."
    const val NOTICE_FORGOTTEN = "El lugar del aviso ya no está guardado: esto es de tu lugar actual."

    /** The first card waits this much for the rest of the day, so what is already in memory comes in a single card. */
    private const val CARD_GRACE_MILLIS = 300L

    /** The least between two looks at a radar already on a card. */
    private const val SIGHT_LEAST_MILLIS = 1_000L

    /** Cities abroad kept with their coordinates. */
    private const val MAX_CITIES = 12

    /**
     * `smn_id_interno` of localities the ws1 search does not return by name (catalog data, not a separate path):
     * 4864 is «Capital Federal» (not the `smn_id` 4864, San Antonio de Paclín).
     */
    private val KNOWN_LOCALITIES = mapOf("capital federal" to 4864)

    @Volatile private var shared: DeviceWeatherQueries? = null

    fun of(context: Context): DeviceWeatherQueries = shared ?: synchronized(this) {
      shared ?: DeviceWeatherQueries(context.applicationContext).also { shared = it }
    }
  }
}
