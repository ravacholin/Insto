package com.example.phone

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * One send to the agent (1.67.0). Its own copy of the file lives in the outbox's folder, so it depends neither on the
 * panel's recording nor on a FileProvider grant. [text] is what the person wrote (not escaped yet); it is never logged.
 */
data class DotOutboxItem(
  val id: String,
  val kind: Kind,
  val text: String?,
  val file: String? = null,
  val fileName: String? = null,
  val mimeType: String? = null,
  val threadTs: String? = null,
  val createdAt: Long,
  val attempts: Int = 0,
  val state: State = State.PENDING,
  val nextAt: Long = createdAt,
  /** The last attempt may have reached Slack: before trying again, Slack's history is checked. */
  val uncertain: Boolean = false,
  /** Text parts already in Slack, in order: a long text is sent in [SlackText.chunks]. */
  val sentParts: Int = 0,
  val error: String? = null,
  /** The `ts` of the first part, once sent: replies of the agent in its thread are read. */
  val ts: String? = null,
  /** For an acknowledgement: the log's correlation of the message it answers, to record it as undelivered. */
  val logMessage: String? = null,
) {
  enum class Kind(val ttlMillis: Long, val request: Boolean) {
    /** A request of the person: text, a transcript or a shared text. */
    REQUEST(DotOutbox.REQUEST_TTL, true),
    /** The original audio, a screenshot, an attachment or a shared file. */
    FILE(DotOutbox.REQUEST_TTL, true),
    /** An acknowledgement in the thread of the order. */
    ACK(DotOutbox.REPLY_TTL, false),
    /** The answer to a question of the agent. */
    ANSWER(DotOutbox.REPLY_TTL, false),
    /** The generated instructions or a test message. */
    INFO(DotOutbox.REPLY_TTL, false),
  }

  enum class State { PENDING, SENT, EXPIRED, FAILED }

  /** The metadata id of text part [part]: the first is the item's own id. */
  fun partId(part: Int): String = if (part == 0) id else "$id:$part"

  /** The unique name a file has in Slack: it carries the id, so a doubtful upload is found by name. */
  val uploadName: String get() = "insto-${id.take(8)}-${(fileName ?: "archivo").replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(60)}"

  fun json(): JSONObject = JSONObject().put("id", id).put("kind", kind.name).put("text", text ?: JSONObject.NULL)
    .put("file", file ?: JSONObject.NULL).put("file_name", fileName ?: JSONObject.NULL).put("mime", mimeType ?: JSONObject.NULL)
    .put("thread_ts", threadTs ?: JSONObject.NULL).put("created_at", createdAt).put("attempts", attempts).put("state", state.name)
    .put("next_at", nextAt).put("uncertain", uncertain).put("sent_parts", sentParts).put("error", error ?: JSONObject.NULL)
    .put("ts", ts ?: JSONObject.NULL).put("log_message", logMessage ?: JSONObject.NULL)

  companion object {
    fun from(o: JSONObject): DotOutboxItem {
      fun s(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
      return DotOutboxItem(o.getString("id"), Kind.valueOf(o.getString("kind")), s("text"), s("file"), s("file_name"), s("mime"),
        s("thread_ts"), o.getLong("created_at"), o.optInt("attempts"), State.valueOf(o.getString("state")), o.optLong("next_at"),
        o.optBoolean("uncertain"), o.optInt("sent_parts"), s("error"), s("ts"), s("log_message"))
    }
  }
}

/** The outbox's decisions, pure: what an attempt's result means, when to try again and when to give up. */
object DotOutboxPolicy {
  const val BASE_BACKOFF = 30_000L
  const val MAX_BACKOFF = 15 * 60_000L

  sealed interface Result {
    data class Sent(val ts: String) : Result
    data class Failed(val error: SlackError) : Result
  }

  /**
   * After a doubtful attempt, Slack's history was read: [found] means the part is there, so it counts as sent and is
   * never sent again; otherwise it is sent again (now, its backoff already waited).
   */
  fun afterCheck(item: DotOutboxItem, found: Boolean, ts: String?): DotOutboxItem =
    if (found) partSent(item, ts) else item.copy(uncertain = false)

  /** One more part reached Slack; the item is sent when every part did. */
  fun partSent(item: DotOutboxItem, ts: String?): DotOutboxItem {
    val parts = item.sentParts + 1
    val total = parts(item)
    return item.copy(sentParts = parts, uncertain = false, error = null, ts = item.ts ?: ts,
      state = if (parts >= total) DotOutboxItem.State.SENT else DotOutboxItem.State.PENDING)
  }

  /** How many messages the item takes: the text's parts, or one upload. */
  fun parts(item: DotOutboxItem): Int = if (item.file != null) 1 else SlackText.chunks(SlackText.escape(item.text.orEmpty())).size

  /**
   * A failed attempt. A token, scope or channel problem stops the item until the person fixes it (it waits, with its
   * error, and goes on once Slack works); a transient one waits [backoff] (or Slack's Retry-After) and is tried again.
   */
  fun failed(item: DotOutboxItem, error: SlackError, now: Long): DotOutboxItem {
    val attempts = item.attempts + 1
    val wait = error.retryAfterSeconds?.let { it * 1000 } ?: backoff(attempts)
    return item.copy(attempts = attempts, nextAt = now + wait, uncertain = item.uncertain || error.uncertain, error = error.code)
  }

  /** The message of [messages] that is [item]'s doubtful part, by the id Insto put in its metadata. */
  fun findPart(item: DotOutboxItem, messages: List<SlackMessage>): SlackMessage? =
    item.partId(item.sentParts).let { wanted -> messages.firstOrNull { it.instoId == wanted } }

  fun backoff(attempts: Int): Long = (BASE_BACKOFF shl (attempts - 1).coerceIn(0, 10)).coerceAtMost(MAX_BACKOFF)

  /** Not sent within its time: a request goes to «Pedidos en espera», a reply is recorded as undelivered. */
  fun expired(item: DotOutboxItem, now: Long): Boolean =
    item.state == DotOutboxItem.State.PENDING && (now - item.createdAt >= item.kind.ttlMillis || now < item.createdAt - 60_000L)
}

/**
 * The outbox to the agent (1.67.0): every send to the Dot goes through here, durable and never twice. A JSON file in
 * noBackupFilesDir, written atomically; files are copied to its own folder. A [JobScheduler] job drains it with a
 * network constraint, like the log ([InstinctLog]); the panel also tries once right away ([sendNow]).
 */
object DotOutbox {
  const val REQUEST_TTL = 30 * 60_000L
  const val REPLY_TTL = 24 * 60 * 60_000L
  private const val FILE = "dot-outbox.json"
  private const val DIR = "dot-outbox"
  private const val JOB_ID = 7_316
  private const val MAX_ITEMS = 100
  private const val CHANNEL_ID = "agent-outbox"
  private const val NOTIFICATION_ID = 7_317

  internal var clock: () -> Long = System::currentTimeMillis
  internal var schedule: (Context, Long) -> Unit = ::scheduleJob
  internal var api: (Context) -> SlackApi = { context -> SlackApi({ DotSlackSettings(context).token() }) }
  private val drainLock = Any()

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)
  private fun dir(context: Context) = File(context.applicationContext.noBackupFilesDir, DIR)

  fun items(context: Context): List<DotOutboxItem> = synchronized(DurableFiles.lockFor(file(context))) {
    DurableFiles.readOrSetAside(file(context), emptyList()) { text ->
      val array = JSONArray(text)
      (0 until array.length()).map { DotOutboxItem.from(array.getJSONObject(it)) }
    }
  }

  fun pending(context: Context): List<DotOutboxItem> = items(context).filter { it.state == DotOutboxItem.State.PENDING }

  private fun save(context: Context, values: List<DotOutboxItem>) {
    val kept = values.filter { it.state == DotOutboxItem.State.PENDING } +
      values.filter { it.state != DotOutboxItem.State.PENDING }.sortedByDescending { it.createdAt }.take(20)
    DurableFiles.writeAtomically(file(context), JSONArray(kept.takeLast(MAX_ITEMS).map { it.json() }).toString())
    // A file whose item left the outbox is deleted with it.
    val alive = kept.mapNotNull { it.file?.takeIf { _ -> it.state == DotOutboxItem.State.PENDING } }.toSet()
    dir(context).listFiles()?.filter { it.absolutePath !in alive }?.forEach { it.delete() }
  }

  private fun update(context: Context, id: String, change: (DotOutboxItem) -> DotOutboxItem): DotOutboxItem? =
    synchronized(DurableFiles.lockFor(file(context))) {
      val all = items(context)
      val current = all.firstOrNull { it.id == id } ?: return null
      val next = change(current)
      save(context, all.map { if (it.id == id) next else it })
      next
    }

  /**
   * Adds a send and arms the job. [source] is copied first: the caller may delete its own. Null when nothing could
   * be kept (no space, an unreadable file).
   */
  fun enqueue(context: Context, kind: DotOutboxItem.Kind, text: String?, source: File? = null, fileName: String? = null,
    mimeType: String? = null, threadTs: String? = null, logMessage: String? = null): DotOutboxItem? {
    val app = context.applicationContext
    if (text.isNullOrBlank() && source == null) return null
    val id = UUID.randomUUID().toString()
    return try {
      val copy = source?.let { original ->
        dir(app).mkdirs()
        File(dir(app), "$id.${original.extension.ifEmpty { "bin" }}").also { original.copyTo(it, overwrite = true) }
      }
      val item = DotOutboxItem(id, kind, text?.takeIf { it.isNotBlank() }, copy?.absolutePath, fileName ?: source?.name,
        mimeType, threadTs, clock(), logMessage = logMessage)
      synchronized(DurableFiles.lockFor(file(app))) { save(app, items(app) + item) }
      schedule(app, 0)
      item
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      File(dir(app), id).delete()
      null
    }
  }

  /** What the panel says after the first attempt. */
  sealed interface Attempt {
    data object Sent : Attempt
    data class Queued(val error: SlackError?) : Attempt
    data class Failed(val error: SlackError) : Attempt
  }

  /** One attempt of [id] now. Blocking: off the main thread. A doubtful attempt is checked before anything is repeated. */
  fun sendNow(context: Context, id: String): Attempt = synchronized(drainLock) {
    val app = context.applicationContext
    val item = items(app).firstOrNull { it.id == id } ?: return Attempt.Queued(null)
    if (item.state == DotOutboxItem.State.SENT) return Attempt.Sent
    val after = attempt(app, item)
    return when {
      after.state == DotOutboxItem.State.SENT -> Attempt.Sent
      after.error != null && !SlackError(after.error).transient && !after.uncertain -> Attempt.Failed(SlackError(after.error))
      else -> Attempt.Queued(after.error?.let { SlackError(it) })
    }.also { schedule(app, (after.nextAt - clock()).coerceAtLeast(0)) }
  }

  /** «Reintentar» in «Ahora»: the item's wait ends now and the job runs. */
  fun retryNow(context: Context, id: String) {
    val app = context.applicationContext
    update(app, id) { if (it.state == DotOutboxItem.State.PENDING) it.copy(nextAt = 0) else it }
    schedule(app, 0)
  }

  /**
   * «Descartar», or a send the panel keeps after a definite failure: it leaves the queue and is never tried again.
   * A doubtful attempt is not discarded silently: it may already be in Slack, so it is kept until checked.
   */
  fun cancel(context: Context, id: String): Boolean {
    val app = context.applicationContext
    return update(app, id) {
      if (it.state == DotOutboxItem.State.PENDING && !it.uncertain && it.sentParts == 0) it.copy(state = DotOutboxItem.State.FAILED) else it
    }?.state == DotOutboxItem.State.FAILED
  }

  /** The job: expires what is late, then tries every item whose time came. Returns the wait until the next one. */
  fun drain(context: Context): Long? = synchronized(drainLock) {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    for (item in pending(app).sortedBy { it.createdAt }) {
      if (DotOutboxPolicy.expired(item, clock())) { expire(app, item); continue }
      if (item.nextAt > clock()) continue
      if (!settings.configured()) break
      val after = attempt(app, item)
      // A rejected token or a missing channel stops the round: the others would fail the same way.
      if (after.error != null && !SlackError(after.error).transient) break
    }
    val left = pending(app)
    if (left.isEmpty()) return null
    return (left.minOf { it.nextAt } - clock()).coerceIn(1_000, DotOutboxPolicy.MAX_BACKOFF)
  }

  private fun attempt(app: Context, start: DotOutboxItem): DotOutboxItem {
    val settings = DotSlackSettings(app)
    val config = settings.config() ?: return update(app, start.id) {
      DotOutboxPolicy.failed(it, SlackError(SlackError.NOT_CONFIGURED), clock())
    } ?: start
    val slack = api(app)
    var item = start
    while (item.state == DotOutboxItem.State.PENDING) {
      if (item.uncertain) {
        // Before anything is sent again: was it already? Searched from its creation minus one minute.
        val found = find(slack, config, item) ?: return update(app, item.id) {
          DotOutboxPolicy.failed(it, SlackError(SlackError.NETWORK), clock())
        } ?: item
        item = update(app, item.id) { DotOutboxPolicy.afterCheck(it, found.first, found.second) } ?: return item
        continue
      }
      val result = if (item.file != null) upload(slack, config, item) else postPart(slack, config, item)
      item = when (result) {
        is DotOutboxPolicy.Result.Sent -> update(app, item.id) { DotOutboxPolicy.partSent(it, result.ts) }
        is DotOutboxPolicy.Result.Failed -> update(app, item.id) { DotOutboxPolicy.failed(it, result.error, clock()) }
      } ?: return item
      settings.updateStatus { status ->
        if (result is DotOutboxPolicy.Result.Failed) status.copy(sendAt = clock(), sendError = result.error.code)
        else status.copy(sendAt = clock(), sendError = null)
      }
      if (result is DotOutboxPolicy.Result.Failed) return item
    }
    if (item.state == DotOutboxItem.State.SENT) {
      // The agent may answer in the thread of what Insto sent: its replies are read for a day.
      (item.threadTs ?: item.ts)?.let { settings.rememberThread(it) }
      // 1.68.0: a request's wait for the Dot's answer learns its `ts` (and its thread).
      if (item.kind == DotOutboxItem.Kind.REQUEST) item.ts?.takeIf { it.isNotBlank() }?.let { DotReplies.confirmed(app, item.id, it) }
      if (item.kind.request) DotSlackInbox.afterSend(app)
    }
    return item
  }

  private fun postPart(slack: SlackApi, config: DotSlackConfig, item: DotOutboxItem): DotOutboxPolicy.Result {
    val parts = SlackText.chunks(SlackText.escape(item.text.orEmpty()))
    val part = parts.getOrNull(item.sentParts) ?: return DotOutboxPolicy.Result.Sent(item.ts.orEmpty())
    return when (val sent = slack.post(config.channelId, part, item.partId(item.sentParts), item.threadTs)) {
      is SlackApi.Result.Ok -> DotOutboxPolicy.Result.Sent(sent.value)
      is SlackApi.Result.Err -> DotOutboxPolicy.Result.Failed(sent.error)
    }
  }

  private fun upload(slack: SlackApi, config: DotSlackConfig, item: DotOutboxItem): DotOutboxPolicy.Result {
    val source = item.file?.let(::File)?.takeIf { it.isFile } ?: return DotOutboxPolicy.Result.Failed(SlackError("archivo_perdido"))
    val target = when (val url = slack.uploadUrl(item.uploadName, source.length())) {
      is SlackApi.Result.Ok -> url.value
      is SlackApi.Result.Err -> return DotOutboxPolicy.Result.Failed(url.error)
    }
    slack.uploadBytes(target.url, source, item.mimeType ?: "application/octet-stream")?.let { return DotOutboxPolicy.Result.Failed(it) }
    val comment = item.text?.let { SlackText.escape(it).take(SlackText.MAX_CHARS) }
    return when (val done = slack.completeUpload(target.fileId, item.fileName ?: item.uploadName, config.channelId, comment, item.threadTs)) {
      is SlackApi.Result.Ok -> DotOutboxPolicy.Result.Sent("")
      // A doubtful completion is searched by the file's unique name before anything is uploaded again.
      is SlackApi.Result.Err -> DotOutboxPolicy.Result.Failed(done.error)
    }
  }

  /** Whether the doubtful part of [item] is in Slack (and its ts); null when Slack could not be read. */
  private fun find(slack: SlackApi, config: DotSlackConfig, item: DotOutboxItem): Pair<Boolean, String?>? {
    val from = item.createdAt - 60_000L
    if (item.file != null) {
      val files = (slack.files(config.channelId, config.myUserId, from) as? SlackApi.Result.Ok)?.value ?: return null
      return (files.any { it.name == item.uploadName }) to null
    }
    val page = when (val read = if (item.threadTs != null) slack.replies(config.channelId, item.threadTs, SlackText.ts(from))
      else slack.history(config.channelId, SlackText.ts(from), allMetadata = true)) {
      is SlackApi.Result.Ok -> read.value
      is SlackApi.Result.Err -> return null
    }
    val match = DotOutboxPolicy.findPart(item, page.messages)
    return (match != null) to match?.ts
  }

  /** Late: a request is kept in «Pedidos en espera» and the person is told; a reply goes to the log as undelivered. */
  private fun expire(app: Context, item: DotOutboxItem) {
    val name = AgentIdentity.name(app)
    val reason = "No se pudo mandar a $name" + (item.error?.let { ": " + SlackErrors.describe(SlackError(it)) } ?: ".")
    if (item.kind.request) {
      val audio = item.file?.let(::File)?.takeIf { it.isFile && item.mimeType?.startsWith("audio/") == true }
      runCatching { PendingRequestStore.of(app).add(audio, item.mimeType, item.text ?: item.fileName, reason) }
      notifyUndelivered(app, name, reason)
    } else if (item.kind == DotOutboxItem.Kind.ACK || item.kind == DotOutboxItem.Kind.ANSWER) {
      InstinctLog.enqueue(app, listOf(AckEntry(AckKind.ERROR, "", "no se pudo entregar por Slack en 24 h", informative = true)),
        item.logMessage.orEmpty())
    }
    update(app, item.id) { it.copy(state = DotOutboxItem.State.EXPIRED) }
  }

  private fun notifyUndelivered(app: Context, name: String, reason: String) {
    if (!InstinctProposalCenter.canNotify(app, InstinctProposalCenter.NOTICE_CHANNEL_ID)) return
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Insto · envíos al agente", NotificationManager.IMPORTANCE_DEFAULT)
      .apply { description = "Aviso cuando un pedido no pudo salir hacia el agente." })
    val notification = InstinctProposalCenter.builder(app, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_dialog_alert)
      .setContentTitle("No se pudo mandar a $name").setContentText("Quedó en «Pedidos en espera».")
      .setStyle(android.app.Notification.BigTextStyle().bigText("$reason Quedó en «Pedidos en espera»: no se manda solo."))
      .setAutoCancel(true).build()
    runCatching { manager.notify(NOTIFICATION_ID, notification) }
  }

  /** After a boot or an update: the job again, only if something waits. */
  fun rearm(context: Context) {
    if (runCatching { pending(context).isNotEmpty() }.getOrDefault(false)) schedule(context.applicationContext, 0)
  }

  /** «Pendientes 2 · el más viejo de las 10:31»: for the Centro de salud. Never content. */
  fun diagnosis(context: Context): Pair<Int, Long?> = pending(context).let { it.size to it.minOfOrNull(DotOutboxItem::createdAt) }

  private fun scheduleJob(context: Context, delayMillis: Long) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val job = JobInfo.Builder(JOB_ID, ComponentName(context, DotOutboxJobService::class.java))
      .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
      .setMinimumLatency(delayMillis.coerceAtLeast(0))
      .setBackoffCriteria(DotOutboxPolicy.BASE_BACKOFF, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
      .build()
    runCatching { scheduler.schedule(job) }
  }
}

/** Drains the outbox on its own thread. Not exported: only the system's JobScheduler binds it. */
class DotOutboxJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    com.example.BackgroundScope.executor.execute {
      val next = runCatching { DotOutbox.drain(applicationContext) }.getOrElse { DotOutboxPolicy.BASE_BACKOFF }
      jobFinished(params, false)
      // The next attempt is its own job, after its own wait (backoff or Slack's Retry-After).
      if (next != null) DotOutbox.schedule(applicationContext, next)
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = true
}
