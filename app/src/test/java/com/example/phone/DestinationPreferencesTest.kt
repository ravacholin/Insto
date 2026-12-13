package com.example.phone

import org.junit.Assert.*
import org.junit.Test

class DestinationPreferencesTest {
  private class Memory : DestinationPreferences.Storage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
  }

  @Test fun aDestinationIsOfferedOnlyAfterRepeatedManualChoicesAndRememberedOnlyWhenAuthorized() {
    val storage = Memory()
    val prefs = DestinationPreferences(storage)
    val text = "Lo de los proveedores"
    assertFalse(prefs.noteCorrection(text, Destination.DOT))
    assertNull(prefs.offer(text))
    assertTrue(prefs.noteCorrection("lo de los proveedores", Destination.DOT))
    assertEquals(Destination.DOT, prefs.offer(text))
    // Offering is not remembering: nothing answers until the person accepts.
    assertNull(prefs.lookup(text))
    assertTrue(prefs.remember(text, Destination.DOT, 10))
    assertEquals(Destination.DOT, prefs.lookup("lo de los proveedores"))
    assertNull(prefs.offer(text))
    // It survives a new instance (and so a backup restore of the same preference file).
    assertEquals(Destination.DOT, DestinationPreferences(storage).lookup(text))
  }

  @Test fun aCorrectionToAnotherDestinationStartsAgain() {
    val prefs = DestinationPreferences(Memory())
    prefs.noteCorrection("resumime las novedades", Destination.DOT)
    assertFalse(prefs.noteCorrection("resumime las novedades", Destination.CHATGPT))
    assertNull(prefs.offer("resumime las novedades"))
  }

  @Test fun learnedDestinationsCanBeForgottenOneByOneOrAll() {
    val prefs = DestinationPreferences(Memory())
    prefs.remember("lo de los proveedores", Destination.DOT, 1)
    prefs.remember("dudas de gramática", Destination.CHATGPT, 2)
    assertEquals(2, prefs.entries().size)
    prefs.forget(prefs.entries().first { it.destination == Destination.DOT }.phrase)
    assertNull(prefs.lookup("lo de los proveedores"))
    assertEquals(Destination.CHATGPT, prefs.lookup("dudas de gramática"))
    prefs.clear()
    assertTrue(prefs.entries().isEmpty())
  }

  @Test fun tooShortRequestsAndUnreadableDataAreIgnored() {
    val storage = Memory().apply { value = "{no es json" }
    val prefs = DestinationPreferences(storage)
    assertTrue(prefs.entries().isEmpty())
    assertFalse(prefs.remember("eso", Destination.DOT, 1))
    assertNull(DestinationPreferences.key("eso"))
  }
}
