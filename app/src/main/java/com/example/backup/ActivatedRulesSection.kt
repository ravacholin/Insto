package com.example.backup

import com.example.phone.ActivatedRules
import com.example.phone.LocalRules
import org.json.JSONObject

/**
 * «Reglas activadas» (1.40.0): the rules on trial that the person activated in the Centro de salud. Only ids of rules
 * this version has travel back; restoring never activates anything else, and a rule unknown here is dropped.
 */
class ActivatedRulesSection(private val store: ActivatedRules.Store) : BackupSection {
  override val category = BackupCategory.LOCAL_RULES

  override suspend fun export(): JSONObject? = store.read().takeIf { it.isNotEmpty() }?.let { JSONObject(ActivatedRules.encode(it)) }

  override suspend fun describeCurrent(): String? = describe(store.read())

  override fun validate(json: JSONObject) = CategorySummary(describe(decode(json)) ?: "Sin reglas activadas")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = decode(json)
    val replace = mode == RestoreMode.REPLACE
    return object : PreparedChange {
      override val changes = listOf("Se activan ${describe(incoming) ?: "las reglas"}.")
      override val warnings = emptyList<String>()
      override val attention = mutableListOf<String>()
      override suspend fun snapshot(): Restorable {
        val before = store.read()
        return Restorable { store.write(before) }
      }
      override suspend fun commit() = store.write(if (replace) incoming else store.read() + incoming)
    }
  }

  companion object {
    fun decode(json: JSONObject): Set<String> =
      runCatching { ActivatedRules.decode(json.toString()) }.getOrElse { throw IllegalArgumentException("Reglas inválidas en el respaldo.") }

    private fun describe(ids: Set<String>): String? = ids.filter { LocalRules.byId(it) != null }.size.takeIf { it > 0 }
      ?.let { "$it ${if (it == 1) "regla activada" else "reglas activadas"}" }
  }
}
