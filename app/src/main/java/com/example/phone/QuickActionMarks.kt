package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * A routine pinned in the panel. [created] allows unpinning to remove the routine only when its persistent
 * identity, name and command hash still match the routine created by the pin.
 */
data class QuickMark(val name: String, val created: Boolean, val routineId: String? = null, val stepsHash: String? = null)

/** Quick marks in the shared routine snapshot; also reads the old standalone file's format. */
object QuickActionMarks {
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
    QuickMark(routine.name, created, routine.id, if (created) InstinctRoutines.hash(routine) else null)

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
