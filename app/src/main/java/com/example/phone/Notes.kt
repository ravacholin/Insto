package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * Notas y listas en el teléfono (1.40.0): the pure part. Lists («súper», «ferretería») with their items, and loose
 * notes. Everything stays on the phone: no model, no network, no Instinct, no log, no mailbox. Nothing here touches
 * Android, so it is tested on the JVM.
 */
data class NoteItem(
  val id: Long,
  /** As the person said it, trimmed («leche», «Llamar al contador»). */
  val text: String,
  /** Canonical form for duplicates ([NotesBook.keyOf]). */
  val key: String,
  val addedAt: Long,
  /** When it was crossed out; it stays [NotesBook.CHECKED_KEEP_MILLIS] in grey and then goes. */
  val checkedAt: Long? = null,
)

data class NoteList(
  /** Normalized name: «super», «ferreteria». */
  val key: String,
  /** Shown name: «súper», «ferretería». */
  val name: String,
  val items: List<NoteItem>,
  val usedAt: Long,
)

/** The whole store. [lastList] is «la lista» when no name is said. */
data class NotesBook(
  val lists: List<NoteList> = emptyList(),
  val notes: List<NoteItem> = emptyList(),
  val lastList: String? = null,
  val nextId: Long = 1,
) {
  fun list(key: String): NoteList? = lists.firstOrNull { it.key == key }

  /** What a change did, for the panel's line and the card. */
  data class Change(val book: NotesBook, val list: String?, val done: List<String>, val skipped: List<String>,
    /** Why the loose note was not saved: too long, or no room for it. Nothing changed. */
    val refusal: String? = null) {
    val full: Boolean get() = refusal != null
  }

  /** What [command] does to the book; [key] and [name] are the list it is about. Reading changes nothing. */
  fun apply(command: NotesCommand, key: String, name: String, now: Long): Change = when (command) {
    is NotesCommand.Add -> add(key, name, command.items, now)
    is NotesCommand.Check -> check(key, command.items, now)
    is NotesCommand.Remove -> remove(key, command.items, now)
    is NotesCommand.Clear -> clear(key, now)
    is NotesCommand.AddNote -> addNote(command.text, now)
    is NotesCommand.Read, NotesCommand.Lists, NotesCommand.ReadNotes -> Change(this, key, emptyList(), emptyList())
  }

  /** Adds [texts] to the list [key] (created on first use as [name]). Duplicates by canonical form are skipped. */
  fun add(key: String, name: String, texts: List<String>, now: Long): Change {
    val existing = list(key)
    val items = existing?.items.orEmpty().toMutableList()
    var id = nextId
    val done = ArrayList<String>()
    val skipped = ArrayList<String>()
    for (raw in texts) {
      val text = clean(raw, MAX_ITEM_CHARS)
      val itemKey = keyOf(text)
      if (itemKey.isBlank()) continue
      val index = items.indexOfFirst { it.key == itemKey }
      when {
        index >= 0 && items[index].checkedAt != null -> { items[index] = items[index].copy(checkedAt = null, addedAt = now); done += text }
        index >= 0 -> skipped += text
        items.size >= MAX_ITEMS -> skipped += text
        else -> { items += NoteItem(id++, text, itemKey, now); done += text }
      }
    }
    if (existing == null && lists.size >= MAX_LISTS) return Change(this, null, emptyList(), texts)
    val list = NoteList(key, existing?.name ?: name, items, now)
    val updated = copy(lists = listOf(list) + lists.filterNot { it.key == key }, lastList = key, nextId = id)
    return Change(updated, key, done, skipped)
  }

  /** Crosses out [texts] in [key] (or in the list that has them). Unknown items are reported in [Change.skipped]. */
  fun check(key: String, texts: List<String>, now: Long): Change = mark(key, texts) { it.copy(checkedAt = now) }

  /** Removes [texts] from [key] at once (not crossed out). */
  fun remove(key: String, texts: List<String>, now: Long): Change {
    val list = list(key) ?: return Change(this, null, emptyList(), texts)
    val keys = texts.map(::keyOf)
    val removed = list.items.filter { item -> keys.any { matches(item.key, it) } }
    val skipped = texts.filterIndexed { i, _ -> list.items.none { matches(it.key, keys[i]) } }
    val updated = list.copy(items = list.items - removed.toSet(), usedAt = now)
    return Change(replace(updated), key, removed.map { it.text }, skipped)
  }

  /** A touch on an item's box: crossed out, or back. */
  fun toggle(key: String, id: Long, now: Long): NotesBook {
    val list = list(key) ?: return this
    return replace(list.copy(items = list.items.map {
      if (it.id != id) it else it.copy(checkedAt = if (it.checkedAt == null) now else null)
    }, usedAt = now))
  }

  fun clear(key: String, now: Long): Change {
    val list = list(key) ?: return Change(this, null, emptyList(), emptyList())
    return Change(replace(list.copy(items = emptyList(), usedAt = now)), key, list.items.map { it.text }, emptyList())
  }

  fun deleteList(key: String): NotesBook =
    copy(lists = lists.filterNot { it.key == key }, lastList = lastList.takeUnless { it == key })

  /** Saves [text] on top, whole. When it does not fit it is not saved and nothing is taken away ([Change.refusal]). */
  fun addNote(text: String, now: Long): Change {
    val clean = cleanNote(text)
    val noteKey = keyOf(clean)
    if (noteKey.isBlank()) return Change(this, null, emptyList(), listOf(text))
    if (notes.any { it.key == noteKey }) return Change(this, null, emptyList(), listOf(clean))
    if (notes.size >= MAX_NOTES) return Change(this, null, emptyList(), listOf(clean), NotesSpeech.NOTES_FULL)
    noteRefusal(clean)?.let { return Change(this, null, emptyList(), listOf(clean), it) }
    val note = NoteItem(nextId, clean, noteKey, now)
    return Change(copy(notes = listOf(note) + notes, nextId = nextId + 1), null, listOf(clean), emptyList())
  }

  fun deleteNote(id: Long): NotesBook = copy(notes = notes.filterNot { it.id == id })

  fun deleteItem(key: String, id: Long): NotesBook {
    val list = list(key) ?: return this
    return replace(list.copy(items = list.items.filterNot { it.id == id }))
  }

  /**
   * 1.63.0: undo inserts relative to surviving neighbors and leaves later edits in place. It was the person's note
   * already: it comes back even if another one took its place meanwhile.
   */
  fun restoreNote(note: NoteItem, position: NotePosition<Long>): NotesBook {
    if (notes.any { it.id == note.id || it.key == note.key }) return this
    return copy(notes = position.insert(notes, note, NoteItem::id), nextId = maxOf(nextId, note.id + 1))
  }

  fun restoreItem(key: String, item: NoteItem, position: NotePosition<Long>): NotesBook {
    val list = list(key) ?: return this
    if (list.items.size >= MAX_ITEMS || list.items.any { it.id == item.id || it.key == item.key }) return this
    return replace(list.copy(items = position.insert(list.items, item, NoteItem::id))).copy(
      nextId = maxOf(nextId, item.id + 1),
    )
  }

  fun restoreList(list: NoteList, position: NotePosition<String>, wasCurrent: Boolean): NotesBook {
    val existing = list(list.key)
    if (existing != null) {
      // The list can be recreated by voice before undo. Keep its new items and restore the missing ones.
      return list.items.foldIndexed(this) { index, book, item ->
        book.restoreItem(list.key, item, NotePosition.of(list.items, index, NoteItem::id))
      }
    }
    if (lists.size >= MAX_LISTS) return this
    return copy(lists = position.insert(lists, list, NoteList::key), lastList = lastList ?: list.key.takeIf { wasCurrent },
      nextId = maxOf(nextId, (list.items.maxOfOrNull { it.id } ?: 0L) + 1))
  }

  fun restoreCheck(key: String, before: NoteItem, checkedAt: Long?): NotesBook {
    val list = list(key) ?: return this
    val items = list.items.map {
      if (it.id == before.id && it.checkedAt == checkedAt && it.addedAt == before.addedAt)
        it.copy(checkedAt = before.checkedAt)
      else it
    }
    return replace(list.copy(items = items))
  }

  /** Why [text] cannot be a note here, or the new text of the note [replacing]; null when it fits whole. */
  fun noteRefusal(text: String, replacing: Long? = null): String? {
    val clean = cleanNote(text)
    val before = notes.firstOrNull { it.id == replacing }?.text
    // An older note is never locked: it can always be left the same size or shorter.
    if (before != null && clean.length <= before.length && size(clean) <= size(before)) return null
    if (clean.length > MAX_NOTE_CHARS) return NotesSpeech.NOTE_TOO_LONG
    return NotesSpeech.NOTES_NO_SPACE.takeIf { notesSize() - (before?.let(::size) ?: 0) + size(clean) > MAX_NOTES_BYTES }
  }

  /** What the loose notes take in a copy, in bytes. */
  fun notesSize(): Int = notes.sumOf { size(it.text) }

  /** Changes a loose note; the same book when the new text is empty or does not fit ([noteRefusal]). */
  fun editNote(id: Long, text: String): NotesBook {
    val clean = cleanNote(text)
    if (keyOf(clean).isBlank() || noteRefusal(clean, replacing = id) != null) return this
    return copy(notes = notes.map { if (it.id == id) it.copy(text = clean, key = keyOf(clean)) else it })
  }

  fun editItem(key: String, id: Long, text: String): NotesBook {
    val list = list(key) ?: return this
    val clean = clean(text, MAX_ITEM_CHARS)
    val itemKey = keyOf(clean)
    if (itemKey.isBlank() || list.items.any { it.id != id && it.key == itemKey }) return this
    return replace(list.copy(items = list.items.map { if (it.id == id) it.copy(text = clean, key = itemKey) else it }))
  }

  /** Crossed-out items older than a day go; nothing else changes. */
  fun prune(now: Long): NotesBook {
    if (lists.none { l -> l.items.any { expired(it, now) } }) return this
    return copy(lists = lists.map { l -> l.copy(items = l.items.filterNot { expired(it, now) }) })
  }

  /** The list «la lista» means now: the last one used, or «súper» when none was. */
  fun currentListKey(): String = lastList?.takeIf { list(it) != null } ?: NotesLists.DEFAULT_KEY

  private fun mark(key: String, texts: List<String>, change: (NoteItem) -> NoteItem): Change {
    val keys = texts.map(::keyOf)
    // «Ya compré la yerba»: the list named, else the one that has it, else the current one.
    val target = list(key)?.takeIf { l -> keys.any { k -> l.items.any { matches(it.key, k) } } }
      ?: lists.firstOrNull { l -> keys.all { k -> l.items.any { matches(it.key, k) } } }
      ?: return Change(this, null, emptyList(), texts)
    val done = ArrayList<String>()
    val items = target.items.map { item ->
      if (item.checkedAt == null && keys.any { matches(item.key, it) }) { done += item.text; change(item) } else item
    }
    val skipped = texts.filterIndexed { i, _ -> target.items.none { matches(it.key, keys[i]) } }
    return Change(replace(target.copy(items = items, usedAt = items.maxOf { it.addedAt }.coerceAtLeast(target.usedAt))).copy(lastList = target.key),
      target.key, done, skipped)
  }

  private fun replace(list: NoteList): NotesBook = copy(lists = lists.map { if (it.key == list.key) list else it })

  companion object {
    const val CHECKED_KEEP_MILLIS = 24 * 60 * 60 * 1000L
    const val MAX_LISTS = 20
    const val MAX_ITEMS = 100
    /** Loose notes a new one may join (1.101.0; it was 100). Never a reason to drop one that is already saved. */
    const val MAX_NOTES = 1000
    const val MAX_ITEM_CHARS = 80
    /** 1.113.0: the same limit as «IA» on a dictation. A longer text is refused, never cut. */
    const val MAX_NOTE_CHARS = com.example.speech.DictationRewriter.MAX_TEXT
    /** 1.113.0: all the loose notes together, so that a whole backup stays under its own 8 MB. */
    const val MAX_NOTES_BYTES = 4 * 1_048_576

    fun expired(item: NoteItem, now: Long) = item.checkedAt != null && now - item.checkedAt >= CHECKED_KEEP_MILLIS

    private val articles = setOf("el", "la", "los", "las", "un", "una", "unos", "unas")

    /** «La leche», «leche», «Leche.»: the same item ([PhraseCanonicalizer] over the words without articles). */
    fun keyOf(text: String): String {
      val words = PhoneCommandParser.normalize(text).split(' ').filter { it.isNotEmpty() }
      val body = words.dropWhile { it in articles }.ifEmpty { words }
      return PhraseCanonicalizer.canonical(body.joinToString(" "))
    }

    /** One item matches what was said if the canonical forms are equal, or one is the other plus a plural «s». */
    fun matches(itemKey: String, said: String): Boolean =
      itemKey == said || itemKey == said + "s" || itemKey + "s" == said || itemKey == said + "es" || itemKey + "es" == said

    /** A loose note as written: its lines and its punctuation stay. Never cut. */
    internal fun cleanNote(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').trim()

    /** The note inside a spoken order («anotá: llamar al contador.»): one line, without what closes the sentence. */
    internal fun cleanSpoken(text: String): String = clean(text, Int.MAX_VALUE)

    /** Bytes of [text] inside a JSON string, in UTF-8. */
    internal fun size(text: String): Int = text.sumOf { c ->
      when {
        c == '"' || c == '\\' || c == '/' || c == '\n' || c == '\t' -> 2
        c.code < 0x20 -> 6
        c.code < 0x80 -> 1
        c.code < 0x800 || c.isSurrogate() -> 2
        else -> 3
      }
    }

    internal fun clean(text: String, max: Int): String =
      text.trim().trim('.', ',', ';', ':', '!', '¡', '¿', '?', '"', '«', '»', '“', '”').trim().replace(Regex("\\s+"), " ").take(max)

    fun encode(book: NotesBook): String = JSONObject().put("v", 1).put("nextId", book.nextId).put("lastList", book.lastList ?: JSONObject.NULL)
      .put("lists", JSONArray(book.lists.map { list ->
        JSONObject().put("key", list.key).put("name", list.name).put("usedAt", list.usedAt).put("items", items(list.items))
      })).put("notes", items(book.notes)).toString()

    private fun items(items: List<NoteItem>) = JSONArray(items.map {
      JSONObject().put("id", it.id).put("text", it.text).put("addedAt", it.addedAt).apply { it.checkedAt?.let { c -> put("checkedAt", c) } }
    })

    /** Throws on a malformed file; the caller sets it aside ([DurableFiles.readOrSetAside]). */
    fun decode(text: String): NotesBook {
      val json = JSONObject(text)
      fun items(array: JSONArray?, clean: (String) -> String): List<NoteItem> = (0 until (array?.length() ?: 0)).map { i ->
        val o = array!!.getJSONObject(i)
        val value = clean(o.getString("text"))
        require(keyOf(value).isNotBlank()) { "ítem vacío" }
        NoteItem(o.getLong("id"), value, keyOf(value), o.getLong("addedAt"), if (o.has("checkedAt")) o.getLong("checkedAt") else null)
      }.distinctBy { it.key }
      val lists = json.optJSONArray("lists")
      val decoded = (0 until (lists?.length() ?: 0)).map { i ->
        val o = lists!!.getJSONObject(i)
        val name = clean(o.getString("name"), 40)
        val key = NotesLists.keyOf(name)
        require(key.isNotBlank()) { "lista sin nombre" }
        NoteList(key, name, items(o.optJSONArray("items")) { clean(it, MAX_ITEM_CHARS) }.take(MAX_ITEMS), o.optLong("usedAt", 0L))
      }.distinctBy { it.key }.take(MAX_LISTS)
      val notes = items(json.optJSONArray("notes"), ::cleanNote)
      val maxId = (decoded.flatMap { it.items } + notes).maxOfOrNull { it.id } ?: 0L
      val last = json.optString("lastList").takeIf { json.has("lastList") && !json.isNull("lastList") && it.isNotBlank() }
      return NotesBook(decoded, notes, last?.takeIf { k -> decoded.any { it.key == k } }, maxOf(json.optLong("nextId", 1L), maxId + 1))
    }
  }
}

/** The place of a deleted row among its immediate neighbors (1.63.0). */
data class NotePosition<K>(val index: Int, val previous: K?, val next: K?) {
  internal fun <T> insert(rows: List<T>, row: T, key: (T) -> K): List<T> {
    val after = rows.indexOfFirst { key(it) == next }
    val before = rows.indexOfFirst { key(it) == previous }
    val insertion = when {
      after >= 0 -> after
      before >= 0 -> before + 1
      else -> index.coerceIn(0, rows.size)
    }
    return rows.toMutableList().apply { add(insertion, row) }
  }

  companion object {
    fun <T, K> of(rows: List<T>, index: Int, key: (T) -> K) =
      NotePosition(index, rows.getOrNull(index - 1)?.let(key), rows.getOrNull(index + 1)?.let(key))
  }
}

/** List names: «lista del súper», «de compras», «del supermercado» are one list; any other is its own. */
object NotesLists {
  const val DEFAULT_KEY = "super"
  const val DEFAULT_NAME = "súper"
  private val supermarket = setOf("super", "supermercado", "compras", "mercado", "almacen", "la compra", "compra", "chino")

  /** The supermarket's name that [text] starts with, when something follows it: «compras pan y leche» → «compras». */
  internal fun namedFirst(text: String): String? =
    supermarket.sortedByDescending { it.length }.firstOrNull { text.startsWith("$it ") }

  /** Normalized key of a spoken or written list name; «súper» for the supermarket's synonyms. */
  fun keyOf(name: String): String {
    val words = PhoneCommandParser.normalize(name).split(' ').filter { it.isNotEmpty() }.toMutableList()
    if (words.firstOrNull() == "lista") words.removeAt(0)
    while (words.firstOrNull() in setOf("del", "de", "la", "las", "los", "el", "para")) words.removeAt(0)
    val key = words.joinToString(" ")
    return if (key in supermarket) DEFAULT_KEY else key
  }

  /** The shown name for [raw]: «súper» for its synonyms, else the words as said, without «lista de». */
  fun displayOf(raw: String): String {
    val key = keyOf(raw)
    if (key == DEFAULT_KEY) return DEFAULT_NAME
    val words = raw.trim().split(Regex("\\s+")).toMutableList()
    fun head() = PhoneCommandParser.normalize(words.firstOrNull() ?: "")
    if (head() == "lista") words.removeAt(0)
    while (head() in setOf("del", "de", "la", "las", "los", "el", "para")) words.removeAt(0)
    return words.joinToString(" ").trim('.', ',', '?', '!').ifBlank { key }.lowercase()
  }

  /** «la lista del súper», «la lista de la ferretería». */
  fun phrase(name: String): String = if (name == DEFAULT_NAME) "la lista del súper" else "la lista de $name"
}

/** What a request about notes asks. [list] null: «la lista» without a name. */
sealed interface NotesCommand {
  data class Add(val list: String?, val items: List<String>) : NotesCommand
  /** «Tachá el pan», «ya compré la yerba». */
  data class Check(val list: String?, val items: List<String>) : NotesCommand
  /** «Sacá la leche de la lista». */
  data class Remove(val list: String?, val items: List<String>) : NotesCommand
  data class Read(val list: String?) : NotesCommand
  data object Lists : NotesCommand
  /** «Vaciá la lista del súper»: always confirmed first. */
  data class Clear(val list: String?) : NotesCommand
  data class AddNote(val text: String) : NotesCommand
  data object ReadNotes : NotesCommand

  /** What a chain may carry: adding and removing items, never clearing nor sharing. */
  val chainable: Boolean get() = this is Add || this is Check || this is Remove
}

/**
 * «Anotá leche en la lista del súper», «¿qué hay en la lista?», «anotá que el lunes viene el plomero». Local and
 * deterministic: the whole phrase must have one of these shapes, else it is not a notes request. The order part goes
 * through [RequestSafetyPolicy] (conditions, hypotheses and prohibitions never run); what is noted is a literal payload,
 * like a quoted text. Every item must be in the words said ([grounded]), the same discipline as [SemanticCommandGuard].
 */
object NotesCommandParser {
  private const val ADD = "(?:anota|anotame|anotar|agrega|agregame|agregar|suma|sumame|sumar|pone|poneme|mete|meteme)"
  private const val LIST = "(?:a|en|para) (?:la |mi )?lista(?: (?:del?|de la|de los|de las|para el|para la) ([a-z0-9 ]+?))?"
  private const val REMOVE = "(?:saca|sacame|sacar|borra|borrame|quita|quitame|elimina)"
  private const val CHECK = "(?:tacha|tachame|tachar)"
  private val leading = Regex("^(?:(?:che|dale|bueno|a ver|eh|por favor|porfa)\\s+)+")

  private val addToList = Regex("^$ADD (?:tambien )?(.+?) $LIST(?: tambien)?$")
  /** «Anotá en la lista del súper tomate» (1.97.0): the list first; [namedFirst] says where its name ends. */
  private val listFirst = Regex("^$ADD (?:tambien )?(?:a|en) (?:la |mi )?lista (?:de la|de los|de las|del?|para el|para la) (.+)$")
  /** A list the person names with several words («regalos de navidad»), then its items. */
  private val anyName = Regex("^[a-z0-9]+(?: del? (?:la |las |los )?[a-z0-9]+)*(?= )")
  private val addAlso = Regex("^$ADD (?:tambien )(.+)$")
  private val addBare = Regex("^(?:anota|anotame|anotar) (.+)$")
  private val noteQue = Regex("^(?:anota|anotame|anotar|toma nota|tomame nota|hace una nota|haceme una nota)(?: de)? que (.+)$")
  private val removeFrom = Regex("^$REMOVE (.+?) de (?:la |mi )?lista(?: (?:del?|de la|de los|de las) ([a-z0-9 ]+?))?$")
  private val checkFrom = Regex("^$CHECK (.+?)(?: (?:de|en) (?:la |mi )?lista(?: (?:del?|de la|de los|de las) ([a-z0-9 ]+?))?)?$")
  private val bought = Regex("^ya (?:compre|consegui|traje) (.+)$")
  /** Lists that are not the person's notes: a playlist, the calendar. */
  private val foreignList = Regex("\\b(?:reproduccion|spotify|youtube|favoritos|canciones|temas|contactos)\\b")
  /** «Anotá en la agenda…», «anotá un turno»: the calendar's, never a note. */
  private val calendarWords = Regex("\\b(?:agenda|calendario|evento|turno|cita|alarma|recordatorio|reunion)\\b")
  private val readList = Regex("^(?:que (?:hay|tengo|queda|falta|anote) en|leeme|lee|mostrame|mostra|decime|deci|cual es) (?:la |mi )?lista(?: (?:del?|de la|de los|de las) ([a-z0-9 ]+?))?$")
  private val lists = Regex("^(?:que listas tengo|cuales son mis listas|mis listas|que listas hay|mostrame (?:mis|las) listas|leeme (?:mis|las) listas)$")
  private val clear = Regex("^(?:vacia|vaciame|vaciar|borra|borrame|limpia) (?:toda )?(?:la |mi )?lista(?: (?:del?|de la|de los|de las) ([a-z0-9 ]+?))?$")
  private val readNotes = Regex("^(?:que anote|que notas tengo|mis notas|leeme (?:mis |las )?notas|mostrame (?:mis |las )?notas|que tengo anotado)$")
  private val infinitive = Regex("^[a-z]+(?:ar|er|ir)(?:le|la|lo|les|los|las|me|te|se)?$")
  private val articles = Regex("^(?:el|la|los|las|un|una|unos|unas) ")

  /** [listContext]: right after a list was shown («agregá también café» needs no list name). */
  fun parse(text: String, listContext: Boolean = false): NotesCommand? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.length > 400) return null
    // The note's text is literal (like a quoted payload); the order around it is checked as any other.
    val folded = CompoundRequestParser.fold(trimmed)
    val colon = trimmed.indexOf(':')
    if (colon > 0) {
      val head = normalized(trimmed.substring(0, colon))
      if (head in setOf("anota", "anotame", "nota", "toma nota", "tomame nota", "anotar")) {
        val body = NotesBook.cleanSpoken(trimmed.substring(colon + 1))
        return if (body.isBlank() || refused(trimmed.substring(0, colon))) null else NotesCommand.AddNote(body)
      }
    }
    val s = normalized(trimmed)
    noteQue.matchEntire(s)?.let { m ->
      if (calendarWords.containsMatchIn(m.groupValues[1].substringBefore(' '))) return null
      val range = locate(folded, m.groupValues[1]) ?: return null
      if (refused(trimmed.substring(0, range.first))) return null
      return NotesCommand.AddNote(NotesBook.cleanSpoken(trimmed.substring(range.first, range.last + 1)))
    }
    if (RequestSafetyPolicy.refusal(trimmed) != null && !RequestSafetyPolicy.isQuestion(trimmed)) return null
    readNotes.matchEntire(s)?.let { return NotesCommand.ReadNotes }
    lists.matchEntire(s)?.let { return NotesCommand.Lists }
    readList.matchEntire(s)?.let { return NotesCommand.Read(listName(it.groups[1]?.value)) }
    clear.matchEntire(s)?.let { return NotesCommand.Clear(listName(it.groups[1]?.value)) }
    listFirst.matchEntire(s)?.let { m ->
      val rest = m.groupValues[1].replaceFirst(": ", " ")
      // «En la lista de regalos de Ana: un libro»: the colon says where the name ends.
      val named = if (colon > 0) listFirst.matchEntire(normalized(trimmed.substring(0, colon)))?.groupValues?.get(1) else null
      val name = named?.takeIf { rest.startsWith("$it ") } ?: NotesLists.namedFirst(rest) ?: anyName.find(rest)?.value
      if (name != null && !foreignList.containsMatchIn(name))
        return items(trimmed, folded, rest.removePrefix(name).trim())?.let { NotesCommand.Add(name, it) }
      if (name != null) return null
    }
    addToList.matchEntire(s)?.let { m ->
      if (m.groups[2]?.value?.let(foreignList::containsMatchIn) == true) return null
      return items(trimmed, folded, m.groupValues[1])?.let { NotesCommand.Add(listName(m.groups[2]?.value), it) }
    }
    removeFrom.matchEntire(s)?.let { m -> return items(trimmed, folded, m.groupValues[1])?.let { NotesCommand.Remove(listName(m.groups[2]?.value), it) } }
    checkFrom.matchEntire(s)?.let { m -> return items(trimmed, folded, m.groupValues[1])?.let { NotesCommand.Check(listName(m.groups[2]?.value), it) } }
    bought.matchEntire(s)?.let { m -> return items(trimmed, folded, m.groupValues[1])?.let { NotesCommand.Check(null, it) } }
    if (listContext) addAlso.matchEntire(s)?.let { m -> return items(trimmed, folded, m.groupValues[1])?.let { NotesCommand.Add(null, it) } }
    addBare.matchEntire(s)?.let { m ->
      val body = m.groupValues[1]
      if (calendarWords.containsMatchIn(body)) return null
      val first = body.substringBefore(' ')
      // «Anotá llamar al contador»: an infinitive or a long phrase is a note; «anotá pan» goes to the list.
      if (infinitive.matches(first) && first !in setOf("azucar", "yogur", "pure") || body.split(' ').size > 4)
        return NotesCommand.AddNote(NotesBook.cleanSpoken(original(trimmed, folded, body) ?: body))
      return items(trimmed, folded, body)?.let { NotesCommand.Add(null, it) }
    }
    return null
  }

  /** «Leche, pan y huevos» → three items, each as said, without leading articles. Null when one is empty. */
  private fun items(original: String, folded: String, said: String): List<String>? {
    val source = original(original, folded, said) ?: said
    val parts = source.split(Regex("\\s*,\\s*|\\s+y\\s+|\\s+e\\s+(?=[iI])", RegexOption.IGNORE_CASE)).map { it.trim() }
    if (parts.isEmpty() || parts.any { it.isBlank() }) return null
    val cleaned = parts.map { part ->
      val folded2 = CompoundRequestParser.fold(part)
      val article = articles.find(folded2)
      NotesBook.clean(if (article != null) part.substring(article.value.length) else part, NotesBook.MAX_ITEM_CHARS)
    }
    if (cleaned.any { it.isBlank() } || cleaned.size > 20) return null
    // Grounded: every item is in the words said.
    val said2 = normalized(original)
    if (cleaned.any { normalized(it) !in said2 }) return null
    return cleaned
  }

  /** The words of [said] (normalized) as written in [original], with accents and capitals; null if not found. */
  private fun original(original: String, folded: String, said: String): String? =
    locate(folded, said)?.let { original.substring(it.first, it.last + 1) }

  /** Where the normalized words [said] are in [folded] (same length as the original text). */
  private fun locate(folded: String, said: String): IntRange? {
    val words = said.split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val pattern = Regex(words.joinToString("[^a-z0-9]+") { Regex.escape(it) })
    return pattern.findAll(folded).lastOrNull()?.range
  }

  private fun refused(order: String): Boolean = RequestSafetyPolicy.refusal(order) != null

  private fun listName(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

  internal fun normalized(text: String): String = PhoneCommandParser.normalize(text).replace(leading, "").let { s ->
    val head = PhoneCommandParser.requestHeadStart(s)
    s.substring(head).replace(PhoneCommandParser.courtesySuffix, "").trim()
  }
}

/** What the panel reads aloud or shows as a sentence: up to [MAX_SPOKEN] items, then «y N más». */
object NotesSpeech {
  const val MAX_SPOKEN = 8
  const val NOTES_FULL = "No la guardé: llegaste al máximo de ${NotesBook.MAX_NOTES} notas. Borrá alguna y probá de nuevo."
  const val NOTES_NO_SPACE = "No la guardé: tus notas ya ocupan todo el lugar que entra en la copia. Borrá alguna y probá de nuevo."
  const val NOTE_TOO_LONG = "No la guardé: es demasiado larga. Una nota admite hasta 20.000 caracteres."
  /** What is read aloud or put in a line of a long note; the note itself is whole in its card. */
  const val MAX_BRIEF = 280

  fun brief(note: String): String {
    val line = note.replace(Regex("\\s+"), " ")
    return if (line.length <= MAX_BRIEF) line else line.take(MAX_BRIEF).substringBeforeLast(' ') + "…"
  }

  fun list(list: NoteList?, name: String): String {
    val pending = list?.items?.filter { it.checkedAt == null }.orEmpty()
    if (pending.isEmpty()) return "${NotesLists.phrase(name).replaceFirstChar { it.uppercase() }} está vacía."
    return "En ${NotesLists.phrase(name)} hay ${enumerate(pending.map { it.text })}."
  }

  fun notes(notes: List<NoteItem>): String =
    if (notes.isEmpty()) "No tenés notas." else "Tus notas: ${enumerate(notes.map { brief(it.text) }, separator = "; ")}."

  fun lists(book: NotesBook): String =
    if (book.lists.isEmpty()) "Todavía no tenés listas." else "Tus listas: ${enumerate(book.lists.map { l ->
      val n = l.items.count { it.checkedAt == null }
      "${l.name} ($n)"
    })}."

  fun enumerate(items: List<String>, separator: String = ", "): String {
    val shown = items.take(MAX_SPOKEN)
    val rest = items.size - shown.size
    val joined = when {
      shown.size == 1 -> shown[0]
      rest > 0 -> shown.joinToString(separator)
      else -> shown.dropLast(1).joinToString(separator) + " y " + shown.last()
    }
    return if (rest > 0) "$joined y $rest más" else joined
  }

  /** The panel's line for a change: «Anoté leche y pan en la lista del súper.» */
  fun change(command: NotesCommand, change: NotesBook.Change, name: String): String {
    val where = NotesLists.phrase(name)
    val done = change.done
    val already = change.skipped
    return when (command) {
      is NotesCommand.Add -> when {
        done.isEmpty() && already.isNotEmpty() -> "${enumerate(already).replaceFirstChar { it.uppercase() }} ya está en $where."
        done.isEmpty() -> "No anoté nada."
        else -> "Anoté ${enumerate(done)} en $where." + if (already.isNotEmpty()) " ${enumerate(already).replaceFirstChar { it.uppercase() }} ya estaba." else ""
      }
      is NotesCommand.Check -> if (done.isEmpty()) "No encontré ${enumerate(command.items)} en tus listas." else "Taché ${enumerate(done)}."
      is NotesCommand.Remove -> if (done.isEmpty()) "No encontré ${enumerate(command.items)} en $where." else "Saqué ${enumerate(done)} de $where."
      is NotesCommand.Clear -> "Vacié $where."
      is NotesCommand.AddNote -> when {
        change.refusal != null -> change.refusal
        done.isEmpty() -> "Esa nota ya estaba."
        else -> "Anoté: ${brief(done.first())}"
      }
      else -> ""
    }
  }
}
