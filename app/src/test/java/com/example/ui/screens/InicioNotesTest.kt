package com.example.ui.screens

import com.example.phone.NotesBook
import com.example.phone.NotesSpeech
import com.example.phone.NotesStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.101.0: Inicio's «Nota nueva» gives up what was written only once it is kept. */
class InicioNotesTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotesStore(File(folder.root, "notes.json")) }

  /** Adds [text] and waits; what the field shows afterwards, and the error. */
  private fun add(text: String): Pair<String, String?> {
    var draft = text
    lateinit var notes: InicioNotes
    runBlocking { notes = InicioNotes(store, this); notes.addNote(text) { draft = "" } }
    return draft to notes.error
  }

  @Test fun aNoteThatDoesNotFitStaysWrittenWithTheReason() {
    val full = (1..NotesBook.MAX_NOTES).fold(NotesBook()) { book, i -> book.addNote("nota número $i", i.toLong()).book }
    store.replace(full)
    assertEquals("una más" to NotesSpeech.NOTES_FULL, add("una más"))
    assertEquals(full, store.read())
  }

  @Test fun aSavedNoteEmptiesTheField() {
    val (draft, error) = add("una más")
    assertEquals("", draft)
    assertNull(error)
    assertEquals("una más", store.read().notes.single().text)
  }

  @Test fun aNoteThatCouldNotBeWrittenStaysWritten() {
    File(folder.root, "notes.json").mkdir()
    assertEquals("una más" to "No se pudo guardar el cambio.", add("una más"))
  }
}
