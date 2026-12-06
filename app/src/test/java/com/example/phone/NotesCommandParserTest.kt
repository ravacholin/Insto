package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesCommandParserTest {
  @Test fun addsToTheShoppingList() {
    assertEquals(NotesCommand.Add("super", listOf("leche")), NotesCommandParser.parse("anotá leche en la lista del súper"))
    val two = NotesCommandParser.parse("agregá pan y huevos a la lista del súper") as NotesCommand.Add
    assertEquals(listOf("pan", "huevos"), two.items)
    assertEquals("super", NotesLists.keyOf("lista de compras"))
    assertEquals("super", NotesLists.keyOf("supermercado"))
  }

  @Test fun removesChecksReadsAndClears() {
    assertTrue(NotesCommandParser.parse("sacá la leche de la lista") is NotesCommand.Remove)
    assertTrue(NotesCommandParser.parse("tachá el pan") is NotesCommand.Check)
    assertTrue(NotesCommandParser.parse("ya compré la yerba") is NotesCommand.Check)
    assertTrue(NotesCommandParser.parse("¿qué hay en la lista del súper?") is NotesCommand.Read)
    assertTrue(NotesCommandParser.parse("¿qué listas tengo?") is NotesCommand.Lists)
    assertTrue(NotesCommandParser.parse("vaciá la lista del súper") is NotesCommand.Clear)
  }

  @Test fun looseNotes() {
    assertEquals(NotesCommand.AddNote("llamar al contador"), NotesCommandParser.parse("anotá: llamar al contador"))
    assertTrue(NotesCommandParser.parse("anotá que el lunes viene el plomero") is NotesCommand.AddNote)
    assertTrue(NotesCommandParser.parse("¿qué anoté?") is NotesCommand.ReadNotes)
  }

  @Test fun negationsAndOtherThingsAreNotNotes() {
    assertNull(NotesCommandParser.parse("no anotes leche en la lista"))
    assertNull(NotesCommandParser.parse("agregá una alarma a las 7"))
    assertNull(NotesCommandParser.parse("poné música"))
  }

  @Test fun noDuplicatesAndCrossedItemsGoAfterADay() {
    var book = NotesBook()
    book = book.add("super", "súper", listOf("leche"), 0).book
    val again = book.add("super", "súper", listOf("Leche"), 1)
    assertEquals(1, again.book.list("super")!!.items.size)
    book = again.book.check("super", listOf("leche"), 10).book
    assertEquals(1, book.prune(10 + NotesBook.CHECKED_KEEP_MILLIS - 1).list("super")!!.items.size)
    assertEquals(0, book.prune(10 + NotesBook.CHECKED_KEEP_MILLIS + 1).list("super")!!.items.size)
  }

  @Test fun speechSaysHowManyMore() {
    var book = NotesBook()
    book = book.add("super", "súper", (1..10).map { "cosa $it" }, 0).book
    assertTrue(NotesSpeech.list(book.list("super"), "súper").contains("y 2 más"))
  }
}
