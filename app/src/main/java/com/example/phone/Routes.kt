package com.example.phone

import java.util.Calendar
import java.util.Locale

/**
 * «¿Cuánto tardo a X?» (1.45.0), read on the phone and never by a model: «¿cuánto tardo a casa?», «¿cuánto tardo en
 * colectivo a Expanish?», «¿cuánto tardo caminando hasta lo de Juan?», «¿en cuánto llego al trabajo en bici?». Reads
 * the canonical request (lowercase, no accents). «Llevame a X» stays a [PhoneCommand.Navigate].
 */
object RouteParser {
  private const val MODES = "en colectivo|en bondi|en subte|en tren|en transporte publico|en transporte|en auto|en coche|en el auto|" +
    "en taxi|en uber|manejando|caminando|a pie|andando|en bici|en bicicleta|pedaleando"
  private const val ASK = "cuanto (?:tardo|tarda|tardas|tardamos|se tarda|demoro|demora|me lleva|me tardo|tiempo tardo|tiempo me lleva)|" +
    "en cuanto (?:llego|estoy)|cuanto (?:me )?falta para llegar|cuanto hay"
  private val question = Regex("^(?:$ASK)(?: en llegar)?(?: ($MODES))?(?: en llegar)? (?:a|al|a la|hasta|hasta el|hasta la|para) (.+?)(?: ($MODES))?$")

  fun parse(s: String): PhoneRoute? {
    val match = question.matchEntire(s.trim()) ?: return null
    val destination = match.groupValues[2].trim().removeSuffix(" desde aca").trim()
    if (destination.isEmpty() || destination in setOf("ahi", "alla", "el lugar", "lugar", "destino"))
      return PhoneRoute.Clarify("¿A dónde? Por ejemplo, cuánto tardo a casa.", "route")
    val mode = (match.groupValues[1].ifEmpty { match.groupValues[3] }).takeIf { it.isNotEmpty() }?.let(::mode)
    return PhoneRoute.Local(PhoneCommand.Route(destination, mode))
  }

  fun mode(words: String): TravelMode = when (words.trim()) {
    "en colectivo", "en bondi", "en subte", "en tren", "en transporte publico", "en transporte" -> TravelMode.TRANSIT
    "caminando", "a pie", "andando" -> TravelMode.WALKING
    "en bici", "en bicicleta", "pedaleando" -> TravelMode.BICYCLING
    else -> TravelMode.DRIVING
  }
}

/** The mode «llevame» and «¿cuánto tardo?» use when none is said (Ajustes › Cómo llegar). */
object RouteDefaults {
  @Volatile var mode: TravelMode = TravelMode.DRIVING
}

object RouteText {
  fun mode(mode: TravelMode): String = when (mode) {
    TravelMode.DRIVING -> "en auto"
    TravelMode.WALKING -> "caminando"
    TravelMode.BICYCLING -> "en bici"
    TravelMode.TRANSIT -> "en colectivo"
  }

  /** For a chip: «En auto». */
  fun modeLabel(mode: TravelMode): String = mode(mode).replaceFirstChar { it.titlecase(Locale.ROOT) }

  /** «casa» → «Casa», «lo de juan» → «Lo de Juan». */
  fun place(destination: String): String {
    val small = setOf("de", "del", "la", "el", "los", "las", "y", "a", "al", "lo")
    return destination.trim().split(Regex("\\s+")).mapIndexed { i, word ->
      if (i > 0 && word in small) word else word.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }.joinToString(" ")
  }

  /** «25 min», «1 h 10 min». */
  fun duration(seconds: Long): String {
    val minutes = ((seconds + 59) / 60).coerceAtLeast(1)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it > 0) " $it min" else "" }
  }

  /** «850 m», «12,4 km»: always metric, with a comma. */
  fun distance(meters: Long): String = if (meters < 1000) "${(meters / 10) * 10} m"
    else String.format(Locale.ROOT, "%.1f km", meters / 1000.0).replace('.', ',')

  /** «llegás 18:42». */
  fun arrival(now: Long, seconds: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
    val at = Calendar.getInstance(zone).apply { timeInMillis = now + seconds * 1000 }
    return "llegás %d:%02d".format(Locale.ROOT, at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE))
  }

  /** «Routes API» answer `"1234s"` → 1234. */
  fun seconds(duration: String?): Long? = duration?.trim()?.removeSuffix("s")?.toDoubleOrNull()?.toLong()?.takeIf { it >= 0 }
}

/**
 * Where «a X» points, the pure part (1.45.0): a saved place («casa», «el trabajo», or a word of its saved address such
 * as «Expanish»), a contact's home («lo de Juan», «la casa de Juan») or free text for the geocoder.
 */
object RouteDestinations {
  sealed interface Target {
    data class Saved(val alias: String) : Target
    data class Contact(val name: String) : Target
    data class Free(val text: String) : Target
  }

  private val contact = Regex("^(?:lo de|lo del|la casa de|la casa del|casa de|casa del|lo de mi|la casa de mi) (.+)$")
  private val placeAliases = mapOf(
    "casa" to "casa", "mi casa" to "casa", "la casa" to "casa", "casita" to "casa",
    "trabajo" to "trabajo", "el trabajo" to "trabajo", "mi trabajo" to "trabajo", "laburo" to "trabajo", "el laburo" to "trabajo",
    "la oficina" to "trabajo", "oficina" to "trabajo",
  )

  /** [saved]: alias → address of the places saved on the phone. */
  fun target(destination: String, saved: Map<String, String>): Target {
    val d = PhoneCommandParser.normalize(destination)
    placeAliases[d]?.let { return Target.Saved(it) }
    // A word of a saved address: «Expanish» when the work address is «Expanish, Viamonte 927».
    if (d.length >= 4) saved.entries.firstOrNull { (_, address) ->
      PhoneCommandParser.normalize(address).split(Regex("[\\s,]+")).any { it == d } ||
        PhoneCommandParser.normalize(address).startsWith("$d ") || PhoneCommandParser.normalize(address) == d
    }?.let { return Target.Saved(it.key) }
    contact.matchEntire(d)?.let { return Target.Contact(it.groupValues[1]) }
    return Target.Free(destination.trim())
  }

  /** The cache key of a destination: the same place said differently shares it. */
  fun key(destination: String): String = PhoneCommandParser.normalize(destination)
}

/**
 * Recent travel times (5 minutes): the same origin (rounded to about 100 m), destination and mode answer from here
 * without calling the API again. In memory, per process.
 */
class RouteCache(private val ttlMillis: Long = TTL_MILLIS, private val clock: () -> Long = System::currentTimeMillis) {
  data class Entry(val seconds: Long, val meters: Long, val at: Long)

  private val entries = LinkedHashMap<String, Entry>()

  fun key(lat: Double, lng: Double, destination: String, mode: TravelMode): String =
    "%.3f,%.3f|%s|%s".format(Locale.ROOT, lat, lng, RouteDestinations.key(destination), mode.name)

  @Synchronized fun get(key: String): Entry? {
    val entry = entries[key] ?: return null
    if (clock() - entry.at > ttlMillis) { entries.remove(key); return null }
    return entry
  }

  @Synchronized fun put(key: String, seconds: Long, meters: Long) {
    entries[key] = Entry(seconds, meters, clock())
    while (entries.size > MAX) entries.remove(entries.keys.first())
  }

  companion object {
    const val TTL_MILLIS = 5 * 60_000L
    private const val MAX = 40
  }
}
