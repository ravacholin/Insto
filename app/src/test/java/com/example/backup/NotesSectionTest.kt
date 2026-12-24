package com.example.backup

import com.example.phone.NotesBook
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.101.0: restoring notes never takes one away, and says how many did not fit. */
class NotesSectionTest {
  private class Store(var book: NotesBook) : NotesAccess {
    override fun read() = book
    override fun write(book: NotesBook) { this.book = book }
  }
  private fun book(name: String, count: Int) =
    (1..count).fold(NotesBook()) { book, i -> book.addNote("$name $i", i.toLong()).book }

  private fun restore(local: NotesBook, copy: NotesBook, mode: RestoreMode): Pair<NotesBook, List<String>> = runBlocking {
    val store = Store(local)
    val change = NotesSection(store).prepare(NotesSection.encode(copy)!!, mode, RestoreOptions())
    val announced = change.attention.toList()
    change.commit()
    assertEquals(announced, change.attention)
    store.book to announced
  }

  @Test fun mergingKeepsWhatIsHereAndSaysHowManyStayedOut() {
    val local = book("acá", NotesBook.MAX_NOTES - 2)
    val (after, attention) = restore(local, book("copia", 5), RestoreMode.MERGE)
    assertEquals(NotesBook.MAX_NOTES, after.notes.size)
    assertTrue(after.notes.containsAll(local.notes))
    // The most recent ones of the copy are the ones that come in, in their order.
    assertEquals(listOf("copia 5", "copia 4"), after.notes.take(2).map { it.text })
    assertEquals(listOf("3 notas quedan afuera: el máximo es de 1000 notas. Siguen en la copia."), attention)
  }

  @Test fun aRepeatedNoteTakesNoPlace() {
    val local = book("acá", NotesBook.MAX_NOTES - 1)
    val (after, attention) = restore(local, NotesBook().addNote("nueva", 1).book.addNote("acá 3", 2).book, RestoreMode.MERGE)
    assertEquals("nueva", after.notes.first().text)
    assertTrue(attention.isEmpty())
  }

  @Test fun replacingBringsTheWholeCopy() {
    val copy = book("copia", 150)
    val (after, attention) = restore(book("acá", 3), copy, RestoreMode.REPLACE)
    assertEquals(copy.notes, after.notes)
    assertTrue(attention.isEmpty())
  }
}
