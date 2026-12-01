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
data class QuickMark(val name: String, val created: Boolean)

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

  /**
   * The marks for [routines], migrating once when there are none yet: before 1.36 every routine was listed as a
   * quick action and pinning created a one-step routine named after its command. Only routines that look exactly
   * like that are marked (still as not [QuickMark.created], so unpinning never deletes them); everything else stays a
   * plain routine, untouched. Nothing in the routines file changes. Marks of routines that no longer exist are kept
   * out of the result (a restore may bring the routine back).
   */
  fun marksFor(routines: List<ConfiguredRoutine>): List<QuickMark> = synchronized(ConfiguredRoutineStore.LOCK) {
    val marks = read() ?: migrate(routines).also { runCatching { save(it) } }
    val names = routines.map { it.name }.toSet()
    marks.filter { it.name in names }
  }

  companion object {
    const val FILE_NAME = "quick-actions.json"
    const val MAX = 50

    fun migrate(routines: List<ConfiguredRoutine>): List<QuickMark> =
      routines.filter(::looksPinned).map { QuickMark(it.name, created = false) }

    /** A one-step routine named as a pin names its command («Encender linterna», «Encender linterna (2)»). */
    fun looksPinned(routine: ConfiguredRoutine): Boolean {
      val command = routine.commands.singleOrNull() ?: return false
      if (!PanelHistoryPolicy.pinnable(command)) return false
      val base = PanelHistoryPolicy.name(command)
      return routine.name == base || Regex(Regex.escape(base.take(90)) + """ \(\d{1,2}\)""").matches(routine.name)
    }

    fun encode(marks: List<QuickMark>): String = JSONObject().put("version", 1)
      .put("items", JSONArray(marks.map { JSONObject().put("name", it.name).put("created", it.created) })).toString()

    fun decode(text: String): List<QuickMark> {
      require(text.length <= 65536)
      val items = JSONObject(text).getJSONArray("items")
      return (0 until minOf(items.length(), MAX)).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val name = item.optString("name").takeIf { it.isNotBlank() && it.length <= 100 } ?: return@mapNotNull null
        QuickMark(name, item.optBoolean("created", false))
      }.distinctBy { it.name }
    }
  }
}
