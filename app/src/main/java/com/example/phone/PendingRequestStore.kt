package com.example.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.PersistableBundle
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pedidos en espera (1.43.0), the pure part: a request the panel kept because it needed Internet survives the panel
 * and the process, for six hours, at most three. It never runs by itself: only «Hacer ahora», a tap, runs it again,
 * through the usual pipeline, because it may have effects (messages, alarms).
 *
 * 1.87.0: the sends to the agent kept here ([Request.send]) are not panel requests: they live a day and never leave to
 * make room, nor do they push a panel request out. The outbox already limits how many there can be.
 */
object PendingRequests {
  /** Panel requests only. */
  const val MAX = 3
  const val TTL_MILLIS = 6 * 60 * 60_000L
  const val SEND_TTL_MILLIS = 24 * 60 * 60_000L
  /** The notice before a request expires, and how close to it another one is told in the same notice. */
  const val WARNING_MILLIS = 60 * 60_000L
  const val WARNING_GROUP_MILLIS = 30 * 60_000L

  data class Request(
    val id: String,
    val at: Long,
    val reason: String,
    /** The audio's file name inside the store's folder, or null for a typed request. */
    val audio: String? = null,
    val mimeType: String? = null,
    val text: String? = null,
    val notified: Boolean = false,
    /**
     * 1.76.0: a send to the agent that failed or expired in [DotOutbox]: the outbox item as it was (its id, kind, text
     * or instructions, file name, MIME type, destination and how far it got), so «Hacer ahora» sends it again with
     * the same id and never twice ([DotOutbox.resend]). Its file, of any kind, is [audio]. Null for a panel request.
     */
    val send: DotOutboxItem? = null,
    /** 1.87.0: its expiry was already announced. */
    val warned: Boolean = false,
  ) {
    val expiresAt: Long get() = at + ttl
    internal val ttl: Long get() = if (send == null) TTL_MILLIS else SEND_TTL_MILLIS
    /** How far the send got, for the row and «Abrir en Slack». Null for a panel request. */
    val delivery: DotDelivery? get() = send?.let(DotDelivery::of)
  }

  /** [sends]: how many are sends to the agent; from two on, «Mandar todos» is offered. */
  data class Notice(val count: Int, val oldestAt: Long, val firstId: String, val sends: Int = 0) {
    val sendAll: Boolean get() = sends >= 2
  }

  /** Live requests only: one older than its lifetime (or from a clock that went back longer than it) is gone. */
  fun live(requests: List<Request>, now: Long): List<Request> = requests.filter { now - it.at in -it.ttl until it.ttl }

  /**
   * [request] added; the oldest panel requests leave beyond [MAX], a send never does. Returns what stays and what was
   * dropped (their audio goes too).
   */
  fun add(requests: List<Request>, request: Request, now: Long): Pair<List<Request>, List<Request>> {
    val alive = live(requests, now)
    val all = (alive + request).sortedBy { it.at }
    val panel = all.filter { it.send == null }.takeLast(MAX).toSet()
    val kept = all.filter { it.send != null || it in panel }
    return kept to (requests - kept.toSet())
  }

  /** When to announce the next expiry: an hour before the first request not announced yet. Null: nothing to announce. */
  fun nextWarning(requests: List<Request>, now: Long): Long? =
    live(requests, now).filterNot { it.warned }.minOfOrNull { it.expiresAt }?.let { it - WARNING_MILLIS }

  /** What the notice of [now] announces, together: what expires within the hour, plus what follows closely. */
  fun expiring(requests: List<Request>, now: Long): List<Request> {
    val fresh = live(requests, now).filterNot { it.warned }
    if (fresh.none { it.expiresAt - now <= WARNING_MILLIS }) return emptyList()
    return fresh.filter { it.expiresAt - now <= WARNING_MILLIS + WARNING_GROUP_MILLIS }
  }

  /** «1 pedido en espera vence a las 14:02» / «3 pedidos en espera empiezan a vencer a las 14:02». */
  fun expirySentence(expiring: List<Request>, time: (Long) -> String): String {
    val first = time(expiring.minOf { it.expiresAt })
    return if (expiring.size == 1) "1 pedido en espera vence a las $first" else "${expiring.size} pedidos en espera empiezan a vencer a las $first"
  }

  /**
   * The request to run again: only with [confirmedByTap] (the person touched «Hacer ahora») and only while it lives.
   * Anything else — a network coming back, a panel opening, a boot — runs nothing.
   */
  fun toRun(requests: List<Request>, id: String, now: Long, confirmedByTap: Boolean): Request? =
    if (!confirmedByTap) null else live(requests, now).firstOrNull { it.id == id }

  fun notice(requests: List<Request>, now: Long): Notice? {
    val alive = live(requests, now).sortedBy { it.at }
    val first = alive.firstOrNull() ?: return null
    return Notice(alive.size, first.at, first.id, alive.count { it.send != null })
  }

  /** «Tenés 1 pedido sin hacer de las 14:02» / «Tenés 2 pedidos sin hacer desde las 14:02». */
  fun sentence(notice: Notice, time: (Long) -> String): String =
    if (notice.count == 1) "Tenés 1 pedido sin hacer de las ${time(notice.oldestAt)}"
    else "Tenés ${notice.count} pedidos sin hacer desde las ${time(notice.oldestAt)}"

  fun encode(requests: List<Request>): String = JSONArray(requests.map {
    JSONObject().put("id", it.id).put("at", it.at).put("reason", it.reason).put("audio", it.audio).put("mime", it.mimeType)
      .put("text", it.text).put("notified", it.notified).put("warned", it.warned).apply { it.send?.let { send -> put("send", send.copy(file = null).json()) } }
  }).toString()

  fun decode(text: String): List<Request> {
    val a = JSONArray(text)
    return (0 until a.length()).mapNotNull { i ->
      runCatching {
        val o = a.getJSONObject(i)
        fun opt(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
        Request(o.getString("id"), o.getLong("at"), o.optString("reason"), opt("audio"), opt("mime"), opt("text"), o.optBoolean("notified"),
          o.optJSONObject("send")?.let { runCatching { DotOutboxItem.from(it) }.getOrNull() }, o.optBoolean("warned"))
      }.getOrNull()
    }
  }
}

/**
 * The requests in `noBackupFilesDir/pending-requests.json`, each audio copied into `pending-requests/` under its own
 * name. Expired requests are removed with their audio on every read. Atomic writes ([DurableFiles]).
 */
class PendingRequestStore internal constructor(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
  private val file = File(dir, FILE)
  private val audioDir = File(dir, AUDIO_DIR)

  /**
   * The live requests. A file that cannot be read right now (not damaged, only unreadable) reads as no request, but
   * nothing is written or swept on that read: the requests and their audio stay for the next one.
   */
  fun list(): List<PendingRequests.Request> = synchronized(DurableFiles.lockFor(file)) {
    try {
      load()
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      emptyList()
    }
  }

  /**
   * The live requests, for a read that may be written back: a file that cannot be read now throws instead of reading as
   * empty, so no write drops the other requests nor [sweep] deletes their audio. A damaged file is still set aside and
   * recovered from its previous copy, as on any read.
   */
  private fun load(): List<PendingRequests.Request> {
    val all = DurableFiles.readForUpdate(file, emptyList()) { PendingRequests.decode(it) }
    val alive = PendingRequests.live(all, clock())
    if (alive.size != all.size) save(alive)
    sweep(alive)
    return alive
  }

  /** Keeps a request: a copy of [audio] (the panel deletes its own) or [text]. Null when nothing could be kept. */
  fun add(audio: File?, mimeType: String?, text: String?, reason: String): PendingRequests.Request? = synchronized(DurableFiles.lockFor(file)) {
    if (audio == null && text.isNullOrBlank()) return null
    val id = UUID.randomUUID().toString()
    val name = audio?.let { id + "." + (it.extension.ifEmpty { "audio" }) }
    try {
      val current = load()
      if (audio != null) { audioDir.mkdirs(); audio.copyTo(File(audioDir, name!!), overwrite = true) }
      val request = PendingRequests.Request(id, clock(), reason, name, mimeType, text?.takeIf { audio == null })
      val (kept, _) = PendingRequests.add(current, request, clock())
      save(kept)
      sweep(kept)
      request
    } catch (error: Exception) {
      name?.let { File(audioDir, it).delete() }
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      null
    }
  }

  /**
   * 1.76.0: a send of the outbox that failed or expired, with its file of any kind (an audio, a screenshot, a
   * document) and its text or instructions. The copy and the record are written before this returns; null when they
   * could not be, and then the outbox keeps its own copy ([DotOutbox.expire] deletes nothing until this succeeded).
   */
  fun keepSend(item: DotOutboxItem, source: File?, reason: String): PendingRequests.Request? = synchronized(DurableFiles.lockFor(file)) {
    if (source == null && item.text.isNullOrBlank() && item.fileName == null) return null
    val id = UUID.randomUUID().toString()
    val name = source?.let { id + "." + (it.extension.ifEmpty { "bin" }) }
    try {
      val current = load()
      // Already kept (an expiry that ran twice after a crash): the same send is never two rows.
      current.firstOrNull { it.send?.id == item.id }?.let { return it }
      if (source != null) { audioDir.mkdirs(); source.copyTo(File(audioDir, name!!), overwrite = true) }
      val request = PendingRequests.Request(id, clock(), reason, name, item.mimeType, item.text ?: item.fileName,
        send = item.copy(file = null))
      val (kept, _) = PendingRequests.add(current, request, clock())
      save(kept)
      // Read back: the outbox may delete its copy only once this one is on disk.
      if (PendingRequests.decode(file.readText()).none { it.id == id }) throw java.io.IOException("pedido no guardado")
      sweep(kept)
      request
    } catch (error: Exception) {
      name?.let { File(audioDir, it).delete() }
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      null
    }
  }

  /**
   * 1.76.0: «Hacer ahora» of a kept send: [put] hands it (and its file) back to the outbox; only once it says so is the
   * row removed. A failed [put] leaves everything as it was.
   */
  internal fun takeForResend(id: String, put: (PendingRequests.Request, File?) -> Boolean): Boolean = synchronized(DurableFiles.lockFor(file)) {
    val all = list()
    val request = PendingRequests.toRun(all, id, clock(), confirmedByTap = true)?.takeIf { it.send != null } ?: return false
    val source = if (request.audio == null) null else audioOf(request) ?: return false
    if (!put(request, source)) return false
    val kept = all.filterNot { it.id == id }
    save(kept)
    sweep(kept)
    true
  }

  fun remove(id: String) = synchronized(DurableFiles.lockFor(file)) {
    val all = list()
    if (all.none { it.id == id }) return
    val kept = all.filterNot { it.id == id }
    save(kept)
    sweep(kept)
  }

  /** Claims a waiting request and copies its audio under the same lock as discard. */
  internal fun takeForRun(id: String, workDir: File, stillRequested: () -> Boolean = { true }): Pair<PendingRequests.Request, File?>? =
    synchronized(DurableFiles.lockFor(file)) {
      val all = list()
      val request = PendingRequests.toRun(all, id, clock(), confirmedByTap = true) ?: return null
      val source = if (request.audio == null) null else audioOf(request) ?: return null
      val copy = source?.let {
        workDir.mkdirs()
        File(workDir, STAGED_PREFIX + it.name)
      }
      try {
        if (source != null && copy != null) source.copyTo(copy, overwrite = true)
        if (!stillRequested()) { copy?.delete(); return null }
        val kept = all.filterNot { it.id == id }
        save(kept)
        sweep(kept)
        request to copy
      } catch (error: Exception) {
        copy?.delete()
        throw error
      }
    }

  /** Restores the same waiting request if its panel closed after the claim but before it could start. */
  internal fun restoreForRun(request: PendingRequests.Request, copy: File?): Boolean =
    synchronized(DurableFiles.lockFor(file)) {
      val current = try { load() } catch (error: Exception) {
        SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
        return false
      }
      if (current.any { it.id == request.id }) return true
      if (!PendingRequests.live(listOf(request), clock()).contains(request)) return true
      val target = request.audio?.let { File(audioDir, it) }
      try {
        if (target != null) {
          if (copy == null) return false
          audioDir.mkdirs()
          copy.copyTo(target, overwrite = true)
        }
        val (kept, _) = PendingRequests.add(current, request, clock())
        save(kept)
        sweep(kept)
        true
      } catch (error: Exception) {
        target?.delete()
        SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
        false
      }
    }

  fun clear() = synchronized(DurableFiles.lockFor(file)) { save(emptyList()); sweep(emptyList()) }

  /**
   * Marks every live request (or only [ids]) as already notified: one notification per request, not one per network
   * change.
   */
  fun markNotified(ids: Set<String>? = null) = synchronized(DurableFiles.lockFor(file)) {
    val all = list()
    val marked = all.map { if (ids == null || it.id in ids) it.copy(notified = true) else it }
    if (marked != all) save(marked)
  }

  /** 1.87.0: the expiry of [ids] was announced: once per request. */
  fun markWarned(ids: Set<String>) = synchronized(DurableFiles.lockFor(file)) {
    val all = list()
    if (all.none { it.id in ids && !it.warned }) return
    save(all.map { if (it.id in ids) it.copy(warned = true) else it })
  }

  fun audioOf(request: PendingRequests.Request): File? = request.audio?.let { File(audioDir, it) }?.takeIf { it.isFile }

  private fun save(requests: List<PendingRequests.Request>) {
    if (requests.isEmpty()) DurableFiles.delete(file) else DurableFiles.writeAtomically(file, PendingRequests.encode(requests))
  }

  /** Audio files without a live request (expired, dropped, run or discarded) are deleted. */
  private fun sweep(alive: List<PendingRequests.Request>) {
    val keep = alive.mapNotNull { it.audio }.toSet()
    audioDir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
  }

  companion object {
    const val FILE = "pending-requests.json"
    const val AUDIO_DIR = "pending-requests"
    /**
     * The working copy [takeForRun] makes in the recordings' folder. 2026-12 audit: swept with the recordings after 24 h
     * ([com.example.audio.FloatingVoiceCapture.stale]); before, a copy left by a closed app stayed in the cache.
     */
    const val STAGED_PREFIX = "pendiente-"

    fun of(context: Context) = PendingRequestStore(context.applicationContext.noBackupFilesDir)
  }
}

/**
 * When a validated network comes back while requests wait, ONE quiet notification: «Tenés 1 pedido sin hacer de las
 * 14:02 · Hacer ahora / Descartar». The network callback lives only while there are requests; the panel also checks
 * when it opens. Nothing here runs a request.
 *
 * 1.87.0: about an hour before the next one expires, the same quiet notification says so ([warn]), from an inexact
 * job ([JobIds.PENDING_EXPIRY]) armed whenever the requests change and when Insto starts.
 *
 * 1.88.0: a send that just failed is told here too ([undelivered]), in the same notification and with its actions.
 */
object PendingRequestNotice {
  const val CHANNEL_ID = "insto-pending-requests"
  const val ACTION_RUN = "com.example.phone.RUN_PENDING_REQUEST"
  const val ACTION_DISCARD = "com.example.phone.DISCARD_PENDING_REQUEST"
  const val ACTION_SEND_ALL = "com.example.phone.SEND_ALL_PENDING_REQUESTS"
  const val EXTRA_ID = "pending_request_id"
  /** 1.88.0: the channel of a send that just failed, with sound as before; the rest stay in the quiet one. */
  private const val UNDELIVERED_CHANNEL_ID = "agent-outbox"
  private const val NOTIFICATION_ID = 7_343
  private const val EXTRA_AT = "at"

  private var callback: ConnectivityManager.NetworkCallback? = null
  /** One notice at a time: a send that just failed is not told again by a network that comes back meanwhile. */
  private val noticeLock = Any()

  /** Watches the network and the next expiry while requests wait; stops when none does. Cheap; any thread. */
  fun watch(context: Context) {
    val app = context.applicationContext
    val requests = runCatching { PendingRequestStore.of(app).list() }.getOrDefault(emptyList())
    val waiting = requests.isNotEmpty()
    runCatching { armWarning(app, PendingRequests.nextWarning(requests, System.currentTimeMillis())) }
    synchronized(this) {
      val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
      if (!waiting) {
        callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }
        callback = null
        return
      }
      if (callback != null) return
      val cb = object : ConnectivityManager.NetworkCallback() {
        private val networks = ValidatedNetworks<Network>()
        override fun onLost(network: Network) = networks.lost(network)
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
          // 1.88.0: also called when only the signal changes: the file is read once per network that gets validated.
          if (networks.changed(network, capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)))
            com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL, "pending.online") {
              runCatching { check(app, online = true) }
            }
        }
      }
      val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).build()
      if (runCatching { manager.registerNetworkCallback(request, cb) }.isSuccess) callback = cb
    }
  }

  /**
   * 1.88.0: the sends [sendIds] just went to «Pedidos en espera» because they could not be sent: one notification says
   * why and offers their actions, with or without a network. Before, this and [check] showed one each.
   */
  internal fun undelivered(context: Context, sendIds: Set<String>) {
    val app = context.applicationContext
    synchronized(noticeLock) {
      val store = PendingRequestStore.of(app)
      val requests = store.list()
      val fresh = requests.filter { it.send?.id in sendIds }
      if (fresh.isNotEmpty()) PendingRequests.notice(requests, System.currentTimeMillis())?.let { notice ->
        // The buttons act on what the notification is about.
        val shown = show(app, notice.copy(firstId = fresh.minBy { it.at }.id),
          detail = DotOutboxRecovery.undelivered(fresh, AgentIdentity.name(app)), failed = true)
        if (shown) store.markNotified(fresh.mapTo(HashSet()) { it.id })
      }
    }
    watch(app)
  }

  /** With a validated network ([online]), notifies the requests not notified yet. Off the main thread. */
  fun check(context: Context, online: Boolean = context.internetValidated()) {
    val app = context.applicationContext
    synchronized(noticeLock) {
      val store = PendingRequestStore.of(app)
      val requests = store.list()
      if (requests.isEmpty()) { cancel(app); watch(app); return }
      if (!online || requests.all { it.notified }) return
      val notice = PendingRequests.notice(requests, System.currentTimeMillis()) ?: return
      if (show(app, notice)) store.markNotified()
    }
  }

  /** The job of the next expiry: one, moved when the first to expire changes, cancelled when nothing is left to say. */
  private fun armWarning(app: Context, at: Long?) {
    val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
    if (at == null) { scheduler.cancel(JobIds.PENDING_EXPIRY); return }
    if (scheduler.getPendingJob(JobIds.PENDING_EXPIRY)?.extras?.getLong(EXTRA_AT) == at) return
    scheduler.schedule(JobInfo.Builder(JobIds.PENDING_EXPIRY, ComponentName(app, PendingExpiryJobService::class.java))
      .setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(0))
      .setExtras(PersistableBundle().apply { putLong(EXTRA_AT, at) })
      .build())
  }

  /**
   * The job's work: one notice for everything about to expire. What Android would not show is marked too: asking again
   * every few seconds would not show it either.
   */
  internal fun warn(context: Context) {
    val app = context.applicationContext
    val store = PendingRequestStore.of(app)
    val requests = store.list()
    val expiring = PendingRequests.expiring(requests, System.currentTimeMillis())
    if (expiring.isNotEmpty()) {
      PendingRequests.notice(requests, System.currentTimeMillis())
        ?.let { show(app, it.copy(firstId = expiring.minBy { r -> r.expiresAt }.id), PendingRequests.expirySentence(expiring, ::clock)) }
      store.markWarned(expiring.mapTo(HashSet()) { it.id })
    }
  }

  /**
   * 1.87.0: a request was resolved (done, sent or discarded, here or in the panel): the notification, if it is still
   * there, says what is left instead of going away with it; [result] is what just happened, when something stayed.
   * After «Descartar» the button is not offered again ([discardable]): a second tap must not discard the next one.
   */
  fun settled(context: Context, result: String? = null, discardable: Boolean = true) {
    val app = context.applicationContext
    val notice = PendingRequests.notice(PendingRequestStore.of(app).list(), System.currentTimeMillis())
    if (notice == null) cancel(app)
    else if (runCatching { app.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
        .any { it.id == NOTIFICATION_ID } }.getOrDefault(false)) show(app, notice, detail = result, discardable = discardable)
    runCatching { watch(app) }
  }

  private fun show(app: Context, notice: PendingRequests.Notice, text: String = PendingRequests.sentence(notice, ::clock),
    detail: String? = null, discardable: Boolean = true, failed: Boolean = false): Boolean {
    if (!InstinctProposalCenter.canNotify(app, InstinctProposalCenter.NOTICE_CHANNEL_ID)) return false
    val manager = app.getSystemService(NotificationManager::class.java) ?: return false
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Insto · pedidos en espera", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Aviso silencioso cuando vuelve Internet y hay un pedido que quedó sin hacer, o cuando está por vencer."
        setSound(null, null)
        enableVibration(false)
      })
    if (failed) manager.createNotificationChannel(
      NotificationChannel(UNDELIVERED_CHANNEL_ID, "Insto · envíos al agente", NotificationManager.IMPORTANCE_DEFAULT)
        .apply { description = "Aviso cuando un pedido no pudo salir hacia el agente." })
    val run = PendingIntent.getActivity(app, NOTIFICATION_ID,
      Intent(app, com.example.assist.AssistActivity::class.java).setAction(ACTION_RUN).putExtra(EXTRA_ID, notice.firstId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val discard = PendingIntent.getBroadcast(app, NOTIFICATION_ID + 1,
      // Its own data: without it, this notice's button would also change the one of the notice it replaces.
      Intent(app, PendingRequestReceiver::class.java).setAction(ACTION_DISCARD).setData(Uri.fromParts("insto-pedido", notice.firstId, null))
        .putExtra(EXTRA_ID, notice.firstId),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val sendAll = PendingIntent.getBroadcast(app, NOTIFICATION_ID + 3,
      Intent(app, PendingRequestReceiver::class.java).setAction(ACTION_SEND_ALL),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    // Touching the body opens the panel, where the same row waits: it runs nothing.
    val open = PendingIntent.getActivity(app, NOTIFICATION_ID + 2,
      Intent(app, com.example.assist.AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notification = InstinctProposalCenter.builder(app, if (failed) UNDELIVERED_CHANNEL_ID else CHANNEL_ID)
      .setSmallIcon(if (failed) android.R.drawable.ic_dialog_alert else android.R.drawable.ic_dialog_info)
      .setContentTitle(text).setOnlyAlertOnce(!failed).setAutoCancel(true).setContentIntent(open)
      .apply {
        detail?.let { setContentText(it).setStyle(Notification.BigTextStyle().bigText(it)) }
        if (notice.sendAll) addAction(Notification.Action.Builder(null, "Mandar todos", sendAll).build())
        addAction(Notification.Action.Builder(null, "Hacer ahora", run).build())
        if (discardable) addAction(Notification.Action.Builder(null, "Descartar", discard).build())
      }
      .build()
    return runCatching { manager.notify(NOTIFICATION_ID, notification) }.isSuccess
  }

  fun cancel(context: Context) {
    runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
  }

  fun clock(at: Long): String = java.text.SimpleDateFormat("H:mm", java.util.Locale.ROOT).format(java.util.Date(at))
}

/** The notice before a request expires ([PendingRequestNotice.warn]). Not exported: only the system's JobScheduler binds it. */
class PendingExpiryJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      val told = runCatching { PendingRequestNotice.warn(applicationContext) }
        .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.isSuccess
      jobFinished(params, false)
      // The next one has the same id: armed once this job ended. After a failure, at the next change or start.
      if (told) runCatching { PendingRequestNotice.watch(applicationContext) }
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = true
}

/**
 * «Descartar» in the notification (the request and its audio are deleted) and, 1.87.0, «Mandar todos»
 * ([DotOutbox.resendAll]). Not exported.
 */
class PendingRequestReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val all = intent.action == PendingRequestNotice.ACTION_SEND_ALL
    if (!all && intent.action != PendingRequestNotice.ACTION_DISCARD) return
    val id = intent.getStringExtra(PendingRequestNotice.EXTRA_ID)
    if (!all && id == null) return
    val app = context.applicationContext
    val pending = goAsync()
    com.example.BackgroundScope.submit(com.example.WorkPriority.IMMEDIATE) {
      try {
        if (all) runCatching {
          val result = DotOutbox.resendAll(app)
          PendingRequestNotice.settled(app, DotOutboxRecovery.resentAll(result, AgentIdentity.name(app)).takeIf { result.left > 0 })
        } else runCatching {
          PendingRequestStore.of(app).remove(id!!)
          PendingRequestNotice.settled(app, discardable = false)
        }
      } finally { pending.finish() }
    }
  }
}
