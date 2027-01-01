package com.example.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.20.0: every store in the sources is classified in [BackupInventory]. A new file, preference key, DataStore or
 * SharedPreferences fails here until it is listed, so the backup never forgets a setting silently.
 */
class BackupInventoryTest {
  private val main: File = generateSequence(File("").absoluteFile) { it.parentFile }
    .first { File(it, "app/src/main/java").isDirectory || File(it, "src/main/java").isDirectory }
    .let { if (File(it, "app/src/main/java").isDirectory) File(it, "app/src/main/java") else File(it, "src/main/java") }

  private val sources by lazy { main.walkTopDown().filter { it.isFile && it.extension == "kt" }.associateWith { it.readText() } }

  private fun found(vararg patterns: Regex): Set<String> =
    sources.values.flatMap { text -> patterns.flatMap { p -> p.findAll(text).map { it.groupValues[1] }.toList() } }.toSet()

  @Test fun `every stored file in the sources is in the inventory`() {
    val files = found(
      Regex("""noBackupFilesDir, *"([^"]+)""""),
      Regex("""const val [A-Z_]*FILE[A-Z_]* *= *"([^"]+)""""),
      Regex("""const val MARKER *= *"([^"]+)""""),
      Regex("""WorkflowStore\([^,)]+(?:, *name *=)? *"([^"]+)"\)"""),
      Regex("""class WorkflowStore\([^)]*name: String = "([^"]+)""""),
    ) + found(Regex("""GroqKeyStore\([^,)]+, *"([^"]+)"\)""")).map { "$it-key.enc" } + "groq-key.enc"
    assertTrue("the scan finds the stores: $files", files.size > 30)
    val missing = files.filter { BackupInventory.named(it) == null }.sorted()
    assertEquals("Clasificá en BackupInventory: $missing", emptyList<String>(), missing)
  }

  @Test fun `every assistant preference key, DataStore and SharedPreferences is in the inventory`() {
    val repository = sources.entries.first { it.key.name == "AssistantPreferencesRepository.kt" }.value
    val keys = Regex("""(?:string|boolean|int|long|float)PreferencesKey\("([^"]+)"\)""").findAll(repository).map { it.groupValues[1] }.toSet()
    assertTrue(keys.size >= 15)
    val stores = found(Regex("""preferencesDataStore\(name = "([^"]+)""""), Regex("""getSharedPreferences\("([^"]+)"""")) +
      sharedPreferencesByConstant()
    val missing = (keys + stores).filter { BackupInventory.named(it) == null }.sorted()
    assertEquals("Clasificá en BackupInventory: $missing", emptyList<String>(), missing)
  }

  /** `getSharedPreferences(PILL_PREFS, …)`: the name is a constant of the same file, resolved here. */
  private fun sharedPreferencesByConstant(): Set<String> = sources.values.flatMap { text ->
    Regex("""getSharedPreferences\(([A-Z_]+),""").findAll(text).mapNotNull { use ->
      Regex("""const val ${use.groupValues[1]} *= *"([^"]+)"""").find(text)?.groupValues?.get(1)
    }.toList()
  }.toSet()

  @Test fun `every directory in internal storage or the cache is in the inventory`() {
    // A name built from a template (the partial download of the Vosk ZIP) is not a store of its own.
    val directories = found(Regex("""\b(?:filesDir|cacheDir), *"([^"$]+)""""))
    assertTrue("the scan finds the directories: $directories", "vosk" in directories && "instinct_screenshots" in directories)
    val missing = directories.filter { BackupInventory.named(it) == null }.sorted()
    assertEquals("Clasificá en BackupInventory: $missing", emptyList<String>(), missing)
  }

  /**
   * Android's own backup copies `filesDir` and SharedPreferences (never `noBackupFilesDir`). What the inventory says
   * stays on this phone must be excluded there too, or the copy carries it anyway. The Vosk model alone exceeds the
   * 25 MB of the cloud backup and would make the whole backup fail.
   */
  @Test fun `android backup rules exclude what the inventory keeps on this phone`() {
    val res = File(main.parentFile, "res/xml")
    val local = BackupInventory.items.filter { it.cls == BackupInventory.Class.DEVICE_BOUND || it.cls == BackupInventory.Class.NOT_EXPORTABLE }
    val expected = local.mapNotNull { item ->
      when {
        item.kind == BackupInventory.Kind.SHARED_PREFERENCES -> """domain="sharedpref" path="${item.name}.xml""""
        item.kind == BackupInventory.Kind.DIRECTORY && sources.values.any { Regex("""\bfilesDir, *"${item.name}"""").containsMatchIn(it) } ->
          """domain="file" path="${item.name}""""
        else -> null
      }
    }
    assertTrue("vosk, captures and the device-bound preferences: $expected", expected.size >= 4)
    val fullBackup = File(res, "backup_rules.xml").readText()
    val extraction = File(res, "data_extraction_rules.xml").readText()
    val cloud = extraction.substringAfter("<cloud-backup").substringBefore("</cloud-backup>")
    val transfer = extraction.substringAfter("<device-transfer").substringBefore("</device-transfer>")
    for (rule in expected) for ((name, text) in listOf("backup_rules" to fullBackup, "cloud-backup" to cloud, "device-transfer" to transfer))
      assertTrue("Falta <exclude $rule/> en $name", "<exclude $rule/>" in text)
  }

  /** 1.98.0: the originals stay out of Android's backup; the mirror and its switch must go in. */
  @Test fun `android backup carries the mirror of the notes and reminders`() {
    val rules = listOf("backup_rules.xml", "data_extraction_rules.xml").map { File(main.parentFile, "res/xml/$it").readText() }
    for (name in listOf(AndroidCopies.MIRROR_FILE, AndroidCopies.OFF_FILE)) {
      assertTrue(name, rules.none { "path=\"$name\"" in it || "<include" in it })
      assertEquals(BackupInventory.Class.ANDROID_BACKUP_ONLY, BackupInventory.named(name)!!.cls)
    }
  }

  @Test fun `every file of the general category has a setting that travels, and the other way round`() {
    assertEquals(BackupInventory.items.filter { it.category == BackupCategory.GENERAL }.map { it.name }.toSet(),
      GeneralSection.FIELDS.map { it.key.substringBefore('/') }.toSet())
  }

  @Test fun `what is exportable has a category, what is not has none`() {
    for (item in BackupInventory.items) when (item.cls) {
      BackupInventory.Class.CONFIG, BackupInventory.Class.SECRET -> assertNotNull(item.name, item.category)
      else -> assertNull(item.name, item.category)
    }
  }

  @Test fun `every secret travels only in a category the copy without secrets drops or strips`() {
    val secrets = BackupInventory.items.filter { it.cls == BackupInventory.Class.SECRET }
    assertTrue(secrets.any { it.name == "instinct-log-token" } && secrets.any { it.name == "instinct-mailbox-key" })
    assertTrue(secrets.all { it.category == BackupCategory.CREDENTIALS || it.category == BackupCategory.INSTINCT })
  }

  @Test fun `device-bound and history data are never exported`() {
    for (name in listOf("instinct-doorbell-endpoint", "instinct-doorbell-sealed", "instinct-doorbell-state.json", "instinct-executions.db"))
      assertNull(name, BackupInventory.named(name)!!.category)
  }

  /** «Usar reconocimiento local si Groq falla» travels with the assistant settings; the model never does. */
  @Test fun `the transcription fallback switch is exported and the model stays on the phone`() {
    val switch = BackupInventory.named("local_transcription_fallback")!!
    assertEquals(BackupInventory.Class.CONFIG, switch.cls)
    assertEquals(BackupCategory.ASSISTANT, switch.category)
    assertTrue("local_transcription_fallback" in com.example.data.AssistantPreferencesRepository.BACKUP_KEYS)
    val model = BackupInventory.named("vosk")!!
    assertEquals(BackupInventory.Class.DEVICE_BOUND, model.cls)
    assertNull(model.category)
  }
}
