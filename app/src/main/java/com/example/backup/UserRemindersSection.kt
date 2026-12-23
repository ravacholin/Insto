package com.example.backup

import com.example.phone.ContextRuleSpec
import com.example.phone.InstinctNotice
import com.example.phone.RuleOrigin
import com.example.phone.TimeReminder
import com.example.phone.TimeReminderBook
import org.json.JSONArray
import org.json.JSONObject

/** One reminder of the person in a backup (1.38.0): its rule's line, when it ends, paused or not, once or every time. */
data class UserReminderBackup(val line: String, val expiresAt: Long, val enabled: Boolean, val once: Boolean)

/** The reminders' store, behind an interface for tests. */
internal interface UserReminderAccess {
  /** The live reminders (neither fulfilled nor expired). */
  fun current(): List<UserReminderBackup>
  /** Saves [items] ([replace]: the current ones go first). Returns what needs attention afterwards. */
  fun restore(items: List<UserReminderBackup>, replace: Boolean): List<String>
  /** 1.94.0: the reminders at a time still to be told. */
  fun timed(): List<TimeReminder>
  /** Saves [items] as they are ([replace]: the current ones go first). Returns what needs attention afterwards. */
  fun restoreTimed(items: List<TimeReminder>, replace: Boolean): List<String>
}

/**
 * «Recordatorios» (1.38.0): the person's reminders by state. Restoring saves them as they were; one whose permission
 * is missing on this phone stays paused until it is granted. Instinct's rules travel in their own category. 1.94.0: those at
 * a time go apart, in «timed», which an older Insto ignores; a single one that already passed is not restored.
 */
internal class UserRemindersSection(
  private val access: UserReminderAccess,
  private val now: () -> Long = System::currentTimeMillis,
  private val zone: () -> java.time.ZoneId = java.time.ZoneId::systemDefault,
) : BackupSection {
  override val category = BackupCategory.REMINDERS

  override suspend fun export(): JSONObject? = encode(access.current(), access.timed())

  override suspend fun describeCurrent(): String? =
    (access.current().size + access.timed().size).takeIf { it > 0 }?.let { "$it recordatorios" }

  override fun validate(json: JSONObject) = CategorySummary("${decode(json).size + decodeTimed(json).size} recordatorios")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val items = decode(json).filter { it.expiresAt > now() }
    val saved = decodeTimed(json)
    val timed = TimeReminder.restorable(saved, now(), zone())
    val replace = mode == RestoreMode.REPLACE
    return object : PreparedChange {
      override val changes = listOf("Se restauran ${items.size + timed.size} recordatorios vigentes.") +
        listOfNotNull((saved.size - timed.size).takeIf { it > 0 }?.let { "$it ya pasaron y no se restauran." })
      override val warnings = if (replace) listOf("Se reemplazan los recordatorios de este teléfono.") else emptyList()
      override val attention = mutableListOf<String>()
      override suspend fun snapshot(): Restorable {
        val before = access.current()
        val timedBefore = access.timed()
        return Restorable { access.restore(before, replace = true); access.restoreTimed(timedBefore, replace = true) }
      }
      override suspend fun commit() {
        attention += access.restore(items, replace)
        // Read again: one may have passed while the person looked at the preview.
        attention += access.restoreTimed(TimeReminder.restorable(saved, now(), zone()), replace)
      }
    }
  }

  companion object {
    /** Null when there is nothing to save. Also for the copy Android's backup takes ([AndroidCopy], 1.98.0). */
    fun encode(items: List<UserReminderBackup>, timed: List<TimeReminder>): JSONObject? {
      if (items.isEmpty() && timed.isEmpty()) return null
      return JSONObject().put("reminders", JSONArray(items.map {
        JSONObject().put("line", it.line).put("expiresAt", it.expiresAt).put("enabled", it.enabled).put("once", it.once)
      })).put("timed", JSONArray(timed.map(TimeReminder::encode)))
    }

    /** Every reminder checked with the rules Insto applies when the person dictates it. Throws [IllegalArgumentException]. */
    fun decode(json: JSONObject): List<UserReminderBackup> {
      val array = json.optJSONArray("reminders") ?: JSONArray()
      require(array.length() <= RuleOrigin.MAX_USER_RULES) { "Demasiados recordatorios en el respaldo." }
      return List(array.length()) { index ->
        val item = array.getJSONObject(index)
        val line = item.getString("line")
        val spec = ContextRuleSpec.parse(line, allowPlace = true)
        val end = item.optLong("expiresAt", 0L)
        require(spec != null && InstinctNotice.text(spec.action)?.let(InstinctNotice::valid) == true && end > 0 &&
          item.get("enabled") is Boolean && item.get("once") is Boolean) { "Recordatorio inválido en el respaldo." }
        UserReminderBackup(line, end, item.getBoolean("enabled"), item.getBoolean("once"))
      }
    }

    /** Those at a time; none in a backup from before 1.94.0. Throws [IllegalArgumentException]. */
    fun decodeTimed(json: JSONObject): List<TimeReminder> {
      val array = json.optJSONArray("timed") ?: JSONArray()
      require(array.length() <= TimeReminderBook.MAX) { "Demasiados recordatorios en el respaldo." }
      return List(array.length()) { index ->
        runCatching { TimeReminder.decode(array.getJSONObject(index)) }
          .getOrElse { throw IllegalArgumentException("Recordatorio inválido en el respaldo.", it) }
      }
    }
  }
}
