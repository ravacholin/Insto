package com.example.phone

import com.example.backup.NotesAccess
import com.example.backup.NotesSection
import com.example.backup.RestoreMode
import com.example.backup.RestoreOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.113.0: a dictated note is kept whole, as written, or it is not kept and the reason is said. */
class LongNotesTest {
  private val text = ("Primer párrafo, con comas; y puntos.\n\n¿Y esto? «Sí».\n- uno\n- dos\n".repeat(200).take(8_690).trimEnd() + "?").let {
    it.padStart(8_691, 'a')
  }

  private class Store(var book: NotesBook = NotesBook()) : NotesAccess {
    override fun read() = book
    override fun write(book: NotesBook) { this.book = book }
  }

  @Test fun aLongNoteKeepsItsLinesAndPunctuationThroughEveryStep() {
    assertEquals(8_691, text.length)
    val change = NotesBook().addNote(text, 1)
    assertNull(change.refusal)
    val read = NotesBook.decode(NotesBook.encode(change.book))
    assertEquals(text, read.notes.single().text)
    val edited = read.editNote(read.notes.single().id, "$text\n\n¡Listo!")
    assertEquals("$text\n\n¡Listo!", edited.notes.single().text)
    for (mode in RestoreMode.entries) {
      val store = Store()
      runBlocking { NotesSection(store).prepare(NotesSection.encode(edited)!!, mode, RestoreOptions()).commit() }
      assertEquals("$text\n\n¡Listo!", store.book.notes.single().text)
    }
  }

  @Test fun aTextOverTheLimitIsRefusedWholeAndNeverCut() {
    val book = NotesBook().addNote("corta", 1).book
    val limit = "a".repeat(NotesBook.MAX_NOTE_CHARS)
    assertEquals(limit, book.addNote(limit, 2).book.notes.first().text)
    val change = book.addNote(limit + "b", 2)
    assertEquals(book, change.book)
    assertEquals(NotesSpeech.NOTE_TOO_LONG, change.refusal)
    assertEquals(NotesSpeech.NOTE_TOO_LONG, NotesSpeech.change(NotesCommand.AddNote(limit + "b"), change, ""))
    val id = book.notes.single().id
    assertEquals(book, book.editNote(id, limit + "b"))
    assertEquals(NotesSpeech.NOTE_TOO_LONG, book.noteRefusal(limit + "b", replacing = id))
  }

  @Test fun theNotesTogetherLeaveRoomForTheRestOfTheCopy() {
    var book = NotesBook()
    var i = 0
    while (true) {
      val change = book.addNote("nota ${i++} " + "ñ".repeat(19_900), 1)
      if (change.refusal != null) { assertEquals(NotesSpeech.NOTES_NO_SPACE, change.refusal); assertEquals(book, change.book); break }
      book = change.book
    }
    assertTrue(NotesBook.encode(book).toByteArray().size < com.example.backup.BackupCrypto.MAX_PLAINTEXT * 6 / 10)
    // A smaller edit still goes in, and a merge says what stayed out.
    assertEquals("corta", book.editNote(book.notes[3].id, "corta").notes[3].text)
    val store = Store(book)
    val copy = NotesBook().addNote("otra " + "é".repeat(19_000), 1).book
    val change = runBlocking { NotesSection(store).prepare(NotesSection.encode(copy)!!, RestoreMode.MERGE, RestoreOptions()).also { it.commit() } }
    assertEquals(book.notes, store.book.notes)
    assertEquals(listOf("1 nota queda afuera: no hay más lugar para notas. Sigue en la copia."), change.attention)
  }

  @Test fun theSizeOfANoteIsWhatItTakesInTheFile() {
    for (value in listOf("ñandú\n\"sí\"", "a\\b\tc", "emoji 😀 y 中"))
      assertEquals(org.json.JSONObject.quote(value).toByteArray().size - 2, NotesBook.size(value))
  }

  @Test fun listItemsStayAsTheyWere() {
    val book = NotesBook().add("super", "súper", listOf("Leche.\n descremada?"), 1).book
    assertEquals("Leche. descremada", book.list("super")!!.items.single().text)
  }

  @Test fun aLongNoteIsReadAloudInShort() {
    val book = NotesBook().addNote(text, 1).book
    assertTrue(NotesSpeech.notes(book.notes).length < 400)
  }
}
