package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactMemoryTest {
  private fun entry(key: String, kind: ContactMemory.Kind, local: String = "1155550000") =
    ContactMemory.Entry(key, kind, 7, "María López", local, "+5491155550000")

  @Test fun nicknameOrders() {
    assertEquals(ContactMemory.Nickname("el contador", "Juan Pérez"), ContactMemory.parseNickname("guardá a Juan Pérez como el contador"))
    assertEquals(ContactMemory.Nickname("mamá", "María López"), ContactMemory.parseNickname("mamá es María López"))
    assertEquals("contador", ContactMemory.keyOf("el contador"))
  }

  @Test fun notNicknames() {
    assertNull(ContactMemory.parseNickname("¿mamá es María López?"))
    assertNull(ContactMemory.parseNickname("el clima es lindo"))
    assertNull(ContactMemory.parseNickname("la reunión es mañana"))
    assertNull(ContactMemory.parseNickname("no guardes a Juan como el contador"))
  }

  @Test fun nicknameWinsOverChoiceAndSplitsAMessage() {
    val book = ContactMemory.Book().remember(entry("colo", ContactMemory.Kind.CHOICE, "111111"))
      .remember(entry("colo", ContactMemory.Kind.NICKNAME))
    assertEquals(ContactMemory.Kind.NICKNAME, book.find("la Colo")!!.kind)
    val split = ContactMemory.split("la Colo que llego tarde", book)!!
    assertEquals("llego tarde", split.body)
  }

  @Test fun anOldNumberIsNeverUsed() {
    val e = entry("mama", ContactMemory.Kind.NICKNAME)
    assertTrue(ContactMemory.stillValid(e, listOf(ContactMemory.AgendaNumber("11 5555-0000", null))))
    assertFalse(ContactMemory.stillValid(e, listOf(ContactMemory.AgendaNumber("11 4444-0000", null))))
    assertFalse(ContactMemory.stillValid(e, emptyList()))
  }

  @Test fun encodesAndDecodes() {
    val book = ContactMemory.Book().remember(entry("mama", ContactMemory.Kind.NICKNAME))
    assertEquals(book.entries.map { it.copy(at = 0) }, ContactMemory.decode(ContactMemory.encode(book)).entries)
  }
}
