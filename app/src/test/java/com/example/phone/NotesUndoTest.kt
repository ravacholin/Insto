package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotesUndoTest {
  @Test fun restoresTheNoteAmongItsNeighborsAndKeepsNewNotes() {
    val before = NotesBook().addNote("Primera", 1).book.addNote("Segunda", 2).book
    val note = before.notes.first()
    val position = NotePosition.of(before.notes, 0, NoteItem::id)
    val current = before.deleteNote(note.id).addNote("Por voz", 3).book
    val restored = current.restoreNote(note, position)
    assertEquals(listOf("Por voz", "Segunda", "Primera"), restored.notes.map { it.text })
    assertEquals(current.nextId, restored.nextId)
  }

  @Test fun restoresADeletedItemAlongsideLaterAdditions() {
    val before = NotesBook().add("super", "súper", listOf("café", "pan", "leche"), 1).book
    val items = before.list("super")!!.items
    val deleted = items[1]
    val current = before.deleteItem("super", deleted.id).add("super", "súper", listOf("huevos"), 2).book
    val restored = current.restoreItem("super", deleted, NotePosition.of(items, 1, NoteItem::id))
    assertEquals(listOf("café", "pan", "leche", "huevos"), restored.list("super")!!.items.map { it.text })
  }

  @Test fun restoresAListWithoutOverwritingWhatVoiceAddedToIt() {
    val before = NotesBook().add("super", "súper", listOf("café", "pan"), 1).book
    val previous = before.list("super")!!
    val current = before.deleteList("super").add("super", "súper", listOf("pan", "leche"), 2).book
    val restored = current.restoreList(previous, NotePosition.of(before.lists, 0, NoteList::key), wasCurrent = true)
    val items = restored.list("super")!!.items
    assertEquals(setOf("café", "pan", "leche"), items.map { it.text }.toSet())
    assertEquals(current.list("super")!!.items.first(), items.single { it.text == "pan" })
  }

  @Test fun undoCheckKeepsEditsAndSkipsAChangedCheck() {
    val before = NotesBook().add("super", "súper", listOf("café"), 1).book
    val item = before.list("super")!!.items.single()
    val checked = before.toggle("super", item.id, 2).editItem("super", item.id, "café molido")
    val restored = checked.restoreCheck("super", item, 2).list("super")!!.items.single()
    assertEquals("café molido", restored.text)
    assertNull(restored.checkedAt)

    val rechecked = checked.toggle("super", item.id, 3).toggle("super", item.id, 4)
    assertEquals(rechecked, rechecked.restoreCheck("super", item, 2))
  }

  @Test fun undoUncheckRestoresTheOriginalCheck() {
    val before = NotesBook().add("super", "súper", listOf("café"), 1).book.toggle("super", 1, 2)
    val item = before.list("super")!!.items.single()
    val unchecked = before.toggle("super", item.id, 3)
    assertEquals(item, unchecked.restoreCheck("super", item, null).list("super")!!.items.single())
  }
}
