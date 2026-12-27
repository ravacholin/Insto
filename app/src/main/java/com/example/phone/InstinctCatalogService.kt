package com.example.phone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.io.File
import java.util.Calendar
import org.json.JSONObject

/**
 * «Catálogo vivo» (1.18.0): Insto publishes the catalog as JSON in the sheet ([InstinctProtocolCatalog.json]), so
 * Instinct reads the rules in force instead of depending on a pasted copy. Published when its hash differs from the
 * last one published (`instinct-catalog-last.json` in noBackupFilesDir) or the last attempt failed: after a setting that
 * goes into it changes, on the first start after an update and on `BOOT_COMPLETED`. Over the log's transport, with JobScheduler retries
 * like the outbox and a job of its own. A failure never blocks anything.
 */
object InstinctCatalogPublisher {
  const val LAST_FILE = "instinct-catalog-last.json"
  const val ACTION = "catalogo"
  private const val BACKOFF_MILLIS = 30_000L

  internal var clock: () -> Long = { InstinctScheduler.wallClock() }
  /** Arms the job; tests run it inline or record it. */
  internal var schedule: (Context) -> Unit = ::scheduleJob
  internal var client: () -> InstinctLogClient = { InstinctLog.client() }
  internal var instoVersion: () -> String = { com.example.BuildConfig.VERSION_NAME }
  private val lock = Any()
  private val jobLock = Any()
  private var revision = 0L
  internal class JobRun(val revision: Long)
  private var running: JobRun? = null
  private var scheduled = false
  internal val publications = java.util.concurrent.atomic.AtomicLong()

  internal fun jobStarted(): JobRun = synchronized(jobLock) {
    scheduled = false
    JobRun(revision).also { running = it }
  }

  internal fun jobCompleted(context: Context, started: JobRun, retry: Boolean) {
    val changed = synchronized(jobLock) {
      if (running !== started) return
      running = null
      revision != started.revision
    }
    if (changed && !retry) runCatching { schedule(context) }
  }

  /**
   * The last result: the hash and time of the last catalog the script took, and the last failure, if any, with what it
   * is for the Centro de salud ([code], 1.103.1).
   */
  internal data class Last(val hash: String?, val at: Long?, val failure: String?, val code: HealthCode? = null) {
    fun json(): String = JSONObject().put("hash", hash).put("at", at).put("failure", failure).put("code", code?.name).toString()

    companion object {
      val NONE = Last(null, null, null)

      /** A file from before 1.103.1 has only the reason: its words say the cause. */
      fun parse(text: String): Last = runCatching {
        val o = JSONObject(text)
        val failure = o.optString("failure").takeIf { it.isNotEmpty() }
        Last(o.optString("hash").takeIf { it.length == 64 }, o.optLong("at", 0L).takeIf { it > 0 }, failure,
          failure?.let { reason -> HealthCode.entries.firstOrNull { it.name == o.optString("code") } ?: cause(reason) })
      }.getOrDefault(NONE)

      private fun cause(reason: String): HealthCode = when {
        reason == "HTTP 429" -> HealthCode.RATE_LIMIT
        reason.startsWith("HTTP ") -> HealthCode.PROVIDER_DOWN
        else -> InstinctLogClient.Failure.entries.firstOrNull { it.label == reason }?.let { InstinctLogClient.healthCode(it) } ?: HealthCode.CONFIG
      }
    }
  }

  /** Published only with the log configured and «Recibir órdenes de Instinct» on. */
  fun active(context: Context): Boolean = InstinctProposalSettings(context).isEnabled() && InstinctLogSettings(context).configured()

  /** The channels as the catalog says them: which are on, never their addresses. */
  fun channels(context: Context): InstinctCatalogChannels {
    val app = context.applicationContext
    val proposals = InstinctProposalSettings(app)
    val mailbox = InstinctMailboxSettings(app)
    val doorbell = mailbox.enabled() && InstinctDoorbell.active(app)
    return InstinctCatalogChannels(
      slack = mailbox.accept() == InstinctMailboxAccept.SLACK_Y_BUZON && DotSlackSettings(app).configured(),
      log = InstinctLogSettings(app).configured(),
      mailbox = mailbox.enabled(),
      doorbell = doorbell,
      doorbellDirect = doorbell && InstinctDoorbell.settings(app).withOrder(),
      replyMode = proposals.replyMode(),
      ackChannel = proposals.channel(),
      showQuestionsOnLockScreen = InstinctAutonomySettings(app).showQuestionsOnLockScreen(),
    )
  }

  /** The catalog now, from the settings in force. */
  fun current(context: Context): InstinctCatalogJson {
    val app = context.applicationContext
    val channels = channels(app)
    val calendars = if (InstinctDeviceCapabilities.granted(app, android.Manifest.permission.READ_CALENDAR))
      runCatching { InstinctCalendarActions(app.contentResolver).calendars() }.getOrDefault(emptyList()) else emptyList()
    val calendarAccess = InstinctCalendarAccess(app)
    val enabledCalendars = calendars.map { it.id }.intersect(calendarAccess.enabled()).sorted()
    val writableCalendars = calendars.filter { it.writable }.map { it.id }.intersect(calendarAccess.enabled(write = true)).sorted()
    val remote = if (channels.mailbox) runCatching { InstinctDeviceCapabilities.discoverOmniremote(app) }.getOrDefault(emptyMap())
      else emptyMap()
    val discovery = if (channels.mailbox) InstinctCapabilities.specs.mapValues { (_, spec) ->
      if (spec.adapter == InstinctCapabilities.Adapter.OMNIREMOTE) {
        remote[spec.id] ?: InstinctDeviceCapabilities.Discovery(InstinctDeviceCapabilities.Block("No se pudo comprobar la disponibilidad.", false))
      } else runCatching { InstinctDeviceCapabilities.discover(app, spec) }.getOrElse {
        InstinctDeviceCapabilities.Discovery(InstinctDeviceCapabilities.Block("No se pudo comprobar la disponibilidad.", false))
      }
    } else emptyMap()
    val availability = InstinctCapabilities.specs.mapValues { (id, spec) ->
      val blocker = discovery[id]?.blocker
      when {
        !channels.mailbox -> "requiere el buzón firmado"
        blocker?.pending == true -> "pendiente: ${blocker.reason}"
        blocker != null -> "no disponible: ${blocker.reason}"
        spec.id.startsWith("calendar_") && (if (spec.id == "calendar_query") enabledCalendars else writableCalendars).isEmpty() -> "no hay calendarios habilitados disponibles"
        !spec.runsLocked -> "requiere un toque"
        else -> "disponible"
      }
    }
    val routines = InstinctRoutineGrants(app).access()
    val names = routines.enabledNames()
    val health = CapabilityHealthRuntime.current()
    val devices = discovery.filterKeys { InstinctCapabilities.specs[it]?.adapter == InstinctCapabilities.Adapter.OMNIREMOTE }
      .values.flatMap { it.targets }.distinct()
    return InstinctProtocolCatalog.json(names, InstinctAutonomySettings(app).policy(), channels, instoVersion(),
      scenes = runCatching { SceneStore(app).read().map { it.name } }.getOrDefault(emptyList()),
      availability = availability, calendarIds = enabledCalendars, calendarWriteIds = writableCalendars,
      calendarLabels = calendars.filter { it.id in enabledCalendars }.associate {
        it.id to InstinctAck.cut(InstinctAck.flat(it.label), 80).takeIf(InstinctAck::safe).orEmpty()
      },
      capabilityTargets = discovery.mapValues { it.value.targets }.filterValues { it.isNotEmpty() },
      capabilityHealth = health?.let { reader -> InstinctCapabilities.specs.keys.associateWith(reader::protocolStatus) }.orEmpty(),
      operationsHealth = health?.protocolOperations().orEmpty(),
      targetHealth = health?.let { reader -> devices.associateWith { reader.protocolStatus(OmniremoteHealth.deviceId(it)) } }.orEmpty(),
      healthKeys = health?.protocolKeys(devices) ?: InstinctCatalogHealthKeys(),
      routineRevisions = names.mapNotNull { name -> routines.resolve(name)?.let { name to InstinctRoutines.hash(it) } }.toMap())
  }

  internal fun last(context: Context): Last =
    runCatching { Last.parse(File(context.applicationContext.noBackupFilesDir, LAST_FILE).readText()) }.getOrDefault(Last.NONE)

  private fun writeLast(context: Context, value: Last) = runCatching {
    writeAtomically(File(context.applicationContext.noBackupFilesDir, LAST_FILE), value.json(), "insto-catalog-")
  }

  /** Something that goes into the catalog changed (or the process started, or the phone booted): the job decides. */
  fun changed(context: Context) {
    val app = context.applicationContext
    if (!runCatching { active(app) }.getOrDefault(false)) return
    val idle = synchronized(jobLock) {
      revision++
      running == null
    }
    if (idle) runCatching { schedule(app) }
  }

  internal sealed interface Outcome {
    data class Published(val hash: String) : Outcome
    data object Unchanged : Outcome
    data object Inactive : Outcome
    /** [retry]: no network or an HTTP error; otherwise it waits for the person (token, an old script). [code]: the cause. */
    data class Failed(val reason: String, val retry: Boolean, val code: HealthCode) : Outcome
  }

  /**
   * Publishes [catalog] through [post] when its hash differs from the last one taken, when the last attempt failed (what
   * the script holds is not known then, and the failure must not stay) or with [force]. The outcome and what to keep.
   */
  internal fun deliver(catalog: InstinctCatalogJson, last: Last, token: String, now: Long, force: Boolean = false,
    post: (String) -> InstinctLogClient.Raw): Pair<Outcome, Last> {
    if (!force && last.failure == null && last.hash == catalog.hash) return Outcome.Unchanged to last
    val body = JSONObject().put("token", token).put("action", ACTION).put("hash", catalog.hash)
      .put("json", catalog.published(InstinctLogEvents.iso(now))).toString()
    val raw = runCatching { post(body) }.getOrElse { InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.NETWORK) }
    return when (val outcome = parse(raw, catalog.hash)) {
      is Outcome.Failed -> outcome to last.copy(failure = outcome.reason, code = outcome.code)
      else -> outcome to Last(catalog.hash, now, null)
    }
  }

  /**
   * Publishes when the hash differs from the last published one, after a failure, or always with [force] («Publicar
   * catálogo ahora»). With the same hash as the sheet's, the script answers «igual» and writes nothing.
   * Blocking: call it from a job's thread or off the main thread.
   */
  internal fun publish(context: Context, force: Boolean = false): Outcome = synchronized(lock) {
    val app = context.applicationContext
    if (!active(app)) return Outcome.Inactive
    val log = InstinctLogSettings(app)
    val url = log.url() ?: return Outcome.Inactive
    val token = log.token() ?: return Outcome.Inactive
    CapabilityHealthRuntime.current()?.awaitLoaded()
    val (outcome, result) = deliver(current(app), last(app), token, clock(), force) { client().post(url, it) }
    when (outcome) {
      is Outcome.Published -> {
        publications.incrementAndGet()
        writeLast(app, result)
        CapabilityHealthRuntime.current()?.report("instinct.catalog", HealthCode.VERIFIED, evidence = HealthEvidence.TRANSPORT)
      }
      is Outcome.Failed -> {
        writeLast(app, result)
        CapabilityHealthRuntime.current()?.report("instinct.catalog", outcome.code, evidence = HealthEvidence.TRANSPORT)
      }
      else -> Unit
    }
    outcome
  }

  const val OLD_SCRIPT = "el Apps Script no conoce «catalogo»: pegá el instinct-bitacora.gs de 1.18.0 e implementá una versión nueva"

  /** `{ok:true, catalogo:"guardado"|"igual"}`; anything else, why, in Spanish. */
  internal fun parse(raw: InstinctLogClient.Raw, hash: String): Outcome = when (raw) {
    is InstinctLogClient.Raw.Failed -> Outcome.Failed(raw.reason,
      retry = raw.failure != InstinctLogClient.Failure.TOKEN && raw.failure != InstinctLogClient.Failure.NOT_CONFIGURED &&
        raw.failure != InstinctLogClient.Failure.LOGIN, code = InstinctLogClient.healthCode(raw.failure, raw.code))
    is InstinctLogClient.Raw.Body -> {
      val o = raw.text?.let { runCatching { JSONObject(it) }.getOrNull() }
      when {
        o == null -> Outcome.Failed(InstinctLogClient.Failure.INVALID.label, retry = true, code = HealthCode.RESPONSE)
        !o.optBoolean("ok", false) && o.optString("error") == "token" -> Outcome.Failed(InstinctLogClient.Failure.TOKEN.label, retry = false, code = HealthCode.CREDENTIAL_REJECTED)
        !o.optBoolean("ok", false) && o.optString("error") == ACTION -> Outcome.Failed("el script rechazó el catálogo", retry = false, code = HealthCode.CONFIG)
        o.optBoolean("ok", false) && o.optString(ACTION) in setOf("guardado", "igual") -> Outcome.Published(hash)
        // A script older than 1.18.0 answers the events branch: {ok:true, accepted:[]}.
        else -> Outcome.Failed(OLD_SCRIPT, retry = false, code = HealthCode.CONFIG)
      }
    }
  }

  /** «Catálogo para Instinct: publicado HH:MM · ••••<6 del hash>», or why not. Null when it is not published at all. */
  fun line(context: Context): String? {
    if (!active(context)) return null
    return InstinctCatalogText.line(last(context), current(context).hash) { InstinctDeferral.clock(it, Calendar.getInstance()) }
  }

  private fun scheduleJob(context: Context) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val job = JobInfo.Builder(JobIds.CATALOG, ComponentName(context, InstinctCatalogJobService::class.java))
      .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
      .setBackoffCriteria(BACKOFF_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
      .build()
    synchronized(jobLock) {
      if (running != null || scheduled && scheduler.getPendingJob(JobIds.CATALOG) != null) return
      scheduled = scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }
  }
}

/** The catalog's line in Settings. Pure. */
object InstinctCatalogText {
  /** «••••» and the last 6 characters of the hash. */
  fun mask(hash: String): String = "••••" + hash.takeLast(6)

  internal fun line(last: InstinctCatalogPublisher.Last, currentHash: String, clock: (Long) -> String): String {
    val published = if (last.hash != null && last.at != null) "publicado ${clock(last.at)} · ${mask(last.hash)}" else null
    return "Catálogo para ${AgentIdentity.current}: " + when {
      last.failure != null -> "no se pudo publicar (motivo: ${last.failure})" + (published?.let { "; el último, $it" } ?: "")
      published == null -> "todavía no se publicó"
      last.hash != currentHash -> "$published · cambió, se publica en cuanto haya red"
      else -> published
    }
  }
}

/** Publishes the catalog on its own thread, with backoff. Not exported: only the system's JobScheduler binds it. */
class InstinctCatalogJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    val version = InstinctCatalogPublisher.jobStarted()
    val queued = com.example.BackgroundScope.submit(com.example.WorkPriority.SYNC) {
      val retry = when (val outcome = runCatching { InstinctCatalogPublisher.publish(applicationContext) }.getOrNull()) {
        is InstinctCatalogPublisher.Outcome.Failed -> outcome.retry
        null -> true
        else -> false
      }
      jobFinished(params, retry)
      InstinctCatalogPublisher.jobCompleted(applicationContext, version, retry)
    }
    // A full queue: the system runs the job again later.
    if (!queued) { jobFinished(params, true); InstinctCatalogPublisher.jobCompleted(applicationContext, version, true) }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = true
}
