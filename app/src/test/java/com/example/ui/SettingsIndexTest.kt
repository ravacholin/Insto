package com.example.ui

import com.example.phone.PhoneCommandParser
import java.io.File
import kotlinx.coroutines.runBlocking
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

  /** With the parser's reading first, as the panel does: «los ajustes del clima» also reads as an app of that name. */
  @Test fun theRealPathOpensInstosSectionAndLeavesAndroidItsOwn() = runBlocking {
    val parser = PhoneCommandParser()
    suspend fun section(text: String, vararg apps: String) = SettingsIndex.voiceTarget(text, parser.parse(text)) { name ->
      apps.any { PhoneCommandParser.normalize(it) == PhoneCommandParser.normalize(name) }
    }?.sectionKey
    assertEquals("weather", section("Abrí los ajustes del clima"))
    assertEquals("weather", section("abrí los ajustes de clima"))
    assertEquals("places", section("abrí los ajustes de lugares"))
    assertEquals("places", section("abrí los ajustes de los lugares"))
    assertEquals("places", section("Configurá los lugares"))
    // Android's, as always.
    for (text in listOf("abrí los ajustes del wifi", "abrí ajustes de wifi", "abrí los ajustes del bluetooth", "abrí los ajustes de la pantalla",
      "abrí los ajustes de batería", "abrí los ajustes del sonido", "abrí los ajustes de notificaciones", "abrí los ajustes de seguridad",
      "abrí Spotify", "activá el wifi")) assertNull(text, section(text))
    // Nothing of Insto's is called that: what it did before.
    assertNull(section("abrí los ajustes del microondas"))
    assertNull(section("abrí los ajustes del wifi de casa"))
    // An installed app with that very name wins.
    assertNull(section("Abrí los ajustes del clima", "Los ajustes del clima"))
    assertNull(section("abrí los ajustes de lugares", "Lugares"))
    assertEquals("places", section("abrí los ajustes de lugares", "Lugares cercanos"))
    assertNull(section("abrí ajustes de Spotify", "Spotify"))
    assertEquals("weather", section("Abrí los ajustes del clima", "Clima", "Spotify"))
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
