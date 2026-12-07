package com.example.phone

import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

/**
 * «Avisale a X que llego» (1.46.0), read on the phone and never by a model: «avisale a Laura que llego», «avisale a
 * Laura cuándo llego», «decile a mamá que estoy llegando», «mandale a Juan a qué hora llego», «avisale a Laura que
 * llego a casa», «avisale a Juan que voy para lo de él», with a mode («… que llego en colectivo / caminando / en auto
 * / en bici»). Reads the canonical request ([PhoneCommandParser.canonicalRequest]: lowercase, no accents, «mandale»
 * folded to «manda»). Runs before the rest of the grammar, like [MediaCommandParser]. Negations and conditions never
 * match ([RequestSafetyPolicy.refusal]), and neither does «avisale a Laura cuando llegue» (a reminder by place).
 */
object ArrivalMessageParser {
  private const val VERB = "(?:avisale|avisales|avisa|avisarle|decile|deciles|decirle|deci|manda|envia|escribile|escribi)"
  private const val CHANNEL = "(?: (?:un |una )?(?:mensaje|mensajito|whatsapp|wasap|whats))?"
  private const val MODES = "en colectivo|en bondi|en subte|en tren|en transporte publico|en transporte|en auto|en coche|en el auto|" +
    "en taxi|en uber|manejando|caminando|a pie|andando|en bici|en bicicleta|pedaleando"
  private const val WHEN = "que (?:ya )?(?:llego|estoy llegando|voy llegando|ya llego|estoy yendo|voy|ya voy|salgo|ya salgo|estoy saliendo)|" +
    "cuando llego|a que hora llego|en cuanto llego|cuanto (?:me )?falta(?: para llegar)?|cuanto tardo(?: en llegar)?"
  private const val TO = "(?:a la|a lo de|al|a|para lo de|para el|para la|para|hacia|hasta el|hasta la|hasta)"

  private val phrase = Regex("^$VERB$CHANNEL (?:a |al )?(.+?) ($WHEN)(?: ($MODES))?(?: ($TO) (.+?))?(?: ($MODES))?$")

  /** Words that turn the request into something else: a condition, a negation, a time. Never in a contact or a place. */
  private val forbidden = setOf("si", "cuando", "no", "nunca", "salvo", "excepto", "aunque", "tarde", "temprano", "mañana", "manana")

  /** «A lo de él», «a su casa»: the contact's own address. */
  private val theirPlace = setOf("lo de el", "lo de ella", "lo de ellos", "lo de ellas", "su casa", "lo suyo", "su departamento", "su depto")

  private val asksWhen = Regex("^$VERB$CHANNEL (?:a |al )?.+? cuando llego(?: .*)?$")

  /**
   * [text] with the «cuando llego» of «avisale a Laura cuándo llego» read as «a qué hora llego», so the safety policy
   * does not take it for a condition; [canonical] decides whether the request is one. Anything else stays as it is.
   */
  fun withoutWhen(canonical: String, text: String): String =
    if (asksWhen.matches(canonical.trim())) text.replaceFirst(Regex("\\bcuando llego\\b"), "a que hora llego") else text

  fun parse(s: String): PhoneRoute? {
    val text = s.trim()
    if (text.isEmpty() || RequestSafetyPolicy.refusal(text) != null) return null
    val match = phrase.matchEntire(text) ?: return null
    val contact = match.groupValues[1].trim().removePrefix("mi ").trim()
    if (contact.isEmpty() || contact.split(' ').any { it in forbidden } || contact.split(' ').size > 4) return null
    val mode = (match.groupValues[3].ifEmpty { match.groupValues[6] }).takeIf { it.isNotEmpty() }?.let(RouteParser::mode)
    val preposition = match.groupValues[4]
    val place = match.groupValues[5].trim()
    if (place.split(' ').any { it in forbidden }) return null
    val destination = place.takeIf { it.isNotEmpty() }?.let { destination(preposition, it, contact) }
    return PhoneRoute.Local(PhoneCommand.Arrival(contact, destination, mode))
  }

  /** The destination as [RouteDestinations] reads it: «al trabajo» → «el trabajo», «para lo de él» → «lo de Laura». */
  internal fun destination(preposition: String, place: String, contact: String): String {
    val full = when (preposition) {
      "a lo de", "para lo de" -> "lo de $place"
      "al" -> "el $place"
      else -> place
    }
    return if (full in theirPlace || full == "lo de $contact") "lo de $contact" else full
  }
}

/** The words of the arrival message and of its card. Pure. */
object ArrivalText {
  /** Within this distance the message is «Ya estoy llegando.». */
  const val NEAR_METERS = 300L
  const val WITHOUT_TIME = "Ya salgo para allá."
  const val ALMOST_THERE = "Ya estoy llegando."

  /** The travel time rounded up to a multiple of 5 minutes, at least 5. */
  fun roundedMinutes(seconds: Long): Long {
    val minutes = (seconds.coerceAtLeast(0) + 59) / 60
    return (((minutes + 4) / 5) * 5).coerceAtLeast(5)
  }

  /** «20 min», «1 h», «1 h 10 min». */
  fun duration(minutes: Long): String =
    if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it > 0) " $it min" else "" }

  /** «13:45», 24 h. */
  fun clock(millis: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val at = Calendar.getInstance(zone).apply { timeInMillis = millis }
    return "%d:%02d".format(Locale.ROOT, at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE))
  }

  /**
   * «Llego en 20 min, a las 13:45 aprox.»; «Llego en 1 h 10 min, a las 14:55 aprox.»; «(en colectivo)» at the end by
   * public transport; «Ya estoy llegando.» within [NEAR_METERS] ([meters]: the distance to the destination, when known).
   */
  fun draft(seconds: Long, now: Long, mode: TravelMode, meters: Long? = null, zone: TimeZone = TimeZone.getDefault()): String {
    if (meters != null && meters in 0 until NEAR_METERS) return ALMOST_THERE
    val minutes = roundedMinutes(seconds)
    val text = "Llego en ${duration(minutes)}, a las ${clock(now + minutes * 60_000, zone)} aprox."
    return if (mode == TravelMode.TRANSIT) "$text (en colectivo)" else text
  }

  /** The straight distance in meters between two points (haversine). */
  fun meters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Long {
    val r = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLng = Math.toRadians(lng2 - lng1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
      Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2)
    return (2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))).toLong()
  }
}

/**
 * The last destination used with each contact for «avisale a X que llego» (1.46.0): «Laura» → «lo de Laura». Only on
 * the phone ([File] in `noBackupFilesDir`, written atomically), never in a backup. Pure codec, Android-free store.
 */
class ArrivalMemory(private val file: File) {
  fun destination(contact: String): String? = read()[key(contact)]

  fun remember(contact: String, destination: String) {
    val k = key(contact)
    if (k.isEmpty() || destination.isBlank()) return
    synchronized(DurableFiles.lockFor(file)) {
      val map = LinkedHashMap(read())
      map.remove(k)
      map[k] = destination.trim().take(300)
      while (map.size > MAX) map.remove(map.keys.first())
      DurableFiles.writeAtomically(file, encode(map))
    }
  }

  fun read(): Map<String, String> = runCatching { DurableFiles.readOrSetAside(file, emptyMap()) { decode(it) } }.getOrDefault(emptyMap())

  companion object {
    const val FILE = "arrival-destinations.json"
    const val MAX = 50

    /** The memory on this phone only (excluded from backups, [com.example.backup.BackupInventory]). */
    fun of(context: android.content.Context): ArrivalMemory = ArrivalMemory(File(context.noBackupFilesDir, FILE))

    fun key(contact: String): String = ContactMemory.keyOf(contact)

    fun encode(map: Map<String, String>): String = JSONObject().put("v", 1).put("last", JSONObject(map)).toString()

    fun decode(text: String): Map<String, String> {
      val last = JSONObject(text).optJSONObject("last") ?: return emptyMap()
      return last.keys().asSequence().associateWith { last.optString(it) }.filterValues { it.isNotBlank() }
    }
  }
}
