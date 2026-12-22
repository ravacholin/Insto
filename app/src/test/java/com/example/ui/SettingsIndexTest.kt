package com.example.ui

import com.example.phone.PhoneCommandParser
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIndexTest {
  private fun source(name: String): String {
    val path = "src/main/java/com/example/ui/$name"
    return listOf(File(path), File("app/$path")).first { it.exists() }.readText()
  }

  /** The index and the screen say the same: every section has its content, and no content is out of the index. */
  @Test fun everySectionHasItsContentAndNothingElse() {
    val text = source("screens/SettingsSections.kt")
    val constants = Regex("const val (\\w+) = \"(\\w+)\"").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    val keys = Regex("SettingsEntry\\(\\s*(?:\"(\\w+)\"|SettingsKeys\\.(\\w+))").findAll(text).map { m ->
      m.groupValues[1].ifEmpty { constants.getValue(m.groupValues[2]) }
    }.toList()
    assertEquals(SettingsIndex.sections.map { it.key }.sorted(), keys.sorted())
    assertTrue(SettingsIndex.settings.all { SettingsIndex.section(it.section) != null })
  }

  /** No category is a catch-all again: each has a few sections, and each section is in one of them. */
  @Test fun theCategoriesAreBalanced() {
    val sizes = SettingsIndex.sections.groupingBy { it.group }.eachCount()
    assertEquals(SettingsIndex.groups.toSet(), sizes.keys)
    assertTrue("$sizes", sizes.values.all { it in 2..7 })
    assertEquals(SettingsIndex.groups.size, SettingsIndex.groups.map { it.key }.toSet().size)
  }

  /** The buttons of the panel's errors and of the Centro de salud lead to sections that exist. */
  @Test fun everyLinkToASectionLeadsSomewhere() {
    val links = Regex("OpenSettings\\(\"(\\w+)\"").findAll(source("PanelErrors.kt")).map { it.groupValues[1] }.toSet() +
      listOf("ai.learned_phrases", "ai.gemini", "agent.slack", "instinct.channel", "omniremote", "alarm.listening", "screen.capture",
        "whatsapp.autosend", "whatsapp.reply", "assistant.role", "routes.key", "spotify", "location.background",
        com.example.phone.ShortcutResolver.CAPABILITY).map { checkNotNull(HealthFixes.section(it)) { it } }
    assertEquals(emptySet<String>(), links - SettingsIndex.sections.map { it.key }.toSet())
    assertEquals("whatsapp_reply", HealthFixes.section("whatsapp.reply"))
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

  /** A section named by its title comes before the settings inside it, and those before a mere keyword. */
  @Test fun searchPutsWhatIsNamedFirst() {
    assertEquals("Lugares", SettingsIndex.search("lugares").first().let { it.setting?.title ?: it.section.title })
    assertEquals("Botón flotante", SettingsIndex.search("botón flotante").first().setting?.title)
    assertEquals("Abrir con la tecla de volumen", SettingsIndex.search("volumen").first().setting?.title)
  }

  @Test fun eachSettingIsFoundWhereItsControlLives() {
    assertEquals("panel", SettingsIndex.search("teclado").first().section.key)
    assertEquals("chatgpt", SettingsIndex.search("enviar capturas").first().section.key)
    assertEquals("context", SettingsIndex.search("compartís").first().section.key)
    assertEquals("health", SettingsIndex.search("arreglar").first().section.key)
    assertEquals("health", SettingsIndex.parseVoice("abrí los ajustes de salud")?.sectionKey)
  }
}
