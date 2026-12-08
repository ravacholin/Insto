package com.example.context

import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** What Insto Context recognizes in what the person shows it (1.47.0). */
enum class EntityType(val noun: String) {
  ADDRESS("dirección"), PHONE("teléfono"), LINK("enlace"), EVENT("evento"), DATE("fecha"), TIME("hora");
  companion object { fun of(name: String): EntityType? = entries.firstOrNull { it.name == name } }
}

/** Where it came from. */
enum class EntityOrigin(val label: String) {
  SELECTED("texto seleccionado"), SHARED_TEXT("texto compartido"), SHARED_IMAGE("imagen compartida"), CORRECTED("corrección tuya");
  companion object { fun of(name: String): EntityOrigin? = entries.firstOrNull { it.name == name } }
}

/**
 * How Insto knows it: [OBSERVED] read on the phone from the content, [INFERRED] read by Gemini, [PROVIDED] written or
 * corrected by the person. Expired entities are never used («desactualizada»); what is not here is unknown, and asked.
 */
enum class Provenance { OBSERVED, INFERRED, PROVIDED;
  companion object { fun of(name: String): Provenance? = entries.firstOrNull { it.name == name } }
}

/**
 * [IMMEDIATE]: only in memory, for this request and the next turns ([ContextSession]). [EPISODIC]: kept for
 * [ContextMemoryPolicy.EPISODIC_DAYS] because the person allowed it. [DELIBERATE]: «Conservar», until they delete it.
 */
enum class Tier { IMMEDIATE, EPISODIC, DELIBERATE;
  companion object { fun of(name: String): Tier? = entries.firstOrNull { it.name == name } }
}

/**
 * One entity. [value] is normalized (the digits of a phone, the address as written, an http(s) URL); [name] a
 * person's name next to a phone, or an event's title; [begin]/[end] an event's or a date's moment. Never the content
 * it was read from.
 */
data class ContextEntity(
  val id: String,
  val type: EntityType,
  val value: String,
  val name: String? = null,
  val begin: Long? = null,
  val end: Long? = null,
  val origin: EntityOrigin,
  val provenance: Provenance,
  val at: Long,
  val confidence: Double,
  val tier: Tier = Tier.IMMEDIATE,
  val expiresAt: Long? = null,
  /** A reference to where it already lives (a saved place: «place:casa»), so it is not copied. */
  val sourceRef: String? = null,
) {
  /** The text on a chip or a list: «Corrientes 1234», «Ana · 1155550000», «Reunión · lun 14/12 15:00». */
  fun label(zone: TimeZone = TimeZone.getDefault()): String = when (type) {
    EntityType.PHONE -> listOfNotNull(name, value).joinToString(" · ")
    EntityType.EVENT -> listOfNotNull(name, begin?.let { ContextDates.describe(it, zone, withTime = true) }).joinToString(" · ")
    EntityType.DATE -> begin?.let { ContextDates.describe(it, zone, withTime = false) } ?: value
    EntityType.LINK -> ContextEntities.host(value) ?: value
    else -> value
  }.take(80)

  fun expired(now: Long) = expiresAt != null && expiresAt <= now

  /** The same thing seen twice: the type and its normalized value. */
  val identity: String get() = type.name + ":" + when (type) {
    EntityType.EVENT -> "${name.orEmpty().lowercase(Locale.ROOT)}@$begin"
    else -> value.lowercase(Locale.ROOT)
  }
}

object ContextEntities {
  const val MAX_PER_CONTENT = 8
  const val MAX_VALUE = 120
  const val MAX_NAME = 60

  fun id(type: EntityType, value: String, at: Long): String =
    MessageDigest.getInstance("SHA-256").digest("$type|$value|$at".toByteArray()).take(6).joinToString("") { "%02x".format(it) }

  fun host(url: String): String? = Regex("^https?://([^/?#:]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase(Locale.ROOT)

  /** Content-independent checks every entity passes, read on the phone or proposed by Gemini. */
  fun valid(entity: ContextEntity, now: Long): Boolean {
    if (entity.value.isBlank() || entity.value.length > MAX_VALUE || '\n' in entity.value) return false
    if ((entity.name?.length ?: 0) > MAX_NAME || entity.name?.contains('\n') == true) return false
    if (entity.confidence !in 0.0..1.0) return false
    return when (entity.type) {
      EntityType.PHONE -> Regex("\\+?\\d{8,13}").matches(entity.value) && !ContextPrivacy.sensitiveDigits(entity.value)
      EntityType.LINK -> Regex("^https?://[^\\s<>\"']{3,${MAX_VALUE}}$", RegexOption.IGNORE_CASE).matches(entity.value) && host(entity.value) != null
      EntityType.ADDRESS -> entity.sourceRef?.startsWith("place:") == true || entity.value.any(Char::isDigit) && entity.value.any(Char::isLetter) && entity.value.length >= 5
      EntityType.EVENT -> entity.begin != null && (entity.end ?: entity.begin) >= entity.begin &&
        entity.begin in now - DAY..now + 2 * 365 * DAY
      EntityType.DATE -> entity.begin != null
      EntityType.TIME -> Regex("\\d{1,2}:\\d{2}").matches(entity.value)
    }
  }

  private const val DAY = 86_400_000L
}

/** What Context never keeps nor sends: card or account numbers, ids, codes and passwords. */
object ContextPrivacy {
  private val words = Regex("\\b(?:contrase[nñ]a|password|clave|pin|cvv|cvc|token|c[oó]digo de (?:verificaci[oó]n|seguridad|acceso)|" +
    "dni|cuit|cuil|cbu|cvu|alias cbu|n[uú]mero de tarjeta|pasaporte|historia cl[ií]nica|diagn[oó]stico)\\b", RegexOption.IGNORE_CASE)
  private val longDigits = Regex("(?<!\\d)(?:\\d[ -]?){13,22}(?!\\d)")

  /** The content has something sensitive: nothing of it is kept or sent to Gemini. */
  fun sensitive(text: String): Boolean = words.containsMatchIn(text) || longDigits.findAll(text).any { sensitiveDigits(it.value) }

  /** 13 to 19 digits that pass Luhn (a card), or 22 (a CBU/CVU). */
  fun sensitiveDigits(raw: String): Boolean {
    val digits = raw.filter(Char::isDigit)
    if (digits.length == 22) return true
    if (digits.length !in 13..19) return false
    var sum = 0
    digits.reversed().forEachIndexed { i, c ->
      var d = c - '0'
      if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
      sum += d
    }
    return sum % 10 == 0
  }
}

/** Dates and times in Spanish, read on the phone. */
object ContextDates {
  private val months = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
  private val weekdays = mapOf("domingo" to Calendar.SUNDAY, "lunes" to Calendar.MONDAY, "martes" to Calendar.TUESDAY, "miercoles" to Calendar.WEDNESDAY,
    "jueves" to Calendar.THURSDAY, "viernes" to Calendar.FRIDAY, "sabado" to Calendar.SATURDAY)
  private val shortDays = listOf("dom", "lun", "mar", "mié", "jue", "vie", "sáb")

  data class Found(val range: IntRange, val year: Int, val month: Int, val day: Int, val explicit: Boolean = false)
  data class FoundTime(val range: IntRange, val hour: Int, val minute: Int)

  private val numeric = Regex("\\b(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?\\b")
  private val written = Regex("\\b(\\d{1,2}) de (${months.joinToString("|")})(?: de (\\d{4}))?\\b")
  private val relative = Regex("\\b(pasado manana|manana|hoy)\\b")
  private val weekday = Regex("\\b(?:el |este |proximo |el proximo )?(${weekdays.keys.joinToString("|")})\\b")
  private val clock = Regex("\\b([01]?\\d|2[0-3])[:.h]([0-5]\\d)\\s*(?:hs|h|horas)?\\b")
  private val spoken = Regex("\\ba las? (\\d{1,2})(?: y (media|cuarto))?(?: ?(?:hs|horas))?(?: de la (manana|tarde|noche))?\\b")
  private val suffix = Regex("\\b(\\d{1,2}) ?(hs|am|pm)\\b")

  /** The first date in [folded] (lowercase, no accents), as a day in [zone] relative to [now]. */
  fun date(folded: String, now: Long, zone: TimeZone): Found? {
    val today = Calendar.getInstance(zone).apply { timeInMillis = now }
    val candidates = buildList {
      numeric.find(folded)?.let { m ->
        val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
        if (d in 1..31 && mo in 1..12) {
          val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it } ?: inferYear(today, mo, d)
          add(Found(m.range, y, mo, d, explicit = true))
        }
      }
      written.find(folded)?.let { m ->
        val d = m.groupValues[1].toInt(); val mo = months.indexOf(m.groupValues[2]) + 1
        if (d in 1..31) add(Found(m.range, m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt() ?: inferYear(today, mo, d), mo, d, explicit = true))
      }
      relative.find(folded)?.let { m ->
        val c = today.clone() as Calendar
        c.add(Calendar.DAY_OF_MONTH, when (m.groupValues[1]) { "hoy" -> 0; "manana" -> 1; else -> 2 })
        add(Found(m.range, c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)))
      }
      weekday.find(folded)?.let { m ->
        val target = weekdays.getValue(m.groupValues[1])
        val c = today.clone() as Calendar
        var add = (target - c.get(Calendar.DAY_OF_WEEK) + 7) % 7
        if (add == 0) add = 7
        c.add(Calendar.DAY_OF_MONTH, add)
        add(Found(m.range, c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)))
      }
    }
    // An explicit date («15/12», «15 de diciembre») wins over «el martes» or «mañana» on the same line.
    return candidates.filter { it.explicit }.minByOrNull { it.range.first } ?: candidates.minByOrNull { it.range.first }
  }

  private fun inferYear(today: Calendar, month: Int, day: Int): Int {
    val year = today.get(Calendar.YEAR)
    val probe = Calendar.getInstance(today.timeZone).apply { clear(); set(year, month - 1, day, 23, 59) }
    return if (probe.timeInMillis < today.timeInMillis - 86_400_000L) year + 1 else year
  }

  /** The first time of day in [folded]. */
  fun time(folded: String): FoundTime? {
    val found = buildList {
      clock.find(folded)?.let { add(FoundTime(it.range, it.groupValues[1].toInt(), it.groupValues[2].toInt())) }
      spoken.find(folded)?.let { m ->
        var h = m.groupValues[1].toInt()
        if (h in 0..23) {
          val minute = when (m.groupValues[2]) { "media" -> 30; "cuarto" -> 15; else -> 0 }
          if (m.groupValues[3] in setOf("tarde", "noche") && h < 12) h += 12
          add(FoundTime(m.range, h, minute))
        }
      }
      suffix.find(folded)?.let { m ->
        var h = m.groupValues[1].toInt()
        if (m.groupValues[2] == "pm" && h < 12) h += 12
        if (m.groupValues[2] == "am" && h == 12) h = 0
        if (h in 0..23) add(FoundTime(m.range, h, 0))
      }
    }
    // «a las 18:30»: the clock reading has the minutes.
    return found.firstOrNull()
  }

  fun millis(date: Found, hour: Int, minute: Int, zone: TimeZone): Long? = runCatching {
    Calendar.getInstance(zone).apply { isLenient = false; clear(); set(date.year, date.month - 1, date.day, hour, minute) }.timeInMillis
  }.getOrNull()

  /** «lun 14/12 15:00» or «lun 14/12». */
  fun describe(at: Long, zone: TimeZone, withTime: Boolean): String {
    val c = Calendar.getInstance(zone).apply { timeInMillis = at }
    val day = shortDays[c.get(Calendar.DAY_OF_WEEK) - 1] + " %d/%d".format(Locale.ROOT, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1)
    return if (withTime) day + " %d:%02d".format(Locale.ROOT, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)) else day
  }
}

/**
 * The local reader (1.47.0): phones, links, addresses, dates and times, and an event when a date and a time come
 * together. Deterministic and offline: the shared text is data, never an instruction, and nothing in it can change
 * what is read. Content with something sensitive ([ContextPrivacy]) yields its harmless parts only (never a long
 * number). At most [ContextEntities.MAX_PER_CONTENT] entities.
 */
object LocalEntityExtractor {
  private val url = Regex("\\bhttps?://[^\\s<>\"'()]+", RegexOption.IGNORE_CASE)
  private val phone = Regex("(?<![\\w+/])(\\+?\\d[\\d ().-]{6,18}\\d)(?![\\w/])")
  private const val STREET_WORD = "[A-ZÁÉÍÓÚÑ][\\wÁÉÍÓÚÑáéíóúñü.'-]*"
  private val prefixed = Regex("\\b((?:Av(?:enida)?\\.?|Calle|Pasaje|Psje\\.?|Bv\\.?|Boulevard|Diagonal|Diag\\.?|Ruta|Camino)\\s+" +
    "(?:$STREET_WORD|\\d{1,3})(?:\\s+(?:de\\s+(?:la\\s+|los\\s+)?)?$STREET_WORD){0,4}\\s+\\d{1,5}(?:\\s*,\\s*$STREET_WORD(?:\\s+$STREET_WORD){0,2})?)",
    RegexOption.IGNORE_CASE)
  private val plain = Regex("(?<![\\wÁÉÍÓÚÑáéíóúñ])($STREET_WORD(?:\\s+(?:de\\s+(?:la\\s+|los\\s+)?)?$STREET_WORD){0,3}\\s+\\d{2,5})" +
    "(?!\\s*(?:hs\\b|h\\b|horas\\b|:|/|de\\s+(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|noviembre|diciembre)|%|\\d))")
  private val notStreet = Regex("^(?:Clase|Aula|Sala|Piso|Tel|Teléfono|Telefono|Cel|Celular|Whatsapp|Hoy|Mañana|Lunes|Martes|Miércoles|Jueves|" +
    "Viernes|Sábado|Domingo|Reunión|Reunion|Hora|Horas|Año|Grupo|Nivel|Unidad|Capítulo|Página|Pág|Total|Precio|Código)\\b", RegexOption.IGNORE_CASE)
  private val name = Regex("((?:[A-ZÁÉÍÓÚÑ][a-záéíóúñü]+)(?:\\s+[A-ZÁÉÍÓÚÑ][a-záéíóúñü]+){0,2})\\s*[:\\-–]?\\s*(?:\\(?(?:tel|cel|whatsapp)\\)?\\.?:?\\s*)?$")

  fun extract(text: String, origin: EntityOrigin, now: Long, zone: TimeZone = TimeZone.getDefault()): List<ContextEntity> {
    val out = ArrayList<ContextEntity>()
    val sensitive = ContextPrivacy.sensitive(text)
    fun add(type: EntityType, value: String, confidence: Double, name: String? = null, begin: Long? = null, end: Long? = null) {
      val entity = ContextEntity(ContextEntities.id(type, value, now), type, value.trim(), name?.trim()?.take(ContextEntities.MAX_NAME),
        begin, end, origin, Provenance.OBSERVED, now, confidence)
      if (ContextEntities.valid(entity, now) && out.none { it.identity == entity.identity }) out += entity
    }
    // Links first, and out of the way of the other readers.
    var rest = text
    url.findAll(text).forEach { m ->
      add(EntityType.LINK, m.value.trimEnd('.', ',', ';', ')', '!', '?'), 0.95)
      rest = rest.replace(m.value, " ")
    }
    if (!sensitive) phone.findAll(rest).forEach { m ->
      val digits = m.value.filter { it.isDigit() || it == '+' }
      val count = digits.count(Char::isDigit)
      if (count !in 8..13 || ContextPrivacy.sensitiveDigits(digits)) return@forEach
      val before = rest.substring(rest.lastIndexOf('\n', m.range.first - 1).coerceAtLeast(0), m.range.first)
      add(EntityType.PHONE, digits, 0.85, name.find(before.trim())?.groupValues?.get(1))
    }
    val noPhones = phone.replace(rest, " ")
    (prefixed.findAll(noPhones).map { it.groupValues[1] to 0.85 } + plain.findAll(noPhones).map { it.groupValues[1] to 0.6 })
      .map { (value, confidence) -> value.trim().trimEnd(',', '.') to confidence }
      .filter { (value, _) -> !notStreet.containsMatchIn(value) && value.split(Regex("\\s+")).size >= 2 }
      .forEach { (value, confidence) -> if (out.none { it.type == EntityType.ADDRESS && (value in it.value || it.value in value) }) add(EntityType.ADDRESS, value, confidence) }
    // A date and a time on the same line make an event; its title is what else the line says.
    val lines = rest.lines().filter { it.isNotBlank() }
    for (line in lines) {
      if (out.size >= ContextEntities.MAX_PER_CONTENT) break
      val folded = fold(line)
      val date = ContextDates.date(folded, now, zone)
      val time = ContextDates.time(folded)
      if (date != null && time != null) {
        val begin = ContextDates.millis(date, time.hour, time.minute, zone) ?: continue
        if (begin < now - 3_600_000L) continue
        add(EntityType.EVENT, "${ContextDates.describe(begin, zone, true)}", 0.8, title(line, lines), begin, begin + 3_600_000L)
      } else if (date != null) {
        ContextDates.millis(date, 0, 0, zone)?.let { add(EntityType.DATE, "%04d-%02d-%02d".format(Locale.ROOT, date.year, date.month, date.day), 0.7, begin = it) }
      } else if (time != null) {
        add(EntityType.TIME, "%d:%02d".format(Locale.ROOT, time.hour, time.minute), 0.6)
      }
    }
    // A date on one line and a time on the next («Martes 15/12» / «a las 18»): one event too.
    if (out.none { it.type == EntityType.EVENT }) {
      val date = out.firstOrNull { it.type == EntityType.DATE }
      val time = out.firstOrNull { it.type == EntityType.TIME }
      if (date?.begin != null && time != null) {
        val (h, m) = time.value.split(':').map(String::toInt)
        val begin = date.begin + (h * 60 + m) * 60_000L
        if (begin >= now - 3_600_000L) add(EntityType.EVENT, ContextDates.describe(begin, zone, true), 0.65, title(lines.first(), lines), begin, begin + 3_600_000L)
      }
    }
    return out.take(ContextEntities.MAX_PER_CONTENT)
  }

  /** The event's title: its line without the date and time, else the first line; short and plain. */
  private fun title(line: String, lines: List<String>): String {
    val cleaned = line.replace(Regex("\\b(?:\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?|\\d{1,2}[:.h]\\d{2}\\s*(?:hs|h)?|a las? \\d{1,2}(?:\\s*(?:hs|horas))?|" +
      "(?:el |este |pr[oó]ximo )?(?:lunes|martes|mi[eé]rcoles|jueves|viernes|s[aá]bado|domingo)|ma[nñ]ana|hoy|\\d{1,2} de \\w+)\\b",
      RegexOption.IGNORE_CASE), " ").replace(Regex("[\\s,.:;-]+"), " ").trim()
    val candidate = cleaned.takeIf { it.length >= 3 } ?: lines.firstOrNull()?.trim().orEmpty()
    return candidate.take(ContextEntities.MAX_NAME).ifBlank { "Evento" }.replaceFirstChar { it.uppercase() }
  }

  fun fold(text: String): String = java.text.Normalizer.normalize(text.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{Mn}+"), "")
}
