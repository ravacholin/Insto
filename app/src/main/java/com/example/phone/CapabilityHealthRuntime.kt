package com.example.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.FileObserver
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process wiring. The engine only handles typed evidence and can run independently of Android or the UI. */
internal class CapabilityHealthRuntime private constructor(private val app: Context) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val omniremote = OmniremoteHealth(app, onDevice = ::register)
  val engine: CapabilityHealthEngine = CapabilityHealthEngine(scope, HealthStore(File(app.noBackupFilesDir, FILE)),
    listOf(AndroidHealthChecks(app), AiHealthChecks(app), WhatsAppHealthChecks(app), AgentHealthChecks(app), InstinctHealthChecks(app), omniremote).flatMap { it.checks() },
    monotonic = SystemClock::elapsedRealtime,
    release = HealthRelease(com.example.BuildConfig.VERSION_NAME, com.example.BuildConfig.VERSION_CODE, com.example.BuildConfig.COMMIT))
  private val pending = HealthObservations()
  private val catalogUpdates = HealthCatalogUpdates()
  private val loaded = java.util.concurrent.CountDownLatch(1)
  private var loggedDrops = 0L
  private val lastReactive = mutableMapOf<String, Long>()
  private val started = SystemClock.elapsedRealtime()
  private val process = java.util.UUID.randomUUID().toString()

  // Watch only configuration writes. Health, journal and transport writes never feed back into invalidation.
  @Suppress("DEPRECATION")
  private val configuration = object : FileObserver(app.noBackupFilesDir.path, CLOSE_WRITE or MOVED_TO or DELETE) {
    override fun onEvent(event: Int, path: String?) {
      val ids = when (path) {
        "gemini-enabled", "gemini-key.enc" -> setOf("ai.gemini", "ai.llm", "ai.breaker", com.example.speech.TranscriptionHealth.GEMINI,
          com.example.speech.TranscriptionHealth.GEMINI_LIVE, com.example.speech.TranscriptionHealth.GEMINI_TEST,
          com.example.speech.TranscriptionHealth.GEMINI_LIVE_TEST)
        "groq-key.enc" -> setOf("ai.groq_verify", "ai.groq_extraction", "ai.transcription", "ai.fallback")
        "alarm-voice-enabled", "alarm-voice.properties" -> setOf("alarm.listening", "alarm.stop_voice", "vosk.files", "vosk.load")
        "instinct-proposals-enabled", "instinct-mailbox-enabled", "instinct-mailbox-key", "instinct-doorbell-enabled",
        "instinct-log-url", "instinct-log-token" ->
          engine.checks.keys.filter { it.startsWith("instinct.") }.toSet()
        "routes-key.enc" -> setOf("routes.key")
        "rainbow-key.enc" -> setOf("rainbow.key")
        "spotify-key.enc" -> setOf("spotify.account", "spotify.playback", "spotify.catalog")
        else -> return
      }
      invalidate(ids)
      if (path.endsWith("-key.enc")) scope.launch { engine.reconfigured(ids) }
    }
  }

  init {
    GeminiDiagnostics.healthObserver = { id, code, duration, ref ->
      val router = id == "ai.router"
      val stage = when {
        code == HealthCode.SEMANTIC_REJECTION -> HealthStage.VALIDATION
        id == "ai.groq_verify" -> HealthStage.VERIFICATION
        code == HealthCode.HTTP_RESPONSE -> HealthStage.RESPONSE
        else -> HealthStage.INTERPRETATION
      }
      report(id, code, duration, stage,
        if (router) HealthEvidence.EXECUTION else HealthEvidence.TRANSPORT, executionRef = ref)
    }
    HealthCalls.observer = { key, outcome, millis -> scope.launch { engine.recordCall(key, outcome, millis) } }
    scope.launch {
      try { engine.load() } finally { loaded.countDown() }
      val bootMarker = runCatching { android.provider.Settings.Global.getInt(app.contentResolver, "boot_count", -1) }.getOrDefault(-1)
      val file = File(app.noBackupFilesDir, BOOT_FILE)
      if (bootMarker >= 0 && runCatching { file.readText().toInt() }.getOrNull() != bootMarker) {
        if (engine.invalidate(engine.checks.keys)) runCatching { writeAtomically(file, bootMarker.toString(), "insto-health-boot-") }
      }
      while (true) {
        try {
          when (val next = pending.receive()) {
            is HealthObservations.Item.Invalidation -> engine.invalidate(next.ids)
            is HealthObservations.Item.Observation -> with(next.value) {
              val authorized = when {
                id == "omniremote.authorization" && code == HealthCode.VERIFIED -> true
                id == "omniremote.authorization" && code == HealthCode.PROVIDER_UNTRUSTED -> false
                else -> null
              }
              engine.record(id, status(code, authorized = authorized, evidence = evidence), duration, stage, executionRef, count, samples)
              if (code.state.isProblem && code !in setOf(HealthCode.CONSENT, HealthCode.UNLOCK)) reactive(id, code)
            }
          }
          val stats = pending.stats()
          if (stats.dropped > loggedDrops) {
            loggedDrops = stats.dropped
            android.util.Log.w("InstoHealth", "Observaciones descartadas: ${stats.dropped}; incidentes compactados: ${stats.criticalCompacted}")
          }
        } catch (error: kotlinx.coroutines.CancellationException) {
          throw error
        } catch (_: Exception) {
          android.util.Log.w("InstoHealth", "No se pudo registrar una observación")
        }
      }
    }
    scope.launch {
      engine.snapshots.collect { snapshot ->
        catalogUpdates.observe(snapshot.diagnostics.filterKeys(::publishedId))
      }
    }
    scope.launch {
      catalogUpdates.publish {
        InstinctCatalogPublisher.changed(app)
      }
    }
    scope.launch { runCatching { watch(); configuration.startWatching() } }
  }

  private fun register(check: HealthCheck) { engine.register(check) }

  fun report(id: String, code: HealthCode, duration: Long? = null, stage: HealthStage? = null,
    evidence: HealthEvidence = HealthEvidence.EXECUTION, executionRef: String? = null) {
    if (executionRef != null) HealthJourneys.add(executionRef, HealthJourneys.Step(System.currentTimeMillis(), id, code, duration, stage))
    if (!engine.contains(id)) return
    // The reference correlates failures. On a success it would only keep equal ones from being merged.
    pending.offer(PendingHealthObservation(id, code, evidence, duration, stage,
      executionRef.takeIf { code.state.isProblem || code.outcome?.failed == true }))
  }

  // Router outcomes are local telemetry. They can appear on the next existing catalog publication.
  private fun publishedId(id: String) = id in InstinctCapabilities.specs || id in publicOperations && id !in localOnly ||
    id in omniremotePublicationSignals ||
    id.startsWith("omniremote.device.") && !id.endsWith(".read")

  fun omniremoteEvidence(code: HealthCode, previous: HealthCode?) {
    report("omniremote.binder", code, evidence = HealthEvidence.TRANSPORT)
    when (code) {
      HealthCode.VERIFIED, HealthCode.PROVIDER_UNTRUSTED -> report("omniremote.authorization", code, evidence = HealthEvidence.TRANSPORT)
      else -> Unit
    }
    if (code in omniremoteProviderErrors) {
      report("omniremote.catalog", code, evidence = HealthEvidence.TRANSPORT)
      val controls = OmniremoteAdapter.Control.entries.mapTo(mutableSetOf()) { it.capability }
      val dependent = engine.checks.keys.filterTo(controls) {
        it == "omniremote.contract" || it.startsWith("omniremote.device.") && !it.endsWith(".read")
      }
      invalidate(dependent)
    } else if (code == HealthCode.VERIFIED && previous in omniremoteProviderErrors) {
      invalidate(setOf("omniremote.catalog", "omniremote.contract"))
    }
  }

  fun omniremoteTargetsChanged(targets: Set<String>, loss: Boolean) {
    val affected = OmniremoteAdapter.Control.entries.mapTo(mutableSetOf()) { it.capability }
    targets.forEach { target ->
      val id = OmniremoteHealth.deviceId(target)
      affected.add(id)
      affected.add("$id.read")
    }
    invalidate(affected)
    catalogUpdates.request(loss)
  }

  fun performance(): Map<String, Any> {
    val queue = pending.stats()
    val health = engine.metrics
    val uptime = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1)
    val vm = Runtime.getRuntime()
    return mapOf(
      "elapsed_ms" to uptime,
      "health" to mapOf(
        "writes" to health.writes.get(), "ordinary_writes" to health.ordinaryWrites.get(),
        "writes_per_minute" to health.writes.get() * 60_000.0 / uptime,
        "write_ms" to health.writeMillis.get(), "write_failures" to health.writeFailures.get(),
        "mutex_wait_ms" to health.lockWaitMillis.get(), "checks_avoided" to health.avoidedChecks.get(),
        "consolidated" to queue.consolidated, "discarded" to queue.dropped,
        "critical_compacted" to queue.criticalCompacted, "queue_peak" to queue.peak,
        "publications" to InstinctCatalogPublisher.publications.get(),
        "process_java_heap_bytes" to vm.totalMemory() - vm.freeMemory(),
        "recovery_ms" to health.recoveryMillis.get(), "recovery_attempts" to health.recoveries.get(),
      ),
      "ai" to mapOf("cancelled_interpretations" to GeminiDiagnostics.snapshot().cancelledInterpretations),
      "omniremote" to InstinctDeviceCapabilities.omniremoteProvider.metrics(),
    )
  }

  private fun reactive(id: String, code: HealthCode) {
    val now = SystemClock.elapsedRealtime()
    // The shared connection manager owns Omniremote reconnects and its short failure cooldown.
    if (id.startsWith("omniremote") && code in omniremoteProviderErrors) return
    val previous = lastReactive[id]
    if (previous != null && now - previous < 60_000L) return
    if (id !in engine.checks) return
    lastReactive[id] = now
    val related = when {
      id == "alarm.listening" || id == "vosk.load" -> setOf("vosk.files", "microphone.permission")
      id == ShortcutResolver.CAPABILITY -> setOf(id)
      id == "microphone" -> setOf("microphone.permission")
      id == "instinct.poll" -> setOf("instinct.poll_job")
      id in clockCapabilities -> setOf("clock.insto")
      else -> emptySet()
    }
    if (related.isEmpty() && engine.checks[id]?.recovery == null) return
    // The existing catalog job owns transport retries.
    if (id == "instinct.catalog") return
    scope.launch {
      related.forEach { engine.check(it) }
      val recovery = when {
        "instinct.poll_job" in related -> "instinct.poll_job"
        "clock.insto" in related -> "clock.insto"
        else -> id
      }
      engine.recover(recovery)
    }
  }

  suspend fun answer(command: CapabilityHealthCommand): String {
    engine.load()
    suspend fun explain(id: String): String {
      engine.check(id)
      val label = engine.checks[id]?.label ?: id
      val now = System.currentTimeMillis()
      val row = engine.snapshots.value.diagnostics[id] ?: HealthDiagnostic(id)
      val assessed = row.assess(now)
      return "$label. ${assessed.verdict.label}. ${HealthSafety.explain(row, assessed)}"
    }
    fun overview(checks: Collection<HealthCheck>) = this.overview(checks.map(HealthCheck::id))
    fun summary(): String {
      val health = overview(engine.checks.values)
      if (health.issues.isEmpty()) return "Sin problemas activos: ${health.verified} funciones verificadas y ${health.available} disponibles." +
        if (health.off.isEmpty()) "" else " Tenés ${health.off.size} apagadas por elección."
      return "Hay ${health.issues.size} ${if (health.issues.size == 1) "cosa" else "cosas"} para revisar, " +
        "${health.verified} funciones verificadas y ${health.available} disponibles. Podés verlas en el Centro de salud."
    }
    return when (command) {
      CapabilityHealthCommand.STATUS -> summary()
      CapabilityHealthCommand.FULL -> { engine.checkAll(); summary() }
      CapabilityHealthCommand.RECOVER -> repairAll().sentence
      CapabilityHealthCommand.UNAVAILABLE -> {
        val checks = engine.checks
        val health = overview(checks.values.sortedBy { it.label })
        val issues = health.issues.take(3).map { it.label ?: checks.getValue(it.id).label }
        when {
          issues.isNotEmpty() -> "Revisá ${issues.joinToString(", ")}."
          health.limits.isNotEmpty() -> "Hay ${health.limits.size} funciones sin soporte. Podés verlas en el Centro de salud."
          else -> "Todavía no hay fallas vigentes registradas."
        }
      }
      CapabilityHealthCommand.OMNIREMOTE -> explain("omniremote.catalog")
      CapabilityHealthCommand.INSTINCT -> explain("instinct.channel")
      CapabilityHealthCommand.GEMINI -> explain("ai.gemini")
      CapabilityHealthCommand.MICROPHONE -> explain("microphone")
      CapabilityHealthCommand.LAST_FAILURE -> latestFailure()
    }
  }

  suspend fun recover(): Int = engine.checks.values.filter { it.recovery != null }.count { engine.recover(it.id) == true }

  /** What «Arreglar lo que se pueda» did: verified repairs and the notices left, which need the person. */
  data class Repair(val repaired: Int, val remaining: Int) {
    val sentence: String get() = when {
      repaired == 0 && remaining == 0 -> "Todo en orden: no hacía falta reparar nada."
      remaining == 0 -> "Reparé ${count(repaired)}. Ya no quedan avisos."
      repaired == 0 -> "No había nada que pudiera reparar solo. Quedan ${count(remaining)} que necesitan" +
        if (remaining == 1) " tu intervención." else " tu intervención; cada una tiene su botón."
      else -> "Reparé ${count(repaired)}. Quedan ${count(remaining)} que necesitan tu intervención."
    }
    private fun count(n: Int) = if (n == 1) "1 cosa" else "$n cosas"
  }

  /**
   * 1.53.0, «Arreglar lo que se pueda»: a fresh read of every safe check, then every registered safe repair (each
   * with the engine's budget and backoff), then a fresh read again. Plus the alarm volume a voice stop left lowered.
   * Never opens a screen nor grants anything: what needs the person stays as a notice with its own button.
   */
  suspend fun repairAll(): Repair {
    engine.checkAll(refresh = true)
    runCatching { com.example.alarmvoice.AlarmVolumeDucker.restoreLeftover(app) }
    val repaired = recover()
    engine.checkAll(refresh = true)
    return Repair(repaired, overview().issues.size)
  }

  /** The summary of every registered check with the evidence kept now; nothing runs. */
  fun overview(ids: Collection<String> = engine.checks.keys, snapshot: HealthSnapshot = engine.snapshots.value,
    now: Long = System.currentTimeMillis()) =
    HealthOverview(ids.map { snapshot.diagnostics[it] ?: HealthDiagnostic(it) }, now, snapshot.episodes)

  /** The technical report («Exportar informe técnico»). */
  fun technicalReport(): String = engine.snapshots.value.sanitizedReport(System.currentTimeMillis(), engine.checks.keys,
    performance(), SpotifyDiagnostics(app).report(),
    rain = runCatching { com.example.phone.nowcast.RainNowcastScheduler.summary(app) }.getOrNull(), context = HealthReportContext(engine.release, engine.checks.values.toList(), HealthJourneys.recent(), com.example.ai.AiCallLedger.recent()))

  fun localRef(session: Long): String = sha256("$process:$session").take(20)

  fun commandResult(command: PhoneCommand, result: PhoneActionResult, duration: Long, executionRef: String? = null,
    awaitsVerdict: Boolean = false) {
    val id = commandId(command) ?: return
    if (result.confirmation != null || result.contactOptions.isNotEmpty() ||
      result.appOptions.isNotEmpty()) return
    if (awaitsVerdict && observedLater(command, result)) return
    val missing = result.needsCamera || result.needsContacts || result.needsNotifications ||
      result.accessSettingsAction != null
    if (result.outcome == PhoneActionOutcome.COMPLETED && !result.verifiedLocally && result.healthCode == null &&
      (command is PhoneCommand.Volume || command is PhoneCommand.Torch || command is PhoneCommand.TemporaryMode ||
        command == PhoneCommand.EndMode || command is PhoneCommand.Platform && command.action in observedSettings)) {
      scope.launch {
        val verdict = runCatching { AndroidActionOutcomeVerifier(app).verify(command, null, result).verdict }.getOrNull()
        when (verdict) {
          OutcomeVerdict.VERIFIED -> report(id, HealthCode.VERIFIED, duration, HealthStage.VERIFICATION, executionRef = executionRef)
          OutcomeVerdict.NOT_ACHIEVED -> report(id, HealthCode.NO_RESULT, duration, HealthStage.VERIFICATION, executionRef = executionRef)
          else -> Unit
        }
      }
      return
    }
    val code = result.healthCode?.let { name -> HealthCode.entries.firstOrNull { it.name == name } } ?: when {
      missing -> HealthCode.PERMISSION
      result.effectUnverified || result.outcome == PhoneActionOutcome.UNCERTAIN -> HealthCode.NO_RESULT
      result.outcome == PhoneActionOutcome.HANDOFF -> HealthCode.HANDOFF
      result.verifiedLocally -> HealthCode.VERIFIED
      result.outcome == PhoneActionOutcome.REJECTED -> HealthCode.REJECTED
      else -> return
    }
    val stage = when (code) {
      HealthCode.PERMISSION -> HealthStage.PERMISSION
      HealthCode.NO_RESULT -> HealthStage.VERIFICATION
      HealthCode.UNLOCK -> HealthStage.DISPATCH
      else -> HealthStage.EXECUTION
    }
    if (InstinctCapabilities.isOmniremote(command) && command is PhoneCommand.Platform) {
      val target = runCatching { InstinctCapabilities.platform(command).second.getString("device") }.getOrNull()
      if (target != null) {
        val device = OmniremoteHealth.deviceId(target)
        if (device !in engine.checks) register(HealthCheck(device, "Dispositivo Omniremote") { status(HealthCode.DECLARATION) })
        if (code !in omniremoteProviderErrors) report(device, code, duration, stage, executionRef = executionRef)
      }
      if (code != HealthCode.VERIFIED && code !in omniremoteProviderErrors) return
    }
    report(id, code, duration, stage, executionRef = executionRef)
  }

  /**
   * How a playback the panel observed ended. The order alone («accepted», «opened») says nothing of what sounded, so
   * [commandResult] leaves these to the verification: one execution, one result.
   */
  fun verdict(command: PhoneCommand, result: PhoneActionResult, verdict: OutcomeVerdict, session: Long, duration: Long? = null) {
    if (!observedLater(command, result)) return
    val id = commandId(command) ?: return
    report(id, when (verdict) {
      OutcomeVerdict.VERIFIED -> HealthCode.VERIFIED
      OutcomeVerdict.NOT_ACHIEVED -> HealthCode.NO_RESULT
      OutcomeVerdict.NOT_OBSERVABLE, OutcomeVerdict.INDETERMINATE -> HealthCode.HANDOFF
    }, duration, HealthStage.VERIFICATION, executionRef = localRef(session))
  }

  private fun observedLater(command: PhoneCommand, result: PhoneActionResult) =
    (command is PhoneCommand.Media || command is PhoneCommand.MusicSearch) && result.healthCode == null &&
      result.outcome in setOf(PhoneActionOutcome.COMPLETED, PhoneActionOutcome.HANDOFF, PhoneActionOutcome.UNCERTAIN)

  /** Keep device-specific records local unless the target is already present in the authorized catalog. */
  fun protocolOperations(): Map<String, Map<String, Any>> = publicOperations.associateWith(::protocolStatus)

  /** [targets]: the devices of the catalog, by their protocol id. */
  fun protocolKeys(targets: Collection<String>): InstinctCatalogHealthKeys {
    fun keys(ids: Collection<String>, of: (String) -> String = { it }) = ids.mapNotNull { id -> protocolKey(of(id))?.let { id to it } }.toMap()
    return InstinctCatalogHealthKeys(keys(InstinctCapabilities.specs.keys), keys(publicOperations), keys(targets, OmniremoteHealth::deviceId))
  }

  fun protocolStatus(id: String): Map<String, Any> = engine.result(id).wire()

  /** What of [id] counts as a change of the catalog, from the evidence kept, expired or not ([publicationKey]). */
  private fun protocolKey(id: String): String? = if (id in localOnly) null else engine.snapshots.value.diagnostics[id]?.publicationKey()

  /**
   * Waits for the evidence kept, off the main thread: a catalog built before it is read would say that no function has
   * a problem, and would be published only to be corrected a moment later.
   */
  fun awaitLoaded() {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) loaded.await(5, java.util.concurrent.TimeUnit.SECONDS)
  }

  suspend fun latestFailure(): String {
    engine.load()
    val local = engine.snapshots.value.reportedIncidents.lastOrNull {
      it.stage != null && it.stage != HealthStage.RESPONSE && it.recovery == null &&
        it.id in engine.checks && it.id !in setOf("instinct.execution", "ai.gemini", "ai.groq", "ai.groq_verify", "ai.groq_extraction", "ai.llm", "ai.breaker", "ai.fallback")
    }
    val remote = runCatching { InstinctExecutions.existingJournal(app)?.recent(24)?.firstOrNull {
      it.state in setOf(ExecutionState.FAILED, ExecutionState.UNCERTAIN)
    } }.getOrNull()
    if (remote != null && (local == null || remote.updatedAt >= local.at)) return when {
      remote.state == ExecutionState.UNCERTAIN -> "La orden de ${AgentIdentity.current} quedó sin verificar. Revisá el resultado antes de repetirla."
      remote.firstDispatchAt == null -> "La orden de ${AgentIdentity.current} falló antes del despacho. Revisá su registro en Propuestas de ${AgentIdentity.current}."
      else -> "La orden de ${AgentIdentity.current} falló después del despacho. Revisá su registro en Propuestas de ${AgentIdentity.current}."
    }
    return local?.let { "La última falla registrada fue en ${it.stage?.label}. ${it.code.detail}" }
      ?: "No tengo una falla de orden registrada."
  }

  private fun invalidate(ids: Set<String>) {
    pending.invalidate(ids.filter(engine::contains).toSet())
  }

  private fun watch() {
    val permissions = engine.checks.keys.filterNot { it.startsWith("ai.") || it.startsWith("instinct.") || it.startsWith("omniremote") }.toSet()
    val network = app.getSystemService(ConnectivityManager::class.java)
    runCatching { network?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      private var validated: Boolean? = null
      // 1.87.0: the pool's idle connections belong to the network that is gone.
      private val change = DefaultNetworkChange {
        ConnectionFreshness.networkChanged()
        scope.launch { runCatching { ProviderHttp.dropIdleConnections() } }
      }
      // 1.95.0: the suggested scenes and the rain notice hear of the network from here too, while the process lives.
      private val moves = network?.activeNetwork.let { now ->
        val capabilities = now?.let { runCatching { network?.getNetworkCapabilities(it) }.getOrNull() }
        NetworkMoves(wifi(now, capabilities), validated(capabilities))
      }
      private fun wifi(network: Network?, capabilities: NetworkCapabilities?): Long? =
        network?.networkHandle?.takeIf { capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
      private fun validated(capabilities: NetworkCapabilities?): Boolean =
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
      private fun tell(move: NetworkMoves.Move?) {
        if (move != null) runCatching { ProactiveScheduler.networkChanged(app, move) }
        // 1.125.0: «Lluvia inminente» brings its alarm forward after a check that failed without Internet.
        if (move?.backOnline == true) com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL, "rain-nowcast-online") {
          runCatching { com.example.phone.nowcast.RainNowcastScheduler.online(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
        }
      }
      override fun onAvailable(network: Network) = change.seen(network.networkHandle)
      override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        tell(moves.seen(wifi(network, capabilities), validated(capabilities)))
        val current = validated(capabilities)
        if (validated == current) return
        if (validated != null) invalidate(networkChecks)
        validated = current
      }
      override fun onLost(network: Network) {
        tell(moves.lost())
        if (validated == true) invalidate(networkChecks)
        validated = false
      }
    }) }

    val packages = IntentFilter().apply {
      addAction(Intent.ACTION_PACKAGE_ADDED)
      addAction(Intent.ACTION_PACKAGE_REMOVED)
      addAction(Intent.ACTION_PACKAGE_REPLACED)
      addAction(Intent.ACTION_PACKAGE_DATA_CLEARED)
      addDataScheme("package")
    }
    registerReceiver(packages) { intent ->
      invalidate(setOf("open_app", ShortcutResolver.CAPABILITY, "voice.tts", "voice.recognizer", "whatsapp.installed", "whatsapp.autosend"))
      if (intent.data?.schemeSpecificPart == OmniremoteBinding.PACKAGE) {
        omniremote.invalidate()
        invalidate(engine.checks.keys.filter { it.startsWith("omniremote") }.toSet())
      }
    }
    val system = IntentFilter().apply {
      addAction(Intent.ACTION_USER_PRESENT)
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_CONFIGURATION_CHANGED)
    }
    registerReceiver(system) { intent ->
      invalidate(if (intent.action == Intent.ACTION_CONFIGURATION_CHANGED) permissions
        else setOf("system.locked", ShortcutResolver.CAPABILITY))
    }
    val settingsObserver = object : android.database.ContentObserver(null) {
      override fun onChange(selfChange: Boolean) {
        invalidate(setOf("notifications.listener", "notifications.media", "system.accessibility", "assistant.role",
          "whatsapp.autosend", "screen.capture"))
      }
    }
    listOf("enabled_notification_listeners", android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "assistant")
      .forEach { setting ->
        runCatching {
          app.contentResolver.registerContentObserver(android.provider.Settings.Secure.getUriFor(setting), false, settingsObserver)
        }
      }
    // AppOps covers while-in-use microphone and permission changes while the process is alive.
    val ops = app.getSystemService(android.app.AppOpsManager::class.java)
    runCatching {
      ops?.startWatchingMode(android.app.AppOpsManager.OPSTR_RECORD_AUDIO, app.packageName) { _, _ ->
        invalidate(setOf("microphone", "microphone.permission", "microphone.test", "alarm.listening"))
      }
    }
  }

  @Suppress("DEPRECATION")
  private fun registerReceiver(filter: IntentFilter, receive: (Intent) -> Unit) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) = receive(intent)
    }
    app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
  }

  companion object {
    const val FILE = "capability-health.json"
    const val BOOT_FILE = "capability-health-boot"
    private val clockCapabilities = setOf("insto_timer", "insto_alarm")
    private val publicOperations = setOf("ai.router", "ai.llm", "instinct.channel", "instinct.mailbox", "instinct.push", "instinct.sync")
    private val localOnly = setOf("ai.router")
    private val observedSettings = setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF,
      PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF)
    private val networkChecks = setOf("ai.gemini", "ai.groq_verify", "ai.groq_extraction", "ai.llm", "ai.transcription",
      com.example.speech.TranscriptionHealth.GEMINI, com.example.speech.TranscriptionHealth.GEMINI_LIVE, "ai.fallback", "instinct.channel")
    private val omniremotePublicationSignals = setOf("omniremote.authorization", "omniremote.catalog")
    private val omniremoteProviderErrors = setOf(HealthCode.PROVIDER_DOWN, HealthCode.PROVIDER_UNTRUSTED,
      HealthCode.RESPONSE, HealthCode.VERSION, HealthCode.PROVIDER_MISSING, HealthCode.TIMEOUT)
    @Volatile private var instance: CapabilityHealthRuntime? = null

    fun start(app: Context) = synchronized(this) {
      instance ?: CapabilityHealthRuntime(app.applicationContext).also { instance = it }
    }

    fun current(): CapabilityHealthRuntime? = instance

    private fun commandId(command: PhoneCommand): String? = when (command) {
      is PhoneCommand.Platform -> when (command.action) {
        PlatformAction.INSTINCT_CAPABILITY -> command.argument
        PlatformAction.EXECUTE_APP_SHORTCUT -> ShortcutResolver.CAPABILITY
        PlatformAction.CALENDAR_QUERY -> "calendar_query"
        PlatformAction.CALENDAR_UPDATE -> "calendar_update"
        PlatformAction.CALENDAR_DELETE -> "calendar_cancel"
        PlatformAction.CONTACT_PHONES, PlatformAction.CONTACT_SEARCH -> "contacts"
        else -> command.action.name.lowercase()
      }
      is PhoneCommand.Volume -> "volume"
      is PhoneCommand.Torch -> "torch"
      is PhoneCommand.Media, is PhoneCommand.MusicSearch -> "media"
      is PhoneCommand.Scene -> "scene"
      is PhoneCommand.TemporaryMode, PhoneCommand.EndMode -> "temporary_mode"
      is PhoneCommand.OpenApp -> "open_app"
      is PhoneCommand.CalendarEvent -> "calendar_create"
      is PhoneCommand.Timer -> "clock_timer"
      is PhoneCommand.Alarm -> "clock_alarm"
      is PhoneCommand.YouTubeSearch -> "youtube"
      is PhoneCommand.SpotifySearch -> "spotify"
      else -> null
    }
  }
}
