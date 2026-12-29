package com.example.backup

import com.example.phone.NotesBook
import org.json.JSONObject

/** The notes' store, behind an interface for tests. */
interface NotesAccess {
  fun read(): NotesBook
  fun write(book: NotesBook)
}

/**
 * «Notas y listas» (1.40.0): the lists with their items and the loose notes. Restoring replaces them, or adds what is
 * missing (same list and item by canonical form). Crossed-out items travel with the time they were crossed out, so
 * they still go a day later.
 */
class NotesSection(private val access: NotesAccess) : BackupSection {
  override val category = BackupCategory.NOTES

  override suspend fun export(): JSONObject? = encode(access.read())

  override suspend fun describeCurrent(): String? = describe(access.read())

  override fun validate(json: JSONObject) = CategorySummary(describe(decode(json)) ?: "Sin notas ni listas")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = decode(json)
    val replace = mode == RestoreMode.REPLACE
    fun left(merged: Merged?) = merged?.left?.takeIf { it > 0 }?.let {
      val why = if (merged.book.notes.size >= NotesBook.MAX_NOTES) "el máximo es de ${NotesBook.MAX_NOTES} notas" else "no hay más lugar para notas"
      "${if (it == 1) "1 nota queda" else "$it notas quedan"} afuera: $why. " +
        if (it == 1) "Sigue en la copia." else "Siguen en la copia."
    }
    val expected = left(if (replace) null else merge(access.read(), incoming))
    return object : PreparedChange {
      override val changes = listOf("Se restauran ${describe(incoming) ?: "las notas"}.")
      override val warnings = if (replace) listOf("Se reemplazan las notas y listas de este teléfono.") else emptyList()
      override val attention = listOfNotNull(expected).toMutableList()
      override suspend fun snapshot(): Restorable {
        val before = access.read()
        return Restorable { access.write(before) }
      }
      override suspend fun commit() {
        if (replace) return access.write(incoming)
        val merged = merge(access.read(), incoming)
        access.write(merged.book)
        // The notes may have changed since the preview.
        attention.clear()
        left(merged)?.let(attention::add)
      }
    }
  }

  companion object {
    /** Null when there is nothing to save. Also for the copy Android's backup takes ([AndroidCopy], 1.98.0). */
    fun encode(book: NotesBook): JSONObject? =
      book.takeIf { it.lists.isNotEmpty() || it.notes.isNotEmpty() }?.let { JSONObject(NotesBook.encode(it)) }

    /** Throws [IllegalArgumentException] for anything [NotesBook.decode] would not accept. */
    fun decode(json: JSONObject): NotesBook =
      runCatching { NotesBook.decode(json.toString()) }.getOrElse { throw IllegalArgumentException("Notas inválidas en el respaldo.") }

    private fun describe(book: NotesBook): String? {
      if (book.lists.isEmpty() && book.notes.isEmpty()) return null
      return listOfNotNull(book.lists.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "lista" else "listas"}" },
        book.notes.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "nota" else "notas"}" }).joinToString(" y ")
    }

    /** [left]: loose notes of the copy without room here. */
    class Merged(val book: NotesBook, val left: Int)

    /**
     * What is here plus what the copy has and this phone does not (by list name and item, canonically). What is here
     * always stays; of the copy's loose notes, the most recent ones that fit.
     */
    fun merge(local: NotesBook, incoming: NotesBook): Merged {
      var book = local
      val now = System.currentTimeMillis()
      for (list in incoming.lists) {
        book = book.add(list.key, list.name, list.items.filter { it.checkedAt == null }.map { it.text }, now).book
      }
      val here = book.notes.map { it.key }.toSet()
      val missing = incoming.notes.filter { it.key !in here }
      var bytes = book.notesSize()
      val room = (NotesBook.MAX_NOTES - book.notes.size).coerceAtLeast(0)
      val fit = ArrayList<com.example.phone.NoteItem>()
      for (note in missing) {
        val size = NotesBook.size(note.text)
        if (fit.size >= room) break
        if (note.text.length > NotesBook.MAX_NOTE_CHARS || bytes + size > NotesBook.MAX_NOTES_BYTES) continue
        fit += note
        bytes += size
      }
      for (note in fit.reversed()) book = book.addNote(note.text, now).book
      return Merged(book.copy(lastList = local.lastList ?: incoming.lastList), missing.size - fit.size)
    }
  }
}
