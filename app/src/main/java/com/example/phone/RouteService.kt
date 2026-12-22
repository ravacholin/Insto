package com.example.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.provider.ContactsContract
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Ajustes › Cómo llegar (1.45.0): the Google Routes API key (encrypted with the Keystore, never in backups or logs) and
 * the mode used when none is said.
 */
class RouteSettings(context: Context) {
  private val app = context.applicationContext
  private val keys = com.example.speech.GroqKeyStore(app, "routes")
  private val prefs = app.getSharedPreferences("routes", Context.MODE_PRIVATE)

  fun key(): String? = keys.readValue()?.takeIf { it.isNotBlank() }
  fun saveKey(value: String) = keys.save(value.trim())
  fun clearKey() = keys.clear()

  fun mode(): TravelMode = runCatching { TravelMode.valueOf(prefs.getString("mode", null)!!) }.getOrDefault(TravelMode.DRIVING)
  fun saveMode(mode: TravelMode) {
    prefs.edit().putString("mode", mode.name).apply()
    RouteDefaults.mode = mode
  }

  /** The choice made among several places for a name («Corrientes» → «Av. Corrientes 1234»), like contacts. */
  fun chosen(query: String): String? = prefs.getString("choice:" + RouteDestinations.key(query), null)
  fun choose(query: String, destination: String) {
    prefs.edit().putString("choice:" + RouteDestinations.key(query), destination).apply()
  }

  /** Loads the default mode for the grammar at start, and lets it read the saved places when a phrase needs them. */
  fun warm() {
    RouteDefaults.mode = mode()
    RouteDefaults.places = {
      runCatching {
        val saved = SavedPlacesRepository(app)
        saved.aliases().mapNotNull { alias -> saved.address(alias)?.let { alias to it } }.toMap()
      }.getOrDefault(emptyMap())
    }
  }
}

/**
 * «¿Cuánto tardo a X?» on the phone (1.45.0): where X is ([RouteDestinations]), where the phone is (the fused
 * location, balanced accuracy) and the travel time from Google's Routes API (traffic for the car, real public
 * transport). A recent identical question answers from [RouteCache]. Without a key, or when the API fails, the card
 * offers «Abrir en Maps». Blocking: off the main thread.
 */
class RouteQueries(context: Context) {
  private val app = context.applicationContext
  private val settings = RouteSettings(app)

  sealed interface Reply {
    data class Answer(val answer: InfoAnswer) : Reply
    /** The text of a failure; [PANEL_LOCATION] has a fix (the permission). */
    data class Failed(val message: String) : Reply
  }

  /** A destination resolved to one place: a label for the card, the text Routes and Maps read, and its point if known. */
  data class Place(val label: String, val query: String, val lat: Double? = null, val lng: Double? = null)

  fun answer(command: PhoneCommand.Route, now: Long = System.currentTimeMillis()): Reply {
    val mode = command.mode ?: settings.mode()
    command.rememberAs?.let { settings.choose(it, command.destination) }
    if (!located()) return Reply.Failed(NEEDS_LOCATION)
    val places = when (val resolved = resolve(command.destination)) {
      is Resolved.Failed -> return Reply.Failed(resolved.message)
      is Resolved.Places -> resolved.places
    }
    if (places.size > 1) return Reply.Answer(choices(command, places, mode))
    val place = places.single()
    return when (val travel = travel(place, mode)) {
      Travel.NoOrigin -> Reply.Answer(fallback(place, mode, "No pude saber dónde estás ahora."))
      Travel.NoKey -> Reply.Answer(fallback(place, mode, "Configurá la clave de Google Routes en Ajustes › Cómo llegar."))
      Travel.Failed -> Reply.Answer(fallback(place, mode, "Google Routes no respondió. Probá en Maps."))
      is Travel.Measured -> Reply.Answer(card(command, place, mode, travel.seconds, travel.meters, now))
    }
  }

  /** The travel time to one place (1.46.0, shared with «avisale a X que llego»): from the cache or one Routes query. */
  sealed interface Travel {
    /** [straight]: the distance in a straight line, when the place's point is known. */
    data class Measured(val seconds: Long, val meters: Long, val straight: Long?) : Travel
    data object NoOrigin : Travel
    data object NoKey : Travel
    data object Failed : Travel
  }

  fun travel(place: Place, mode: TravelMode): Travel {
    val origin = location() ?: return Travel.NoOrigin
    val key = settings.key() ?: return Travel.NoKey
    val cacheKey = cache.key(origin.first, origin.second, place.query, mode)
    val cached = cache.get(cacheKey)
    val travel = cached?.let { it.seconds to it.meters } ?: compute(key, origin, place, mode) ?: return Travel.Failed
    if (cached == null) cache.put(cacheKey, travel.first, travel.second)
    val straight = if (place.lat != null && place.lng != null) ArrivalText.meters(origin.first, origin.second, place.lat, place.lng) else null
    return Travel.Measured(travel.first, travel.second, straight)
  }

  sealed interface Resolved {
    data class Places(val places: List<Place>) : Resolved
    data class Failed(val message: String) : Resolved
  }

  /** The saved address of [alias] («casa», «trabajo»), or null. */
  fun saved(alias: String): String? = SavedPlacesRepository(app).address(alias)?.takeIf { it.isNotBlank() }

  /** The first postal address of the agenda's contact [contactId], or null (1.46.0). */
  fun contactAddress(contactId: Long): String? {
    if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching {
      app.contentResolver.query(ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI,
        arrayOf(ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS),
        "${ContactsContract.CommonDataKinds.StructuredPostal.CONTACT_ID} = ?", arrayOf(contactId.toString()), null)?.use { c ->
        generateSequence { if (c.moveToNext()) c.getString(0) else null }.mapNotNull { it?.replace('\n', ' ')?.trim()?.takeIf(String::isNotEmpty) }.firstOrNull()
      }
    }.getOrNull()
  }

  fun resolve(destination: String): Resolved {
    settings.chosen(destination)?.let { return Resolved.Places(listOf(Place(RouteText.place(destination), it))) }
    val repository = SavedPlacesRepository(app)
    val saved = repository.aliases().associateWith { repository.address(it).orEmpty() }.filterValues { it.isNotBlank() }
    return when (val target = RouteDestinations.target(destination, saved)) {
      is RouteDestinations.Target.Saved -> saved[target.alias]?.let { Resolved.Places(listOf(Place(RouteText.place(target.alias), it))) }
        ?: Resolved.Failed("Primero guardá la dirección de ${target.alias}: decime «guardá mi ${target.alias} en» y la dirección.")
      is RouteDestinations.Target.Contact -> contact(target.name)
      is RouteDestinations.Target.Free -> geocode(target.text)
    }
  }

  /** «Lo de Juan»: the postal addresses of the contacts with that name. */
  private fun contact(name: String): Resolved {
    if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
      return Resolved.Failed("No se habilitaron los contactos. Los necesito para la dirección de $name.")
    val found = ArrayList<Place>()
    runCatching {
      app.contentResolver.query(ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI,
        arrayOf(ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME, ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS),
        "${ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME} LIKE ?", arrayOf("%$name%"), null)?.use { c ->
        while (c.moveToNext() && found.size < 4) {
          val display = c.getString(0) ?: continue
          val address = c.getString(1)?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: continue
          if (PhoneCommandParser.normalize(display).split(" ").none { it.startsWith(PhoneCommandParser.normalize(name).substringBefore(' ')) }) continue
          found += Place("Lo de ${display.substringBefore(' ')}", address)
        }
      }
    }
    val places = found.distinctBy { it.query }
    return if (places.isEmpty()) Resolved.Failed("No encontré una dirección para $name en tus contactos.") else Resolved.Places(places.take(3))
  }

  /** Free text: Android's geocoder near where the phone is; up to three distinct places. */
  @Suppress("DEPRECATION")
  private fun geocode(text: String): Resolved {
    if (!Geocoder.isPresent()) return Resolved.Places(listOf(Place(RouteText.place(text), text)))
    val near = location()
    val results = runCatching {
      val geocoder = Geocoder(app, Locale.forLanguageTag("es-AR"))
      if (near != null) geocoder.getFromLocationName(text, 3, near.first - 0.5, near.second - 0.5, near.first + 0.5, near.second + 0.5)
        ?.takeIf { it.isNotEmpty() } ?: geocoder.getFromLocationName(text, 3)
      else geocoder.getFromLocationName(text, 3)
    }.getOrNull().orEmpty()
    val places = results.map { address ->
      val line = address.getAddressLine(0) ?: listOfNotNull(address.featureName, address.locality).joinToString(", ")
      Place(line.substringBefore(',').ifBlank { RouteText.place(text) }, line.ifBlank { text }, address.latitude, address.longitude)
    }.distinctBy { "%.3f,%.3f".format(Locale.ROOT, it.lat, it.lng) }
    // Nothing found: the text as it is, for Routes and Maps to resolve.
    return Resolved.Places(places.ifEmpty { listOf(Place(RouteText.place(text), text)) }.take(3))
  }

  fun located(): Boolean = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
    app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

  /** The fused location, balanced accuracy (about a block), a recent one when it is fresh. */
  @SuppressLint("MissingPermission")
  private fun location(): Pair<Double, Double>? {
    if (!located()) return null
    return runCatching {
      val client = LocationServices.getFusedLocationProviderClient(app)
      val token = CancellationTokenSource()
      val current = runCatching {
        Tasks.await(client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, token.token), 8, TimeUnit.SECONDS)
      }.getOrNull().also { if (it == null) token.cancel() }
      val location = current ?: runCatching { Tasks.await(client.lastLocation, 2, TimeUnit.SECONDS) }.getOrNull()
      location?.let { it.latitude to it.longitude }
    }.getOrNull()
  }

  /** Google Routes API, `computeRoutes`: seconds and meters, or null when it failed. */
  private fun compute(key: String, origin: Pair<Double, Double>, place: Place, mode: TravelMode): Pair<Long, Long>? = runCatching {
    fun latLng(lat: Double, lng: Double) = JSONObject().put("location", JSONObject().put("latLng",
      JSONObject().put("latitude", lat).put("longitude", lng)))
    val destination = if (place.lat != null && place.lng != null) latLng(place.lat, place.lng) else JSONObject().put("address", place.query)
    val body = JSONObject().put("origin", latLng(origin.first, origin.second)).put("destination", destination)
      .put("travelMode", when (mode) {
        TravelMode.DRIVING -> "DRIVE"
        TravelMode.WALKING -> "WALK"
        TravelMode.BICYCLING -> "BICYCLE"
        TravelMode.TRANSIT -> "TRANSIT"
      })
      .put("languageCode", "es-419").put("units", "METRIC")
      .apply { if (mode == TravelMode.DRIVING) put("routingPreference", "TRAFFIC_AWARE") }
    val request = Request.Builder().url(ENDPOINT)
      .header("X-Goog-Api-Key", key).header("X-Goog-FieldMask", "routes.duration,routes.distanceMeters")
      .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    ProviderHttp.sharedBase().newCall(request).execute().use { response ->
      if (!response.isSuccessful) return@runCatching null
      val route = JSONObject(response.body?.string() ?: return@runCatching null).optJSONArray("routes")?.optJSONObject(0) ?: return@runCatching null
      val seconds = RouteText.seconds(route.optString("duration")) ?: return@runCatching null
      seconds to route.optLong("distanceMeters")
    }
  }.getOrNull()

  private fun card(command: PhoneCommand.Route, place: Place, mode: TravelMode, seconds: Long, meters: Long, now: Long): InfoAnswer {
    val label = "A ${place.label} · ${RouteText.mode(mode)}"
    val caption = "${RouteText.distance(meters)} · ${RouteText.arrival(now, seconds)}"
    return InfoAnswer(InfoAnswer.Kind.TEXT, label, RouteText.duration(seconds), caption,
      rows = otherModes(command, place, mode), source = "Google Routes",
      spoken = "${RouteText.duration(seconds)} ${RouteText.mode(mode)} a ${place.label}. ${caption.replaceFirstChar { it.uppercase() }}.",
      actions = listOf(InfoAction.Run("Llevame", PhoneCommand.Navigate(place.query, mode))),
      openAction = InfoAction.Run("Abrir en Maps", PhoneCommand.Navigate(place.query, mode)))
  }

  /** «Cambiar modo»: the other three, each a new question with the same destination. */
  private fun otherModes(command: PhoneCommand.Route, place: Place, mode: TravelMode): List<InfoAnswer.Row> =
    TravelMode.entries.filter { it != mode }.map { other ->
      InfoAnswer.Row(null, RouteText.modeLabel(other), action = InfoAction.Run(RouteText.modeLabel(other),
        PhoneCommand.Route(place.query.takeIf { command.rememberAs != null || place.lat != null } ?: command.destination, other)))
    }

  /** No time to show: the place, and Maps one touch away. */
  private fun fallback(place: Place, mode: TravelMode, why: String): InfoAnswer =
    InfoAnswer(InfoAnswer.Kind.TEXT, "A ${place.label} · ${RouteText.mode(mode)}", null, why, spoken = why,
      actions = listOf(InfoAction.Run("Abrir en Maps", PhoneCommand.Navigate(place.query, mode)),
        InfoAction.Run("Llevame", PhoneCommand.Navigate(place.query, mode))))

  /** Several places for the name: chips, and the choice is remembered. */
  private fun choices(command: PhoneCommand.Route, places: List<Place>, mode: TravelMode): InfoAnswer =
    InfoAnswer(InfoAnswer.Kind.TEXT, "¿Cuál ${RouteText.place(command.destination)}?", null, "Elegí el lugar; lo recuerdo para la próxima.",
      rows = places.map { place ->
        InfoAnswer.Row(null, place.label, place.query.takeIf { it != place.label },
          InfoAction.Run(place.label, PhoneCommand.Route(place.query, mode, rememberAs = command.destination)))
      }, spoken = "Encontré ${places.size} lugares. ¿Cuál?")

  companion object {
    const val ENDPOINT = "https://routes.googleapis.com/directions/v2:computeRoutes"
    /** The text the panel's fix recognizes ([com.example.ui.PanelErrors]): the location permission. */
    const val NEEDS_LOCATION = "Falta el permiso de ubicación para calcular cuánto tardás."
    private val cache = RouteCache()
  }
}
