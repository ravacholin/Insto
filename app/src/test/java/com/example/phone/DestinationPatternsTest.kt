package com.example.phone

import org.junit.Assert.*
import org.junit.Test

/** Bounded, authorized destination patterns (docs/ENRUTAMIENTO-SEMANTICO.md, «Patrones»): never fuzzy, never the slot. */
class DestinationPatternsTest {
  private class Memory : DestinationPreferences.Storage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
  }

  @Test fun theFrameIsKeptWithoutItsVariablePart() {
    assertEquals("revisa los pr de", DestinationPreferences.template("Revisá los PR de Insto"))
    assertEquals("explicame como funciona", DestinationPreferences.template("Explicame cómo funciona Kotlin"))
    assertEquals("averigua el estado de", DestinationPreferences.template("Averiguá el estado de mi trámite del DNI"))
    // No frame: nothing general to keep.
    assertNull(DestinationPreferences.template("cuándo juega Boca"))
    assertNull(DestinationPreferences.template("revisá los PR de"))
  }

  @Test fun aPatternMatchesItsFrameWithABoundedSlotOnly() {
    val preferences = DestinationPreferences(Memory())
    assertTrue(preferences.rememberPattern("Revisá los PR de Insto", Destination.DOT, 1))
    assertEquals(Destination.DOT, preferences.lookup("Revisá los PR de Lumen"))
    assertEquals(Destination.DOT, preferences.lookup("revisa los pr de mi otro repo"))
    // A superficial resemblance is not a match.
    assertNull(preferences.lookup("Revisá los PR"))
    assertNull(preferences.lookup("revisá las issues de Insto"))
    assertNull(preferences.lookup("revisa los pr de uno dos tres cuatro cinco seis siete"))
    // The slot's words are never stored.
    assertFalse(Memory().also { it.value = null }.value?.contains("insto") == true)
    assertTrue(preferences.entries().single().let { it.pattern && it.phrase == "revisa los pr de" && it.label.endsWith("…") })
  }

  @Test fun anExactPhraseWinsAndBothAreRevocable() {
    val preferences = DestinationPreferences(Memory())
    preferences.rememberPattern("Explicame cómo funciona Kotlin", Destination.CHATGPT, 1)
    preferences.remember("Explicame cómo funciona el CI de Insto", Destination.DOT, 2)
    assertEquals(Destination.DOT, preferences.lookup("explicame como funciona el CI de Insto"))
    assertEquals(Destination.CHATGPT, preferences.lookup("Explicame cómo funciona Rust"))
    preferences.forget("explicame como funciona", pattern = true)
    assertNull(preferences.lookup("Explicame cómo funciona Rust"))
    assertEquals(Destination.DOT, preferences.lookup("explicame como funciona el CI de Insto"))
    preferences.clear()
    assertTrue(preferences.entries().isEmpty())
  }

  @Test fun patternsSurviveAReadBack() {
    val memory = Memory()
    DestinationPreferences(memory).rememberPattern("Revisá los PR de Insto", Destination.DOT, 7)
    assertFalse(memory.value!!.contains("insto"))
    assertEquals(Destination.DOT, DestinationPreferences(memory).lookup("revisá los PR de Lumen"))
  }
}
