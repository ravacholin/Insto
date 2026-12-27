package com.example.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * The mailbox's settings, all in [Context.getNoBackupFilesDir]: never in backups nor restored. Off by default. The
 * key is never returned whole ([maskedKey]), never logged and never shown in the diagnosis.
 */
class InstinctMailboxSettings(context: Context) {
  private val app = context.applicationContext
  private val enabledFile = File(app.noBackupFilesDir, "instinct-mailbox-enabled")
  private val keyFile = File(app.noBackupFilesDir, KEY_FILE)
  private val acceptFile = File(app.noBackupFilesDir, "instinct-mailbox-accept")
  private val capFile = File(app.noBackupFilesDir, "instinct-whatsapp-cap")
  private val intervalFile = File(app.noBackupFilesDir, "instinct-mailbox-interval")

  fun enabled(): Boolean = DurableFiles.readSetting(enabledFile, false, DurableFiles::flag)
  fun setEnabled(value: Boolean) {
    DurableFiles.writeSetting(enabledFile, if (value) "true" else null)
    InstinctMailbox.rearm(app)
    InstinctCatalogPublisher.changed(app)
  }

  internal fun key(): String? = runCatching { keyFile.readText() }.getOrNull()?.takeIf(InstinctMailboxKey::valid)
  fun maskedKey(): String = InstinctMailboxKey.mask(key())
  fun hasKey(): Boolean = key() != null

  /** False when [value] is not a valid key: nothing is saved then. */
  fun saveKey(value: String): Boolean {
    val clean = value.trim()
    if (!InstinctMailboxKey.valid(clean)) return false
    writeAtomically(keyFile, clean, "insto-mailbox-key-")
    InstinctMailbox.rearm(app)
    return true
  }

  /** «Generar clave»: a new random key, saved. Returned once, for «Copiar clave». */
  fun generateKey(): String = InstinctMailboxKey.generate().also { saveKey(it) }

  fun accept(): InstinctMailboxAccept =
    DurableFiles.readSetting(acceptFile, InstinctMailboxAccept.SLACK_Y_BUZON) { InstinctMailboxAccept.parse(it.trim()) ?: error("aceptar") }
  fun setAccept(value: InstinctMailboxAccept) {
    DurableFiles.writeSetting(acceptFile, value.name.takeIf { value != InstinctMailboxAccept.SLACK_Y_BUZON })
    InstinctCatalogPublisher.changed(app)
  }

  /** «Las órdenes por WhatsApp (sin firma) como máximo en»: Solo (default) or Confirmar. */
  fun whatsappCap(): InstinctAutonomy =
    if (DurableFiles.readSetting(capFile, null) { it } == InstinctAutonomy.CONFIRMAR.name) InstinctAutonomy.CONFIRMAR else InstinctAutonomy.SOLO
  fun setWhatsappCap(value: InstinctAutonomy) {
    DurableFiles.writeSetting(capFile, value.name.takeIf { value == InstinctAutonomy.CONFIRMAR })
  }

  /** 2, 5 (default) or 15 minutes. */
  fun intervalMinutes(): Int = DurableFiles.readSetting<Int?>(intervalFile, null) { it.trim().toInt() }?.takeIf { it in INTERVALS } ?: 5
  fun setIntervalMinutes(value: Int) {
    if (value !in INTERVALS) return
    DurableFiles.writeSetting(intervalFile, value.toString().takeIf { value != 5 })
    InstinctMailbox.rearm(app)
  }

  /** 1.53.0: the person turned Instinct's orders or the mailbox off (a choice, not a fault for the Centro de salud). */
  fun switchedOff(): Boolean = !InstinctProposalSettings(app).isEnabled() || !enabled()

  /** Why the mailbox cannot poll now, in Spanish; null when it can. */
  fun blocker(): String? = when {
    !InstinctProposalSettings(app).isEnabled() -> "«Recibir órdenes de ${AgentIdentity.current}» está apagado."
    !enabled() -> "«Recibir órdenes por el buzón» está apagado."
    !InstinctLogSettings(app).configured() -> "falta configurar la bitácora"
    key() == null -> "falta la clave"
    else -> null
  }

  companion object {
    const val KEY_FILE = "instinct-mailbox-key"
    val INTERVALS = listOf(2, 5, 15)
  }
}

/** Why a poll of the mailbox ran, for the local counters of the Centro de salud. */
enum class MailboxPollOrigin(val counter: LocalCounters.Key) {
  PANEL(LocalCounters.Key.POLL_PANEL),
  APP_OPENED(LocalCounters.Key.POLL_APP_OPENED),
  NOTIFICATION(LocalCounters.Key.POLL_NOTIFICATION),
  DOORBELL(LocalCounters.Key.POLL_DOORBELL),
  BACKUP(LocalCounters.Key.POLL_BACKUP),
}

/**
 * Polls the mailbox: one-shot JobScheduler jobs with a network constraint, each rescheduling the next; at once when
 * Insto or the floating panel opens and when any WhatsApp notification of Instinct's contact arrives. The cycle is:
 * GET ordenes → verify each → mark the ids seen on disk → POST tomadas (every id read) → dispatch the valid ones.
 */
object InstinctMailbox {
  private const val STATUS_FILE = "instinct-mailbox-status.json"
  /** Immediate polls closer than this to the last one are skipped: the Apps Script quota is not spent on bursts. */
  private const val MIN_SPACING_MILLIS = 20_000L
  /** The record of seen ids could not be written: a disk problem, not the network. */
  const val STORAGE_FAILURE = "no se pudo guardar el registro de órdenes vistas"

  internal var clock: () -> Long = { InstinctScheduler.wallClock() }
  internal var client: () -> InstinctMailboxClient = { InstinctMailboxClient(InstinctLog.client()) }
  internal var schedule: (Context, Long?) -> Unit = ::scheduleJob
  internal var background: (Runnable) -> Unit = { executor.execute(it) }
  internal var doorbellHealthy: (Context) -> Boolean = InstinctDoorbell::healthyRecently
  private val executor by lazy { Executors.newSingleThreadExecutor { Thread(it, "insto-buzon") } }
  private val lock = Any()
  /** Elapsed-realtime millis of the last immediate poll; tests reset it. */
  @Volatile internal var lastPollAt = 0L
  /**
   * Every poll begins and ends here (1.17.0), so a doorbell ring knows whether one is running or just started:
   * a ring during a poll polls once more after it, one within 5 seconds of the last start waits for the window.
   */
  val gate = InstinctMailboxGate { SystemClock.elapsedRealtime() }

  /**
   * The one record of seen ids, shared by the poll and the orders that come inside the doorbell (1.18.0): its
   * claim is what keeps an order from running twice. Since 1.20.0 it lives in the execution journal, which imported
   * `instinct-mailbox-seen.json` once (the file is kept) and records each claimed order's lines in the same
   * transaction.
   */
  fun seen(context: Context, receivedAt: Long? = null): InstinctOrderClaims =
    JournalClaims(InstinctExecutionJournal.of(context), receivedAt,
      identity = RemoteOperation.identity(runCatching { DotSlackSettings(context).config() }.getOrNull()),
      refused = { orderId, detail -> InstinctLog.enqueue(context, listOf(AckEntry(AckKind.ERROR, "", detail, informative = true)),
        InstinctMailboxSignature.messageId(orderId)) })

  /** The job, armed while the mailbox can poll; cancelled otherwise. */
  fun rearm(context: Context) {
    val app = context.applicationContext
    val settings = InstinctMailboxSettings(app)
    // While the doorbell rings, the backup poll is every 15 minutes, whatever was chosen (1.17.0).
    schedule(app, if (settings.blocker() == null) InstinctDoorbell.backupMinutes(app, settings.intervalMinutes()) * 60_000L else null)
  }

  internal fun scheduled(context: Context): Boolean =
    context.getSystemService(JobScheduler::class.java)?.getPendingJob(JobIds.MAILBOX) != null

  /**
   * At once, off the main thread, unless one ran in the last 20 seconds. Opening the panel does not poll while the
   * doorbell is healthy and rang in the last 15 minutes: the doorbell announces orders and the backup job still runs.
   */
  fun pollSoon(context: Context, origin: MailboxPollOrigin = MailboxPollOrigin.APP_OPENED) {
    val app = context.applicationContext
    if (InstinctMailboxSettings(app).blocker() != null) return
    if (origin == MailboxPollOrigin.PANEL && runCatching { doorbellHealthy(app) }.getOrDefault(false)) {
      LocalCounters.add(LocalCounters.Key.POLL_SKIPPED_DOORBELL)
      return
    }
    val now = SystemClock.elapsedRealtime()
    if (lastPollAt != 0L && now - lastPollAt < MIN_SPACING_MILLIS) return
    lastPollAt = now
    background(Runnable {
      runCatching { poll(app, origin) }
      // Pushes left on disk by a process that died (1.19.0): opening Insto dispatches them too.
      runCatching { if (InstinctPushDispatcher.inbox(app).size() > 0) InstinctPushDispatcher.kick(app) }
      // So are the journal's unfinished rows (1.20.0).
      runCatching { InstinctExecutionRecoveryManager.recover(app) }
    })
  }

  sealed interface Result {
    data class Done(val orders: Int, val badSignatures: Int, val expired: Int) : Result
    data class Failed(val reason: String) : Result
  }

  /**
   * One cycle, and one more while a doorbell ring arrived during it (that cycle may have read the sheet before the
   * order was written). Blocking: call it from a job's thread or [background].
   */
  fun poll(context: Context, origin: MailboxPollOrigin? = null): Result = synchronized(lock) {
    origin?.let { LocalCounters.add(it.counter) }
    var result: Result
    do {
      gate.begin()
      result = try { pollOnce(context, origin) } catch (error: Throwable) { gate.end(); throw error }
    } while (gate.end() && result is Result.Done)
    result
  }

  private fun pollOnce(context: Context, origin: MailboxPollOrigin? = null): Result {
    val app = context.applicationContext
    val settings = InstinctMailboxSettings(app)
    val log = InstinctLogSettings(app)
    val url = log.url(); val token = log.token(); val key = settings.key()
    if (!InstinctProposalSettings(app).isEnabled() || !settings.enabled()) return Result.Failed("apagado")
    if (url == null || token == null) return status(app, Result.Failed("falta la URL o el token"))
    if (key == null) return status(app, Result.Failed("falta la clave"))
    val fetched = runCatching { client().fetch(url, token, InstinctMailboxPoll.MAX_ORDERS) }
      .getOrElse { InstinctMailboxClient.Fetch.Failed(InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.NETWORK).reason) }
    val orders = when (fetched) {
      is InstinctMailboxClient.Fetch.Failed -> return status(app, Result.Failed(fetched.reason))
      is InstinctMailboxClient.Fetch.Orders -> fetched.orders
    }
    // Verified and marked seen on disk before anything else: a valid order is dispatched at most once. If the record
    // cannot be written nothing runs and nothing is marked taken: the next poll reads them again.
    val receivedAt = clock()
    val outcome = try { InstinctMailboxPoll.process(orders, key, receivedAt, seen(app, receivedAt)) } catch (_: Exception) {
      return status(app, Result.Failed(STORAGE_FAILURE))
    }
    // 1.19.0: run first, then tell the sheet. Every id read, also the refused ones, is marked taken so it never comes
    // back; if that fails nothing repeats (they are seen) and the next poll marks them.
    outcome.valid.forEach { order -> runCatching { InstinctProposalIntake.onMailbox(app, order) } }
    if (outcome.taken.isNotEmpty()) runCatching { client().take(url, token, outcome.taken) }
    // «Latido del timbre»: orders this poll found that no ring announced. Only counts, never their content.
    runCatching { InstinctDoorbell.onPolledOrders(app, origin, outcome.valid) }
    return status(app, Result.Done(outcome.valid.size, outcome.badSignatures, outcome.expired))
  }

  /** «Probar buzón»: how many orders are pending, without taking, verifying or running anything. */
  fun test(context: Context): String {
    val app = context.applicationContext
    val log = InstinctLogSettings(app)
    val url = log.url(); val token = log.token()
    if (url == null || token == null) return "Falta configurar la bitácora (URL y token)."
    if (InstinctMailboxSettings(app).key() == null) return "Falta guardar la clave del buzón."
    return when (val fetched = runCatching { client().fetch(url, token, InstinctMailboxPoll.MAX_ORDERS) }
      .getOrElse { InstinctMailboxClient.Fetch.Failed("sin red") }) {
      is InstinctMailboxClient.Fetch.Orders -> when (val n = fetched.orders.size) {
        0 -> "El buzón respondió bien: no hay órdenes pendientes."
        1 -> "El buzón respondió bien: hay 1 orden pendiente."
        else -> "El buzón respondió bien: hay $n órdenes pendientes."
      }
      is InstinctMailboxClient.Fetch.Failed -> "No se pudo leer el buzón (motivo: ${fetched.reason})."
    }
  }

  /** Cumulative counters and the last result, without any content. */
  data class Status(val at: Long, val failure: String?, val orders: Int, val badSignatures: Int, val expired: Int)

  fun status(context: Context): Status? = runCatching {
    val o = JSONObject(File(context.applicationContext.noBackupFilesDir, STATUS_FILE).readText())
    Status(o.getLong("at"), o.optString("failure").takeIf { it.isNotEmpty() }, o.optInt("orders"), o.optInt("bad"), o.optInt("expired"))
  }.getOrNull()

  private fun status(context: Context, result: Result): Result {
    val old = status(context)
    val now = clock()
    val o = JSONObject().put("at", now).put("orders", old?.orders ?: 0).put("bad", old?.badSignatures ?: 0).put("expired", old?.expired ?: 0)
    when (result) {
      is Result.Done -> o.put("orders", (old?.orders ?: 0) + result.orders).put("bad", (old?.badSignatures ?: 0) + result.badSignatures)
        .put("expired", (old?.expired ?: 0) + result.expired)
      is Result.Failed -> o.put("failure", result.reason)
    }
    runCatching { writeAtomically(File(context.applicationContext.noBackupFilesDir, STATUS_FILE), o.toString(), "insto-mailbox-status-") }
    CapabilityHealthRuntime.current()?.let { health ->
      val code = when (result) {
        is Result.Done -> HealthCode.VERIFIED
        is Result.Failed -> instinctMailboxHealth(result.reason)
      }
      // One exchange seen by two rows: the shared reference keeps it one incident.
      val ref = health.localRef(now)
      health.report("instinct.poll", code, evidence = HealthEvidence.TRANSPORT, executionRef = ref)
      health.report("instinct.channel", code, evidence = HealthEvidence.TRANSPORT, executionRef = ref)
      if (result is Result.Done && (result.orders > 0 || result.badSignatures > 0)) {
        health.report("instinct.signature", if (result.badSignatures > 0) HealthCode.RESPONSE else HealthCode.VERIFIED,
          evidence = HealthEvidence.TRANSPORT)
      }
    }
    return result
  }

  /** «Buzón: último sondeo HH:MM · órdenes N · firmas inválidas N · vencidas N», or why it failed. Never any content. */
  fun diagnosis(context: Context): String {
    val settings = InstinctMailboxSettings(context)
    settings.blocker()?.let { if (settings.enabled()) return "Buzón: no se sondea ($it)." }
    val s = status(context) ?: return "Buzón: todavía no se sondeó."
    val counts = "órdenes ${s.orders} · firmas inválidas ${s.badSignatures} · vencidas ${s.expired}"
    val at = InstinctDeferral.clock(s.at, Calendar.getInstance())
    return if (s.failure == null) "Buzón: último sondeo $at · $counts" else "Buzón: no se pudo sondear a las $at (motivo: ${s.failure}) · $counts"
  }

  private fun scheduleJob(context: Context, delayMillis: Long?) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    if (delayMillis == null) { runCatching { scheduler.cancel(JobIds.MAILBOX) }; return }
    val job = JobInfo.Builder(JobIds.MAILBOX, ComponentName(context, InstinctMailboxJobService::class.java))
      .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
      .setMinimumLatency(delayMillis)
      .build()
    runCatching { scheduler.schedule(job) }
  }
}

/** One poll, then the next one is scheduled. Not exported: only the system's JobScheduler binds it. */
class InstinctMailboxJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    val queued = com.example.BackgroundScope.submit(com.example.WorkPriority.SYNC) {
      runCatching { InstinctMailbox.poll(applicationContext, MailboxPollOrigin.BACKUP) }
      jobFinished(params, false)
      InstinctMailbox.rearm(applicationContext)
    }
    // A full queue: this poll is skipped and the next one is scheduled, as when the system stops the job.
    if (!queued) { jobFinished(params, false); InstinctMailbox.rearm(applicationContext) }
    return true
  }

  /** Stopped by the system: the next one is scheduled; seen ids never repeat. */
  override fun onStopJob(params: JobParameters): Boolean { InstinctMailbox.rearm(applicationContext); return false }
}

/**
 * «#insto avisarme <texto>»: a notification of Insto for the person, in «Insto · mensajes de Instinct». Plain text,
 * no links to tap, at most 3 an hour, without sound during the quiet hours. Not a message to anyone else.
 */
object InstinctNotices {
  const val CHANNEL_ID = "instinct-messages"
  const val QUIET_CHANNEL_ID = "instinct-messages-quiet"
  private const val NOTIFICATION_BASE = 80_000
  val budget = AutoRunBudget({ InstinctProposalCenter.clock() }, max = InstinctNotice.PER_HOUR, periodMillis = 60 * 60_000L)
  private var next = 0

  /** Shows [text]; the reason it was not shown otherwise. [quiet]: without sound. */
  fun show(context: Context, text: String, quiet: Boolean): String? {
    if (!budget.tryAcquire()) return "ya hubo ${InstinctNotice.PER_HOUR} avisos en la última hora; no se mostró."
    val app = context.applicationContext
    val channel = if (quiet) QUIET_CHANNEL_ID else CHANNEL_ID
    if (!InstinctProposalCenter.canNotify(app, InstinctProposalCenter.ACTIONS_CHANNEL_ID)) return "Insto no puede mostrar notificaciones."
    val manager = app.getSystemService(NotificationManager::class.java) ?: return "Insto no puede mostrar notificaciones."
    manager.createNotificationChannel(
      if (quiet) NotificationChannel(QUIET_CHANNEL_ID, "Insto · mensajes de ${AgentIdentity.current} (horas de silencio)", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Lo que ${AgentIdentity.current} te avisa durante las horas de silencio, sin sonido."
      } else NotificationChannel(CHANNEL_ID, "Insto · mensajes de ${AgentIdentity.current}", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "Lo que ${AgentIdentity.current} te avisa con «avisarme», desde el buzón firmado."
      })
    // A plain String: nothing is linkified, nothing can be tapped but the notification itself.
    val plain: String = text
    val notification = InstinctProposalCenter.builder(app, channel).setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentTitle("${AgentIdentity.current} te avisa").setContentText(plain).setStyle(Notification.BigTextStyle().bigText(plain))
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(InstinctProposalCenter.builder(app, channel).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("${AgentIdentity.current} te avisa").build())
      .setAutoCancel(true).build()
    val id = synchronized(this) { NOTIFICATION_BASE + (next++ % 16) }
    return if (runCatching { manager.notify(id, notification) }.isSuccess) null else "Android no mostró el aviso."
  }
}


/** Legacy transport exposes only these sanitized reasons. Unknown replies keep an unknown cause. */
internal fun instinctMailboxHealth(reason: String?): HealthCode = when (reason) {
  InstinctLogClient.Failure.NETWORK.label -> HealthCode.NETWORK
  InstinctLogClient.Failure.TOKEN.label -> HealthCode.CREDENTIAL_REJECTED
  InstinctLogClient.Failure.NOT_CONFIGURED.label, "falta la clave", "apagado" -> HealthCode.CONFIG
  InstinctLogClient.Failure.LOGIN.label -> HealthCode.PROVIDER_UNTRUSTED
  InstinctLogClient.Failure.INVALID.label -> HealthCode.RESPONSE
  else -> reason?.removePrefix("HTTP ")?.toIntOrNull()?.let { providerHealth(it) } ?: HealthCode.INTERNAL
}
