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
) {
  val state get() = observation.code.state
  fun at(now: Long) = if (now in checkedAt until expiresAt) this
    else copy(observation = HealthObservation(HealthCode.UNKNOWN, HealthEvidence.DEFINITION))
  val advertisedStatus get() = observation.code to (observation.configured to observation.authorized)

  fun publicationKey() = Triple(advertisedStatus, expiresAt != 0L,
    if (expiresAt > checkedAt) checkedAt / (expiresAt - checkedAt) else 0L)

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
) {
  val reportedIncidents get() = incidents.filter(HealthIncident::reportable)

  fun incidentGroups(history: List<HealthIncident> = reportedIncidents): List<List<HealthIncident>> =
    history.withIndex().groupBy(
      keySelector = { (index, incident) -> incident.executionRef?.takeIf { incident.id.startsWith("ai.") } ?: index },
      valueTransform = { it.value },
    ).values.sortedBy { it.last().at }
}

internal data class HealthIssue(val id: String, val capabilities: List<HealthDiagnostic>) {
  val code get() = capabilities.first().observation.code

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

internal class HealthOverview(rows: Collection<HealthDiagnostic>) {
  val verified = rows.count { it.state == HealthState.VERIFIED }
  val available = rows.count { it.state == HealthState.AVAILABLE }
  val pendingOrLimited = rows.count { it.state == HealthState.UNKNOWN || it.state == HealthState.LIMITED }
  val limits = rows.filter { it.state == HealthState.UNSUPPORTED }
  /** 1.53.0: turned off by the person; shown apart and never counted as a notice. */
  val off = rows.filter { it.state == HealthState.OFF }
  val issues = rows.filter { it.state.isProblem && it.id !in hidden }.groupBy { row ->
    when {
      row.observation.code == HealthCode.PERMISSION && row.id in calendarPermissionIds -> "calendar.permissions"
      // The four Groq rows read the same key: one notice, one fix.
      row.id in groqKeyIds && row.observation.code in credentialCodes -> "ai.groq.key"
      else -> row.id
    }
  }.map { (id, capabilities) -> HealthIssue(id, capabilities) }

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
    require(file.length() <= 512_000L)
    val root = JSONObject(file.readText())
    val records = root.getJSONArray("records")
    val incidents = root.getJSONArray("incidents")
    // A renamed id whose new id is also stored keeps the newer record: the old one is dropped.
    val stored = (0 until records.length()).mapNotNull { records.optJSONObject(it)?.optString("id") }.toSet()
    fun legacy(id: String): String? = RENAMED[id].let { renamed -> if (renamed == null) id else renamed.takeIf { it !in stored } }
    HealthSnapshot(
      (0 until records.length()).mapNotNull { index -> runCatching {
        val row = records.getJSONObject(index)
        val id = legacy(row.getString("id"))?.takeIf { it in ids || DEVICE.matches(it) } ?: return@runCatching null
        val samples = row.getJSONArray("samples")
        id to HealthDiagnostic(id, HealthObservation(HealthCode.valueOf(row.getString("code")),
          HealthEvidence.valueOf(row.getString("evidence")), row.booleanOrNull("configured"), row.booleanOrNull("authorized")),
          row.getLong("at"), row.getLong("expires"), row.longOrNull("success"), row.longOrNull("failure"),
          row.getInt("streak"), row.longOrNull("latency"), row.getLong("successes"), row.getLong("failures"),
          row.getLong("timeouts"), (0 until samples.length()).toList().takeLast(32).map(samples::getLong),
          row.getInt("attempts"), row.getLong("retry"), row.getLong("recoveries"),
          row.optLong("technical_failures"), row.optLong("semantic_rejections"), row.optLong("resolved_interpretations"))
      }.getOrNull() }.toMap(),
      (0 until incidents.length()).toList().takeLast(64).mapNotNull { index -> runCatching {
        val row = incidents.getJSONObject(index)
        val id = (RENAMED[row.getString("id")] ?: row.getString("id")).takeIf { it in ids || DEVICE.matches(it) }
          ?: return@runCatching null
        HealthIncident(id, HealthCode.valueOf(row.getString("code")), row.getLong("at"),
          row.optString("stage").takeIf(String::isNotEmpty)?.let(HealthStage::valueOf), row.booleanOrNull("recovery"),
          row.optString("execution").takeIf(REFERENCE::matches), row.optLong("occurrences", 1))
      }.getOrNull() }.filter(HealthIncident::reportable))
  }.getOrDefault(HealthSnapshot())

  fun save(snapshot: HealthSnapshot) {
    val records = JSONArray(snapshot.diagnostics.values.map { row ->
      JSONObject().put("id", row.id).put("code", row.observation.code.name).put("evidence", row.observation.evidence.name)
        .put("configured", row.observation.configured).put("authorized", row.observation.authorized)
        .put("at", row.checkedAt).put("expires", row.expiresAt).put("success", row.lastSuccess).put("failure", row.lastFailure)
        .put("streak", row.consecutiveFailures).put("latency", row.latencyMillis).put("successes", row.successes)
        .put("failures", row.failures).put("timeouts", row.timeouts).put("samples", JSONArray(row.durations))
        .put("attempts", row.recoveryAttempts).put("retry", row.retryAt).put("recoveries", row.recoveries)
        .put("technical_failures", row.technicalFailures).put("semantic_rejections", row.semanticRejections).put("resolved_interpretations", row.resolvedInterpretations)
    })
    val incidents = JSONArray(snapshot.incidents.map { row ->
      JSONObject().put("id", row.id).put("code", row.code.name).put("at", row.at)
        .put("stage", row.stage?.name).put("recovery", row.recovery).put("occurrences", row.occurrences).put("execution", row.executionRef?.takeIf(REFERENCE::matches))
    })
    writeAtomically(file, JSONObject().put("records", records).put("incidents", incidents).toString(), "insto-health-", beforeCommit)
  }

  private companion object {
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
      val affected = ids.mapNotNull { id -> snapshot.diagnostics[id]?.takeIf { it.expiresAt != 0L } }
      if (affected.isEmpty()) null else commit(snapshot.copy(
        diagnostics = snapshot.diagnostics + affected.associate { it.id to it.copy(expiresAt = 0) }), critical = true)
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
      if (!refresh && cached != null && wallClock() in cached.checkedAt until cached.expiresAt) {
        metrics.avoidedChecks.incrementAndGet()
        return cached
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

  private fun update(spec: HealthCheck, observation: HealthObservation, duration: Long?, stage: HealthStage?,
    operation: Boolean, executionRef: String? = null, count: Long = 1,
    samples: List<Long> = listOfNotNull(duration)): Pair<HealthDiagnostic, Revision?> {
    val snapshot = current.value
    val now = wallClock()
    val old = snapshot.diagnostics[spec.id] ?: HealthDiagnostic(spec.id)
    val code = observation.code
    // A successful read-only preflight cannot disprove a failed execution or renew an earlier functional proof.
    val permissionGranted = old.observation.code == HealthCode.PERMISSION &&
      code == HealthCode.PREFLIGHT && observation.authorized == true
    if (!operation && !permissionGranted && code in setOf(HealthCode.PREFLIGHT, HealthCode.DECLARATION) &&
      old.at(now).state !in setOf(HealthState.UNKNOWN, HealthState.AVAILABLE)) return old to null
    val success = code == HealthCode.VERIFIED
    val semanticRejection = code == HealthCode.SEMANTIC_REJECTION
    val technicalFailure = spec.id == "ai.router" && !success && !semanticRejection
    val failure = code.state.isProblem && code != HealthCode.CONSENT && (operation || code != HealthCode.PERMISSION)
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
      lastFailure = if (failure) now else old.lastFailure,
      consecutiveFailures = if (success || semanticRejection) 0 else old.consecutiveFailures + if (failure && (operation || old.observation.code != code)) count.coerceAtMost(Int.MAX_VALUE - old.consecutiveFailures.toLong()).toInt() else 0,
      latencyMillis = elapsed,
      successes = old.successes + if (operation && success) count else 0,
      failures = old.failures + if (operation && failure) count else 0,
      resolvedInterpretations = old.resolvedInterpretations + if (operation && spec.id == "ai.router" && success) count else 0,
      technicalFailures = old.technicalFailures + if (operation && technicalFailure) count else 0,
      semanticRejections = old.semanticRejections + if (operation && semanticRejection) count else 0,
      timeouts = old.timeouts + if (code in setOf(HealthCode.TIMEOUT, HealthCode.BUDGET_EXHAUSTED)) count else 0,
      durations = if (operation && samples.isNotEmpty()) (old.durations + samples.map { it.coerceAtLeast(0) }).takeLast(32) else old.durations,
      recoveryAttempts = if (success) 0 else old.recoveryAttempts,
      retryAt = if (success) 0 else old.retryAt,
    )
    val incidentStage = stage ?: HealthStage.PERMISSION.takeIf { operation && code == HealthCode.PERMISSION }
    val incidents = if (failure && (operation || old.observation.code != code))
      snapshot.incidents + HealthIncident(spec.id, code, now, incidentStage, executionRef = executionRef, occurrences = count) else snapshot.incidents
    val critical = incidents !== snapshot.incidents || updated.observation.authorized != old.observation.authorized ||
      updated.observation.configured != old.observation.configured || updated.retryAt != old.retryAt ||
      old.state.available == true && code.state.available != true ||
      old.state == HealthState.VERIFIED && code.state != HealthState.VERIFIED ||
      (code.state.isProblem || old.state.isProblem) && code != old.observation.code
    return updated to commit(HealthSnapshot(snapshot.diagnostics + (spec.id to updated), incidents.takeLast(64)), critical)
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
