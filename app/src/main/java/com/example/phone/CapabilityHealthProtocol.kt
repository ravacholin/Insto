package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/** Additive wire representation, as of now. Only [publicationKey] counts for the catalog's hash. */
internal fun HealthDiagnostic.wire(): Map<String, Any> = buildMap {
  put("estado", state.name)
  put("codigo", observation.code.name)
  put("implementada", true)
  state.available?.let { put("disponible", it) }
  observation.configured?.let { put("configurada", it) }
  observation.authorized?.let { put("autorizada", it) }
  put("transitorio", observation.code.transient)
  put("requiere_intervencion", state in setOf(HealthState.PERMISSION_MISSING, HealthState.INCOMPLETE,
    HealthState.INVALID_CREDENTIALS, HealthState.USER_REQUIRED, HealthState.VERSION_MISMATCH, HealthState.SYSTEM_RESTRICTED))
  if (checkedAt > 0 && state != HealthState.UNKNOWN) {
    put("comprobada_en", checkedAt)
    put("vigente_hasta", expiresAt)
  }
}

/** The operations that are the channel with the agent itself. */
private val agentChannel = setOf("instinct.channel", "instinct.mailbox", "instinct.push", "instinct.sync")

/**
 * What of a capability is a change for the agent, and so goes into the catalog's hash: a permission or a configuration
 * lost, or a problem, a limit or a switch of the function. Null: nothing to tell.
 *
 * It reads the evidence kept, not [HealthDiagnostic.at]: neither its dates nor its expiry are a change, and verified,
 * available and not yet checked are the same news. Nor is a passing cut of the channel with the agent: it could only be
 * told through the channel that is down. A locked phone and a hand-off come and go with each use.
 */
internal fun HealthDiagnostic.publicationKey(): String? {
  val code = observation.code
  val passing = code == HealthCode.OFFLINE || code == HealthCode.UNLOCK || code == HealthCode.CONSENT ||
    id in agentChannel && (code.transient || code == HealthCode.LIMITED)
  val condition = code.name.takeIf {
    !passing && (state.isProblem || state == HealthState.OFF || state == HealthState.UNSUPPORTED || code == HealthCode.LIMITED)
  }
  return listOfNotNull(condition, "sin permiso".takeIf { observation.authorized == false },
    "sin configurar".takeIf { observation.configured == false }).joinToString(" ").takeIf(String::isNotEmpty)
}

/** The export has no user-controlled labels, provider payloads, stack traces, order text or target IDs. */
internal fun HealthSnapshot.sanitizedReport(now: Long, allowed: Set<String>, performance: Map<String, Any> = emptyMap(), spotify: JSONObject? = null,
  context: HealthReportContext = HealthReportContext(), rain: JSONObject? = null): String {
  val records = diagnostics.values.filter { it.id in allowed && !it.id.startsWith("omniremote.device.") }
    .sortedBy { it.id }
  val history = reportedIncidents.filter { it.id in allowed && !it.id.startsWith("omniremote.device.") }
  val overview = HealthOverview(records.filterNot { it.id == "ai.groq" }, now, episodes)
  val changes = HealthReport.changes(this, context.release, allowed)
  val (regressions, improvements) = changes.partition(HealthChange::worse)
  fun ids(rows: Collection<HealthDiagnostic>) = JSONArray(rows.map(HealthDiagnostic::id))
  val checks = context.checks.associateBy(HealthCheck::id)
  return JSONObject().put("version", 1).put("schema_version", HealthReport.SCHEMA).put("generated_at", now)
    .put("app", JSONObject().put("version", context.release.version).put("build", context.release.build).put("commit", context.release.commit))
    .put("windows_ms", JSONObject().put("last_1h", HealthHistory.HOUR).put("last_24h", HealthHistory.DAY).put("last_7d", HealthHistory.WEEK))
    .put("summary", JSONObject()
      .put("issues", JSONArray(overview.issues.map { issue ->
        JSONObject().put("id", issue.id).put("code", issue.code.name)
          .put("affected_capabilities", JSONArray(issue.capabilities.map(HealthDiagnostic::id)))
          .put("state", issue.main.verdict.name).put("severity", issue.severity.name).put("reason", issue.main.reason)
          .put("since", issue.main.since)
          .put("incident_id", episodes.lastOrNull { it.status(now) == "activo" && it.components[issue.main.id]?.open == true }?.id)
      }))
      .put("device_limits", JSONArray(overview.limits.map(HealthDiagnostic::id)))
      .put("state", overview.general.name).put("text", HealthReport.headline(overview))
      .put("verified", overview.verified).put("available", overview.available)
      .put("isolated_failures", ids(overview.isolated)).put("recovered", ids(overview.recovered))
      .put("disabled_by_user", ids(overview.off)).put("pending_verification", ids(overview.unverified))
      .put("regressions", JSONArray(regressions.map(HealthReport::describe)))
      .put("improvements", JSONArray(improvements.map(HealthReport::describe)))
      .put("recommendations", JSONArray(HealthReport.recommendations(overview, regressions))))
    .put("capabilities", JSONArray(records.map { row ->
      JSONObject(row.at(now).wire()).put("id", row.id).put("source", row.observation.evidence.name)
        .put("last_success", row.lastSuccess).put("last_failure", row.lastFailure)
        .put("consecutive_failures", row.consecutiveFailures).put("successes", row.successes).put("failures", row.failures)
        .put("p50_ms", row.percentile(50)).put("p95_ms", row.percentile(95)).put("timeouts", row.timeouts)
        .put("recoveries", row.recoveries).apply {
          put("historical_scope", "all_versions; before 1.103.0 failures include skipped and blocked executions")
          put("assessment", HealthReport.assessment(row, HealthAssessment.of(row, now), now, checks[row.id],
            context.checks.firstOrNull { it.verifies == row.id }))
          put("metrics", HealthReport.metrics(row.history, context.release, now))
          if (row.id == "ai.router") {
            put("successes_and_failures_scope", "all_recorded_versions")
            put("resolved_interpretations", row.resolvedInterpretations)
            put("resolved_interpretations_since", "groq_resilience")
            put("classified_failures_since", "pr_135")
            put("technical_failures", row.technicalFailures)
            put("semantic_rejections", row.semanticRejections)
          }
          if (row.id == "ai.groq") put("counter_scope", "verification_and_extraction_until_groq_resilience")
          if (row.id == "instinct.publication") put("publication_failures", row.failures)
        }
    }))
    .put("recent_correlated_ai_incidents", incidentGroups(history.filter { it.id.startsWith("ai.") && it.executionRef != null }).size)
    .put("performance", JSONObject(performance).takeIf { performance.isNotEmpty() })
    .put("spotify", spotify)
    // 1.125.0: «Lluvia inminente», in ages and counts; without places, keys or the name of a radar.
    .put("rain_nowcast", rain)
    .put("ai", HealthReport.ai(this, context, now))
    .put("correlated_incidents", JSONArray(episodes.map { HealthReport.episode(it, now) }))
    .put("incidents", JSONArray(history.map { row ->
      JSONObject().put("id", row.id).put("code", row.code.name).put("at", row.at)
        .put("stage", row.stage?.name).put("interpretation_ref", row.executionRef?.takeIf { row.id.startsWith("ai.") }).put("recovered", row.recovery).put("occurrences", row.occurrences)
    })).toString(2)
}


/** Status 429 alone is rate limiting. A structured provider code can establish quota exhaustion. */
internal fun providerHealth(status: Int, body: String? = null): HealthCode? = when (status) {
  in 200..299 -> null
  401, 403 -> HealthCode.CREDENTIAL_REJECTED
  408 -> HealthCode.TIMEOUT
  404, 405, 501 -> HealthCode.MODEL
  429 -> {
    val error = body?.let { runCatching { JSONObject(it).optJSONObject("error") }.getOrNull() }
    val details = error?.optJSONArray("details")
    val dailyLimit = details != null && (0 until details.length()).any { index ->
      val detail = details.optJSONObject(index) ?: return@any false
      if (detail.optString("@type") != "type.googleapis.com/google.rpc.QuotaFailure") return@any false
      val violations = detail.optJSONArray("violations") ?: return@any false
      (0 until violations.length()).any { violation ->
        val quotaId = violations.optJSONObject(violation)?.optString("quotaId").orEmpty()
        quotaId.contains("PerDay", ignoreCase = true)
      }
    }
    val exhausted = dailyLimit || error?.optString("code") == "insufficient_quota" ||
      error?.optString("type") == "insufficient_quota"
    if (exhausted) HealthCode.QUOTA else HealthCode.RATE_LIMIT
  }
  in 500..599 -> HealthCode.PROVIDER_DOWN
  else -> HealthCode.RESPONSE
}

internal fun GeminiFailureKind.healthCode(): HealthCode = when (this) {
  GeminiFailureKind.AUTH -> HealthCode.CREDENTIAL_REJECTED
  GeminiFailureKind.QUOTA -> HealthCode.RATE_LIMIT
  GeminiFailureKind.UNAVAILABLE -> HealthCode.MODEL
  GeminiFailureKind.NETWORK -> HealthCode.NETWORK
  GeminiFailureKind.SERVER -> HealthCode.PROVIDER_DOWN
  GeminiFailureKind.TIMEOUT -> HealthCode.TIMEOUT
  GeminiFailureKind.INVALID_RESPONSE -> HealthCode.RESPONSE
  GeminiFailureKind.INVALID_REQUEST -> HealthCode.INTERPRETATION
}
