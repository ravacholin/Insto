package com.example.context

import com.example.phone.CalendarSelectionParser
import com.example.phone.FoldedRequest
import com.example.phone.PhoneNumbers
import com.example.whatsapp.PhoneNumberUtils

/** Something on screen Insto can act on with a path it already has, after the same confirmations. */
data class ScreenEntity(
  val kind: Kind,
  /** As it appears on screen. */
  val display: String,
  /** Canonical value: dialable number, absolute URL, address, 22 digits, alias or the date in parser syntax. */
  val value: String,
  /** Only for [Kind.DATE]: a time the calendar parser understands («17:30», «18 horas»), when the screen had one. */
  val time: String? = null,
) {
  enum class Kind { PHONE, DATE, URL, EMAIL, CBU, ALIAS }
}

/** Local extraction, no LLM: phones, dates and times, URLs, emails, CBU/CVU and aliases. At most [MAX] results. */
object ScreenEntities {
  const val MAX = 8

  private val monthNames = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto",
    "septiembre", "setiembre", "octubre", "noviembre", "diciembre")
  private const val WEEKDAY = "(?:lunes|martes|miercoles|jueves|viernes|sabado|domingo)"
  private const val CLOCK = "([0-9]{1,2}(?:[:.][0-9]{2})?)(?: ?(hs|h|horas)\\b)?"
  private val date = Regex(
    "(?<![0-9/])(?:($WEEKDAY),? )?(el )?" +
      "(?:([0-9]{1,2})/([0-9]{1,2})(?:/([0-9]{4}|[0-9]{2}))?(?![0-9/])|([0-9]{1,2}) de (${monthNames.joinToString("|")})(?: (?:de|del) ([0-9]{4}))?)" +
      "(?:,? (?:a las?|desde las?|de) $CLOCK|,? $CLOCK(?=\\s|$|[,.;)]))?")
  private val email = Regex("(?<![\\w.+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(?![\\w-])")
  private val url = Regex("(?i)\\b(?:https?://|www\\.)[^\\s<>\"'«»]+")
  private val cbu = Regex("(?<![0-9])((?:[0-9][ -]?){21}[0-9])(?![0-9])")
  private val cbuKeyword = Regex("(?i)\\b(?:cbu|cvu)\\b")
  private val alias = Regex("(?i)\\balias\\b(?: (?:cbu|cvu))?\\s*[:=]?\\s*([A-Za-z0-9][A-Za-z0-9.-]{4,18}[A-Za-z0-9])(?![A-Za-z0-9.-])")
  private val phone = Regex("(?<![\\w/.,+-])\\+?[0-9][0-9 ().-]{6,20}[0-9](?![\\w/:])")
  private val thousands = Regex("^[0-9]{1,3}(?:\\.[0-9]{3})+$")
  private val numericDate = Regex("^[0-9]{1,2}[-./][0-9]{1,2}[-./][0-9]{2,4}$")
  private val decimal = Regex("^[0-9]+[.,][0-9]{1,2}$")

  fun extract(text: String): List<ScreenEntity> {
    if (text.isBlank()) return emptyList()
    val taken = mutableListOf<IntRange>()
    val found = mutableListOf<Pair<Int, ScreenEntity>>()
    fun free(range: IntRange) = taken.none { it.first <= range.last && range.first <= it.last }
    fun add(range: IntRange, entity: ScreenEntity) {
      if (!free(range)) return
      taken += range
      found += range.first to entity
    }

    email.findAll(text).forEach { add(it.range, ScreenEntity(ScreenEntity.Kind.EMAIL, it.value, it.value.lowercase())) }
    url.findAll(text).forEach { match ->
      val value = match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')
      if (value.length < 8) return@forEach
      val absolute = if (value.startsWith("www.", ignoreCase = true)) "https://$value" else value
      add(match.range.first until match.range.first + value.length, ScreenEntity(ScreenEntity.Kind.URL, value, absolute))
    }
    alias.findAll(text).forEach { match ->
      val group = match.groups[1] ?: return@forEach
      val value = group.value
      if (value.all { it.isDigit() } || value.count { it.isLetter() } < 2) return@forEach
      add(group.range, ScreenEntity(ScreenEntity.Kind.ALIAS, value, value.lowercase()))
    }
    cbu.findAll(text).forEach { match ->
      val digits = match.value.filter(Char::isDigit)
      val keyword = cbuKeyword.containsMatchIn(text.substring(maxOf(0, match.range.first - 24), match.range.first))
      if (keyword || validCbu(digits)) add(match.range, ScreenEntity(ScreenEntity.Kind.CBU, match.value, digits))
    }
    dates(text).forEach { (range, entity) -> add(range, entity) }
    phone.findAll(text).forEach { match ->
      val candidate = match.value.trim()
      val digits = PhoneNumberUtils.normalizeDigits(candidate)
      if (digits.length !in 8..15 || !PhoneNumberUtils.isValidPhoneNumber(candidate)) return@forEach
      if (thousands.matches(candidate) || numericDate.matches(candidate) || decimal.matches(candidate)) return@forEach
      val canonical = PhoneNumbers.canonical(candidate) ?: return@forEach
      add(match.range, ScreenEntity(ScreenEntity.Kind.PHONE, candidate, canonical))
    }

    val priority = listOf(ScreenEntity.Kind.PHONE, ScreenEntity.Kind.DATE, ScreenEntity.Kind.CBU, ScreenEntity.Kind.ALIAS,
      ScreenEntity.Kind.EMAIL, ScreenEntity.Kind.URL)
    val seen = HashSet<Pair<ScreenEntity.Kind, String>>()
    return found.sortedWith(compareBy({ priority.indexOf(it.second.kind) }, { it.first }))
      .map { it.second }
      .filter { seen.add(it.kind to (it.value + "|" + it.time.orEmpty())) }
      .take(MAX)
  }

  /** Dates in the calendar parser's own syntax, checked by it; a bare «1/2» needs a weekday, «el» or a time. */
  private fun dates(text: String): List<Pair<IntRange, ScreenEntity>> {
    val folded = FoldedRequest.of(text)
    // [FoldedRequest] trims the input; the offsets below are relative to that trimmed text.
    val shift = text.indexOf(folded.raw).coerceAtLeast(0)
    val parser = CalendarSelectionParser()
    return date.findAll(folded.text).mapNotNull { match ->
      val g = match.groupValues
      val numeric = g[3].isNotEmpty()
      val clock = g[9].ifEmpty { g[11] }
      val unit = g[10].ifEmpty { g[12] }
      if (numeric && g[5].isEmpty() && g[1].isEmpty() && g[2].isEmpty() && clock.isEmpty()) return@mapNotNull null
      val dateText = if (numeric) {
        val year = g[5].let { if (it.length == 2) "20$it" else it }
        listOf(g[3], g[4], year).filter(String::isNotEmpty).joinToString("/")
      } else {
        val month = if (g[7] == "setiembre") "septiembre" else g[7]
        "${g[6]} de $month" + (g[8].takeIf(String::isNotEmpty)?.let { " de $it" } ?: "")
      }
      if (parser.date(dateText) == null) return@mapNotNull null
      val time = clock.takeIf { it.isNotEmpty() }?.let { value ->
        val hour = value.substringBefore(':').substringBefore('.').toIntOrNull() ?: return@let null
        if (hour > 23) return@let null
        when {
          ':' in value || '.' in value -> value.replace('.', ':')
          unit.isNotEmpty() -> "$value horas"
          else -> value
        }
      }
      val start = match.range.first + if (g[1].isEmpty() && g[2].isNotEmpty()) 3 else 0
      val end = if (time == null && clock.isNotEmpty()) dateEnd(match) else match.range.last
      val range = start..end
      val display = folded.capture(range)
      // Map the folded range to the original text for overlap checks with the other kinds.
      val original = text.indexOf(display, shift).takeIf { it >= 0 }?.let { it until it + display.length } ?: return@mapNotNull null
      original to ScreenEntity(ScreenEntity.Kind.DATE, display, dateText, time)
    }.toList()
  }

  private fun dateEnd(match: MatchResult): Int =
    (match.groups[5] ?: match.groups[4] ?: match.groups[8] ?: match.groups[7])?.range?.last ?: match.range.last

  /** Argentine CBU check digits: 8 digits (bank and branch) and 14 (account), each with its own verifier. */
  fun validCbu(digits: String): Boolean {
    if (digits.length != 22 || !digits.all(Char::isDigit)) return false
    fun check(block: String, weights: IntArray): Boolean {
      val body = block.dropLast(1)
      val sum = body.indices.sumOf { (body[it] - '0') * weights[it % weights.size] }
      return (10 - sum % 10) % 10 == block.last() - '0'
    }
    return check(digits.substring(0, 8), intArrayOf(7, 1, 3, 9, 7, 1, 3)) &&
      check(digits.substring(8), intArrayOf(3, 9, 7, 1, 3, 9, 7, 1, 3, 9, 7, 1, 3))
  }
}
