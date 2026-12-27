package com.example.phone

import com.example.ai.AiCallLedger
import org.json.JSONArray
import org.json.JSONObject

/** What the report needs besides the evidence kept: the installed build, the checks and the latest AI requests. */
internal class HealthReportContext(
  val release: HealthRelease = HealthRelease.UNKNOWN,
  val checks: List<HealthCheck> = emptyList(),
  val journeys: Map<String, List<HealthJourneys.Step>> = emptyMap(),
  val requests: List<AiCallLedger.Request> = emptyList(),
)

/** Why a function is not tried on its own, and what does verify it. Read by the report and the screen. */
internal object HealthSafety {
  fun reason(id: String): String? = when {
    id == "media" || id == SpotifyHealth.PLAYBACK || id == "spotify" || id == "youtube" -> "Probarla reproduciría contenido"
    id == SpotifyHealth.CATALOG -> "Probarla leería tu biblioteca de Spotify"
    id.startsWith("agent.slack.") || id == "agent.outbox" -> "Probarla enviaría un mensaje por Slack"
    id.startsWith("whatsapp.") -> "Probarla abriría o enviaría un mensaje de WhatsApp"
    id.startsWith("omniremote.device.") || id.startsWith("omniremote_") -> "Probarla encendería o cambiaría un dispositivo"
    id.startsWith("calendar_") && id != "calendar_query" || id == "calendar.write" -> "Probarla modificaría tu calendario"
    id in setOf("insto_timer", "insto_alarm", "insto_clock_cancel", "clock_timer", "clock_alarm", "clock.insto") ->
      "Probarla crearía o cancelaría alarmas"
    id == "system.accessibility" || id == "system.banking_reactivation" || id == "screen.capture" ->
      "Probarla cambiaría el servicio de accesibilidad"
    id in setOf("volume", "torch", "silent_on", "silent_off", "vibrate_on", "dnd_on", "dnd_off", "temporary_mode", "system.dnd") ->
      "Probarla cambiaría el estado del teléfono"
    id == "open_app" || id == "open_resource" || id == ShortcutResolver.CAPABILITY -> "Probarla abriría otra aplicación"
    id.startsWith("instinct.") -> "Probarla enviaría o ejecutaría una orden del agente"
    id.startsWith("ai.") && id != "ai.router" && !id.startsWith("ai.learned") -> "Probarla consumiría tu cuota de IA"
    else -> null
  }?.let { "$it. Se verifica con el próximo uso." }

  /**
   * Why [row] is not verified now, for the screen, the voice answer and the report alike; empty when there is nothing
   * to say. Only what was never used says so: the rest says that it was used and what is missing.
   */
  fun pending(row: HealthDiagnostic, assessed: HealthAssessment): List<String> {
    if (!assessed.pending) return emptyList()
    val untried = reason(row.id)
    return when {
      !row.used && row.operationStreak == 0 -> listOf(untried ?:
        if (assessed.verdict == HealthVerdict.STALE) "Falta una comprobación reciente." else "Todavía no se usó con un resultado observable.")
      // It already says that it failed and what is missing.
      row.operationStreak > 0 && assessed.verdict == HealthVerdict.STALE -> listOfNotNull(assessed.reason, untried)
      row.operationStreak > 0 -> listOfNotNull("Ya se usó, pero la última vez falló: falta un uso nuevo que funcione.", untried)
      row.successes == 0L -> listOfNotNull("Ya se usó, pero sin confirmar el resultado final: falta un uso que lo confirme.", untried)
      else -> listOfNotNull("Ya se usó y funcionó: falta un uso reciente que lo confirme.", untried)
    }
  }

  /** The conclusion and, when it is pending, what is missing. */
  fun explain(row: HealthDiagnostic, assessed: HealthAssessment): String =
    (listOf(assessed.reason) + pending(row, assessed)).distinct().joinToString(" ")
}

/** Schema 2: what is added to the export of [sanitizedReport]. The fields of version 1 keep their names and meaning. */
internal object HealthReport {
  const val SCHEMA = 2

  fun label(id: String) = HealthCatalog.label(id) ?: id

  fun headline(overview: HealthOverview): String = when (overview.general) {
    HealthVerdict.FAILING -> "Hay fallas activas en funciones centrales."
    HealthVerdict.DEGRADED -> "Hay funciones degradadas."
    HealthVerdict.BLOCKED -> "Hay funciones que esperan un permiso o una configuración."
    HealthVerdict.VERIFIED -> "Sin problemas activos en lo que se pudo comprobar."
    HealthVerdict.AVAILABLE -> "Sin problemas detectados. Falta verificar con el uso."
    else -> "Todavía no hay evidencia suficiente."
  }

  fun changes(snapshot: HealthSnapshot, release: HealthRelease, allowed: Set<String>): List<HealthChange> =
    if (release == HealthRelease.UNKNOWN) emptyList()
    else snapshot.diagnostics.values.filter { it.id in allowed }.flatMap { HealthChange.of(it.id, it.history, release) } +
      snapshot.calls.flatMap { (key, history) -> HealthChange.of(key, history, release) }

  fun describe(change: HealthChange): String {
    val from = "${change.from.version} (${change.from.build})"
    return "${label(change.id)}: " + when (change.metric) {
      HealthChange.Metric.FAILURE_RATE -> "los fallos pasaron de ${percent(change.before)} a ${percent(change.after)}"
      HealthChange.Metric.P95_MS -> "el p95 pasó de ${change.before.toLong()} a ${change.after.toLong()} ms"
    } + " desde la versión $from, con ${change.samplesBefore} y ${change.samplesAfter} casos."
  }

  private fun percent(rate: Double) = "${Math.round(rate * 100)} %"

  fun assessment(row: HealthDiagnostic, assessed: HealthAssessment, now: Long, check: HealthCheck?, test: HealthCheck?): JSONObject = JSONObject()
    .put("state", assessed.verdict.name).put("reason", assessed.reason).put("code", assessed.code.name)
    .put("evidence", assessed.evidence.name).put("evidence_at", assessed.at).put("since", assessed.since)
    .put("severity", assessed.severity.name)
    .put("dimensions", JSONObject()
      .put("implemented", true)
      .put("compatible", assessed.verdict != HealthVerdict.UNSUPPORTED)
      .put("configured", row.observation.configured).put("authorized", row.observation.authorized)
      .put("preflight", row.preflight?.name).put("preflight_at", row.preflightAt.takeIf { it > 0 })
      .put("provider", provider(row, now))
      .put("last_operation_at", row.operationAt).put("operation_failures_in_a_row", row.operationStreak)
      .put("last_operation_failure", row.lastFailureCode?.name)
      .put("current", now in row.checkedAt until row.expiresAt))
    .apply {
      if (assessed.pending) {
        put("not_verified_because", HealthSafety.pending(row, assessed).joinToString(" "))
        val active = test ?: check?.takeIf { it.effect != HealthEffect.READ_ONLY }
        active?.let { put("active_test", JSONObject().put("id", it.id).put("effect", it.effect.name).put("needs_authorization", true)) }
      }
    }

  /** Only what an execution proves of the other side; null: nothing recent does. */
  private fun provider(row: HealthDiagnostic, now: Long): String? = when {
    !row.unresolved(now) -> null
    row.operationCode?.origin == HealthOrigin.PROVIDER -> "failing"
    row.operationCode?.origin == HealthOrigin.CONNECTIVITY -> "unreachable"
    else -> "undetermined"
  }

  fun metrics(history: HealthHistory, release: HealthRelease, now: Long): JSONObject = JSONObject()
    .put("last_1h", stats(history.window(HealthHistory.HOUR, now)))
    .put("last_24h", stats(history.window(HealthHistory.DAY, now)))
    .put("last_7d", stats(history.window(HealthHistory.WEEK, now)))
    .put("installed_version", history.version(release)?.let(::version))
    .put("previous_versions", JSONArray(history.versions.filter { it.release != release }.map(::version)))

  private fun version(row: HealthVersionStats) = stats(row.stats).put("version", row.release.version).put("build", row.release.build)
    .put("commit", row.release.commit).put("since", row.since).put("last", row.last)

  /** A rate or a percentile without enough cases is null, and [HealthStats.ran] says how many there were. */
  fun stats(stats: HealthStats): JSONObject = JSONObject()
    .put("executions", stats.ran).put("not_run", stats.notRun)
    .put("outcomes", JSONObject(stats.counts.entries.associate { it.key.name.lowercase() to it.value }))
    .put("technical_success_rate", stats.technicalRate ?: JSONObject.NULL)
    .put("functional_success_rate", stats.functionalRate ?: JSONObject.NULL)
    .put("sample_sufficient", stats.ran >= HealthStats.MIN_RATE)
    .put("recoveries", stats.recoveries)
    .put("latency", JSONObject().put("samples", stats.latencySamples)
      .put("p50_ms", stats.percentile(50) ?: JSONObject.NULL).put("p95_ms", stats.percentile(95) ?: JSONObject.NULL)
      .put("p99_ms", stats.percentile(99) ?: JSONObject.NULL))

  fun episode(row: HealthEpisode, now: Long): JSONObject {
    // Device identifiers stay on the phone: only how many were touched.
    val (devices, known) = row.components.entries.partition { it.key.startsWith("omniremote.device.") }
    return JSONObject().put("id", row.id).put("status", row.status(now)).put("origin", row.origin.label)
      .put("started_at", row.startedAt).put("last_at", row.lastAt).put("resolved_at", row.resolvedAt)
      .put("duration_ms", (row.resolvedAt ?: row.lastAt) - row.startedAt).put("occurrences", row.occurrences)
      .put("devices", devices.size.takeIf { it > 0 })
      .put("components", JSONArray(known.map { (id, part) ->
        JSONObject().put("id", id).put("code", part.code.name).put("failures", part.failures).put("recovered", !part.open)
      }))
  }

  fun ai(snapshot: HealthSnapshot, context: HealthReportContext, now: Long): JSONObject = JSONObject()
    .put("calls_scope", "http_requests_sent")
    .put("calls", JSONArray(snapshot.calls.entries.sortedBy { it.key }.map { (key, history) ->
      val (function, provider, model) = key.split('|')
      JSONObject().put("function", function).put("provider", provider).put("model", model)
        .put("metrics", metrics(history, context.release, now))
    }))
    .put("recent_requests", JSONArray((context.journeys.keys + context.requests.map { it.id }).map { ref ->
      JSONObject().put("ref", ref)
        .put("steps", JSONArray(context.journeys[ref].orEmpty().filterNot { it.id.startsWith("omniremote.device.") }.map {
          JSONObject().put("id", it.id).put("at", it.at).put("code", it.code.name).put("ms", it.millis).put("stage", it.stage?.name)
        }))
        .put("ai_calls", JSONArray(context.requests.firstOrNull { it.id == ref }?.calls.orEmpty()
          .filter { HealthCalls.valid(HealthCalls.key(it.function?.id, it.provider.name, it.model)) }.map {
            JSONObject().put("function", it.function?.id).put("provider", it.provider.name.lowercase()).put("model", it.model)
              .put("ms", it.millis).put("outcome", it.outcome.name)
          }))
    }))

  fun recommendations(overview: HealthOverview, regressions: List<HealthChange>): List<String> =
    (overview.issues.map { issue ->
      val name = issue.label ?: label(issue.id)
      "$name: " + (issue.code.action ?: when (issue.code.origin) {
        HealthOrigin.PROVIDER -> "Esperá y volvé a probar; el servicio externo respondió con un error."
        HealthOrigin.CONNECTIVITY -> "Revisá la conexión y volvé a probar."
        else -> "Volvé a usarla y exportá otro informe si se repite."
      })
    } + regressions.map { "Revisar el cambio de versión. ${describe(it)}" }).distinct().take(12)
}
