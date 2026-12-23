package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * Contactos con apodo y memoria de la elección (1.40.0), the pure part. Two kinds of entries:
 * - [Kind.CHOICE]: the contact chosen among several for a name («Juan» → Juan Pérez). Used directly next time, but the
 *   confirmation always shows the full name and the number and offers «Otro Juan»; choosing another replaces it.
 * - [Kind.NICKNAME]: «guardá a Juan Pérez como el contador», «mamá es María López». A nickname wins over the agenda.
 * Each entry keeps the contact's id and its number as the agenda has it (calls dial it) and in E.164 (WhatsApp, with
 * Argentina's 9). Before use the number is checked against the agenda; a deleted contact or a changed number discards
 * the entry with a notice. An old number is never used.
 */
object ContactMemory {
  enum class Kind { CHOICE, NICKNAME }

  data class Entry(
    /** The name or nickname as said, canonical: «juan», «mama», «el contador» → «contador». */
    val key: String,
    val kind: Kind,
    val contactId: Long,
    /** The contact's full name, as the agenda shows it. */
    val name: String,
    /** The number as the agenda has it, canonical ([PhoneNumbers.canonical]): what a call dials. */
    val local: String,
    /** The same number for WhatsApp ([ContactNumbers.forWhatsApp]); null when it could not be told safely. */
    val e164: String?,
    /** The nickname as written, only to show it. */
    val label: String = key,
    val at: Long = 0,
  )

  data class Book(val entries: List<Entry> = emptyList()) {
    /** The nickname first, then the remembered choice. */
    fun find(name: String): Entry? {
      val key = keyOf(name).takeIf { it.isNotEmpty() } ?: return null
      return entries.firstOrNull { it.key == key && it.kind == Kind.NICKNAME } ?: entries.firstOrNull { it.key == key && it.kind == Kind.CHOICE }
    }

    /** [entry] replaces any entry of the same key and kind. */
    fun remember(entry: Entry) = Book((listOf(entry) + entries.filterNot { it.key == entry.key && it.kind == entry.kind }).take(MAX_ENTRIES))

    fun forget(key: String, kind: Kind) = Book(entries.filterNot { it.key == key && it.kind == kind })
    val nicknames: List<Entry> get() = entries.filter { it.kind == Kind.NICKNAME }
  }

  const val MAX_ENTRIES = 200
  private const val MAX_NAME_WORDS = 4

  private val articles = Regex("^(?:el|la|los|las|mi|mis)\\s+")

  /** «la Colo» → «colo», «Mamá» → «mama», «el contador» → «contador». */
  fun keyOf(name: String): String = PhoneCommandParser.normalize(name).trim().replace(articles, "").trim()

  // ---- «guardá a Juan Pérez como el contador», «mamá es María López» ----

  /**
   * [statement]: «X es Y» without a family word, which may just as well be a remark («la reunión es larga»). It is a
   * nickname only when Y names a contact ([names], 1.97.0).
   */
  data class Nickname(val nickname: String, val contact: String, val statement: Boolean = false)

  /** Whether every word of [said] is a whole word of the contact's [name]: «Colo» is no «Colombo», «larga» no «Largacha». */
  fun names(said: String, name: String): Boolean {
    fun words(text: String) = PhoneCommandParser.normalize(text).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
    return words(said).let { it.isNotEmpty() && words(name).containsAll(it) }
  }

  private val saveAs = Regex("^(?:guarda(?:me)?|agenda(?:me)?|anota(?:me)?|registra(?:me)?)\\s+a\\s+(.+?)\\s+como\\s+(.+)$")
  private val family = setOf("mama", "papa", "abuela", "abuelo", "abu", "nona", "nono", "tia", "tio", "hermana", "hermano",
    "esposa", "esposo", "marido", "mujer", "novia", "novio", "suegra", "suegro", "hija", "hijo", "madrina", "padrino")
  private val isPhrase = Regex("^(.+?)\\s+es\\s+(.+)$")
  /** What a nickname or a contact may never be: words that mean the request is something else. */
  // «La Colo no es Carolina»: «no» before «es» negates the statement, it is not part of a nickname.
  private val notAName = Regex("\\b(?:no|nunca|que|cuando|si|donde|como|cuanto|cuanta|hoy|manana|ayer|hora|clima|temperatura|lluvia|alarma|timer|lista)\\b")

  /**
   * The nickname order in [text], or null. «X es Y» counts only with a family word («mamá es María López») or «mi»
   * / «el» / «la» and one or two words («la Colo es Carolina Gómez»); never a question, a negated statement or a condition.
   */
  fun parseNickname(text: String): Nickname? {
    if (text.any { it == '?' || it == '¿' }) return null
    if (RequestSafetyPolicy.refusal(text) != null) return null
    val normalized = PhoneCommandParser.normalize(text).trim().trimEnd('.', '!')
    val found = saveAs.matchEntire(normalized)?.let { it.groupValues[2] to it.groupValues[1] }
      ?: isPhrase.matchEntire(normalized)?.let { m ->
        val subject = m.groupValues[1]
        val words = subject.split(' ')
        val ok = keyOf(subject) in family ||
          words.first() in setOf("mi", "el", "la") && words.size in 2..3
        if (ok) subject to m.groupValues[2] else null
      } ?: return null
    val (nickname, contact) = found
    if (keyOf(nickname).isEmpty() || contact.isBlank()) return null
    if (notAName.containsMatchIn(keyOf(nickname)) || notAName.containsMatchIn(contact)) return null
    if (keyOf(nickname).split(' ').size > MAX_NAME_WORDS - 1 || contact.split(' ').size > MAX_NAME_WORDS) return null
    val statement = !saveAs.matches(normalized) && keyOf(nickname) !in family
    return Nickname(original(text, nickname), original(text, contact), statement)
  }

  /** The words of [normalized] as the person wrote them in [text] (accents and capitals), when they can be found. */
  private fun original(text: String, normalized: String): String {
    val words = Regex("\\S+").findAll(text).toList()
    for (start in words.indices) for (end in start until words.size) {
      val slice = text.substring(words[start].range.first, words[end].range.last + 1).trimEnd('.', '!', ',')
      if (PhoneCommandParser.normalize(slice).trim() == normalized) return slice
    }
    return normalized
  }

  // ---- «mandale a la Colo que llego tarde» ----

  data class Split(val entry: Entry, val name: String, val body: String)

  private val leadingQue = Regex("^(?i:que)\\s+")

  /** The longest leading words of [tail] that are a nickname or a remembered name, and the message after them. */
  fun split(tail: String, book: Book): Split? {
    val tokens = Regex("\\S+").findAll(tail).toList()
    if (tokens.size < 2) return null
    for (count in minOf(tokens.size - 1, MAX_NAME_WORDS) downTo 1) {
      val name = tail.substring(tokens.first().range.first, tokens[count - 1].range.last + 1).trimEnd(':', ',', ';', '.', '-')
      val entry = book.find(name) ?: continue
      val body = ExtendedLocalIntents.literalBody(tail.substring(tokens[count].range.first).replace(leadingQue, ""))
      if (body.isNotEmpty()) return Split(entry, name, body)
    }
    return null
  }

  // ---- Validation against the agenda ----

  /** One phone number of a contact as the agenda has it now. */
  data class AgendaNumber(val raw: String, val normalized: String?)

  /** Whether [entry]'s number is still one of [numbers] of its contact (empty: the contact is gone). */
  fun stillValid(entry: Entry, numbers: List<AgendaNumber>): Boolean =
    numbers.any { PhoneNumbers.canonical(it.raw) == entry.local }

  /** The line shown when an entry had to be discarded. */
  fun discarded(entry: Entry): String =
    "Ya no encontré el número que tenía guardado para «${entry.label}» (${entry.name}); lo olvidé."

  /** How the confirmation names the contact: «Juan Pérez (+5491155550000)». */
  fun shown(entry: Entry, whatsapp: Boolean): String = "${entry.name} (${if (whatsapp) entry.e164 ?: entry.local else entry.local})"

  fun encode(book: Book): String = JSONObject().put("v", 1).put("entries", JSONArray(book.entries.map { e ->
    JSONObject().put("key", e.key).put("kind", e.kind.name).put("contactId", e.contactId).put("name", e.name)
      .put("local", e.local).put("e164", e.e164 ?: JSONObject.NULL).put("label", e.label).put("at", e.at)
  })).toString()

  /** Entries without a valid number are dropped, never kept half. */
  fun decode(text: String): Book {
    val array = JSONObject(text).optJSONArray("entries") ?: JSONArray()
    return Book((0 until array.length()).mapNotNull { i ->
      val o = array.getJSONObject(i)
      val local = PhoneNumbers.canonical(o.optString("local")) ?: return@mapNotNull null
      val kind = runCatching { Kind.valueOf(o.getString("kind")) }.getOrNull() ?: return@mapNotNull null
      val key = keyOf(o.optString("key")).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
      Entry(key, kind, o.optLong("contactId", -1), o.optString("name").ifBlank { return@mapNotNull null }, local,
        o.optString("e164").takeIf { !o.isNull("e164") && it.isNotBlank() }, o.optString("label").ifBlank { key }, o.optLong("at"))
    }.take(MAX_ENTRIES))
  }
}
