package com.example.phone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SceneParserTest {
  private val clase = SceneDefinition("a", "clase", listOf("aula"), listOf(SceneStep.Dnd(true), SceneStep.PauseMedia))
  private val rodaje = SceneDefinition("b", "Modo rodaje", emptyList(), listOf(SceneStep.Ringer(RingerChoice.SILENT)))

  @Before fun setUp() { SceneParser.entries = listOf(clase, rodaje).map(SceneParser::entry) }
  @After fun tearDown() { SceneParser.entries = emptyList() }

  private fun scene(text: String) = (PhoneCommandParser().parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Scene

  @Test fun invocationWithAndWithoutVerb() {
    assertEquals(PhoneCommand.Scene("clase"), scene("Modo clase"))
    assertEquals(PhoneCommand.Scene("Modo rodaje"), scene("Activá modo rodaje"))
    assertEquals(PhoneCommand.Scene("clase"), scene("poné el modo aula"))
    assertNull(SceneParser.parse("clase"))
    assertNull(SceneParser.parse("modo avion"))
  }

  @Test fun durationIsReadLocally() {
    assertEquals(PhoneCommand.Scene("clase", seconds = 7200), scene("Modo clase por dos horas"))
    assertEquals(PhoneCommand.Scene("Modo rodaje", seconds = 2700), scene("activá modo rodaje durante 45 minutos"))
    assertTrue(SceneParser.parse("modo clase por un rato") is PhoneRoute.Clarify)
  }

  @Test fun ending() {
    assertEquals(PhoneCommand.Scene("clase", end = true), scene("Terminá modo clase"))
    assertEquals(PhoneCommand.Scene("Modo rodaje", end = true), scene("salí del modo rodaje"))
    assertNull(SceneParser.parse("termina la reunion"))
  }

  @Test fun codecAndWording() {
    val command = PhoneCommand.Scene("clase", seconds = 3600)
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    assertEquals("Modo clase", SceneText.title("clase"))
    assertEquals("Modo rodaje", SceneText.title("modo rodaje"))
    assertEquals(listOf(clase, rodaje), SceneCodec.decode(SceneCodec.encode(listOf(clase, rodaje))))
  }

  @Test fun restoreKeepsAManualChange() {
    assertEquals(1, SceneRestore.back(previous = 1, applied = 2, current = 2))
    assertNull(SceneRestore.back(previous = 1, applied = 2, current = 3))
  }
}
