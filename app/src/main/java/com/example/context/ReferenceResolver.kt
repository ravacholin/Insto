package com.example.context

import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.pow

/**
 * «Llevame ahí», «agendá lo que dice acá», «guardá ese contacto», «el lugar que te mostré ayer» (1.47.0): local,
 * deterministic reading of references to what the person showed Insto. Pure.
 *
 * - Only requests with a reference marker are read ([mentions]): an explicit request keeps its path untouched, and an
 *   explicit value always wins over a reference (it never reaches here).
 * - Candidates of the right type are ranked by recency, continuity (what was just shown first), tier and confidence;
 *   a temporal hint («ayer», «hoy») filters them. Two close candidates with different values are a question, never a
 *   guess ([Resolution.Ambiguous]).
 * - The result is a proposal for the existing review: a [PhoneCommand] to confirm, or a handoff the person completes
 *   in another app (a contact, a link). Nothing runs from here.
 */
object ReferenceResolver {
  enum class Intent(val type: EntityType) { NAVIGATE(EntityType.ADDRESS), CALENDAR(EntityType.EVENT), SAVE_CONTACT(EntityType.PHONE),
    CALL(EntityType.PHONE), OPEN_LINK(EntityType.LINK), REMIND(EntityType.EVENT) }

  sealed interface Resolution {
    /** A command for the usual review, built from [entity]. */
    data class Command(val command: PhoneCommand, val entity: ContextEntity, val intent: Intent) : Resolution
    /** A draft completed in another app: a new contact, a link in the browser. */
    data class Handoff(val intent: Intent, val entity: ContextEntity) : Resolution
    /** More than one fits: ask which one. */
    data class Ambiguous(val intent: Intent, val options: List<ContextEntity>, val reminder: String? = null) : Resolution {
      val prompt: String get() = "¿Cuál ${intent.type.noun}? " + options.mapIndexed { i, e -> "${i + 1}) ${e.label()}" }.joinToString(" ")
    }
    /** A reference with nothing to point to: say so, never guess. */
    data class Missing(val message: String) : Resolution
  }

  private const val REFERENCE = "(?:ahi|alla|aca|eso|esto|ese|esa|este|esta|anterior|lo que dice|lo que te (?:mostre|pase|comparti|mande)|" +
    "que te (?:mostre|pase|comparti|mande)|de recien|de antes)"
  private val marker = Regex("\\b$REFERENCE\\b")
  private val navigate = Regex("^(?:llevame|como llego|como voy|navega|guiame|quiero ir) (?:hasta |hacia )?(?:a )?(?:ahi|alla|" +
    "(?:esa|la) direccion(?: anterior| de antes| de recien)?|(?:ese|el) lugar(?: anterior| de antes)?|al lugar(?: anterior| de antes)?|" +
    "(?:a )?la direccion que te (?:mostre|pase|comparti|mande)|(?:a )?(?:al |el )?lugar que te (?:mostre|pase|comparti|mande))(?: (ayer|hoy|antes))?$")
  private val calendar = Regex("^(?:agenda(?:me|lo|la)?|anota(?:lo|la)? en el calendario|crea(?:lo|la)? como evento|" +
    "pone(?:lo|la)? en el calendario)(?: (?:eso|esto|lo que dice (?:aca|ahi)|(?:esa|la) reunion(?: anterior)?|(?:ese|el) evento(?: anterior)?|" +
    "(?:esa|la) (?:clase|cita|fecha)(?: anterior)?))?(?: (ayer|hoy|antes))?$")
  private val saveContact = Regex("^(?:guarda(?:me|lo|la)?|agrega(?:lo|la)?|agenda(?:lo|la)?) (?:ese|el|este|esa) (?:contacto|numero|telefono|celular)" +
    "(?: (?:anterior|de antes|de recien))?(?: en (?:mis )?contactos)?$")
  private val call = Regex("^(?:llama(?:lo|la|le)?|marca(?:lo|le)?) (?:a )?(?:ese|el|este|esa) (?:numero|telefono|celular|contacto)" +
    "(?: (?:anterior|de antes|de recien))?$")
  private val openLink = Regex("^(?:abri(?:lo|la)?|abrime|entra a|mostrame) (?:ese|el|este|esa|la) (?:link|enlace|pagina|web)" +
    "(?: (?:anterior|de antes|de recien))?$")
  private val remind = Regex("^(?:recordame|acordame) (?:de |que )?(?:tengo que |hay que )?(.{3,80})$")
  private val explicitTime = Regex("\\b(?:a las?|en \\d+|\\d{1,2}[:.]\\d{2}|manana|hoy|pasado|lunes|martes|miercoles|jueves|viernes|sabado|domingo|" +
    "cuando|cada|todos los|minutos?|horas?|\\d{1,2} ?hs)\\b")

  /** The cheap gate: a reference marker, or a bare «recordame …» while an event is in view. Microseconds. */
  fun mentions(normalized: String, eventInView: Boolean): Boolean =
    marker.containsMatchIn(normalized) || eventInView && remind.matches(normalized) && !explicitTime.containsMatchIn(normalized)

  /** What [normalized] (as [PhoneCommandParser.normalize] leaves it) asks for, and its temporal hint. */
  fun intent(normalized: String): Pair<Intent, String?>? {
    navigate.matchEntire(normalized)?.let { return Intent.NAVIGATE to it.groupValues[1].ifBlank { null } }
    calendar.matchEntire(normalized)?.let { m ->
      // «Agendá» alone is not a reference («agendalo» is): the calendar's own grammar asks for the rest.
      if (normalized == "agenda") return null
      return Intent.CALENDAR to m.groupValues[1].ifBlank { null }
    }
    if (saveContact.matches(normalized)) return Intent.SAVE_CONTACT to null
    if (call.matches(normalized)) return Intent.CALL to null
    if (openLink.matches(normalized)) return Intent.OPEN_LINK to null
    if (remind.matches(normalized) && !explicitTime.containsMatchIn(normalized)) return Intent.REMIND to null
    return null
  }

  /**
   * Resolves [text] against [immediate] (shown in the last minutes) and [memory] (kept), or null when it is not a
   * reference this reads: then the usual path decides, as before.
   */
  fun resolve(text: String, immediate: List<ContextEntity>, memory: List<ContextEntity>, now: Long,
    zone: TimeZone = TimeZone.getDefault()): Resolution? {
    val normalized = PhoneCommandParser.normalize(text)
    val (intent, hint) = intent(normalized) ?: return null
    val candidates = rank(intent, hint, immediate, memory, now, zone)
    if (intent == Intent.REMIND && candidates.isEmpty()) return null
    if (candidates.isEmpty()) return Resolution.Missing(missing(intent, hint))
    val top = candidates.first()
    val close = candidates.drop(1).filter { it.second >= top.second * 0.8 && it.first.identity != top.first.identity }
    val reminder = if (intent == Intent.REMIND) remind.matchEntire(normalized)?.let { reminderText(text, it.groupValues[1]) } else null
    if (close.isNotEmpty()) return Resolution.Ambiguous(intent, (listOf(top) + close).take(3).map { it.first }, reminder)
    return build(intent, top.first, now, zone, reminder)
  }

  /** The person chose [entity] among the options of [ambiguous]. */
  fun choose(ambiguous: Resolution.Ambiguous, entity: ContextEntity, now: Long, zone: TimeZone = TimeZone.getDefault()): Resolution =
    build(ambiguous.intent, entity, now, zone, ambiguous.reminder)

  internal fun build(intent: Intent, entity: ContextEntity, now: Long, zone: TimeZone, reminder: String?): Resolution = when (intent) {
    Intent.NAVIGATE -> Resolution.Command(PhoneCommand.Navigate(entity.value), entity, intent)
    Intent.CALENDAR -> {
      val begin = entity.begin!!
      if (begin <= now) Resolution.Missing("Ese evento ya empezó o pasó. Decime la nueva fecha y hora.")
      else Resolution.Command(PhoneCommand.CalendarEvent(entity.name ?: "Evento", begin, entity.end ?: (begin + 3_600_000L)), entity, intent)
    }
    Intent.CALL -> Resolution.Command(PhoneCommand.Dial(entity.value), entity, intent)
    Intent.SAVE_CONTACT, Intent.OPEN_LINK -> Resolution.Handoff(intent, entity)
    Intent.REMIND -> remindBefore(entity, reminder ?: "Recordatorio", now, zone)
  }

  /** «Recordame llevar los documentos» with a meeting in view: an alarm an hour before it (or 15 minutes, if late). */
  private fun remindBefore(event: ContextEntity, text: String, now: Long, zone: TimeZone): Resolution {
    val begin = event.begin ?: return Resolution.Missing("No sé a qué hora es. Decime cuándo recordártelo.")
    val at = listOf(begin - 3_600_000L, begin - 900_000L).firstOrNull { it > now + 60_000L }
      ?: return Resolution.Missing("${event.name ?: "El evento"} ya empieza. Decime cuándo recordártelo.")
    val c = Calendar.getInstance(zone).apply { timeInMillis = at }
    val date = "%04d-%02d-%02d".format(Locale.ROOT, c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    return Resolution.Command(PhoneCommand.Alarm(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), label = text, date = date), event, Intent.REMIND)
  }

  /** The reminder's words as the person wrote them, short and capitalized. */
  private fun reminderText(original: String, normalizedTail: String): String {
    val words = normalizedTail.split(' ').size
    val tail = original.trim().trimEnd('.', '!').split(Regex("\\s+")).takeLast(words).joinToString(" ")
    return tail.take(60).replaceFirstChar { it.uppercase() }
  }

  private fun missing(intent: Intent, hint: String?): String = when (intent) {
    Intent.NAVIGATE -> "No tengo ninguna dirección ${if (hint == "ayer") "de ayer" else "reciente"}. Decime a dónde querés ir."
    Intent.CALENDAR -> "No encontré una fecha y una hora en lo que me mostraste. Decime qué agendo y cuándo."
    Intent.SAVE_CONTACT, Intent.CALL -> "No tengo ningún número reciente. Decime cuál."
    Intent.OPEN_LINK -> "No tengo ningún enlace reciente."
    Intent.REMIND -> "No sé cuándo recordártelo."
  }

  /**
   * Candidates of [intent]'s type, best first: (entity, score). What was just shown weighs most; then what the person
   * kept on purpose, then what was kept for some days; recency halves the score every day; «ayer» and «hoy» filter.
   */
  internal fun rank(intent: Intent, hint: String?, immediate: List<ContextEntity>, memory: List<ContextEntity>, now: Long,
    zone: TimeZone): List<Pair<ContextEntity, Double>> {
    val all = (immediate + memory.filter { m -> immediate.none { it.identity == m.identity } })
      .filter { it.type == intent.type && !it.expired(now) }
      .filter { intent.type != EntityType.EVENT || (it.begin ?: 0L) > now }
      .filter { hint == null || hint == "antes" || matchesDay(it.at, hint, now, zone) }
    return all.map { e ->
      val tier = when (e.tier) { Tier.IMMEDIATE -> 1.0; Tier.DELIBERATE -> 0.8; Tier.EPISODIC -> 0.7 }
      val recency = 0.5.pow((now - e.at).coerceAtLeast(0L) / 86_400_000.0)
      e to tier * recency * e.confidence
    }.sortedByDescending { it.second }
  }

  private fun matchesDay(at: Long, hint: String, now: Long, zone: TimeZone): Boolean {
    fun day(t: Long) = Calendar.getInstance(zone).apply { timeInMillis = t }.let { it.get(Calendar.YEAR) * 400 + it.get(Calendar.DAY_OF_YEAR) }
    return when (hint) {
      "ayer" -> day(at) == day(now - 86_400_000L)
      "hoy" -> day(at) == day(now)
      else -> true
    }
  }
}
