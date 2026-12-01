package com.example.phone

import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Which configured routines are pinned as the panel's quick actions. The routines stay in their own file and format
 * ([ConfiguredRoutineStore]: same backup, same «ejecutá la rutina …»); this only names the pinned ones, so a quick
 * action is a routine marked as such and not every routine. [created] says the pin made the routine (a one-step
 * routine of the pinned command): only then may removing the quick action remove the routine too. A routine that
 * existed before, or whose origin is unknown, is never removed by unpinning.
 */
data class QuickMark(val name: String, val created: Boolean, val routineId: String? = null, val stepsHash: String? = null)

/** `quick-actions.json` in private storage, next to the routines. Read and written under [ConfiguredRoutineStore.LOCK]. */
class QuickActionMarks(private val file: File) {
  /** The marks, or null before the first migration (the file never existed). */
  fun read(): List<QuickMark>? = synchronized(ConfiguredRoutineStore.LOCK) {
    if (!file.exists()) null else runCatching { decode(file.readText()) }.getOrElse { emptyList() }
  }

  fun save(marks: List<QuickMark>) = synchronized(ConfiguredRoutineStore.LOCK) {
    val data = encode(marks)
    file.parentFile?.mkdirs()
    val temporary = File.createTempFile("insto-quick-", ".tmp", file.absoluteFile.parentFile)
    try {
      FileOutputStream(temporary).use { it.write(data.toByteArray(Charsets.UTF_8)); it.fd.sync() }
      check(temporary.renameTo(file)) { "No se pudieron guardar los accesos rápidos" }
    } finally { temporary.delete() }
  }

  fun marksFor(routines: List<ConfiguredRoutine>): List<QuickMark> = synchronized(ConfiguredRoutineStore.LOCK) {
    val stored = read()
    val current = stored?.let { resolve(it, routines) } ?: migrate(routines)
    if (current != stored) runCatching { save(current) }
    current
  }

  companion object {
    const val FILE_NAME = "quick-actions.json"
    const val MAX = 50

    fun migrate(routines: List<ConfiguredRoutine>): List<QuickMark> =
      routines.filter(::looksPinned).map { mark(it, created = false) }

    /** A one-step routine named as a pin names its command («Encender linterna», «Encender linterna (2)»). */
    fun looksPinned(routine: ConfiguredRoutine): Boolean {
      val command = routine.commands.singleOrNull() ?: return false
      if (!PanelHistoryPolicy.pinnable(command)) return false
      val base = PanelHistoryPolicy.name(command)
      return routine.name == base || Regex(Regex.escape(base.take(90)) + """ \(\d{1,2}\)""").matches(routine.name)
    }

    fun mark(routine: ConfiguredRoutine, created: Boolean): QuickMark =
      QuickMark(routine.name, created, routine.id, InstinctRoutines.hash(routine).takeIf { created })

    fun resolve(marks: List<QuickMark>, routines: List<ConfiguredRoutine>): List<QuickMark> = marks.mapNotNull { mark ->
      val routine = if (mark.routineId == null) routines.firstOrNull { it.name == mark.name }
        else routines.firstOrNull { it.id == mark.routineId }
      routine?.let {
        mark(it, created = mark.routineId != null && mark.created && mark.name == it.name &&
          mark.stepsHash == InstinctRoutines.hash(it))
      }
    }.distinctBy { it.routineId }.take(MAX)

    fun encode(marks: List<QuickMark>): String = JSONObject().put("version", 2)
      .put("items", JSONArray(marks.map {
        JSONObject().put("name", it.name).put("created", it.created)
          .put("id", it.routineId).put("stepsHash", it.stepsHash)
      })).toString()

    fun decode(text: String): List<QuickMark> {
      require(text.length <= 65536)
      val items = JSONObject(text).getJSONArray("items")
      return (0 until items.length()).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val name = item.optString("name").takeIf { it.isNotBlank() && it.length <= 100 } ?: return@mapNotNull null
        QuickMark(name, item.optBoolean("created", false), item.optString("id").ifBlank { null },
          item.optString("stepsHash").ifBlank { null })
      }
    }
  }
}
