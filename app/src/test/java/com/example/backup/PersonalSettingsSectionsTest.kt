package com.example.backup

import com.example.data.PhraseRewrites
import com.example.phone.RingerChoice
import com.example.phone.SceneDefinition
import com.example.phone.SceneStep
import com.example.phone.SceneSuggestion
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.95.0: scenes, text replacements, destinations and suggestions in the copy, through the real manager. JVM only. */
class PersonalSettingsSectionsTest {
  private val password get() = "una clave larga de prueba".toCharArray()
  private val directory: File = Files.createTempDirectory("insto-personal").toFile()
  @After fun clean() { directory.deleteRecursively() }

  private class Prefs(val stored: MutableMap<String, Any> = HashMap()) : PreferencesAccess {
    override fun read(key: String): Any? = stored[key]
    override fun write(values: Map<String, Any?>) = values.forEach { (key, value) -> if (value == null) stored.remove(key) else stored[key] = value }
  }

  private inner class Phone {
    var scenes = emptyList<SceneDefinition>()
    var rules = emptyList<PhraseRewrites.Rule>()
    val routing = Prefs()
    val suggestions = Prefs()
    val manager = ConfigurationBackupManager(listOf(
      ScenesSection(object : ScenesAccess {
        override fun read() = scenes
        override fun write(scenes: List<SceneDefinition>) { this@Phone.scenes = scenes }
      }),
      RewritesSection(object : RewritesAccess {
        override fun read() = rules
        override fun write(rules: List<PhraseRewrites.Rule>) { this@Phone.rules = rules }
      }),
      RoutingSection(routing), SuggestionsSection(suggestions)),
      "1.95.0", 126, FileRestoreMarker(File(directory, "marker.json")), random = SecureRandom(), iterations = BackupCrypto.MIN_ITERATIONS)

    fun open(bytes: ByteArray) = (manager.open(bytes, password) as OpenResult.Ready).plan
    fun restore(plan: RestorePlan, mode: RestoreMode) = runBlocking { manager.restore(plan, plan.categories.associateWith { mode }, RestoreOptions()) }
  }

  private val teaching = SceneDefinition("id-clase", "Modo clase", listOf("dar clase"),
    listOf(SceneStep.Ringer(RingerChoice.VIBRATE), SceneStep.Timer(3600, "clase")), SceneSuggestion(setOf("trabajo"), listOf("clase")), 60)

  private fun entry(phrase: String, destination: String) = JSONObject().put("phrase", phrase).put("destination", destination).put("savedAt", 5)
  private fun destinations(corrections: Boolean, vararg entries: JSONObject) = JSONObject().put("entries", JSONArray(entries.toList()))
    .put("corrections", if (corrections) JSONObject().put("otra cosa", JSONObject().put("destination", "DOT").put("count", 1)) else JSONObject()).toString()

  private fun configured() = Phone().apply {
    scenes = listOf(teaching)
    rules = listOf(PhraseRewrites.Rule("poné lo mío", "poné la lista clase", 7))
    routing.stored.putAll(mapOf("instinct_keywords" to "fidelo\npepe", "RAIN" to "llueve", "auto_dot" to false,
      "destination_preferences" to destinations(true, entry("revisa insto", "DOT"))))
    suggestions.stored.putAll(mapOf("scenes" to true, "rain.alert" to 450, "rain.days" to setOf("2", "3")))
  }

  private fun file(categories: JSONObject): ByteArray = BackupCrypto.encrypt(
    JSONObject().put("format", "insto-config").put("schema", 1).put("createdAt", "2026-01-01T00:00:00Z").put("categories", categories)
      .toString().toByteArray(), password, SecureRandom(), BackupCrypto.MIN_ITERATIONS)

  @Test fun `a new copy brings the four to a clean phone, without what belongs to the old one`() {
    val a = configured()
    val bytes = runBlocking { a.manager.export(BackupCategory.entries.toSet(), password) }
    val b = Phone()
    val report = b.restore(b.open(bytes), RestoreMode.MERGE)
    assertTrue(report.failure, report.success)
    assertEquals(a.scenes, b.scenes)
    assertEquals(a.rules, b.rules)
    assertEquals(a.suggestions.stored, b.suggestions.stored)
    assertEquals(a.routing.stored - "destination_preferences", b.routing.stored - "destination_preferences")
    val destinations = JSONObject(b.routing.stored.getValue("destination_preferences") as String)
    assertEquals("revisa insto", destinations.getJSONArray("entries").getJSONObject(0).getString("phrase"))
    assertEquals("the corrections counted are history", 0, destinations.getJSONObject("corrections").length())
  }

  @Test fun `an old copy without them changes none of the four`() {
    val phone = configured()
    // The manager here only knows the four: what is left of an old copy is not theirs.
    val old = phone.manager.open(file(JSONObject().put("local_rules", JSONObject().put("v", 1)).put("scenes", JSONObject().put("v", 1).put("scenes", JSONArray()))), password)
    val report = phone.restore((old as OpenResult.Ready).plan, RestoreMode.MERGE)
    assertTrue(report.success)
    assertEquals(listOf(teaching), phone.scenes)
    assertEquals(3, phone.suggestions.stored.size)
  }

  @Test fun `an item that is not valid does not stop the rest`() {
    val scene = { name: String -> JSONObject().put("id", "x").put("name", name).put("steps", JSONArray()
      .put(JSONObject().put("type", "brightness").put("percent", 900)).put(JSONObject().put("type", "pause_media"))) }
    val bytes = file(JSONObject()
      .put("scenes", JSONObject().put("v", 1).put("scenes", JSONArray().put(scene("Cine")).put("basura").put(scene("")).put(scene("cine")).put(scene("Noche"))))
      .put("phrase_rewrites", JSONObject().put("v", 1).put("rules", JSONArray().put(JSONObject().put("from", "sí").put("to", "borrar todo"))
        .put(7).put(JSONObject().put("from", "lo de siempre").put("to", "poné música"))))
      .put("assistant_routing", JSONObject().put("v", 1).put("auto_dot", "quizás").put("auto_routing", false).put("TEMPERATURE", "calor").put("RAIN", "calor")
        .put("destinations", JSONArray().put(entry("revisa insto", "MARTE")).put(entry("Revisá Insto", "DOT")).put(entry("resumi esto", "CHATGPT"))))
      .put("proactive", JSONObject().put("v", 1).put("scenes", true).put("rain.alert", 9_999).put("rain.threshold", 80).put("rain.days", JSONArray().put(9)))
      .put("notes", "dañada"))
    val phone = Phone().apply { suggestions.stored["rain.alert"] = 400 }
    val plan = phone.open(bytes)
    assertEquals(setOf("Notas y listas"), plan.unavailable.keys)
    val report = phone.restore(plan, RestoreMode.REPLACE)
    assertTrue(report.failure, report.success)
    assertEquals(listOf("Cine", "Noche"), phone.scenes.map { it.name })
    assertEquals(2, phone.scenes.map { it.id }.toSet().size)
    assertTrue(phone.scenes.all { it.steps == listOf(SceneStep.PauseMedia) })
    assertEquals(listOf("lo de siempre"), phone.rules.map { it.from })
    assertEquals(setOf("auto_routing", "destination_preferences"), phone.routing.stored.keys)
    assertEquals(1, JSONObject(phone.routing.stored.getValue("destination_preferences") as String).getJSONArray("entries").length())
    assertEquals(mapOf<String, Any>("scenes" to true, "rain.threshold" to 80, "rain.alert" to 400), phone.suggestions.stored)
    assertTrue(report.attention.toString(), report.attention.size >= 4)
  }

  @Test fun `merging keeps what is on the phone and replacing goes back when something fails`() {
    val bytes = runBlocking { configured().manager.export(BackupCategory.entries.toSet(), password) }
    val mine = Phone().apply {
      scenes = listOf(teaching.copy(id = "mia", steps = emptyList()))
      rules = listOf(PhraseRewrites.Rule("Poné lo mío", "abrí Spotify"))
      routing.stored.putAll(mapOf("auto_dot" to true, "destination_preferences" to destinations(true, entry("revisa insto", "CHATGPT"))))
      suggestions.stored["scenes"] = false
    }
    val before = mine.routing.stored.getValue("destination_preferences")
    assertTrue(mine.restore(mine.open(bytes), RestoreMode.MERGE).success)
    assertEquals("mia", mine.scenes.single().id)
    assertEquals("abrí Spotify", mine.rules.single().to)
    assertEquals(true, mine.routing.stored["auto_dot"])
    assertEquals("llueve", mine.routing.stored["RAIN"])
    assertEquals(before, mine.routing.stored["destination_preferences"])
    assertEquals(false, mine.suggestions.stored["scenes"])
    assertEquals(450, mine.suggestions.stored["rain.alert"])

    val replaced = mine.restore(mine.open(bytes), RestoreMode.REPLACE)
    assertTrue(replaced.success)
    assertEquals(listOf(teaching), mine.scenes)
    val destinations = JSONObject(mine.routing.stored.getValue("destination_preferences") as String)
    assertEquals("DOT", destinations.getJSONArray("entries").getJSONObject(0).getString("destination"))
    assertEquals("what this phone counted stays", 1, destinations.getJSONObject("corrections").length())
  }

  @Test fun `an unreadable list makes only its category unavailable`() {
    val phone = Phone()
    val plan = phone.open(file(JSONObject().put("scenes", JSONObject().put("v", 1).put("scenes", "x"))
      .put("proactive", JSONObject().put("v", 1).put("scenes", true))))
    assertFalse(BackupCategory.SCENES in plan.categories)
    assertTrue(BackupCategory.SUGGESTIONS in plan.categories)
    assertNull(phone.suggestions.stored["scenes"])
  }

  @Test fun `the switches of Inicio, the appearance and the rest travel, each one checked`() = runBlocking<Unit> {
    fun phone(prefs: Prefs) = ConfigurationBackupManager(listOf(GeneralSection(prefs)), "1.122.0", 161,
      FileRestoreMarker(File(directory, "general.json")), random = SecureRandom(), iterations = BackupCrypto.MIN_ITERATIONS)
    val old = Prefs(hashMapOf("insto_appearance/motion_profile" to "fluid", "inicio_layout/hidden" to "tab_learn,log", "live_updates/stopwatch" to false,
      "context/ai" to true, "routes/mode" to "TRANSIT", "dot-tracking/delay_minutes" to com.example.phone.DotTracking.DELAY_CHOICES.last()))
    val bytes = phone(old).export(setOf(BackupCategory.GENERAL), password)
    val clean = Prefs()
    fun restore(json: ByteArray, to: Prefs, mode: RestoreMode) = phone(to).let { manager ->
      runBlocking { manager.restore((manager.open(json, password) as OpenResult.Ready).plan, mapOf(BackupCategory.GENERAL to mode), RestoreOptions()) } }
    assertTrue(restore(bytes, clean, RestoreMode.REPLACE).success)
    assertEquals(old.stored, clean.stored)

    val mine = Prefs(hashMapOf("routes/mode" to "WALKING"))
    restore(bytes, mine, RestoreMode.MERGE)
    assertEquals("WALKING" to "fluid", mine.stored["routes/mode"] to mine.stored["insto_appearance/motion_profile"])

    val broken = Prefs()
    val report = restore(file(JSONObject().put("general", JSONObject().put("v", 1).put("routes/mode", "TELEPORT").put("context/ai", "yes").put("live_updates/enabled", false))), broken, RestoreMode.MERGE)
    assertEquals(mapOf<String, Any>("live_updates/enabled" to false), broken.stored)
    assertTrue("${report.attention}", report.attention.single().contains("2 datos no válidos"))
  }
}
