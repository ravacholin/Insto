package com.example.lab

import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Insto Lab (1.59.0, docs/LAB.md): a real error of interpretation or execution kept as a reproducible case. The pure
 * part: what a case holds and how it is written. Only the cases the person chose; never credentials, keys, tokens,
 * audio, screenshots or notifications. The original text only when the person allowed it.
 */
enum class LabKind(val label: String) {
  NOT_UNDERSTOOD("No comprendida"),
  WRONG_TRANSCRIPTION("Transcripción incorrecta"),
  WRONG_INTENT("Intención equivocada"),
  REJECTED_BY_VALIDATION("Rechazada por validación"),
  NEEDLESS_INSTINCT("Enviada al agente sin necesidad"),
  FAILED("Fallida"),
  UNCERTAIN("Incierta"),
  WRONG_EXECUTION("Mal ejecutada"),
  MANUAL_CORRECTION("Corrección manual"),
  PROTECT("Resultado correcto a proteger");

  /**
   * Whether the case is about interpretation (the simulation can reproduce it) or about execution or verification
   * (it cannot: a correct interpretation proves nothing about the phone). A transcription is neither: its fix is the
   * corrected text, never the intent.
   */
  val stage: Stage get() = when (this) {
    WRONG_TRANSCRIPTION -> Stage.TRANSCRIPTION
    FAILED, UNCERTAIN, WRONG_EXECUTION -> Stage.EXECUTION
    else -> Stage.INTERPRETATION
  }

  enum class Stage { TRANSCRIPTION, INTERPRETATION, EXECUTION }
}

enum class LabOrigin { VOICE, TEXT, FLOATING_PANEL, INSTINCT, ROUTINE }

/** Where a request ends, compared by meaning, never by the text on the card. */
enum class LabDecision(val label: String) {
  /** A phone action run here without asking. */
  LOCAL("acción local"),
  /** A phone action that asks for a confirmation first. */
  CONFIRMATION("acción con confirmación"),
  /** A read answered on the phone (SMN, agenda, battery). */
  QUERY("consulta"),
  /** A task for the Dot (the agent), by Slack. */
  INSTINCT("Agente"),
  /** A query for the ChatGPT app (1.83.0). */
  CHATGPT("ChatGPT"),
  /** Not a phone action, destination undetermined: the person chooses ChatGPT, the agent, a phone order or editing. */
  DESTINATION("destino por decidir"),
  REJECTED("rechazo"),
  CLARIFICATION("aclaración"),
  /** A provider failed (network, quota): no decision. */
  FAILURE("falla de proveedor"),
}

/**
 * The comparable part of an interpretation: the decision and its commands. [asks]: whether an external request waits on the
 * destination card (true) or leaves by itself (false); null when it is not one, or in a stored case, which never says it.
 */
data class LabOutcome(val decision: LabDecision, val commands: List<PhoneCommand> = emptyList(), val asks: Boolean? = null)

enum class LabStatus(val label: String) {
  PENDING("pendiente"),
  REPRODUCED("reproducido"),
  NOT_REPRODUCED("no reproducido"),
  FIXED("corregido"),
  REGRESSION("regresión"),
  NO_EXPECTATION("sin resultado esperado"),
}

/** One comparison of a case against the interpretation of a version. */
data class LabRun(
  val at: Long,
  val version: String,
  val outcome: LabOutcome,
  val matched: Boolean?,
  /** «determinista» or the providers used, by name. */
  val mode: String,
  val stages: List<String> = emptyList(),
  val latencyMillis: Long? = null,
  val error: String? = null,
)

/** Scripted provider answers for the deterministic replay: the choice Decisions returns and what extraction returns. */
data class LabProviderScript(val choice: String? = null, val score: Double = 0.99, val extraction: List<PhoneCommand>? = null,
  val verified: Boolean = true)

data class LabCase(
  val id: String,
  val createdAt: Long,
  val version: String,
  val kind: LabKind,
  val origin: LabOrigin,
  /** What the person said or wrote; null when they did not allow keeping it (then [correctedText] carries the case). */
  val text: String?,
  /** The text it should have been (a transcription fix) or the text to replay. */
  val correctedText: String? = null,
  val expected: LabOutcome? = null,
  /** What Insto did when the case was saved. */
  val observed: LabOutcome? = null,
  /** The execution's own words (verified, delegated, uncertain…), for an execution case. */
  val observedResult: String? = null,
  val stages: List<String> = emptyList(),
  val provider: String? = null,
  val reasons: List<String> = emptyList(),
  val latencyMillis: Long? = null,
  val status: LabStatus = LabStatus.PENDING,
  val runs: List<LabRun> = emptyList(),
  /** The fixed clock of the replay, as `GeminiCorpusTest.now()`: epoch millis. */
  val simulatedNow: Long? = null,
  val script: LabProviderScript? = null,
  /** Increased each time the person edits the expectation. */
  val correctionVersion: Int = 0,
  val note: String? = null,
) {
  /** The text the replay interprets. */
  val replayText: String? get() = correctedText?.takeIf { it.isNotBlank() } ?: text?.takeIf { it.isNotBlank() }
}

/** The on-phone file: settings and cases. */
data class LabState(
  val cases: List<LabCase> = emptyList(),
  val retentionDays: Int = LabCodec.DEFAULT_RETENTION_DAYS,
  /** Keep the original text of a captured case. Off: only the corrected text the person types. */
  val keepText: Boolean = true,
  /** Automatic detailed capture: off by default; nothing is captured unless the person chooses it. */
  val autoCapture: Boolean = false,
)

object LabCodec {
  /** The version of the case format; a newer one is not read (its cases are kept aside, never half-decoded). */
  const val FORMAT = 1
  const val MAX_CASES = 200
  const val MAX_RUNS = 10
  const val MAX_TEXT = 300
  const val DEFAULT_RETENTION_DAYS = 90
  val RETENTION_CHOICES = listOf(30, 90, 365)

  fun outcome(o: JSONObject): LabOutcome = LabOutcome(
    LabDecision.valueOf(o.getString("decision")),
    o.optJSONArray("commands")?.let { a -> (0 until a.length()).map { PhoneCommandCodec.decode(a.getJSONObject(it)) } }.orEmpty())

  fun outcome(value: LabOutcome): JSONObject = JSONObject().put("decision", value.decision.name)
    .put("commands", JSONArray(value.commands.map(PhoneCommandCodec::encode)))

  private fun strings(a: JSONArray?): List<String> = a?.let { (0 until it.length()).map(it::getString) }.orEmpty()

  fun script(o: JSONObject): LabProviderScript = LabProviderScript(
    o.optString("choice").takeIf { it.isNotBlank() }, o.optDouble("score", 0.99),
    o.optJSONArray("extraction")?.let { a -> (0 until a.length()).map { PhoneCommandCodec.decode(a.getJSONObject(it)) } },
    o.optBoolean("verified", true))

  fun script(value: LabProviderScript): JSONObject = JSONObject().apply {
    value.choice?.let { put("choice", it) }
    put("score", value.score)
    value.extraction?.let { put("extraction", JSONArray(it.map(PhoneCommandCodec::encode))) }
    put("verified", value.verified)
  }

  fun run(o: JSONObject): LabRun = LabRun(o.getLong("at"), o.getString("version"), outcome(o.getJSONObject("outcome")),
    if (o.has("matched") && !o.isNull("matched")) o.getBoolean("matched") else null, o.optString("mode", "determinista"),
    strings(o.optJSONArray("stages")), o.optLong("latencyMillis", -1).takeIf { it >= 0 }, o.optString("error").takeIf { it.isNotBlank() })

  fun run(value: LabRun): JSONObject = JSONObject().put("at", value.at).put("version", value.version)
    .put("outcome", outcome(value.outcome)).put("matched", value.matched ?: JSONObject.NULL).put("mode", value.mode)
    .put("stages", JSONArray(value.stages)).apply {
      value.latencyMillis?.let { put("latencyMillis", it) }
      value.error?.let { put("error", it) }
    }

  fun case(o: JSONObject): LabCase = LabCase(
    id = o.getString("id"),
    createdAt = o.getLong("createdAt"),
    version = o.getString("version"),
    kind = LabKind.valueOf(o.getString("kind")),
    origin = LabOrigin.valueOf(o.optString("origin", LabOrigin.FLOATING_PANEL.name)),
    text = o.optString("text").takeIf { it.isNotBlank() }?.take(MAX_TEXT),
    correctedText = o.optString("correctedText").takeIf { it.isNotBlank() }?.take(MAX_TEXT),
    expected = o.optJSONObject("expected")?.let(::outcome),
    observed = o.optJSONObject("observed")?.let(::outcome),
    observedResult = o.optString("observedResult").takeIf { it.isNotBlank() },
    stages = strings(o.optJSONArray("stages")),
    provider = o.optString("provider").takeIf { it.isNotBlank() },
    reasons = strings(o.optJSONArray("reasons")),
    latencyMillis = o.optLong("latencyMillis", -1).takeIf { it >= 0 },
    status = runCatching { LabStatus.valueOf(o.optString("status")) }.getOrDefault(LabStatus.PENDING),
    runs = o.optJSONArray("runs")?.let { a -> (0 until a.length()).mapNotNull { runCatching { run(a.getJSONObject(it)) }.getOrNull() } }.orEmpty(),
    simulatedNow = o.optLong("simulatedNow", -1).takeIf { it >= 0 },
    script = o.optJSONObject("script")?.let(::script),
    correctionVersion = o.optInt("correctionVersion", 0),
    note = o.optString("note").takeIf { it.isNotBlank() },
  )

  fun case(value: LabCase): JSONObject = JSONObject().apply {
    put("id", value.id); put("createdAt", value.createdAt); put("version", value.version)
    put("kind", value.kind.name); put("origin", value.origin.name)
    value.text?.let { put("text", it) }
    value.correctedText?.let { put("correctedText", it) }
    value.expected?.let { put("expected", outcome(it)) }
    value.observed?.let { put("observed", outcome(it)) }
    value.observedResult?.let { put("observedResult", it) }
    put("stages", JSONArray(value.stages)); value.provider?.let { put("provider", it) }
    put("reasons", JSONArray(value.reasons)); value.latencyMillis?.let { put("latencyMillis", it) }
    put("status", value.status.name); put("runs", JSONArray(value.runs.takeLast(MAX_RUNS).map(::run)))
    value.simulatedNow?.let { put("simulatedNow", it) }
    value.script?.let { put("script", script(it)) }
    put("correctionVersion", value.correctionVersion)
    value.note?.let { put("note", it) }
  }

  /**
   * The stored state. A case that no longer decodes is dropped alone (the rest survives); a file of a newer [FORMAT]
   * throws, so the store sets it aside instead of overwriting what a newer Insto wrote.
   */
  fun decode(text: String): LabState {
    val o = JSONObject(text)
    val format = o.optInt("format", FORMAT)
    require(format <= FORMAT) { "formato $format del Laboratorio, más nuevo que este Insto" }
    val cases = o.optJSONArray("cases")?.let { a -> (0 until a.length()).mapNotNull { runCatching { case(a.getJSONObject(it)) }.getOrNull() } }.orEmpty()
    return LabState(cases.take(MAX_CASES), o.optInt("retentionDays", DEFAULT_RETENTION_DAYS).coerceIn(1, 365),
      o.optBoolean("keepText", true), o.optBoolean("autoCapture", false))
  }

  fun encode(state: LabState): String = JSONObject().put("format", FORMAT).put("retentionDays", state.retentionDays)
    .put("keepText", state.keepText).put("autoCapture", state.autoCapture)
    .put("cases", JSONArray(state.cases.map(::case))).toString()

  /** Drops what is past its retention, then the oldest beyond [MAX_CASES]. */
  fun prune(state: LabState, now: Long): LabState {
    val limit = now - state.retentionDays * 86_400_000L
    val kept = state.cases.filter { it.createdAt >= limit }.sortedByDescending { it.createdAt }.take(MAX_CASES)
    return if (kept == state.cases) state else state.copy(cases = kept)
  }
}
