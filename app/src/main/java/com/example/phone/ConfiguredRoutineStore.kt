package com.example.phone

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where a routine came from (1.48.0). Read from disk without the field (before 1.48.0) it is [IMPORTED].
 */
enum class RoutineOrigin {
  /** An imported template, or a quick action pinned from the history. */
  IMPORTED,
  /** «Guardá eso como modo cine»: built from the panel's last actions, reviewed and saved by the person. */
  USER_DEMONSTRATED,
}

data class ConfiguredRoutine(val name: String, val commands: List<PhoneCommand>, val id: String = UUID.randomUUID().toString(),
  val origin: RoutineOrigin = RoutineOrigin.IMPORTED)

/**
 * Explicitly imported templates, pinned quick actions and (1.48.0) routines the person built by doing the steps and
 * then asking «guardá eso como…». Still never learns a routine from a casual request: that one is an explicit order,
 * always shown step by step to confirm before anything is saved ([RoutineDemonstration]).
 */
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
        writeAtomically(file, backup, "insto-routines-")
        revisions.update { it + 1 }
        recovered
      }
    }
    if (previous.exists()) {
      // A recoverable interrupted first write, or a missing primary after migration.
      val backup = previous.readText()
      val recovered = decodeState(backup)
      writeAtomically(file, backup, "insto-routines-")
      revisions.update { it + 1 }
      return@synchronized recovered
    }
    val routines = if (legacy.exists()) decode(legacy.readText()) else emptyList()
    val marks = if (legacyQuick.exists()) {
      val text = legacyQuick.readText()
      runCatching { QuickActionMarks.decode(text) }.getOrDefault(emptyList())
    } else QuickActionMarks.migrate(routines)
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
    // Commit the primary first. A failed or interrupted mirror never makes an uncommitted change visible.
    writeAtomically(file, data, "insto-routines-")
    revisions.update { it + 1 }
    // 1.48.0: the names a saved routine answers to by voice follow every change (a save, an import, a restore).
    RoutineVoice.publish(snapshot.routines)
    runCatching { writeAtomically(previous, data, "insto-routines-") }
  }

  private fun encodeState(snapshot: Snapshot): String = JSONObject().put("version", 1)
    .put("routines", JSONArray(encode(snapshot.routines)))
    .put("quick", JSONObject(QuickActionMarks.encode(QuickActionMarks.resolve(snapshot.quick, snapshot.routines))).getJSONArray("items"))
    .toString()

  private fun decodeState(text: String): Snapshot {
    require(text.length <= MAX_ENCODED_LENGTH + 65536)
    val json = JSONObject(text)
    require(json.has("version"))
    if (json.getInt("version") != 1) throw UnsupportedVersion()
    val routines = decode(json.getJSONArray("routines").toString())
    val marks = QuickActionMarks.decode(JSONObject().put("items", json.getJSONArray("quick")).toString())
    return Snapshot(routines, QuickActionMarks.resolve(marks, routines))
  }

  private class UnsupportedVersion : IllegalStateException("Versión de rutinas no admitida")

  companion object {
    /**
     * One lock for every instance in the process (each caller builds its own store on the same file): a pin, an
     * import and a restore never interleave their read and write, so none overwrites another's change.
     */
    val LOCK = Any()
    private val revisions = MutableStateFlow(0L)
    internal val updates = revisions.asStateFlow()
    val revision: Long get() = revisions.value
    private const val MAX_ENCODED_LENGTH = 65536 + 50 * 50

    fun decode(text:String):List<ConfiguredRoutine> {
      require(text.length <= MAX_ENCODED_LENGTH)
      return decode(JSONArray(text))
    }

    private fun decode(array: JSONArray): List<ConfiguredRoutine> {
      require(array.length() <= 50)
      val values=(0 until array.length()).map { index ->
        val o=array.getJSONObject(index)
        require(o.keys().asSequence().all { it in setOf("name", "commands", "id", "origin") })
        val name=o.get("name");require(name is String && name.isNotBlank() && name.length<=100)
        val commands=o.getJSONArray("commands");require(commands.length() in 1..10)
        val id = if (o.has("id")) o.getString("id").also { require(UUID.fromString(it).toString() == it) }
          else UUID.randomUUID().toString()
        val origin = if (o.has("origin")) RoutineOrigin.valueOf(o.getString("origin")) else RoutineOrigin.IMPORTED
        ConfiguredRoutine(name,(0 until commands.length()).map {PhoneCommandCodec.decode(commands.getJSONObject(it))}.also { steps ->
          require(steps.none {it is PhoneCommand.Platform && it.action in setOf(PlatformAction.ROUTINE_RUN,PlatformAction.ROUTINE_IMPORT)}) {"No se admiten rutinas anidadas ni importaciones dentro de rutinas"}
          require(steps.none(WorkflowRunner::isWeatherQuery)) {"Las consultas al SMN no forman parte de rutinas"}
          require(steps.none(UntilParser::carries)) {"Los modos «hasta que…» no forman parte de rutinas"}
        }, id, origin)
      }
      require(values.map {PhoneCommandParser.normalize(it.name)}.distinct().size==values.size) {"Nombres de rutina duplicados"}
      require(values.map { it.id }.distinct().size == values.size) { "Identidades de rutina duplicadas" }
      return values
    }
    fun encode(values:List<ConfiguredRoutine>, includeIds: Boolean = true, includeOrigin: Boolean = true):String = JSONArray(values.map {routine ->
      JSONObject().put("name",routine.name).put("commands",JSONArray(routine.commands.map(PhoneCommandCodec::encode)))
        .apply { if (includeIds) put("id", routine.id) }
        // Only when it is not the default, so a file without demonstrated routines reads the same as before 1.48.0.
        .apply { if (includeOrigin && routine.origin != RoutineOrigin.IMPORTED) put("origin", routine.origin.name) }
    }).toString()
  }
}
