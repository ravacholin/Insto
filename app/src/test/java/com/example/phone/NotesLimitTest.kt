package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.101.0: a loose note goes only when the person deletes it. */
class NotesLimitTest {
  private fun book(count: Int) = (1..count).fold(NotesBook()) { book, i -> book.addNote("nota número $i", i.toLong()).book }
  private val full by lazy { book(NotesBook.MAX_NOTES) }

  @Test fun noteOneHundredAndOneKeepsTheFirst() {
    val book = book(101)
    assertEquals(101, book.notes.size)
    assertEquals("nota número 1", book.notes.last().text)
    assertEquals(book, NotesBook.decode(NotesBook.encode(book)))
  }

  @Test fun aFullBookKeepsWhatItHasAndSaysWhy() {
    assertEquals(1000, full.notes.size)
    val change = full.addNote("una más", 5_000)
    assertEquals(full, change.book)
    assertTrue(change.full)
    assertTrue(change.done.isEmpty())
    assertEquals("No la guardé: llegaste al máximo de 1000 notas. Borrá alguna y probá de nuevo.",
      NotesSpeech.change(NotesCommand.AddNote("una más"), change, ""))
  }

  @Test fun aRepeatedNoteIsNotAFullBook() {
    val change = full.addNote("Nota número 7", 5_000)
    assertFalse(change.full)
    assertEquals("Esa nota ya estaba.", NotesSpeech.change(NotesCommand.AddNote("Nota número 7"), change, ""))
  }

  @Test fun noNoteOfAFileIsLeftOutForBeingMany() {
    val many = full.copy(notes = full.notes + NoteItem(9_000, "de otra versión", NotesBook.keyOf("de otra versión"), 1))
    val read = NotesBook.decode(NotesBook.encode(many)).notes
    assertEquals(1001, read.size)
    assertEquals("de otra versión", read.last().text)
  }

  @Test fun aDeletedNoteComesBackEvenIfItsPlaceWasTaken() {
    val note = full.notes[3]
    val position = NotePosition.of(full.notes, 3, NoteItem::id)
    assertEquals(full.notes, full.deleteNote(note.id).restoreNote(note, position).notes)
    val taken = full.deleteNote(note.id).addNote("por voz", 5_000).book
    assertTrue(note in taken.restoreNote(note, position).notes)
  }

  /** «Anotá que el lunes viene el plomero y recordame…» said «ya estaba» and saved nothing. */
  @Test fun theNoteOfARequestWithAReminderIsSaved() {
    val change = NotesBook().apply(NotesCommand.AddNote("viene el plomero"), "super", "súper", 1)
    assertEquals(listOf("viene el plomero"), change.book.notes.map { it.text })
    assertEquals(listOf("viene el plomero"), change.done)
  }

  @Test fun aStepOfAPlanIsRefusedOnlyWhenTheBookIsFull() {
    fun outcome(book: NotesBook, text: String) = NotesCommand.AddNote(text).let { StoreCommands.result(it, book.apply(it, "super", "súper", 5_000), "") }
    assertEquals(PhoneActionOutcome.REJECTED, outcome(full, "una más").outcome)
    assertEquals(NotesSpeech.NOTES_FULL, outcome(full, "una más").message)
    assertEquals(PhoneActionOutcome.COMPLETED, outcome(NotesBook(), "una más").outcome)
    assertEquals(PhoneActionOutcome.COMPLETED, outcome(full, "nota número 7").outcome)
  }
}
