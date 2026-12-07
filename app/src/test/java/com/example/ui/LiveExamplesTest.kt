package com.example.ui

import com.example.ui.UserCapabilityCatalog.Requirement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveExamplesTest {
  private val personal = LiveExamples.Sources(
    nicknames = listOf("mamá"), lists = listOf("súper", "ferretería"), places = listOf("casa", "trabajo"),
    weatherLocality = "Rosario", learned = listOf("Buenas noches"), day = "2026-12-07",
  )

  @Test fun `music playing comes first, with pause and next`() {
    val examples = LiveExamples.build(personal.copy(musicPlaying = true))
    assertEquals(listOf("Pausá la música", "Siguiente canción"), examples.take(2))
    assertTrue(examples.size <= LiveExamples.MAX)
  }

  @Test fun `without personal data, a short generic set`() {
    val examples = LiveExamples.build(LiveExamples.Sources(day = "2026-12-07"))
    assertEquals(LiveExamples.fallback, examples)
    // What needs a missing permission is left out of the generic set too.
    assertFalse(LiveExamples.build(LiveExamples.Sources(missing = setOf(Requirement.CALENDAR))).contains("¿Qué tengo mañana?"))
  }

  @Test fun `nothing already in the chips, and nothing twice`() {
    val examples = LiveExamples.build(personal, exclude = listOf("buenas noches", "¿Qué hay en la lista del súper?"))
    assertFalse(examples.any { it.equals("Buenas noches", ignoreCase = true) })
    assertFalse(examples.contains("¿Qué hay en la lista del súper?"))
    assertEquals(examples.distinct(), examples)
  }

  @Test fun `the same all day, from the person's own data only`() {
    assertEquals(LiveExamples.build(personal), LiveExamples.build(personal))
    val examples = LiveExamples.build(personal, max = 20)
    assertTrue(examples.contains("Llamá a mamá"))
    assertTrue(examples.toString(), examples.contains("Llevame a casa"))
    assertTrue(examples.contains("Llevame al trabajo"))
    assertTrue(examples.contains("Anotá pan en la lista de ferretería"))
    // A missing contacts permission: no call examples.
    assertFalse(LiveExamples.build(personal.copy(missing = setOf(Requirement.CONTACTS)), max = 20).any { it.startsWith("Llamá") })
  }

  @Test fun `the moment of the day`() {
    assertTrue(LiveExamples.build(personal.copy(hour = 23)).contains("Poné una alarma a las 7 de la mañana"))
    assertTrue(LiveExamples.build(personal.copy(alarmTomorrow = true)).contains("¿A qué hora me despierto?"))
    assertTrue(LiveExamples.build(personal.copy(headphones = true)).contains("Leeme la lista del súper"))
  }
}
