package com.example.backup

import com.example.phone.ContextRuleSpec
import com.example.phone.InstinctNotice
import com.example.phone.RuleOrigin
import org.json.JSONArray
import org.json.JSONObject

/** One reminder of the person in a backup (1.38.0): its rule's line, when it ends, paused or not, once or every time. */
data class UserReminderBackup(val line: String, val expiresAt: Long, val enabled: Boolean, val once: Boolean)

/** The reminders' store, behind an interface for tests. */
interface UserReminderAccess {
  /** The live reminders (neither fulfilled nor expired). */
  fun current(): List<UserReminderBackup>
  /** Saves [items] ([replace]: the current ones go first). Returns what needs attention afterwards. */
  fun restore(items: List<UserReminderBackup>, replace: Boolean): List<String>
}

/**
 * «Recordatorios» (1.38.0): the person's reminders by state. Restoring saves them as they were; one whose permission
 * is missing on this phone stays paused until it is granted. Instinct's rules travel in their own category.
 */
class UserRemindersSection(private val access: UserReminderAccess) : BackupSection {
  override val category = BackupCategory.REMINDERS

  override suspend fun export(): JSONObject? = access.current().takeIf { it.isNotEmpty() }?.let { items ->
    JSONObject().put("reminders", JSONArray(items.map {
      JSONObject().put("line", it.line).put("expiresAt", it.expiresAt).put("enabled", it.enabled).put("once", it.once)
    }))
  }

  override suspend fun describeCurrent(): String? = access.current().size.takeIf { it > 0 }?.let { "$it recordatorios" }

  override fun validate(json: JSONObject) = CategorySummary("${decode(json).size} recordatorios")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val items = decode(json).filter { it.expiresAt > System.currentTimeMillis() }
    val replace = mode == RestoreMode.REPLACE
    return object : PreparedChange {
      override val changes = listOf("Se restauran ${items.size} recordatorios vigentes.")
      override val warnings = if (replace) listOf("Se reemplazan los recordatorios de este teléfono.") else emptyList()
      override val attention = mutableListOf<String>()
      override suspend fun snapshot(): Restorable {
        val before = access.current()
        return Restorable { access.restore(before, replace = true) }
      }
      override suspend fun commit() { attention += access.restore(items, replace) }
    }
  }

  companion object {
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
  }
}
