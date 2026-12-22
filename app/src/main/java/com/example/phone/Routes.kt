package com.example.phone

import java.util.Calendar
import java.util.Locale

/** Arrival vocabulary shared by route questions and messages about arrival. */
internal object ArrivalPhrases {
  const val WHEN = "cuando llego"
  const val ARRIVAL = "$WHEN|a que hora llego|en cuanto llego|con que demora llego"
  const val DURATION = "cuanto (?:tiempo )?(?:tardo|demoro|(?:me )?falta)"
  const val MESSAGE = "$ARRIVAL|$DURATION(?: en llegar| para llegar)?"
}

/**
 * «¿Cuánto tardo a X?» (1.45.0), read on the phone and never by a model: «¿cuánto tardo a casa?», «¿cuánto tardo en
 * colectivo a Expanish?», «¿cuánto tardo caminando hasta lo de Juan?», «¿en cuánto llego al trabajo en bici?». Reads
 * the canonical request (lowercase, no accents). «Llevame a X» stays a [PhoneCommand.Navigate].
 */
object RouteParser {
  private const val MODES = "en colectivo|en bondi|en subte|en tren|en transporte publico|en transporte|en auto|en coche|en el auto|" +
    "en taxi|en uber|manejando|caminando|a pie|andando|en bici|en bicicleta|pedaleando"
  private const val ASK = "${ArrivalPhrases.ARRIVAL}|${ArrivalPhrases.DURATION}|" +
    "cuanto (?:tarda|tardas|tardamos|se tarda|demora|me lleva|me tardo|tiempo me lleva)|en cuanto estoy|cuanto hay"
  private const val TO = "(?:a|al|a la|hasta|hasta el|hasta la|para)"
  private const val CONTEXT = "route"
  private const val DESTINATION_PROMPT = "¿A dónde? Por ejemplo, al trabajo."
  private const val TRAVEL = "(?: en llegar| para llegar)?(?: ($MODES))?(?: en llegar| para llegar)?"
  private val question = Regex("^(?:$ASK)$TRAVEL $TO (.+?)(?: ($MODES))?$")
  private val missingDestination = Regex("^(?:${ArrivalPhrases.ARRIVAL}|${ArrivalPhrases.DURATION})$TRAVEL$")
  private val destinationReply = Regex("^(?:$TO )?(.+?)(?: ($MODES))?$")
  private val whenHead = Regex("^${ArrivalPhrases.WHEN}\\b")
  /** «Cuánto falta…» without «llegar»: it asks for a date, a timer or a task as often as for a trip. */
  private val remaining = Regex("^cuanto (?:tiempo )?(?:me )?falta\\b(?!.*\\bllegar\\b)")

  internal fun withoutWhen(canonical: String, text: String): String =
    if (whenHead.containsMatchIn(canonical) && (question.matches(canonical) || missingDestination.matches(canonical)))
      text.replaceFirst(Regex("\\b${ArrivalPhrases.WHEN}\\b"), "a que hora llego")
    else text

  fun parse(s: String): PhoneRoute? {
    val text = s.trim()
    missingDestination.matchEntire(text)?.let { return route("", readMode(it.groupValues[1])) }
    val match = question.matchEntire(text) ?: return null
    val place = match.groupValues[2]
    // The route is the phone order: a condition inside its place («a casa si llueve») holds it.
    if (RequestSafetyPolicy.refusal("ruta $place") != null || RequestSafetyPolicy.hasCondition(place)) return null
    // 1.90.0: «cuánto falta para navidad» is no trip. Only a destination that can be nothing else is read as a route.
    if (remaining.containsMatchIn(text) && !RoutePlaces.unmistakable(place, RouteDefaults.places())) return null
    val mode = readMode(match.groupValues[1].ifEmpty { match.groupValues[3] })
    return route(place, mode)
  }

  internal fun isClarification(context: String): Boolean = context == CONTEXT || context.startsWith("$CONTEXT:")

  internal fun reply(context: String, text: String): PhoneRoute? {
    if (RequestSafetyPolicy.refusal(text) != null || RequestSafetyPolicy.isGeneralRequest(text) || '?' in text || '¿' in text)
      return null
    val match = destinationReply.matchEntire(PhoneCommandParser.normalize(text)) ?: return null
    val mode = readMode(match.groupValues[2])
      ?: TravelMode.entries.firstOrNull { context == "$CONTEXT:${it.name}" }
    return route(match.groupValues[1], mode)
  }

  private fun route(place: String, mode: TravelMode?): PhoneRoute {
    val destination = place.trim().removeSuffix(" desde aca").trim()
    if (destination.isEmpty() || destination in setOf("ahi", "alla", "el lugar", "lugar", "destino"))
      return PhoneRoute.Clarify(DESTINATION_PROMPT, mode?.let { "$CONTEXT:${it.name}" } ?: CONTEXT)
    return PhoneRoute.Local(PhoneCommand.Route(destination, mode))
  }

  private fun readMode(words: String): TravelMode? = words.takeIf { it.isNotEmpty() }?.let(::mode)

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
  /** The places saved on the phone (alias → address), read when a phrase needs them ([RouteSettings.warm]). */
  @Volatile var places: () -> Map<String, String> = { emptyMap() }
}

/**
 * 1.90.0: whether the words after «cuánto falta para…» name a place and nothing else: a saved place («casa», «el
 * trabajo», «Expanish»), «lo de Juan», a street with its number or a corner. Everything else («navidad», «el feriado»,
 * «terminar el libro») is left to the rest of the grammar and to Decisions. Reads normalized text.
 */
internal object RoutePlaces {
  private const val MONTH = "(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|setiembre|octubre|noviembre|diciembre)"
  private const val WEEKDAY = "(?:lunes|martes|miercoles|jueves|viernes|sabados?|domingos?)"
  private const val STREET = "(?:calle|avenida|av|avda|pasaje|diagonal|boulevard|bulevar|ruta)"
  private val streetType = Regex("^(?:(?:la|el) )?$STREET\\b")
  private val date = Regex("^(?:(?:el|la) )?(?:[0-9]{1,2} (?:de )?$MONTH(?: (?:del? )?[0-9]{4})?|$MONTH|$WEEKDAY)$")
  private val event = Regex("\\b(?:navidad|nochebuena|reyes|pascuas?|carnaval|ano|anos|vacaciones|feriados?|cumple(?:anos)?|" +
    "finde|fin|semanas?|mes|meses|dias?|horas?|minutos?|hoy|manana|noche|tarde|siempre|verano|invierno|otono|primavera|" +
    "partidos?|clases?|reunion(?:es)?|turno|examen(?:es)?|fiestas?|mundial|final|recital|boda|casamiento|viaje|" +
    "almuerzo|cena|desayuno|recreo|elecciones|sueldo|aguinaldo|$WEEKDAY)\\b")
  private val determiner = Regex("^(?:el|la|los|las|mi|mis|tu|tus|su|sus|un|una|unos|unas|que|este|esta|ese|esa|otro|otra)\\b")
  /** An infinitive names something to do («juntar 500 pesos»), not a street; two common streets end the same way. */
  private val infinitive = Regex("^(?!(?:alvear|bolivar)\\b)[a-z]+(?:ar|er|ir)(?:me|se|lo|la)?\\b")
  private val numbered = Regex("^(.*[a-z].*) ([0-9]{1,5})$")
  private val corner = Regex("^(?:la esquina de )?(.+?) (y|esquina|esq) (.+)$")

  fun unmistakable(place: String, saved: Map<String, String>): Boolean {
    val text = PhoneCommandParser.normalize(place).removeSuffix(" desde aca").trim()
    if (text.isEmpty() || date.matches(text)) return false
    return when (val target = RouteDestinations.target(text, saved)) {
      is RouteDestinations.Target.Saved -> true
      is RouteDestinations.Target.Contact -> !event.containsMatchIn(target.name) && !date.matches(target.name)
      is RouteDestinations.Target.Free -> address(text) || corner(text)
    }
  }

  private fun address(text: String): Boolean {
    val (street, number) = numbered.matchEntire(text)?.destructured ?: return false
    if (streetType.containsMatchIn(street)) return true
    if (determiner.containsMatchIn(street) || infinitive.containsMatchIn(street) || event.containsMatchIn(street)) return false
    // «Nivel 12» is no address, and «Lollapalooza 2027» may be a year.
    return number.toInt().let { it >= 100 && it !in 1900..2100 }
  }

  private fun corner(text: String): Boolean {
    val (first, link, second) = corner.matchEntire(text)?.destructured ?: return false
    val sides = listOf(first, second)
    if (sides.any { event.containsMatchIn(it) || infinitive.containsMatchIn(it) || it.split(' ').size > 4 }) return false
    if (sides.all(date::matches)) return false
    if (link != "y") return true
    return sides.none { !streetType.containsMatchIn(it) && (determiner.containsMatchIn(it) || PhoneCommandParser.number(it) != null) }
  }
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
