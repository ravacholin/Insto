package com.example.shadow

import org.json.JSONArray
import org.json.JSONObject

/**
 * The automatic report of the shadow mode: real traffic only, never mixed with the Lab's simulated or corpus numbers.
 * Without [includeText] (the default) it carries no phrase; it never carries a credential, a contact or a provider
 * body, because none is ever recorded.
 */
object ShadowReport {
  data class Summary(
    val comparisons: Int, val errors: Int, val agreements: Int, val discrepancies: Int,
    val reviewed: Map<ShadowVerdict, Int>, val routeChanges: Int, val policyChanges: Int,
    val medianMillis: Long?, val p90Millis: Long?, val tokens: Int,
  ) {
    val agreementRate: Double? get() = (comparisons - errors).takeIf { it > 0 }?.let { agreements.toDouble() / it }
    /** Reviewed discrepancies each architecture got right (both counts for both). */
    val classicRight: Int get() = (reviewed[ShadowVerdict.CLASSIC] ?: 0) + (reviewed[ShadowVerdict.BOTH] ?: 0)
    val multiRight: Int get() = (reviewed[ShadowVerdict.MULTI] ?: 0) + (reviewed[ShadowVerdict.BOTH] ?: 0)
    val reviewedTotal: Int get() = reviewed.values.sum()
  }

  fun summary(records: List<ShadowRecord>): Summary {
    val answered = records.filter { it.multi != null }
    val latencies = answered.map { it.millis }.sorted()
    fun percentile(p: Double) = latencies.takeIf { it.isNotEmpty() }?.let { it[((it.size - 1) * p).toInt()] }
    return Summary(
      comparisons = records.size, errors = records.count { it.multi == null },
      agreements = answered.count { it.agrees }, discrepancies = answered.count { it.discrepancy },
      reviewed = records.mapNotNull { it.verdict }.groupingBy { it }.eachCount(),
      routeChanges = answered.count { it.multi!!.route != it.classic.route },
      policyChanges = answered.count { it.notes > 0 },
      medianMillis = percentile(.5), p90Millis = percentile(.9), tokens = records.sumOf { it.tokens },
    )
  }

  fun text(records: List<ShadowRecord>, settings: ShadowSettings, includeText: Boolean = false): String = buildString {
    val s = summary(records)
    appendLine("Modo sombra de Decisions · datos reales (no simulados)")
    appendLine("Muestra ${settings.ratePercent} % · máximo ${settings.dailyMax}/día · ${settings.dailyTokens} tokens/día · ${settings.days} días")
    appendLine("Comparaciones ${s.comparisons} · errores ${s.errors} · coinciden ${s.agreements} · difieren ${s.discrepancies}" +
      (s.agreementRate?.let { " (%.0f %% de coincidencia)".format(java.util.Locale.ROOT, it * 100) } ?: ""))
    appendLine("Cambios de destino ${s.routeChanges} · respuestas ajustadas por la política ${s.policyChanges}")
    appendLine("Revisadas ${s.reviewedTotal}: " + ShadowVerdict.entries.joinToString(" · ") { "${it.label} ${s.reviewed[it] ?: 0}" })
    appendLine("Latencia mediana ${s.medianMillis ?: "—"} ms · p90 ${s.p90Millis ?: "—"} ms · tokens ${s.tokens}")
    records.filter { it.discrepancy }.forEach { r ->
      appendLine("· ${r.classic.choice} → ${r.multi!!.choice}" + (r.verdict?.let { " · ${it.label}" } ?: "") +
        (if (includeText && r.text != null) " · «${r.text}»" else ""))
    }
  }.trimEnd()

  fun json(records: List<ShadowRecord>, includeText: Boolean = false): String {
    val s = summary(records)
    return JSONObject().put("source", "shadow").put("real", true)
      .put("summary", JSONObject().put("comparisons", s.comparisons).put("errors", s.errors)
        .put("agreements", s.agreements).put("discrepancies", s.discrepancies).put("routeChanges", s.routeChanges)
        .put("policyChanges", s.policyChanges).put("medianMillis", s.medianMillis ?: JSONObject.NULL)
        .put("p90Millis", s.p90Millis ?: JSONObject.NULL).put("tokens", s.tokens)
        .put("reviewed", JSONObject(ShadowVerdict.entries.associate { it.id to (s.reviewed[it] ?: 0) })))
      .put("records", JSONArray(records.map { r ->
        JSONObject().put("at", r.at).put("model", r.model).put("classic", r.classic.choice)
          .put("classicProbability", r.classic.probability).put("multi", r.multi?.choice ?: JSONObject.NULL)
          .put("multiProbability", r.multi?.probability ?: JSONObject.NULL).put("millis", r.millis).put("tokens", r.tokens)
          .put("verdict", r.verdict?.id ?: JSONObject.NULL).put("error", r.error ?: JSONObject.NULL)
          .apply { if (includeText && r.text != null) put("text", r.text) }
      })).toString(2)
  }

  fun csv(records: List<ShadowRecord>, includeText: Boolean = false): String = buildString {
    append("at,model,classic,classic_probability,multi,multi_probability,millis,tokens,verdict,error")
    if (includeText) append(",text")
    append('\n')
    for (r in records) {
      val cells = listOf(r.at.toString(), r.model, r.classic.choice, r.classic.probability.toString(),
        r.multi?.choice.orEmpty(), r.multi?.probability?.toString().orEmpty(), r.millis.toString(), r.tokens.toString(),
        r.verdict?.id.orEmpty(), r.error.orEmpty()) + if (includeText) listOf(r.text.orEmpty()) else emptyList()
      append(cells.joinToString(",") { cell ->
        // Quoted, and a leading formula character neutralized for spreadsheets.
        val safe = if (cell.firstOrNull() in listOf('=', '+', '-', '@') && cell.toDoubleOrNull() == null) "'$cell" else cell
        "\"" + safe.replace("\"", "\"\"") + "\""
      })
      append('\n')
    }
  }
}
