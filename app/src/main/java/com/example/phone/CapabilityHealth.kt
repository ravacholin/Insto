package com.example.phone

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.cancellation.CancellationException

internal enum class HealthState(val label: String, val available: Boolean? = false) {
  VERIFIED("Operativa y verificada", true), AVAILABLE("Disponible, por verificar", true),
  LIMITED("Disponible con limitaciones", true), DEGRADED("Temporalmente degradada"),
  PERMISSION_MISSING("Permiso faltante"), INCOMPLETE("Configuración incompleta"),
  INVALID_CREDENTIALS("Credenciales rechazadas"), PROVIDER_UNREACHABLE("Proveedor inaccesible"),
  QUOTA_EXHAUSTED("Cuota agotada"), VERSION_MISMATCH("Versión incompatible"),
  UNSUPPORTED("No compatible"), SYSTEM_RESTRICTED("Restricción del sistema"),
  USER_REQUIRED("Requiere intervención"), NOT_OPERATIONAL("No operativa"), UNKNOWN("Sin comprobación vigente", null),
  /** 1.53.0: a feature the person turned off. Not a problem: it does not count as a notice. */
  OFF("Desactivada por vos", null);

  val isProblem get() = available == false && this != UNSUPPORTED
}

internal enum class HealthCode(
  val state: HealthState, val detail: String, val action: String? = null,
  val confirmed: Boolean = true, val transient: Boolean = false,
) {
  UNKNOWN(HealthState.UNKNOWN, "Todavía falta evidencia de funcionamiento.", confirmed = false),
  DECLARATION(HealthState.UNKNOWN, "La función está implementada. Falta observar una ejecución.", confirmed = false),
  PREFLIGHT(HealthState.AVAILABLE, "Las condiciones básicas se cumplen."),
  VERIFIED(HealthState.VERIFIED, "La comprobación observó el resultado esperado."),
  SEMANTIC_REJECTION(HealthState.VERIFIED, "El router rechazó un pedido o una propuesta por su contenido."),
  HANDOFF(HealthState.LIMITED, "Se entregó la solicitud. El resultado final queda por confirmar."),
  LIMITED(HealthState.LIMITED, "El entorno limita esta función.", "Revisá las condiciones de la función."),
  PERMISSION(HealthState.PERMISSION_MISSING, "Android indica que falta un permiso.", "Concedé el acceso en Ajustes."),
  CONFIG(HealthState.INCOMPLETE, "Falta habilitar o configurar la función.", "Revisá la configuración de Insto."),
  DISABLED(HealthState.OFF, "La función está apagada en Ajustes. Podés activarla cuando la quieras usar."),
  /** 1.118.0: it works by the clock, and now it is out of its hours. */
  PAUSED(HealthState.AVAILABLE, "En pausa por horario. Vuelve sola a la hora elegida."),
  CREDENTIAL_MISSING(HealthState.INCOMPLETE, "Faltan credenciales.", "Revisá la configuración del proveedor."),
  CREDENTIAL_UNREADABLE(HealthState.USER_REQUIRED, "Insto no pudo leer las credenciales guardadas.", "Volvé a ingresarlas en Ajustes."),
  CREDENTIAL_REJECTED(HealthState.INVALID_CREDENTIALS, "El proveedor rechazó las credenciales.", "Revisá la clave y sus accesos."),
  SCOPES(HealthState.USER_REQUIRED, "La cuenta no autorizó el control de la reproducción.", "Volvé a conectarla en Ajustes."),
  OFFLINE(HealthState.PROVIDER_UNREACHABLE, "Android no informa una conexión a Internet validada.", "Revisá la conexión.", transient = true),
  JOB_MISSING(HealthState.DEGRADED, "Android no tiene programado el trabajo de sincronización.", transient = true),
  NETWORK(HealthState.PROVIDER_UNREACHABLE, "Falló la comunicación con el proveedor.", "Revisá la conexión.", confirmed = false, transient = true),
  DNS(HealthState.PROVIDER_UNREACHABLE, "Falló la resolución DNS del proveedor.", "Revisá Internet y el DNS privado.", transient = true),
  CONNECT(HealthState.PROVIDER_UNREACHABLE, "Falló la conexión con el proveedor.", "Revisá Internet y el proxy.", transient = true),
  TLS(HealthState.PROVIDER_UNREACHABLE, "Falló la conexión TLS con el proveedor.", "Revisá la fecha del teléfono y la configuración de red.", transient = true),
  HTTP_REQUEST_REJECTED(HealthState.NOT_OPERATIONAL, "El proveedor rechazó la solicitud HTTP.", "Revisá la compatibilidad del modelo y de la API."),
  HTTP_RESPONSE(HealthState.PROVIDER_UNREACHABLE, "No se recibió una respuesta HTTP completa.", "Revisá la conexión y el estado del proveedor.", transient = true),
  /** The provider refused the content for safety: never a technical failure, never recovered by another provider. */
  SAFETY_BLOCK(HealthState.USER_REQUIRED, "El proveedor bloqueó el pedido por su política de seguridad.", "Reformulá el pedido si corresponde."),
  GENERATION(HealthState.DEGRADED, "El proveedor interrumpió la generación.", "Revisá el modelo y el límite de salida.", transient = true),
  BUDGET_EXHAUSTED(HealthState.DEGRADED, "Se agotó el presupuesto total de interpretación.", transient = true),
  CIRCUIT_OPEN(HealthState.DEGRADED, "El circuito suspendió temporalmente los pedidos al proveedor.", "Esperá a que termine la suspensión y volvé a probar.", transient = true),
  RATE_LIMIT(HealthState.DEGRADED, "El proveedor limitó las solicitudes.", "Esperá antes de volver a probar.", transient = true),
  QUOTA(HealthState.QUOTA_EXHAUSTED, "El proveedor informó que se agotó la cuota.", "Revisá el límite de uso."),
  MODEL(HealthState.PROVIDER_UNREACHABLE, "El endpoint o modelo solicitado no está disponible.", "Revisá el modelo configurado."),
  PROVIDER_DOWN(HealthState.PROVIDER_UNREACHABLE, "El proveedor no respondió correctamente.", transient = true),
  TIMEOUT(HealthState.DEGRADED, "Se agotó el tiempo de espera.", confirmed = false, transient = true),
  /** Nothing came back on a connection that was already open: it says nothing of the provider, and no circuit counts it. */
  STALE_CONNECTION(HealthState.DEGRADED, "Una conexión que había quedado abierta dejó de responder.",
    "Volvé a probar: Insto ya usa una conexión nueva.", confirmed = false, transient = true),
  PUBLICATION_STORAGE(HealthState.DEGRADED, "No se pudo guardar el estado de publicación de la bitácora.", transient = true),
  /** 1.73.0: [com.example.data.AssistantPreferencesCache] keeps the last valid preferences and retries by itself. */
  PREFERENCES_UNREADABLE(HealthState.DEGRADED, "No se pudieron leer las preferencias guardadas: se usan las últimas válidas o las predeterminadas.",
    "Insto vuelve a intentarlo solo.", transient = true),
  RESPONSE(HealthState.NOT_OPERATIONAL, "La respuesta no cumple el contrato.", "Revisá la compatibilidad del proveedor."),
  INTERPRETATION(HealthState.NOT_OPERATIONAL, "Insto no pudo resolver la interpretación.", confirmed = false),
  VERSION(HealthState.VERSION_MISMATCH, "El proveedor informa una versión del contrato incompatible.", "Actualizá las aplicaciones."),
  UNSUPPORTED(HealthState.UNSUPPORTED, "El dispositivo o aplicación no ofrece esta función."),
  SYSTEM(HealthState.SYSTEM_RESTRICTED, "Android restringió el acceso a la función.", "Revisá los ajustes del sistema."),
  UNLOCK(HealthState.USER_REQUIRED, "La operación requiere el teléfono desbloqueado.", "Desbloqueá el teléfono."),
  CONSENT(HealthState.USER_REQUIRED, "La prueba requiere autorización explícita."),
  PROVIDER_MISSING(HealthState.INCOMPLETE, "El paquete de Omniremote no está disponible en este perfil.", "Instalá Omniremote en este perfil."),
  PROVIDER_UNTRUSTED(HealthState.USER_REQUIRED, "Omniremote rechazó el acceso de Insto.", "Revisá la autorización del certificado en Omniremote."),
  DEVICE_UNREACHABLE(HealthState.DEGRADED, "No se pudo observar el dispositivo en Omniremote.", "Revisá su conexión y emparejamiento.", confirmed = false, transient = true),
  DEVICE_MISSING(HealthState.INCOMPLETE, "Omniremote ya no anuncia este dispositivo."),
  MICROPHONE(HealthState.DEGRADED, "No se pudo obtener audio del micrófono.", "Cerrá otras grabaciones y revisá el acceso al micrófono.", confirmed = false, transient = true),
  MODEL_FILES(HealthState.INCOMPLETE, "Faltan archivos del modelo Vosk o están vacíos.", "Volvé a descargar el modelo."),
  MODEL_LOAD(HealthState.NOT_OPERATIONAL, "Vosk no pudo cargar el modelo.", "Revisá el modelo local.", confirmed = false),
  NO_RESULT(HealthState.DEGRADED, "No se pudo verificar el resultado.", "Comprobá el estado antes de repetir el pedido.", confirmed = false),
  REJECTED(HealthState.NOT_OPERATIONAL, "La ejecución terminó con un rechazo.", confirmed = false),
  INTERNAL(HealthState.UNKNOWN, "La comprobación terminó con un error interno.", confirmed = false),
  PARTIAL(HealthState.LIMITED, "Se hizo una parte de la operación."),
  CLARIFICATION(HealthState.VERIFIED, "Insto entendió el pedido y tuvo que preguntar un dato."),
  /** They count apart and never replace the last evidence: nothing was learnt about the function. */
  CANCELLED(HealthState.UNKNOWN, "La operación se canceló antes de terminar.", confirmed = false),
  SUPERSEDED(HealthState.UNKNOWN, "Otra orden reemplazó a esta antes de terminar.", confirmed = false),
}

internal enum class HealthEvidence { DEFINITION, PREFLIGHT, ACTIVE_TEST, EXECUTION, JOURNAL, TRANSPORT }
internal enum class HealthEffect { READ_ONLY, RESOURCE, TEMPORARY_STATE, INTERACTION, EXTERNAL }
internal enum class HealthStage(val label: String) {
  CAPTURE("captura de audio"), TRANSCRIPTION("transcripción"), INTERPRETATION("interpretación"),
  RESOLUTION("resolución de intención"), VALIDATION("validación"), PERMISSION("permisos"),
  DISPATCH("despacho"), EXECUTION("ejecución"), VERIFICATION("verificación"), RESPONSE("comunicación del resultado"),
}

internal data class HealthObservation(
  val code: HealthCode,
  val evidence: HealthEvidence = HealthEvidence.PREFLIGHT,
  val configured: Boolean? = null,
  val authorized: Boolean? = null,
)

internal data class HealthCheck(
  val id: String,
  val label: String = id,
  val ttlMillis: Long = 15 * 60_000L,
  val timeoutMillis: Long = 5_000L,
  val effect: HealthEffect = HealthEffect.READ_ONLY,
  val recovery: (suspend () -> Unit)? = null,
  val verifies: String? = null,
  val probe: suspend () -> HealthObservation,
)

internal data class HealthDiagnostic(
  val id: String,
  val observation: HealthObservation = HealthObservation(HealthCode.UNKNOWN, HealthEvidence.DEFINITION),
  val checkedAt: Long = 0,
  val expiresAt: Long = 0,
  val lastSuccess: Long? = null,
  val lastFailure: Long? = null,
  val consecutiveFailures: Int = 0,
  val latencyMillis: Long? = null,
  val successes: Long = 0,
  val failures: Long = 0,
  val timeouts: Long = 0,
  val durations: List<Long> = emptyList(),
  val recoveryAttempts: Int = 0,
  val retryAt: Long = 0,
  val recoveries: Long = 0,
  val technicalFailures: Long = 0,
  val semanticRejections: Long = 0,
  val resolvedInterpretations: Long = 0,
  /** Executions that failed since the last one that worked. A preflight never changes it. */
  val operationStreak: Int = 0,
  val streakSince: Long? = null,
  /** The last execution that ran, whatever [observation] holds now, and its failure while [operationStreak] lasts. */
  val operationAt: Long? = null,
  val operationCode: HealthCode? = null,
  val lastFailureCode: HealthCode? = null,
  /** The last safe read of configuration and permissions, kept when it could not replace [observation]. */
  val preflight: HealthCode? = null,
  val preflightAt: Long = 0,
  val preflightExpiresAt: Long = 0,
  /** The last time an execution worked after failing, and how many failures it ended. */
  val recoveredAt: Long? = null,
  val recoveredStreak: Int = 0,
  val history: HealthHistory = HealthHistory(),
) {
  val state get() = observation.code.state
  /**
   * 1.103.1: the streak comes whole from before 1.103.0, whose counters included calls that never ran. Nothing has run
   * since, so it says that the function failed with another version, not that it fails now.
   */
  val inherited get() = operationStreak > 0 && streakSince == null && history.versions.none { it.stats.ran > 0 }
  /** It was used at least once, with any result; a check of its configuration is not a use. */
  val used get() = successes + failures > 0 || history.versions.any { it.stats.ran > 0 }
  /** Its last executions failed and none has worked since, recently enough to still say something ([now] null: always). */
  fun unresolved(now: Long?) = operationStreak > 0 && !inherited &&
    (now == null || operationAt == null || now - operationAt < HealthAssessment.HOLD_MILLIS)
  fun assess(now: Long) = HealthAssessment.of(this, now)
  fun at(now: Long) = if (now in checkedAt until expiresAt) this
    else copy(observation = HealthObservation(HealthCode.UNKNOWN, HealthEvidence.DEFINITION))

  fun percentile(percent: Int): Long? = durations.sorted().let { it.getOrNull((it.size * percent + 99) / 100 - 1) }
}

internal data class HealthIncident(
  val id: String, val code: HealthCode, val at: Long, val stage: HealthStage? = null,
  val recovery: Boolean? = null,
  val executionRef: String? = null,
  val occurrences: Long = 1,
) {
  // Older stores included missing permissions from preflight and unsupported capabilities in the history.
  val reportable get() = recovery != null || code.state.isProblem &&
    (code != HealthCode.PERMISSION || stage != null || executionRef != null)
}

internal data class HealthSnapshot(
  val diagnostics: Map<String, HealthDiagnostic> = emptyMap(),
  val incidents: List<HealthIncident> = emptyList(),
  /** Correlated interruptions, open and closed ([HealthEpisode]). */
  val episodes: List<HealthEpisode> = emptyList(),
  /** HTTP calls that left the phone, by function, provider and model ([HealthCalls]). */
  val calls: Map<String, HealthHistory> = emptyMap(),
) {
  val reportedIncidents get() = incidents.filter(HealthIncident::reportable)

  fun incidentGroups(history: List<HealthIncident> = reportedIncidents): List<List<HealthIncident>> =
    history.withIndex().groupBy(
      keySelector = { (index, incident) -> incident.executionRef?.takeIf { incident.id.startsWith("ai.") } ?: index },
      valueTransform = { it.value },
    ).values.sortedBy { it.last().at }
}

internal data class HealthIssue(val id: String, val capabilities: List<HealthDiagnostic>, val assessments: List<HealthAssessment>) {
  val main get() = assessments.first()
  val code get() = main.code
  val severity get() = assessments.maxOf(HealthAssessment::severity)

  val label: String? get() {
    if (id == "ai.groq.key") return "Clave de Groq"
    if (id != "calendar.permissions") return null
    val ids = capabilities.map(HealthDiagnostic::id)
    val readMissing = "calendar.read" in ids || "calendar_query" in ids
    return when {
      "calendar.write" in ids && !readMissing -> "Permiso de escritura del calendario"
      ids.all { it == "calendar.read" || it == "calendar_query" } -> "Permiso de lectura del calendario"
      else -> "Permisos de calendario"
    }
  }
}

/**
 * The summary every reader shares. [now] null: the rows were already read and count as current. [episodes]: components
 * that fail in the same active interruption are one notice.
 */
internal class HealthOverview(private val rows: Collection<HealthDiagnostic>, now: Long? = null, episodes: List<HealthEpisode> = emptyList()) {
  val assessments: Map<String, HealthAssessment> = rows.associate { it.id to HealthAssessment.of(it, now) }
  private val shown = rows.filter { it.id !in hidden }
  private fun HealthDiagnostic.assessed(): HealthAssessment = assessments.getValue(id)
  private fun having(vararg verdicts: HealthVerdict): List<HealthDiagnostic> = rows.filter { it.assessed().verdict in verdicts }

  val verified = having(HealthVerdict.VERIFIED).size
  private val limited = having(HealthVerdict.AVAILABLE).count { (if (now == null) it else it.at(now)).state == HealthState.LIMITED }
  val available = having(HealthVerdict.AVAILABLE).size - limited
  val pendingOrLimited = having(HealthVerdict.UNKNOWN, HealthVerdict.STALE).size + limited
  val limits = having(HealthVerdict.UNSUPPORTED)
  /** 1.53.0: turned off by the person; shown apart and never counted as a notice. */
  val off = having(HealthVerdict.DISABLED)
  /** Worked before, or never did: nothing recent says how it is now. */
  val unverified = shown.filter { it.assessed().verdict == HealthVerdict.UNKNOWN || it.assessed().verdict == HealthVerdict.STALE }
  /** Failed once, or suspended for a moment: worth knowing, not a notice. */
  val isolated = shown.filter { it.assessed().severity == HealthSeverity.LOW }
  /** Failed repeatedly in the last week and has worked since. */
  val recovered = if (now == null) emptyList() else shown.filter { row ->
    !row.assessed().issue && row.operationStreak == 0 && row.recoveredStreak >= HealthAssessment.DEGRADED_AFTER &&
      row.recoveredAt.let { it != null && now - it < HealthHistory.WEEK }
  }

  val issues: List<HealthIssue> = shown.filter { it.assessed().issue }.groupBy { row ->
    val assessed = row.assessed()
    when {
      assessed.code == HealthCode.PERMISSION && row.id in calendarPermissionIds -> "calendar.permissions"
      // The four Groq rows read the same key: one notice, one fix.
      row.id in groqKeyIds && assessed.code in credentialCodes -> "ai.groq.key"
      assessed.evidence != HealthEvidence.EXECUTION || now == null -> row.id
      else -> episodes.lastOrNull { it.status(now) == "activo" && it.components[row.id]?.open == true }?.id ?: row.id
    }
  }.map { (key, capabilities) ->
    val ordered = capabilities.sortedByDescending { it.assessed().severity }
    HealthIssue(if (key.startsWith("inc_")) ordered.first().id else key, ordered, ordered.map { it.assessed() })
  }.sortedByDescending(HealthIssue::severity)

  /** The worst thing the evidence supports; without notices, whether anything was really verified. */
  val general: HealthVerdict = when {
    issues.any { it.severity == HealthSeverity.HIGH } -> HealthVerdict.FAILING
    issues.any { issue -> issue.assessments.any { it.verdict == HealthVerdict.FAILING || it.verdict == HealthVerdict.DEGRADED } } ->
      HealthVerdict.DEGRADED
    issues.isNotEmpty() -> HealthVerdict.BLOCKED
    verified > 0 -> HealthVerdict.VERIFIED
    available > 0 -> HealthVerdict.AVAILABLE
    else -> HealthVerdict.UNKNOWN
  }

  companion object {
    /** Kept for the protocol and the engine's history, never shown nor counted (the badge and the screen agree). */
    val hidden = setOf("ai.groq")
    private val calendarPermissionIds = setOf("calendar.read", "calendar.write", "calendar_query", "calendar_create",
      "calendar_update", "calendar_cancel")
    val groqKeyIds = setOf("ai.groq_verify", "ai.groq_extraction", "ai.transcription", "ai.fallback")
    private val credentialCodes = setOf(HealthCode.CREDENTIAL_MISSING, HealthCode.CREDENTIAL_UNREADABLE,
      HealthCode.CREDENTIAL_REJECTED, HealthCode.OFFLINE)
  }
}

/** The only data admitted to persistence is typed evidence. IDs must come from the registered catalog. */
internal class HealthStore(private val file: File, private val beforeCommit: () -> Unit = {}) {
  fun load(ids: Set<String>): HealthSnapshot = runCatching {
    require(file.length() <= MAX_BYTES)
    val root = JSONObject(file.readText())
    val records = root.getJSONArray("records")
    val incidents = root.getJSONArray("incidents")
    // A renamed id whose new id is also stored keeps the newer record: the old one is dropped.
    val stored = (0 until records.length()).mapNotNull { records.optJSONObject(it)?.optString("id") }.toSet()
    fun legacy(id: String): String? = RENAMED[id].let { renamed -> if (renamed == null) id else renamed.takeIf { it !in stored } }
    val rows = (0 until records.length()).mapNotNull { index -> runCatching {
      val row = records.getJSONObject(index)
      val id = legacy(row.getString("id"))?.takeIf { it in ids || DEVICE.matches(it) } ?: return@runCatching null
      val samples = row.getJSONArray("samples")
      val base = HealthDiagnostic(id, HealthObservation(HealthCode.valueOf(row.getString("code")),
        HealthEvidence.valueOf(row.getString("evidence")), row.booleanOrNull("configured"), row.booleanOrNull("authorized")),
        row.getLong("at"), row.getLong("expires"), row.longOrNull("success"), row.longOrNull("failure"),
        row.getInt("streak"), row.longOrNull("latency"), row.getLong("successes"), row.getLong("failures"),
        row.getLong("timeouts"), (0 until samples.length()).toList().takeLast(32).map(samples::getLong),
        row.getInt("attempts"), row.getLong("retry"), row.getLong("recoveries"),
        row.optLong("technical_failures"), row.optLong("semantic_rejections"), row.optLong("resolved_interpretations"))
      id to if (row.has("history")) extended(base, row) else base
      }.getOrNull() }.toMap()
    val events = (0 until incidents.length()).toList().takeLast(64).mapNotNull { index -> runCatching {
      val row = incidents.getJSONObject(index)
      val id = (RENAMED[row.getString("id")] ?: row.getString("id")).takeIf { it in ids || DEVICE.matches(it) }
        ?: return@runCatching null
      HealthIncident(id, HealthCode.valueOf(row.getString("code")), row.getLong("at"),
        row.optString("stage").takeIf(String::isNotEmpty)?.let(HealthStage::valueOf), row.booleanOrNull("recovery"),
        row.optString("execution").takeIf(REFERENCE::matches), row.optLong("occurrences", 1))
      }.getOrNull() }.filter(HealthIncident::reportable)
    HealthSnapshot(rows.mapValues { (_, row) -> if (root.optInt("schema", 1) >= SCHEMA) unmixed(row) else migrated(row, events) }, events,
      episodes(root.optJSONArray("episodes"), ids), calls(root.optJSONObject("calls")))
  }.getOrDefault(HealthSnapshot())

  /**
   * A file from before 1.103.0: a streak of failures survived under a preflight that said «disponible». Its executions
   * are the ones counted in `failures`; the cause comes from the last incident kept, when there is one. It stays without
   * [HealthDiagnostic.streakSince], which is what tells it from a streak seen here ([HealthDiagnostic.inherited]).
   */
  private fun migrated(row: HealthDiagnostic, events: List<HealthIncident>): HealthDiagnostic {
    val streak = minOf(row.consecutiveFailures.toLong(), row.failures).toInt()
    if (streak <= 0 || row.lastFailure == null) return row.copy(operationAt = row.lastSuccess)
    val cause = (row.observation.code.takeIf { it.outcome?.failed == true }
      ?: events.lastOrNull { it.id == row.id && it.recovery == null && it.code.outcome?.failed == true }?.code)
    return row.copy(operationStreak = streak, operationAt = row.lastFailure, operationCode = cause, lastFailureCode = cause)
  }

  /**
   * 1.103.0 went on counting from the inherited streak. Without a start it was never broken since, so its own part is
   * every failure the versions recorded.
   */
  private fun unmixed(row: HealthDiagnostic): HealthDiagnostic {
    val failing = row.history.versions.filter { it.stats.failed > 0 }
    if (row.operationStreak == 0 || row.streakSince != null || failing.isEmpty()) return row
    return row.copy(operationStreak = failing.sumOf { it.stats.failed }.coerceAtMost(row.operationStreak.toLong()).toInt(),
      streakSince = failing.minOf { it.since })
  }

  private fun extended(base: HealthDiagnostic, row: JSONObject) = base.copy(
    operationStreak = row.optInt("op_streak"), streakSince = row.longOrNull("op_since"), operationAt = row.longOrNull("op_at"),
    operationCode = code(row, "op_code"), lastFailureCode = code(row, "failure_code"),
    preflight = code(row, "pre_code"), preflightAt = row.optLong("pre_at"), preflightExpiresAt = row.optLong("pre_expires"),
    recoveredAt = row.longOrNull("recovered_at"), recoveredStreak = row.optInt("recovered_streak"),
    history = history(row.optJSONObject("history")))

  private fun code(row: JSONObject, key: String) = row.optString(key).let { name -> HealthCode.entries.firstOrNull { it.name == name } }

  private fun history(json: JSONObject?): HealthHistory = if (json == null) HealthHistory() else runCatching {
    val versions = json.optJSONArray("versions")
    HealthHistory(
      json.optString("windows").split(';').filter(String::isNotEmpty).takeLast(HealthHistory.MAX_BUCKETS).map { entry ->
        val (start, span, stats) = entry.split(':', limit = 3)
        HealthHistory.Bucket(start.toLong(), span.toLong(), HealthStats.decode(stats))
      },
      (0 until (versions?.length() ?: 0)).map { versions!!.getJSONObject(it) }.takeLast(HealthHistory.MAX_VERSIONS).map {
        HealthVersionStats(HealthRelease(it.getString("version"), it.getInt("build"), it.optString("commit")),
          it.getLong("since"), it.getLong("last"), HealthStats.decode(it.getString("stats")))
      })
  }.getOrDefault(HealthHistory())

  private fun json(history: HealthHistory, windows: Boolean) = JSONObject()
    .put("windows", if (!windows) "" else history.buckets.joinToString(";") { "${it.start}:${it.span}:${it.stats.encode()}" })
    .put("versions", JSONArray(history.versions.map {
      JSONObject().put("version", it.release.version).put("build", it.release.build).put("commit", it.release.commit)
        .put("since", it.since).put("last", it.last).put("stats", it.stats.encode())
    }))

  private fun calls(json: JSONObject?): Map<String, HealthHistory> = json?.keys()?.asSequence().orEmpty()
    .filter(HealthCalls::valid).take(HealthCalls.MAX).associateWith { history(json!!.optJSONObject(it)) }

  private fun episodes(json: JSONArray?, ids: Set<String>): List<HealthEpisode> =
    (0 until (json?.length() ?: 0)).toList().takeLast(HealthEpisodes.MAX).mapNotNull { index -> runCatching {
      val row = json!!.getJSONObject(index)
      val parts = row.getJSONObject("components")
      val components = parts.keys().asSequence().filter { it in ids || DEVICE.matches(it) }.associateWith { id ->
        val part = parts.getJSONObject(id)
        HealthEpisode.Component(HealthCode.valueOf(part.getString("code")), part.getBoolean("open"), part.getBoolean("operation"),
          part.getLong("failures"))
      }
      val refs = row.optJSONArray("refs")
      HealthEpisode(row.getString("id"), row.getString("cause"), HealthOrigin.valueOf(row.getString("origin")), row.getLong("started"),
        row.getLong("last"), components, row.getLong("occurrences"), row.longOrNull("resolved"),
        (0 until (refs?.length() ?: 0)).map { refs!!.getString(it) }.filter(REFERENCE::matches)).takeIf { components.isNotEmpty() }
    }.getOrNull() }

  fun save(snapshot: HealthSnapshot) {
    val full = encode(snapshot, windows = true)
    // The limit [load] accepts. The windows are the only part that grows with use: the evidence itself always fits.
    val text = if (full.length <= MAX_BYTES - 32_000) full else encode(snapshot, windows = false)
    writeAtomically(file, text, "insto-health-", beforeCommit)
  }

  private fun encode(snapshot: HealthSnapshot, windows: Boolean): String {
    val records = JSONArray(snapshot.diagnostics.values.map { row ->
      JSONObject().put("id", row.id).put("code", row.observation.code.name).put("evidence", row.observation.evidence.name)
        .put("configured", row.observation.configured).put("authorized", row.observation.authorized)
        .put("at", row.checkedAt).put("expires", row.expiresAt).put("success", row.lastSuccess).put("failure", row.lastFailure)
        .put("streak", row.consecutiveFailures).put("latency", row.latencyMillis).put("successes", row.successes)
        .put("failures", row.failures).put("timeouts", row.timeouts).put("samples", JSONArray(row.durations))
        .put("attempts", row.recoveryAttempts).put("retry", row.retryAt).put("recoveries", row.recoveries)
        .put("technical_failures", row.technicalFailures).put("semantic_rejections", row.semanticRejections).put("resolved_interpretations", row.resolvedInterpretations)
        .put("op_streak", row.operationStreak).put("op_since", row.streakSince).put("op_at", row.operationAt)
        .put("op_code", row.operationCode?.name).put("failure_code", row.lastFailureCode?.name)
        .put("pre_code", row.preflight?.name).put("pre_at", row.preflightAt).put("pre_expires", row.preflightExpiresAt)
        .put("recovered_at", row.recoveredAt).put("recovered_streak", row.recoveredStreak)
        .put("history", json(row.history, windows))
    })
    val incidents = JSONArray(snapshot.incidents.map { row ->
      JSONObject().put("id", row.id).put("code", row.code.name).put("at", row.at)
        .put("stage", row.stage?.name).put("recovery", row.recovery).put("occurrences", row.occurrences).put("execution", row.executionRef?.takeIf(REFERENCE::matches))
    })
    val episodes = JSONArray(snapshot.episodes.map { row ->
      JSONObject().put("id", row.id).put("cause", row.cause).put("origin", row.origin.name).put("started", row.startedAt)
        .put("last", row.lastAt).put("occurrences", row.occurrences).put("resolved", row.resolvedAt)
        .put("refs", JSONArray(row.refs.filter(REFERENCE::matches)))
        .put("components", JSONObject(row.components.mapValues { (_, part) ->
          JSONObject().put("code", part.code.name).put("open", part.open).put("operation", part.operation).put("failures", part.failures)
        }))
    })
    return JSONObject().put("schema", SCHEMA).put("records", records).put("incidents", incidents).put("episodes", episodes)
      .put("calls", JSONObject(snapshot.calls.mapValues { json(it.value, windows) })).toString()
  }

  private companion object {
    const val SCHEMA = 2
    const val MAX_BYTES = 512_000
    val DEVICE = Regex("omniremote\\.device\\.[0-9a-f]{20}(?:\\.read)?")
    // 1.53.0: «vosk.installed» read the same files as «vosk.files».
    val RENAMED = mapOf("voice.vosk_diagnostics" to "voice.local_transcription", "vosk.installed" to "vosk.files")
    val REFERENCE = Regex("[0-9a-f]{20}")
  }

  private fun JSONObject.longOrNull(key: String) = if (isNull(key)) null else getLong(key)
  private fun JSONObject.booleanOrNull(key: String) = if (isNull(key)) null else getBoolean(key)
}

internal class CapabilityHealthEngine(
  private val scope: CoroutineScope,
  private val store: HealthStore,
  checks: Collection<HealthCheck>,
  private val wallClock: () -> Long = System::currentTimeMillis,
  private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
  parallelism: Int = 4,
  private val disk: CoroutineDispatcher = Dispatchers.IO,
  private val persistenceIntervalMillis: Long = 5_000,
  val release: HealthRelease = HealthRelease.UNKNOWN,
) {
  class Metrics {
    val writes = AtomicLong()
    val ordinaryWrites = AtomicLong()
    val writeFailures = AtomicLong()
    val writeMillis = AtomicLong()
    val lockWaitMillis = AtomicLong()
    val avoidedChecks = AtomicLong()
    val recoveryMillis = AtomicLong()
    val recoveries = AtomicLong()
  }

  val metrics = Metrics()
  private val registry = java.util.concurrent.ConcurrentHashMap(checks.associateBy(HealthCheck::id))
  val checks: Map<String, HealthCheck> get() = registry.toSortedMap()

  fun contains(id: String) = registry.containsKey(id)

  fun register(check: HealthCheck) {
    synchronized(registry) {
      if (registry.size < 256 || registry.containsKey(check.id)) registry[check.id] = check
    }
  }
  private val lock = Mutex()
  private val permits = Semaphore(parallelism)
  private val current = MutableStateFlow(HealthSnapshot())
  val snapshots = current.asStateFlow()
  private val initial = scope.async(disk, start = CoroutineStart.LAZY) { store.load(registry.keys) }
  private var loaded = false
  private val writer = Mutex()
  private val dirty = Channel<Unit>(Channel.CONFLATED)
  private data class Revision(val number: Long, val snapshot: HealthSnapshot)
  private var revision = Revision(0, current.value)
  private var persisted = 0L
  private var consecutiveWriteFailures = 0
  private val generations = mutableMapOf<String, Long>()
  private data class Flight(val result: Deferred<HealthDiagnostic>, var callers: Int = 0)
  private val flights = mutableMapOf<Pair<String, Boolean>, Flight>()
  private val recovering = mutableSetOf<String>()

  init {
    require(persistenceIntervalMillis > 0)
    scope.launch {
      for (signal in dirty) {
        delay(persistenceIntervalMillis)
        // A signal arriving after this drain remains queued for the next batch.
        dirty.tryReceive()
        val latest = state { revision }
        persist(latest, ordinary = true)
      }
    }
  }

  private suspend inline fun <T> state(action: () -> T): T {
    val started = monotonic()
    return lock.withLock {
      metrics.lockWaitMillis.addAndGet((monotonic() - started).coerceAtLeast(0))
      action()
    }
  }

  suspend fun load() {
    val snapshot = initial.await()
    state {
      if (!loaded) {
        current.value = snapshot
        loaded = true
      }
    }
  }

  fun result(id: String): HealthDiagnostic = (current.value.diagnostics[id] ?: HealthDiagnostic(id)).at(wallClock())

  suspend fun invalidate(ids: Set<String>): Boolean {
    load()
    val pending = state {
      ids.filter(registry::containsKey).forEach {
        generations[it] = generation(it) + 1
        flights.keys.removeAll { key -> key.first == it }
      }
      val snapshot = current.value
      val affected = ids.mapNotNull { id -> snapshot.diagnostics[id]?.takeIf {
        it.expiresAt != 0L || it.preflightExpiresAt != 0L } }
      if (affected.isEmpty()) null else commit(snapshot.copy(
        diagnostics = snapshot.diagnostics + affected.associate { it.id to it.copy(expiresAt = 0, preflightExpiresAt = 0) }), critical = true)
    }
    return pending?.let { persist(it) } ?: true
  }

  suspend fun check(id: String, refresh: Boolean = false, authorized: Boolean = false): HealthDiagnostic {
    val spec = registry[id] ?: return HealthDiagnostic(id)
    if (spec.effect != HealthEffect.READ_ONLY && !authorized)
      return HealthDiagnostic(id, HealthObservation(HealthCode.CONSENT))
    load()
    val key = id to (authorized && spec.effect != HealthEffect.READ_ONLY)
    val flight = state {
      val cached = current.value.diagnostics[id]
      val now = wallClock()
      if (!refresh && cached != null && (now in cached.checkedAt until cached.expiresAt ||
          now in cached.preflightAt until cached.preflightExpiresAt)) {
        metrics.avoidedChecks.incrementAndGet()
        return cached.at(now)
      }
      if (key in flights) metrics.avoidedChecks.incrementAndGet()
      flights.getOrPut(key) {
        val generation = generation(id)
        Flight(scope.async(start = CoroutineStart.LAZY) {
          probe(spec, generation)
        })
      }.also { it.callers++ }
    }
    return try {
      flight.result.await()
    } finally {
      withContext(NonCancellable) {
        state {
          if (--flight.callers == 0) {
            flight.result.cancel()
            if (flights[key] === flight) flights.remove(key)
          }
        }
      }
    }
  }

  suspend fun checkAll(refresh: Boolean = false, timeoutMillis: Long = 30_000): Map<String, HealthDiagnostic> {
    load()
    val snapshot = current.value.diagnostics
    val safe = registry.values.filter { it.effect == HealthEffect.READ_ONLY }
      .sortedByDescending { snapshot[it.id]?.let { row -> maxOf(row.lastSuccess ?: 0, row.lastFailure ?: 0) } ?: 0 }
    val initial = safe.mapTo(mutableSetOf(), HealthCheck::id)
    withTimeoutOrNull(timeoutMillis) {
      coroutineScope { safe.map { async { check(it.id, refresh = refresh) } }.awaitAll() }
      val discovered = registry.values.filter { it.effect == HealthEffect.READ_ONLY && it.id !in initial }
      coroutineScope { discovered.map { async { check(it.id, refresh = refresh) } }.awaitAll() }
    }
    return registry.values.filter { it.effect == HealthEffect.READ_ONLY }.associate { it.id to result(it.id) }
  }

  private suspend fun probe(spec: HealthCheck, generation: Long): HealthDiagnostic {
    val (observation, elapsed) = permits.withPermit {
      val started = monotonic()
      val observation = withTimeoutOrNull(spec.timeoutMillis) {
        try {
          spec.probe()
        } catch (error: CancellationException) {
          throw error
        } catch (_: SecurityException) {
          HealthObservation(HealthCode.SYSTEM)
        } catch (_: Exception) {
          HealthObservation(HealthCode.INTERNAL)
        }
      } ?: HealthObservation(HealthCode.TIMEOUT)
      observation to (monotonic() - started)
    }
    val (row, pending) = state {
      if (generation != generation(spec.id)) return@state result(spec.id) to null
      val updated = update(spec, observation, elapsed, null, operation = false)
      val verified = spec.verifies?.let(registry::get)?.let { primary ->
        generations[primary.id] = generation(primary.id) + 1
        update(primary, observation, elapsed, null, operation = true)
      }
      updated.first to (verified?.second ?: updated.second)
    }
    pending?.let { persist(it) }
    return row
  }

  suspend fun record(id: String, observation: HealthObservation, duration: Long? = null, stage: HealthStage? = null,
    executionRef: String? = null, count: Long = 1, samples: List<Long> = listOfNotNull(duration)) {
    val spec = registry[id] ?: return
    load()
    val pending = state {
      generations[id] = generation(id) + 1
      flights.keys.removeAll { it.first == id }
      update(spec, observation, duration, stage, operation = true, executionRef = executionRef,
        count = count, samples = samples).second
    }
    pending?.let { persist(it) }
  }

  /** The person saved another key or account: what the previous one was rejected for no longer describes it. */
  suspend fun reconfigured(ids: Set<String>) {
    load()
    state {
      val snapshot = current.value
      val affected = ids.mapNotNull { snapshot.diagnostics[it] }.filter { it.operationCode?.outcome == HealthOutcome.AUTH }
      if (affected.isNotEmpty()) commit(snapshot.copy(
        diagnostics = snapshot.diagnostics + affected.associate { it.id to it.copy(operationStreak = 0, streakSince = null,
          operationCode = null, expiresAt = 0) },
        episodes = affected.fold(snapshot.episodes) { all, row -> HealthEpisodes.recovered(all, row.id, wallClock(), operation = true) }),
        critical = true)
    }
  }

  /** One HTTP call to a provider: [key] is built by [HealthCalls]. Written with the next batch. */
  suspend fun recordCall(key: String, outcome: HealthOutcome, millis: Long?) {
    if (!HealthCalls.valid(key)) return
    load()
    state {
      val snapshot = current.value
      val history = (snapshot.calls[key] ?: HealthHistory()).add(wallClock(), release) { it.plus(outcome, 1, listOfNotNull(millis)) }
      val kept = if (key in snapshot.calls || snapshot.calls.size < HealthCalls.MAX) snapshot.calls
        else snapshot.calls - snapshot.calls.minBy { it.value.last }.key
      commit(snapshot.copy(calls = kept + (key to history)), critical = false)
    }
  }

  private fun update(spec: HealthCheck, observation: HealthObservation, duration: Long?, stage: HealthStage?,
    operation: Boolean, executionRef: String? = null, count: Long = 1,
    samples: List<Long> = listOfNotNull(duration)): Pair<HealthDiagnostic, Revision?> {
    val snapshot = current.value
    val now = wallClock()
    val code = observation.code
    val outcome = if (operation) code.outcomeOf(spec.id) else null
    val answered = outcome?.answered == true
    val failed = outcome?.failed == true
    // The first use with a result starts over: it neither continues nor «recovers» a streak of another version.
    val old = (snapshot.diagnostics[spec.id] ?: HealthDiagnostic(spec.id)).let {
      if (it.inherited && (answered || failed)) it.copy(operationStreak = 0, operationCode = null) else it
    }
    // Handing the order over again does not disprove that its effect was missing last time.
    val proves = answered && !(outcome == HealthOutcome.UNVERIFIED && old.operationCode == HealthCode.NO_RESULT)
    val recovered = proves && old.operationStreak > 0
    val history = if (outcome == null) old.history
      else old.history.add(now, release) { it.plus(outcome, count, samples, recovered) }

    // Cancelled, replaced or never started: counted, but it says nothing about the function. The open circuit is the
    // exception: that row is the circuit itself.
    if (outcome != null && spec.id != "ai.breaker" && (code == HealthCode.SAFETY_BLOCK || outcome in withoutEvidence)) {
      val counted = old.copy(history = history,
        semanticRejections = old.semanticRejections + if (outcome == HealthOutcome.SEMANTIC) count else 0)
      return counted to commit(snapshot.copy(diagnostics = snapshot.diagnostics + (spec.id to counted)), critical = false)
    }

    // A successful read-only preflight cannot disprove a failed execution, not even an expired one, nor renew an
    // earlier functional proof. It can disprove what another preflight had found.
    val preflight = !operation && code in setOf(HealthCode.PREFLIGHT, HealthCode.DECLARATION)
    val superficial = !operation && (preflight || code == HealthCode.VERIFIED && observation.evidence !in functional)
    val holds = superficial && old.operationStreak >= HealthAssessment.DEGRADED_AFTER && old.unresolved(now)
    val permissionGranted = old.observation.code == HealthCode.PERMISSION &&
      code == HealthCode.PREFLIGHT && observation.authorized == true
    val foundByPreflight = old.state.isProblem && old.observation.evidence == HealthEvidence.PREFLIGHT && old.operationAt != old.checkedAt
    if (holds || preflight && !permissionGranted && !foundByPreflight &&
      old.at(now).state !in setOf(HealthState.UNKNOWN, HealthState.AVAILABLE)) {
      val read = old.copy(preflight = code, preflightAt = now, preflightExpiresAt = now + spec.ttlMillis).let { row ->
        if (!holds || row.observation.code == row.operationCode) row
        // What a preflight had found is over: the standing evidence is again the execution that failed.
        else row.copy(observation = HealthObservation(row.operationCode ?: HealthCode.NO_RESULT, HealthEvidence.EXECUTION,
          observation.configured ?: row.observation.configured, observation.authorized ?: row.observation.authorized),
          checkedAt = row.operationAt ?: row.checkedAt, expiresAt = 0)
      }
      return read to commit(snapshot.copy(diagnostics = snapshot.diagnostics + (spec.id to read),
        episodes = HealthEpisodes.recovered(snapshot.episodes, spec.id, now, operation = false)), critical = false)
    }

    // Asking for a missing datum is the router working: it stays a resolved interpretation, as before.
    val success = code == HealthCode.VERIFIED || code == HealthCode.CLARIFICATION
    val semanticRejection = code == HealthCode.SEMANTIC_REJECTION
    // An event of the log: an execution that failed or was blocked, or a condition a check has just found.
    val event = if (operation) failed || outcome == HealthOutcome.BLOCKED && code.state.isProblem
      else code.state.isProblem && code != HealthCode.CONSENT && code != HealthCode.PERMISSION && old.observation.code != code
    val problem = event || !operation && code.state.isProblem && code != HealthCode.CONSENT && code != HealthCode.PERMISSION
    // Only something that exercised the function ends the streak of its executions.
    val worked = proves || !operation && success && observation.evidence in functional
    val streak = when {
      worked -> 0
      failed -> (old.operationStreak + count).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
      else -> old.operationStreak
    }
    val elapsed = duration?.coerceAtLeast(0)
    val ttl = when {
      operation || spec.effect != HealthEffect.READ_ONLY -> spec.ttlMillis
      code.transient -> minOf(spec.ttlMillis, 120_000L * (1 + old.consecutiveFailures.coerceAtMost(3)))
      observation == old.observation && old.checkedAt > 0 -> spec.ttlMillis * 2
      else -> spec.ttlMillis
    }
    val updated = old.copy(
      observation = observation.copy(configured = observation.configured ?: old.observation.configured,
        authorized = observation.authorized ?: old.observation.authorized),
      checkedAt = now, expiresAt = now + ttl,
      lastSuccess = if (success) now else old.lastSuccess,
      lastFailure = if (problem) now else old.lastFailure,
      consecutiveFailures = when {
        proves || !operation && success -> 0
        failed || !operation && event -> (old.consecutiveFailures + count).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        else -> old.consecutiveFailures
      },
      latencyMillis = if (outcome?.kind == HealthOutcome.Kind.NOT_RUN) old.latencyMillis else elapsed,
      successes = old.successes + if (operation && success) count else 0,
      failures = old.failures + if (failed) count else 0,
      resolvedInterpretations = old.resolvedInterpretations + if (operation && spec.id == "ai.router" && success) count else 0,
      technicalFailures = old.technicalFailures + if (spec.id == "ai.router" && failed) count else 0,
      semanticRejections = old.semanticRejections + if (operation && semanticRejection) count else 0,
      timeouts = old.timeouts + if (code == HealthCode.TIMEOUT || outcome == HealthOutcome.TIMEOUT) count else 0,
      durations = if ((answered || failed) && samples.isNotEmpty()) (old.durations + samples.map { it.coerceAtLeast(0) }).takeLast(32) else old.durations,
      recoveryAttempts = if (success) 0 else old.recoveryAttempts,
      retryAt = if (success) 0 else old.retryAt,
      operationStreak = streak,
      streakSince = if (streak == 0) null else if (failed && old.operationStreak == 0) now else old.streakSince,
      operationAt = if (answered || failed) now else old.operationAt,
      operationCode = if (streak == 0) null else if (failed) code else old.operationCode,
      lastFailureCode = if (failed) code else old.lastFailureCode,
      preflight = if (operation) old.preflight else code,
      preflightAt = if (operation) old.preflightAt else now,
      preflightExpiresAt = if (operation) old.preflightExpiresAt else 0,
      recoveredAt = if (worked && old.operationStreak > 0) now else old.recoveredAt,
      recoveredStreak = if (worked && old.operationStreak > 0) old.operationStreak else old.recoveredStreak,
      history = history,
    )
    val incidentStage = stage ?: HealthStage.PERMISSION.takeIf { operation && code == HealthCode.PERMISSION }
    val incidents = if (event)
      snapshot.incidents + HealthIncident(spec.id, code, now, incidentStage, executionRef = executionRef, occurrences = count) else snapshot.incidents
    val episodes = when {
      event && code.outcome?.failed == true ->
        HealthEpisodes.failed(snapshot.episodes, spec.id, code, now, operation, executionRef, count)
      worked || !operation && code.state.available == true ->
        HealthEpisodes.recovered(snapshot.episodes, spec.id, now, operation = worked)
      else -> snapshot.episodes
    }
    val critical = incidents !== snapshot.incidents || episodes !== snapshot.episodes ||
      updated.observation.authorized != old.observation.authorized ||
      updated.observation.configured != old.observation.configured || updated.retryAt != old.retryAt ||
      old.state.available == true && code.state.available != true ||
      old.state == HealthState.VERIFIED && code.state != HealthState.VERIFIED ||
      (code.state.isProblem || old.state.isProblem) && code != old.observation.code
    return updated to commit(snapshot.copy(diagnostics = snapshot.diagnostics + (spec.id to updated),
      incidents = incidents.takeLast(64), episodes = episodes), critical)
  }

  /** Runs only the registered safe repair, never an execution supplied by a caller. Budget is durable before repair. */
  suspend fun recover(id: String): Boolean? {
    val spec = registry[id] ?: return null
    val repair = spec.recovery ?: return null
    if (spec.effect != HealthEffect.READ_ONLY) return null
    load()
    val reservation = state {
      val row = result(id)
      val now = wallClock()
      if (!row.observation.code.transient || id in recovering || row.retryAt > now || row.recoveryAttempts >= 2) return null
      val reserved = row.copy(recoveryAttempts = row.recoveryAttempts + 1,
        retryAt = now + 60_000L * (row.recoveryAttempts + 1))
      recovering += id
      checkNotNull(commit(current.value.copy(diagnostics = current.value.diagnostics + (id to reserved)), critical = true))
    }
    val started = monotonic()
    try {
      if (!persist(reservation)) return null
      if (state { current.value.diagnostics[id]?.retryAt != reservation.snapshot.diagnostics[id]?.retryAt }) return null
      val repaired = withTimeoutOrNull(spec.timeoutMillis) {
        try {
          repair()
          true
        } catch (error: CancellationException) {
          throw error
        } catch (_: Exception) {
          false
        }
      } == true
      val verified = repaired && check(id, refresh = true).state == HealthState.VERIFIED
      val pending = state {
        val snapshot = current.value
        val row = snapshot.diagnostics.getValue(id)
        commit(snapshot.copy(diagnostics = snapshot.diagnostics + (id to row.copy(
          recoveries = row.recoveries + if (verified) 1 else 0)),
          incidents = (snapshot.incidents + HealthIncident(id, row.observation.code, wallClock(), recovery = verified)).takeLast(64)),
          critical = true)
      }
      pending?.let { persist(it) }
      metrics.recoveries.incrementAndGet()
      metrics.recoveryMillis.addAndGet((monotonic() - started).coerceAtLeast(0))
      return verified
    } finally {
      withContext(NonCancellable) { state { recovering -= id } }
    }
  }

  private companion object {
    val withoutEvidence = setOf(HealthOutcome.SKIPPED, HealthOutcome.CANCELLED, HealthOutcome.SUPERSEDED)
    /** Evidence that exercised the function, as opposed to reading that it could work. */
    val functional = setOf(HealthEvidence.ACTIVE_TEST, HealthEvidence.EXECUTION, HealthEvidence.JOURNAL, HealthEvidence.TRANSPORT)
  }

  private fun generation(id: String) = generations[id] ?: 0

  private fun commit(value: HealthSnapshot, critical: Boolean): Revision? {
    revision = Revision(revision.number + 1, value)
    current.value = value
    if (critical) return revision
    dirty.trySend(Unit)
    return null
  }

  private suspend fun persist(requested: Revision, ordinary: Boolean = false): Boolean = withContext(disk + NonCancellable) {
    writer.withLock {
      if (requested.number <= persisted) return@withLock true
      // Always write the newest revision available at the start of the serialized write.
      val latest = state { revision }
      val started = monotonic()
      try {
        store.save(latest.snapshot)
        persisted = latest.number
        consecutiveWriteFailures = 0
        metrics.writes.incrementAndGet()
        if (ordinary) metrics.ordinaryWrites.incrementAndGet()
        true
      } catch (_: Exception) {
        metrics.writeFailures.incrementAndGet()
        if (++consecutiveWriteFailures <= 3) dirty.trySend(Unit)
        false
      } finally {
        metrics.writeMillis.addAndGet((monotonic() - started).coerceAtLeast(0))
      }
    }
  }
}
