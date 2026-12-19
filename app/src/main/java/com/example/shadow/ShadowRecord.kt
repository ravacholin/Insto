package com.example.shadow

import com.example.lab.DecisionsModelComparison
import org.json.JSONArray
import org.json.JSONObject

/**
 * One side's answer: the category and the numbers the policy reads, and who gave it. [model]: the model that answered
 * (the configured one when the classic side's client did not say); [architecture]: CLASSIC or MULTIDIMENSIONAL. Both
 * null in records written before they were kept: unknown, never assumed.
 */
data class ShadowSide(val choice: String, val probability: Double, val confidence: Double, val unconditional: Double,
  val model: String? = null, val architecture: String? = null) {
  val route: DecisionsModelComparison.Route get() = DecisionsModelComparison.route(choice)
}

/** Who was right in a discrepancy, as the person judged it on the phone. */
enum class ShadowVerdict(val id: String, val label: String) {
  CLASSIC("classic", "Clásica"), MULTI("multi", "Multidimensional"), BOTH("both", "Ambas"), NEITHER("neither", "Ninguna");
  companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/**
 * One comparison. [multi] null: the shadow request failed ([error] says how, never a provider body). [text]: only for
 * a discrepancy and only with consent ([ShadowSettings.keepText]).
 */
data class ShadowRecord(
  val id: String, val at: Long, val model: String, val classic: ShadowSide, val multi: ShadowSide?,
  val millis: Long, val tokens: Int, val notes: Int = 0, val error: String? = null, val text: String? = null,
  val verdict: ShadowVerdict? = null,
) {
  val agrees: Boolean get() = multi != null && com.example.phone.CapabilityCatalog.canonical(multi.choice) ==
    com.example.phone.CapabilityCatalog.canonical(classic.choice)
  val discrepancy: Boolean get() = multi != null && !agrees
  /**
   * Both sides were answered by the same model, so the comparison isolates the architecture. False when the models
   * differ (Decision 1 classic against Decision 2 multidimensional compares model and architecture at once); null when
   * a side does not say.
   */
  val sameModel: Boolean? get() {
    val classicModel = classic.model ?: return null
    val multiModel = multi?.model ?: return null
    return classicModel == multiModel
  }
}

object ShadowRecords {
  /** At most this many records, the oldest dropped first, and none older than [RETENTION_MILLIS]. */
  const val MAX = 500
  const val RETENTION_MILLIS = 30 * ShadowSettings.DAY_MILLIS

  fun retain(records: List<ShadowRecord>, now: Long): List<ShadowRecord> =
    records.filter { now - it.at < RETENTION_MILLIS }.sortedBy { it.at }.takeLast(MAX)

  private fun side(s: ShadowSide) = JSONObject().put("choice", s.choice).put("p", s.probability)
    .put("c", s.confidence).put("u", s.unconditional).put("model", s.model ?: JSONObject.NULL)
    .put("arch", s.architecture ?: JSONObject.NULL)

  private fun side(o: JSONObject) = ShadowSide(o.getString("choice"), o.getDouble("p"), o.getDouble("c"), o.getDouble("u"),
    o.optString("model").takeUnless { o.isNull("model") || it.isEmpty() },
    o.optString("arch").takeUnless { o.isNull("arch") || it.isEmpty() })

  fun encode(records: List<ShadowRecord>): String = JSONObject().put("v", 1).put("records", JSONArray(records.map { r ->
    JSONObject().put("id", r.id).put("at", r.at).put("model", r.model).put("classic", side(r.classic))
      .put("multi", r.multi?.let(::side) ?: JSONObject.NULL).put("ms", r.millis).put("tokens", r.tokens)
      .put("notes", r.notes).put("error", r.error ?: JSONObject.NULL).put("text", r.text ?: JSONObject.NULL)
      .put("verdict", r.verdict?.id ?: JSONObject.NULL)
  })).toString()

  fun decode(text: String?): List<ShadowRecord> = runCatching {
    val o = JSONObject(text!!)
    require(o.getInt("v") == 1)
    val a = o.getJSONArray("records")
    (0 until a.length()).mapNotNull { i -> runCatching {
      val r = a.getJSONObject(i)
      ShadowRecord(r.getString("id"), r.getLong("at"), r.getString("model"), side(r.getJSONObject("classic")),
        r.optJSONObject("multi")?.let(::side), r.getLong("ms"), r.getInt("tokens"), r.optInt("notes"),
        r.optString("error").takeUnless { r.isNull("error") }, r.optString("text").takeUnless { r.isNull("text") },
        ShadowVerdict.of(r.optString("verdict").takeUnless { r.isNull("verdict") }))
    }.getOrNull() }
  }.getOrDefault(emptyList())
}
