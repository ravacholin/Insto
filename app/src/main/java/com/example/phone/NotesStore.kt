package com.example.phone

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Notas y listas (1.40.0) on disk: one JSON file in `noBackupFilesDir`, rewritten whole on each change under the
 * file's lock ([DurableFiles]). Never the network. Android's backup does not copy it; Insto's own backup does
 * ([com.example.backup.NotesSection]). Crossed-out items older than a day are pruned on every read.
 */
class NotesStore internal constructor(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
  fun read(): NotesBook = synchronized(DurableFiles.lockFor(file)) {
    DurableFiles.readOrSetAside(file, NotesBook()) { NotesBook.decode(it) }.prune(clock())
  }

  /** Applies [change] to the current book and saves it; returns what [change] returned with the saved book. */
  fun <T> update(change: (NotesBook) -> Pair<NotesBook, T>): Pair<NotesBook, T> = synchronized(DurableFiles.lockFor(file)) {
    val (book, value) = change(DurableFiles.readForUpdate(file, NotesBook()) { NotesBook.decode(it) }.prune(clock()))
    write(book)
    book to value
  }

  fun replace(book: NotesBook) = synchronized(DurableFiles.lockFor(file)) { write(book) }

  private fun write(book: NotesBook) {
    // 1.43.0: one atomic write (AtomicFile). Before, a failed rename fell back to writing the file directly.
    DurableFiles.writeAtomically(file, NotesBook.encode(book))
    // A temporary left by an older version is no longer used.
    File(file.parentFile, file.name + ".tmp").takeIf { it.exists() }?.delete()
    changes.value = book
  }

  companion object {
    const val NOTES_FILE = "notes-lists.json"

    /** The last saved book, for the settings screen to follow changes made from the panel. */
    internal val changes = MutableStateFlow<NotesBook?>(null)
    val updates: StateFlow<NotesBook?> get() = changes

    fun of(context: Context) = NotesStore(File(context.applicationContext.noBackupFilesDir, NOTES_FILE))
  }
}
