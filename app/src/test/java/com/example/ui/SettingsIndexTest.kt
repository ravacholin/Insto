package com.example.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIndexTest {
  private fun source(): String {
    val path = "src/main/java/com/example/ui/screens/AssistantSettingsScreen.kt"
    return listOf(File(path), File("app/$path")).first { it.exists() }.readText()
  }

  /** Every section of Ajustes has its entry in the index, so the search and the voice can find it. */
  @Test fun everySectionOfTheScreenIsIndexed() {
    val text = source()
    val constants = Regex("const val (\\w+) = \"(\\w+)\"").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    val keys = Regex("SettingsEntry\\(\\s*(?:\"(\\w+)\"|SettingsKeys\\.(\\w+))").findAll(text).map { m ->
      m.groupValues[1].ifEmpty { constants.getValue(m.groupValues[2]) }
    }.toSet()
    assertTrue(keys.size >= 20)
    val indexed = SettingsIndex.sections.map { it.key }.toSet()
    assertEquals(emptySet<String>(), keys - indexed)
    assertTrue(SettingsIndex.settings.all { s -> s.section in indexed })
  }

  @Test fun searchIgnoresAccentsCaseAndPartialWords() {
    assertTrue(SettingsIndex.search("CONVERSACIÓN").any { it.setting?.title == "Seguir escuchando después de responder" })
    assertTrue(SettingsIndex.search("vibra").any { it.section.key == "feedback" })
    assertTrue(SettingsIndex.search("").isEmpty())
  }

  @Test fun voiceOpensASectionOrASearch() {
    assertEquals("weather", SettingsIndex.parseVoice("abrí los ajustes del clima")?.sectionKey)
    assertEquals("places", SettingsIndex.parseVoice("configurá los lugares")?.sectionKey)
    assertEquals(SettingsIndex.Target(null, "algo raro"), SettingsIndex.parseVoice("abrí los ajustes de algo raro"))
    assertTrue(SettingsIndex.parseVoice("ajustes de Instinct") != null)
    assertNull(SettingsIndex.parseVoice("configurá una alarma a las 7"))
    assertNull(SettingsIndex.parseVoice("abrí los ajustes del wifi", androidSettings = true))
  }

  /** 1.53.0: the words the search matches live in the index only; the screen does not repeat them. */
  @Test fun theScreenTakesItsKeywordsFromTheIndex() {
    val text = source()
    assertTrue(text.contains("SettingsIndex.section(key)?.keywords"))
    assertTrue(Regex("SettingsEntry\\([^{]*,\\s*\"[a-z ñáéíóú]+\"\\)\\s*\\{").find(text) == null)
  }

  @Test fun eachSettingIsFoundWhereItsControlLives() {
    assertEquals("driving", SettingsIndex.search("boomerang").first().section.key)
    assertEquals("health", SettingsIndex.search("arreglar").first().section.key)
    assertEquals("health", SettingsIndex.parseVoice("abrí los ajustes de salud")?.sectionKey)
  }
}
