package com.example.phone

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.io.File
import java.util.Locale
import org.json.JSONObject

/**
 * «Recordame … cuando llegue a casa / salga del trabajo / esté en casa» (1.39.0): the person's reminders only, never
 * Instinct's rules ([ContextRuleSpec.parse] reads these conditions only with `allowPlace`). A place is «casa» or
 * «trabajo» of Ajustes → Lugares.
 */
internal enum class Place(val code: Int, val alias: String, val noun: String, val at: String, val from: String) {
  HOME(0, "casa", "casa", "a casa", "de casa"),
  WORK(1, "trabajo", "el trabajo", "al trabajo", "del trabajo");

  companion object {
    fun of(code: Int): Place? = entries.firstOrNull { it.code == code % PRESENCE }
    fun alias(alias: String): Place? = entries.firstOrNull { it.alias == alias }
    /** Added to a place's code in [ContextCondition.threshold]: «esté en casa» (presence) rather than «llegue a casa». */
    const val PRESENCE = 10
  }
}

/** The pure part: the conditions, their words, and whether the person is at a place. */
internal object PlaceRules {
  /** Leaving a place by its wifi: disconnected for more than this (a short drop is not leaving). */
  const val LEAVE_MARGIN_MILLIS = 3 * 60_000L
  /** The fallback without wifi: a proximity alert of this radius around the geocoded address. */
  const val RADIUS_METERS = 150f

  fun arrive(place: Place) = ContextCondition(ContextSignal.PLACE, true, place.code)
  fun leave(place: Place) = ContextCondition(ContextSignal.PLACE, false, place.code)
  fun presence(place: Place) = ContextCondition(ContextSignal.PLACE, true, place.code + Place.PRESENCE)

  fun place(condition: ContextCondition): Place? = if (condition.signal == ContextSignal.PLACE) Place.of(condition.threshold) else null
  fun isPresence(condition: ContextCondition) = condition.signal == ContextSignal.PLACE && condition.threshold >= Place.PRESENCE

  /** The rules' grammar for [ContextRuleSpec.parse]: «llegada a casa», «salida del trabajo», «en casa». */
  val grammar: Map<String, ContextCondition> = Place.entries.flatMap { p ->
    listOf("llegada ${p.at}" to arrive(p), "salida ${p.from}" to leave(p), "en ${p.noun}" to presence(p))
  }.toMap()

  fun phrase(c: ContextCondition): String {
    val p = place(c) ?: return "en casa"
    return when {
      isPresence(c) -> "en ${p.noun}"
      c.expected -> "llegada ${p.at}"
      else -> "salida ${p.from}"
    }
  }

  /** «llegues a casa», «salgas del trabajo», «estés en casa». */
  fun describe(c: ContextCondition): String {
    val p = place(c) ?: return "estés en casa"
    return when {
      isPresence(c) -> "estés en ${p.noun}"
      c.expected -> "llegues ${p.at}"
      else -> "salgas ${p.from}"
    }
  }

  fun notice(c: ContextCondition): String {
    val p = place(c) ?: return "Estás en casa"
    return when {
      isPresence(c) -> "Estás en ${p.noun}"
      c.expected -> "Llegaste ${p.at}"
      else -> "Saliste ${p.from}"
    }
  }

  /** The panel's words, already normalized: «llegue a casa», «salga del trabajo», «este en casa». */
  private val spoken = listOf(
    Regex("^(?:llegue|vuelva|este llegando) (?:a (?:mi )?casa)$") to { arrive(Place.HOME) },
    Regex("^(?:llegue|este llegando) (?:al|a mi) trabajo$") to { arrive(Place.WORK) },
    Regex("^(?:salga|me vaya) de (?:mi )?casa$") to { leave(Place.HOME) },
    Regex("^(?:salga|me vaya) del trabajo$") to { leave(Place.WORK) },
    Regex("^(?:este|estes) en (?:mi )?casa$") to { presence(Place.HOME) },
    Regex("^(?:este|estes) en el trabajo$") to { presence(Place.WORK) },
  )

  fun spoken(text: String): ContextCondition? = spoken.firstOrNull { it.first.matches(text) }?.second?.invoke()

  /** How Insto knows it: «wifi de casa» or «ubicación de casa», for the confirmation. */
  fun source(place: Place, wifi: Boolean) = (if (wifi) "wifi " else "ubicación ") + place.from

  /** A place's wifi as last seen: connected or not, and since when. */
  data class WifiState(val connected: Boolean, val changedAt: Long)

  /** The state after reading the wifi now: it changes only when the connection did. */
  fun step(previous: WifiState?, connected: Boolean, now: Long): WifiState = when {
    previous == null -> WifiState(connected, now - LEAVE_MARGIN_MILLIS)
    previous.connected != connected -> WifiState(connected, now)
    else -> previous
  }

  /** At the place: connected, or disconnected for less than [LEAVE_MARGIN_MILLIS]. */
  fun present(state: WifiState, now: Long): Boolean = state.connected || now - state.changedAt < LEAVE_MARGIN_MILLIS

  /** When to read again so that leaving is seen at the end of the margin; null when nothing is pending. */
  fun nextCheck(state: WifiState, now: Long): Long? =
    if (!state.connected && now - state.changedAt < LEAVE_MARGIN_MILLIS) state.changedAt + LEAVE_MARGIN_MILLIS else null

  /**
   * Whether the phone is on [saved] now. Off every wifi: not there. On a wifi whose name Android hides (no precise
   * location, or Insto in the background without location «todo el tiempo»): unknown, null, so a hidden name is
   * never read as having left the place.
   */
  fun onSavedWifi(onWifi: Boolean?, ssid: String?, saved: String): Boolean? = when {
    ssid != null -> ssid == saved
    onWifi == false -> false
    else -> null
  }

  /** «"Casa 5G"» → «Casa 5G»; Android's unknown network is no network. */
  fun ssid(raw: String?): String? = raw?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" && it.length <= 64 }
}

/**
 * The Android side: the saved wifi of each place («Usar el wifi de casa», in `saved_places` with the addresses, and
 * in backups), what was seen of it, and the proximity alerts of the fallback. Nothing leaves the phone except the one
 * geocoding of an address by Android's [Geocoder], cached until the address changes.
 */
internal object PlaceTriggers {
  private val lock = Any()
  /** The alerts as this process knows them: added or removed once, not at every evaluation. */
  private val alerts = PlaceAlerts()
  private val alertsLock = Any()
  const val ACTION_PROXIMITY = "com.example.phone.PLACE_PROXIMITY"
  const val EXTRA_PLACE = "place"
  const val WIFI = "wifi"
  const val LOCATION = "ubicacion"

  /**
   * The places a suggested scene waits for (1.46.0, [ProactiveScheduler]): they keep their alerts without a reminder. Null
   * until the suggestions said it in this process, or when the scenes could not be read: [sync] reads them then. */
  @Volatile var extraPlaces: Set<Place>? = null

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("saved_places", Context.MODE_PRIVATE)

  fun wifi(context: Context, place: Place): String? = prefs(context).getString("wifi:${place.alias}", null)

  /** «wifi» or «ubicacion»: what the person chose for [place] (the wifi when one is saved and nothing else was said). */
  fun source(context: Context, place: Place): String =
    prefs(context).getString("source:${place.alias}", null) ?: if (wifi(context, place) != null) WIFI else LOCATION

  /** «Usar el wifi de casa»: the network connected now. Null when saved; else why not. */
  fun useCurrentWifi(context: Context, place: Place): String? {
    if (!locationGranted(context)) return "Falta el permiso de ubicación: Android lo pide para leer el nombre del wifi."
    if (!locationOn(context)) return "La ubicación del teléfono está apagada: Android la necesita para leer el nombre del wifi."
    val reading = readWifi(context)
    val ssid = reading.ssid ?: return if (reading.connected)
      "Estás en un wifi, pero Android no me dio su nombre. Revisá que Insto tenga la ubicación precisa y probá de nuevo."
      else "No estás conectado a un wifi ahora."
    saveWifi(context, place, ssid)
    return null
  }

  fun saveWifi(context: Context, place: Place, ssid: String?) {
    prefs(context).edit().apply {
      if (ssid == null) remove("wifi:${place.alias}").putString("source:${place.alias}", LOCATION)
      else putString("wifi:${place.alias}", ssid).putString("source:${place.alias}", WIFI)
    }.commit()
    alerts.forget(place)
    InstinctContextScheduler.signal(context)
    ProactiveScheduler.signal(context)
  }

  /** Restored from a backup: the network's name and the choice, nothing else. */
  fun restore(context: Context, place: Place, ssid: String?, source: String?) {
    prefs(context).edit().apply {
      if (ssid == null) remove("wifi:${place.alias}") else putString("wifi:${place.alias}", ssid)
      if (source == null) remove("source:${place.alias}") else putString("source:${place.alias}", source)
    }.commit()
  }

  fun locationGranted(context: Context) =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

  fun backgroundGranted(context: Context) =
    context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

  fun locationOn(context: Context) = runCatching {
    context.getSystemService(LocationManager::class.java)?.isLocationEnabled
  }.getOrNull() == true

  /** The connected wifi's name; null off wifi or when Android hides it. Blocks a moment: see [readWifi]. */
  fun currentSsid(context: Context): String? = readWifi(context).ssid

  /** Whether a wifi network is connected, and its name when Android gives it. */
  data class WifiReading(val connected: Boolean, val ssid: String?)

  /** How long to wait for Android to tell the connected wifi; it answers in milliseconds when there is one. */
  private const val SSID_WAIT_MILLIS = 1_500L
  private val callbacks by lazy { android.os.Handler(android.os.HandlerThread("insto-wifi-name").apply { start() }.looper) }

  /**
   * The network connected now. Since Android 12, [WifiManager.getConnectionInfo] gives «<unknown ssid>» to an app that
   * targets it; the name comes through a network callback that asks for the location info (with the precise location
   * permission). Waits up to [SSID_WAIT_MILLIS] off the main thread; on it, only the old reading.
   */
  fun readWifi(context: Context): WifiReading {
    val app = context.applicationContext
    val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return legacyWifi(app)
    if (onWifi(app) == false) return WifiReading(false, null)
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return WifiReading(true, legacyWifi(app).ssid)
    val found = AtomicReference<String?>(null)
    val done = CountDownLatch(1)
    val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
      override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        val ssid = PlaceRules.ssid((capabilities.transportInfo as? WifiInfo)?.ssid) ?: return
        found.compareAndSet(null, ssid)
        done.countDown()
      }
    }
    val registered = runCatching {
      connectivity.registerNetworkCallback(
        NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback, callbacks)
    }.isSuccess
    if (registered) try {
      done.await(SSID_WAIT_MILLIS, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    } finally {
      runCatching { connectivity.unregisterNetworkCallback(callback) }
    }
    return WifiReading(true, found.get() ?: legacyWifi(app).ssid)
  }

  @Suppress("DEPRECATION")
  private fun legacyWifi(app: Context): WifiReading {
    val ssid = runCatching { PlaceRules.ssid(app.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid) }.getOrNull()
    return WifiReading(ssid != null, ssid)
  }

  /** Connected to any wifi now (its name may be hidden); null when Android does not say. */
  @Suppress("DEPRECATION")
  fun onWifi(context: Context): Boolean? = runCatching {
    val manager = context.applicationContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return@runCatching null
    manager.allNetworks.any { manager.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
  }.getOrNull()

  /** What stops a reminder at [place] from working; null when nothing does. */
  fun blocker(context: Context, place: Place): String? {
    val address = SavedPlacesRepository(context).address(place.alias)
    if (source(context, place) == WIFI && wifi(context, place) != null) {
      if (!locationGranted(context)) return "Falta el permiso de ubicación precisa para reconocer el wifi ${place.from}. Concedelo en Ajustes → Lugares."
      if (!locationOn(context)) return "La ubicación del teléfono está apagada: sin ella Android no dice el nombre del wifi."
      if (!backgroundGranted(context))
        return "Para reconocer el wifi ${place.from} con Insto cerrado, Android pide la ubicación «todo el tiempo». Activala en Ajustes → Lugares."
      return null
    }
    if (address == null) return "Primero guardá la dirección ${place.from} o su wifi en Ajustes → Lugares."
    if (!locationGranted(context) || !backgroundGranted(context))
      return "Para avisarte sin el wifi ${place.from} necesito la ubicación «todo el tiempo». Activala en Ajustes → Lugares, " +
        "o mejor usá el wifi ${place.from}."
    return null
  }

  /** At each place now, for the rules' evaluation; a place whose state is unknown is left out. */
  fun presence(context: Context, now: Long): Map<Int, Boolean> = synchronized(lock) {
    val state = read(context)
    val out = HashMap<Int, Boolean>()
    val ssid = if (locationGranted(context)) currentSsid(context) else null
    val onWifi = onWifi(context)
    for (place in Place.entries) {
      if (source(context, place) == WIFI) {
        val saved = wifi(context, place) ?: continue
        if (!locationGranted(context) || !locationOn(context)) continue
        // A name Android hid is no departure: the place keeps what was last seen of it.
        val connected = PlaceRules.onSavedWifi(onWifi, ssid, saved)
        if (connected == null) {
          state.wifi[place]?.let { out[place.code] = PlaceRules.present(it, now) }
          continue
        }
        val wifi = PlaceRules.step(state.wifi[place], connected, now)
        state.wifi[place] = wifi
        out[place.code] = PlaceRules.present(wifi, now)
      } else state.geo[place]?.let { out[place.code] = it }
    }
    write(context, state)
    out
  }

  /** When to evaluate again to see a departure at the end of its margin. */
  fun nextCheck(context: Context, now: Long): Long? = synchronized(lock) {
    read(context).wifi.values.mapNotNull { PlaceRules.nextCheck(it, now) }.minOrNull()
  }

  /** A proximity alert: inside or outside [place]'s radius. */
  fun entered(context: Context, place: Place, inside: Boolean) = synchronized(lock) {
    val state = read(context)
    state.geo[place] = inside
    write(context, state)
  }

  /**
   * The proximity alerts follow who waits for a place: one per place with a live reminder, a suggested scene or a
   * «hasta que…» and no wifi. Called by each evaluation. 1.95.0: one that nobody needs goes even when another process
   * added it (Android keeps them after a restart), once per process ([PlaceAlerts]); and only when every reader could
   * be read. [reminders]: null when they could not.
   */
  fun sync(context: Context, reminders: List<ContextRule>?) {
    synchronized(alertsLock) { follow(context.applicationContext, reminders) }
  }

  private fun follow(app: Context, reminders: List<ContextRule>?) {
    val manager = app.getSystemService(LocationManager::class.java) ?: return
    val (waited, complete) = PlaceAlerts.wanted(
      reminders?.flatMap { it.spec.conditions }?.mapNotNull(PlaceRules::place)?.toSet(),
      extraPlaces ?: ProactiveScheduler.scenePlaces(app), UntilWatch.places(app))
    val wanted = waited.filter { source(app, it) != WIFI || wifi(app, it) == null }.toSet()
    val permitted = locationGranted(app) && backgroundGranted(app)
    for (place in Place.entries) {
      if (place !in wanted || !permitted) {
        // Still waited for but without the permission: only what this process added, as before.
        val remove = if (place in wanted) alerts.isOn(place) else alerts.needsRemoving(place, complete)
        if (remove && runCatching { manager.removeProximityAlert(proximityIntent(app, place)) }.isSuccess) alerts.removed(place)
        continue
      }
      if (!alerts.needsAdding(place)) continue
      val point = geocode(app, place) ?: continue
      try {
        manager.addProximityAlert(point.first, point.second, PlaceRules.RADIUS_METERS, -1, proximityIntent(app, place))
        alerts.added(place)
      } catch (_: SecurityException) { /* The permission changed after the check. */ }
      catch (_: IllegalArgumentException) { /* No provider for proximity alerts. */ }
    }
    if (wanted.isEmpty() && complete) synchronized(lock) {
      read(app).takeIf { it.geo.isNotEmpty() }?.let { it.geo.clear(); write(app, it) }
    }
  }

  private fun proximityIntent(context: Context, place: Place): PendingIntent =
    // Mutable: the system adds whether the phone entered or left the radius.
    PendingIntent.getBroadcast(context, 7100 + place.code, Intent(context, PlaceProximityReceiver::class.java)
      .setAction(ACTION_PROXIMITY).putExtra(EXTRA_PLACE, place.alias),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

  /** The address's point, geocoded once and cached until the address changes. */
  private fun geocode(context: Context, place: Place): Pair<Double, Double>? {
    val address = SavedPlacesRepository(context).address(place.alias) ?: return null
    val file = File(context.noBackupFilesDir, "place-geocode.json")
    val cache = runCatching { DurableFiles.readOrSetAside(file, JSONObject()) { JSONObject(it) } }.getOrDefault(JSONObject())
    cache.optJSONObject(place.alias)?.takeIf { it.optString("address") == address }?.let {
      return it.getDouble("lat") to it.getDouble("lon")
    }
    if (!Geocoder.isPresent()) return null
    @Suppress("DEPRECATION")
    val found = runCatching { Geocoder(context, Locale.forLanguageTag("es-AR")).getFromLocationName(address, 1)?.firstOrNull() }.getOrNull()
      ?: return null
    cache.put(place.alias, JSONObject().put("address", address).put("lat", found.latitude).put("lon", found.longitude))
    runCatching { DurableFiles.writeAtomically(file, cache.toString()) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    return found.latitude to found.longitude
  }

  private class State(val wifi: MutableMap<Place, PlaceRules.WifiState>, val geo: MutableMap<Place, Boolean>)

  private fun read(context: Context): State {
    val json = runCatching {
      DurableFiles.readOrSetAside(File(context.noBackupFilesDir, "place-presence.json"), JSONObject()) { JSONObject(it) }
    }.getOrDefault(JSONObject())
    val wifi = HashMap<Place, PlaceRules.WifiState>()
    val geo = HashMap<Place, Boolean>()
    for (place in Place.entries) {
      json.optJSONObject("wifi")?.optJSONObject(place.alias)?.let {
        wifi[place] = PlaceRules.WifiState(it.optBoolean("connected"), it.optLong("changedAt"))
      }
      json.optJSONObject("geo")?.takeIf { it.has(place.alias) }?.let { geo[place] = it.getBoolean(place.alias) }
    }
    return State(wifi, geo)
  }

  private fun write(context: Context, state: State) {
    val wifi = JSONObject()
    state.wifi.forEach { (place, s) -> wifi.put(place.alias, JSONObject().put("connected", s.connected).put("changedAt", s.changedAt)) }
    val geo = JSONObject()
    state.geo.forEach { (place, inside) -> geo.put(place.alias, inside) }
    runCatching { DurableFiles.writeAtomically(File(context.noBackupFilesDir, "place-presence.json"), JSONObject().put("wifi", wifi).put("geo", geo).toString()) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }
}

/** A proximity alert of a place reminder (1.39.0): notes inside or outside, and evaluates the reminders. */
class PlaceProximityReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != PlaceTriggers.ACTION_PROXIMITY) return
    val place = Place.alias(intent.getStringExtra(PlaceTriggers.EXTRA_PLACE).orEmpty()) ?: return
    if (!intent.hasExtra(LocationManager.KEY_PROXIMITY_ENTERING)) return
    val inside = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)
    val app = context.applicationContext
    val pending = goAsync()
    InstinctStatePublisher.background(Runnable {
      try {
        runCatching { PlaceTriggers.entered(app, place, inside) }
        InstinctContextScheduler.signal(app)
        ProactiveScheduler.signal(app)
      } finally { pending.finish() }
    })
  }
}
