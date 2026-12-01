package com.example.phone

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class ConfiguredRoutine(val name: String, val commands: List<PhoneCommand>, val id: String = UUID.randomUUID().toString())

/** Explicitly imported templates only; never learns a routine from a casual request. */
class ConfiguredRoutineStore(private val legacy: File) {
  data class Snapshot(val routines: List<ConfiguredRoutine>, val quick: List<QuickMark>)

  private val file = File(legacy.absoluteFile.parentFile, "${legacy.nameWithoutExtension}-state.json")
  private val previous = File(file.path + ".previous")
  private val legacyQuick = File(file.parentFile, QuickActionMarks.FILE_NAME)

  fun read(): List<ConfiguredRoutine> = readState().routines

  fun readState(): Snapshot = synchronized(LOCK) {
    if (file.exists()) {
      val text = file.readText()
      return@synchronized try { decodeState(text) } catch (error: Exception) {
        if (error is UnsupportedVersion) throw error
        val backup = previous.takeIf(File::isFile)?.readText() ?: throw error
        val recovered = decodeState(backup)
        check(DurableFiles.setAside(file, error) != null) { "No se pudo apartar la configuración dañada" }
        writeAtomically(file, backup)
        revision++
        recovered
      }
    }
    if (previous.exists()) {
      // A recoverable interrupted first write, or a missing primary after migration.
      val backup = previous.readText()
      val recovered = decodeState(backup)
      writeAtomically(file, backup)
      revision++
      return@synchronized recovered
    }
    val routines = if (legacy.exists()) decode(legacy.readText()) else emptyList()
    val marks = if (legacyQuick.exists()) runCatching { QuickActionMarks.decode(legacyQuick.readText()) }.getOrDefault(emptyList())
      else QuickActionMarks.migrate(routines)
    val migrated = Snapshot(routines, QuickActionMarks.resolve(marks, routines))
    if (legacy.exists() || legacyQuick.exists()) writeState(migrated)
    migrated
  }

  fun save(routines: List<ConfiguredRoutine>) = synchronized(LOCK) {
    replace(Snapshot(routines, readState().quick))
    Unit
  }

  /** Replaces routines and quick marks in one write. Optionally rejects a change based on an older snapshot. */
  fun replace(next: Snapshot, expected: Snapshot? = null): Snapshot = synchronized(LOCK) {
    val current = readState()
    check(expected == null || current == expected) { "La configuración de rutinas cambió. Volvé a intentar." }
    val resolved = next.copy(quick = QuickActionMarks.resolve(next.quick, next.routines))
    if (resolved != current) writeState(resolved)
    resolved
  }

  private fun writeState(snapshot: Snapshot) {
    val data = encodeState(snapshot)
    decodeState(data)
    // Keep one known-good snapshot. The primary and this copy each replace atomically on the same filesystem.
    val hadPrimary = file.exists()
    if (hadPrimary) writeAtomically(previous, file.readText().also { decodeState(it) })
    writeAtomically(file, data)
    revision++
    // The first committed snapshot is recoverable even before the user makes a second change.
    if (!hadPrimary) runCatching { writeAtomically(previous, data) }
  }

  private fun encodeState(snapshot: Snapshot): String = JSONObject().put("version", 1)
    .put("routines", JSONArray(encode(snapshot.routines)))
    .put("quick", JSONObject(QuickActionMarks.encode(QuickActionMarks.resolve(snapshot.quick, snapshot.routines))).getJSONArray("items"))
    .toString()

  private fun decodeState(text: String): Snapshot {
    require(text.length <= MAX_ENCODED_LENGTH + 65536)
    val json = JSONObject(text)
    if (json.optInt("version") != 1) throw UnsupportedVersion()
    val routines = decode(json.getJSONArray("routines").toString())
    val marks = QuickActionMarks.decode(JSONObject().put("items", json.getJSONArray("quick")).toString())
    return Snapshot(routines, QuickActionMarks.resolve(marks, routines))
  }

  private class UnsupportedVersion : IllegalStateException("Versión de rutinas no admitida")

  private fun writeAtomically(target: File, data: String) {
    target.parentFile?.mkdirs()
    val temporary = File.createTempFile("insto-routines-", ".tmp", target.absoluteFile.parentFile)
    try {
      FileOutputStream(temporary).use { stream -> stream.write(data.toByteArray(Charsets.UTF_8)); stream.fd.sync() }
      check(temporary.renameTo(target)) { "No se pudieron guardar las rutinas" }
    } finally { temporary.delete() }
  }

  companion object {
    /**
     * One lock for every instance in the process (each caller builds its own store on the same file): a pin, an
     * import and a restore never interleave their read and write, so none overwrites another's change.
     */
    val LOCK = Any()
    @Volatile var revision = 0L
      private set
    private const val MAX_ENCODED_LENGTH = 65536 + 50 * 50

    fun decode(text:String):List<ConfiguredRoutine> {
      require(text.length <= MAX_ENCODED_LENGTH)
      return decode(JSONArray(text))
    }

    private fun decode(array: JSONArray): List<ConfiguredRoutine> {
      require(array.length() <= 50)
      val values=(0 until array.length()).map { index ->
        val o=array.getJSONObject(index)
        require(o.keys().asSequence().all { it in setOf("name", "commands", "id") })
        val name=o.get("name");require(name is String && name.isNotBlank() && name.length<=100)
        val commands=o.getJSONArray("commands");require(commands.length() in 1..10)
        val id = if (o.has("id")) o.getString("id").also { require(UUID.fromString(it).toString() == it) }
          else UUID.randomUUID().toString()
        ConfiguredRoutine(name,(0 until commands.length()).map {PhoneCommandCodec.decode(commands.getJSONObject(it))}.also { steps ->
          require(steps.none {it is PhoneCommand.Platform && it.action in setOf(PlatformAction.ROUTINE_RUN,PlatformAction.ROUTINE_IMPORT)}) {"No se admiten rutinas anidadas ni importaciones dentro de rutinas"}
          require(steps.none(WorkflowRunner::isWeatherQuery)) {"Las consultas al SMN no forman parte de rutinas"}
        }, id)
      }
      require(values.map {PhoneCommandParser.normalize(it.name)}.distinct().size==values.size) {"Nombres de rutina duplicados"}
      require(values.map { it.id }.distinct().size == values.size) { "Identidades de rutina duplicadas" }
      return values
    }
    fun encode(values:List<ConfiguredRoutine>, includeIds: Boolean = true):String = JSONArray(values.map {routine ->
      JSONObject().put("name",routine.name).put("commands",JSONArray(routine.commands.map(PhoneCommandCodec::encode)))
        .apply { if (includeIds) put("id", routine.id) }
    }).toString()
  }
}
