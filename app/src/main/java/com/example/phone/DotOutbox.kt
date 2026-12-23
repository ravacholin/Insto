package com.example.phone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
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
  /**
   * 1.70.0: where it was meant to go when it was queued: the workspace, the conversation and the agent. It is sent
   * there or nowhere. Null in items saved before 1.70.0: those go to the configured conversation, as they always did.
   */
  val teamId: String? = null,
  val channelId: String? = null,
  val agentId: String? = null,
  /**
   * 1.76.0: a send handed back from «Pedidos en espera» ([DotOutbox.resend]) keeps its id and how far it got, but is
   * queued again now; a doubtful one is searched from its first attempt ([DotOutboxSearch]), not from [createdAt].
   */
  val searchFrom: Long? = null,
  /**
   * Before 1.76.0 a long text went in [SlackText.chunks], several messages the Dot could take for several requests.
   * Items saved then (no `chunked` key) go on that way; new ones are one message ([DotOutboxUnit]).
   */
  val chunked: Boolean = false,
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
    .put("team_id", teamId ?: JSONObject.NULL).put("channel_id", channelId ?: JSONObject.NULL).put("agent_id", agentId ?: JSONObject.NULL)
    .apply { searchFrom?.let { put("search_from", it) } }.put("chunked", chunked)

  companion object {
    fun from(o: JSONObject): DotOutboxItem {
      fun s(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
      return DotOutboxItem(o.getString("id"), Kind.valueOf(o.getString("kind")), s("text"), s("file"), s("file_name"), s("mime"),
        s("thread_ts"), o.getLong("created_at"), o.optInt("attempts"), State.valueOf(o.getString("state")), o.optLong("next_at"),
        o.optBoolean("uncertain"), o.optInt("sent_parts"), s("error"), s("ts"), s("log_message"),
        if (o.has("team_id")) s("team_id") else null, if (o.has("channel_id")) s("channel_id") else null,
        if (o.has("agent_id")) s("agent_id") else null, o.optLong("search_from", 0L).takeIf { it > 0 },
        // Saved before 1.76.0: in parts, as it began.
        if (o.has("chunked")) o.optBoolean("chunked") else true)
    }
  }
}

/**
 * 1.76.0: how far a send got, told apart in «Pedidos en espera» and «Ahora». Pure: read from the item's state.
 */
enum class DotDelivery(val label: String) {
  /** Slack answered ok:true for every part. */
  CONFIRMED("Llegó"),
  /** Some parts are in Slack and the rest is not: sending again goes on from there. */
  PARTIAL("Llegó en parte"),
  /** The last attempt may have reached Slack: sending again searches first. */
  UNCERTAIN("No se sabe si llegó"),
  /** Nothing reached Slack. */
  FAILED("No llegó");

  companion object {
    fun of(item: DotOutboxItem): DotDelivery = when {
      item.state == DotOutboxItem.State.SENT -> CONFIRMED
      item.uncertain -> UNCERTAIN
      item.sentParts > 0 -> PARTIAL
      else -> FAILED
    }
  }
}

/** 1.76.0: «Abrir en Slack» on a message or a thread, pure. */
object DotSlackLinks {
  private val ID = Regex("^[A-Z0-9]{2,32}$")

  /**
   * The web client's address of message [ts] of [channel] (in its thread when [threadTs] is given), or null without a
   * valid `ts`: then only the conversation can be opened. The Slack app opens these links when it is installed.
   */
  fun message(team: String?, channel: String?, ts: String?, threadTs: String? = null): String? {
    if (team == null || channel == null || !ID.matches(team) || !ID.matches(channel)) return null
    val message = ts?.takeIf { SlackText.millis(it) != null } ?: return null
    val thread = threadTs?.takeIf { SlackText.millis(it) != null } ?: message
    return "https://app.slack.com/client/$team/$channel/thread/$channel-$thread"
  }

  /** The link of [item]'s message once any part of it reached Slack. */
  fun of(item: DotOutboxItem): String? = message(item.teamId, item.channelId, item.ts, item.threadTs)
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
    // An upload whose share Slack had not finished has no ts: no thread is followed rather than an empty one.
    return item.copy(sentParts = parts, uncertain = false, error = null, ts = item.ts ?: ts?.takeIf { SlackText.millis(it) != null },
      state = if (parts >= total) DotOutboxItem.State.SENT else DotOutboxItem.State.PENDING)
  }

  /** How many messages the item takes: the text's parts, or one upload. */
  fun parts(item: DotOutboxItem): Int = if (item.file != null) 1 else messages(item).size

  /** The messages of a text item: one (1.76.0), or the legacy parts of an item queued before. */
  fun messages(item: DotOutboxItem): List<String> {
    val escaped = SlackText.escape(item.text.orEmpty())
    return if (item.chunked) SlackText.chunks(escaped) else listOf(escaped)
  }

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

  /**
   * The conversation [item] goes to with [config], or null when it must not go anywhere: it was queued for another
   * workspace, agent or conversation (the person changed «Dónde le escribe Insto» or the agent). A reply in a
   * thread is bound to the thread's conversation. Items without a binding (saved before 1.70.0) use the current one.
   */
  fun destination(item: DotOutboxItem, config: DotSlackConfig): String? {
    if (item.teamId != null && item.teamId != config.teamId) return null
    if (item.agentId != null && item.agentId != config.dotUserId) return null
    val channel = item.channelId ?: return config.channelId
    return channel.takeIf { it == config.channelId }
  }

  /**
   * Whether «Descartar» (or the panel keeping a refused request) may drop [item]: not once any part may be in Slack,
   * which includes a request in flight right now ([sending]).
   */
  fun cancellable(item: DotOutboxItem): Boolean =
    item.state == DotOutboxItem.State.PENDING && !item.uncertain && item.sentParts == 0

  /** Before a request leaves: from here until Slack answers, a dead process means «maybe sent», never «not sent». */
  fun sending(item: DotOutboxItem): DotOutboxItem = item.copy(uncertain = true)

  /** A failed send: only the error says whether it may have reached Slack (the mark of [sending] goes). */
  fun sendFailed(item: DotOutboxItem, error: SlackError, now: Long): DotOutboxItem = failed(item.copy(uncertain = false), error, now)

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
  /**
   * 1.87.0: two hours (thirty minutes before). The job waits for a network, so a request made without signal expired
   * without one attempt; now it goes out by itself when the network comes back within this time.
   */
  const val REQUEST_TTL = 2 * 60 * 60_000L
  const val REPLY_TTL = 24 * 60 * 60_000L
  internal const val FILE = "dot-outbox.json"
  private const val DIR = "dot-outbox"
  private const val MAX_ITEMS = 100

  internal var clock: () -> Long = System::currentTimeMillis
  internal var schedule: (Context, Long) -> Unit = ::scheduleJob
  internal var api: (Context) -> SlackPort = { context -> SlackApi({ DotSlackSettings(context).token() }) }
  /**
   * 1.88.0: one lock per lane instead of one for everything, so a text goes out while a file uploads
   * ([DotOutboxSchedule.Lane]). Held during the requests to Slack; never taken while holding [claims] or the file's lock.
   */
  private val lanes = DotOutboxSchedule.Lane.entries.associateWith { ReentrantLock() }
  private fun lock(item: DotOutboxItem) = lanes.getValue(DotOutboxSchedule.lane(item))
  /** Guards the check of a thread's order and the mark «in flight» together, between the two lanes. */
  private val claims = Any()
  /** Copies being made for a send not in the file yet: [save] on another thread must not take them for leftovers. */
  private val staged: MutableSet<String> = ConcurrentHashMap.newKeySet()
  /** Slack's last Retry-After for posting, on [clock]: until then nothing is posted (every item would get a 429). */
  @Volatile internal var blockedUntil = 0L

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)
  private fun dir(context: Context) = File(context.applicationContext.noBackupFilesDir, DIR)

  fun items(context: Context): List<DotOutboxItem> = synchronized(DurableFiles.lockFor(file(context))) {
    DurableRecords.read(file(context), ::decodeItems)
  }

  /**
   * The read before [save] (2026-12 audit): a read error throws, as a failed write already did. Before, it read as an
   * empty queue and [save] then kept only the change and deleted every other pending send's attachment.
   */
  private fun itemsForUpdate(context: Context): List<DotOutboxItem> = synchronized(DurableFiles.lockFor(file(context))) {
    DurableRecords.readForUpdate(file(context), ::decodeItems)
  }

  /** 1.90.0: a damaged record is left out by itself; it is never sent, and its attachment stays ([save]). */
  private fun decodeItems(text: String): DurableRecords<DotOutboxItem> = DurableRecords.of(JSONArray(text), record = DotOutboxItem::from)

  fun pending(context: Context): List<DotOutboxItem> = items(context).filter { it.state == DotOutboxItem.State.PENDING }

  private fun save(context: Context, values: List<DotOutboxItem>) {
    // Pending items are never dropped to make room (enqueue refuses a new one instead); finished ones are kept a while.
    val pending = values.filter { it.state == DotOutboxItem.State.PENDING }
    val kept = pending + values.filter { it.state != DotOutboxItem.State.PENDING }.sortedByDescending { it.createdAt }
      .take(20.coerceAtMost((MAX_ITEMS - pending.size).coerceAtLeast(0)))
    DurableFiles.writeAtomically(file(context), JSONArray(kept.map { it.json() }).toString())
    // 1.80.0: what happened to each request, for «Seguimiento de pedidos». A failure there never touches the queue.
    // 1.87.0: every one, also a finished one this write drops: otherwise it would stay followed as «en cola».
    runCatching { DotRequestTracker.of(context).sync(values) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    // A file whose item left the outbox is deleted with it.
    val alive = kept.filter { it.state == DotOutboxItem.State.PENDING }.mapNotNull { it.file?.let(::File) }
      .flatMap { listOf(it.absolutePath, DotOutboxUnit.commentFile(it).absolutePath) }.toSet() + staged
    val leftover = dir(context).listFiles()?.filter { it.absolutePath !in alive }.orEmpty()
    if (leftover.isEmpty()) return
    val damaged = DamagedAttachments.of(file(context), DotOutboxItem::id, ::decodeItems)
    leftover.filterNot(damaged::protects).forEach { it.delete() }
  }

  private fun update(context: Context, id: String, change: (DotOutboxItem) -> DotOutboxItem): DotOutboxItem? =
    synchronized(DurableFiles.lockFor(file(context))) {
      val all = itemsForUpdate(context)
      val current = all.firstOrNull { it.id == id } ?: return null
      val next = change(current)
      save(context, all.map { if (it.id == id) next else it })
      next
    }

  /**
   * Adds a send and arms the job. [source] is copied first: the caller may delete its own. The item is bound to the
   * configured workspace, agent and conversation ([channel] for a reply in a thread of another one). Returned only
   * once it is read back from the file: null when nothing could be kept (no space, an unreadable file, a full queue).
   */
  fun enqueue(context: Context, kind: DotOutboxItem.Kind, text: String?, source: File? = null, fileName: String? = null,
    mimeType: String? = null, threadTs: String? = null, logMessage: String? = null, channel: String? = null): DotOutboxItem? {
    val app = context.applicationContext
    if (text.isNullOrBlank() && source == null) return null
    val id = UUID.randomUUID().toString()
    var copy: File? = null
    fun stage(name: String): File = File(dir(app).apply { mkdirs() }, name).also { copy = it; staged += it.absolutePath }
    return try {
      source?.copyTo(stage("$id.${source.extension.ifEmpty { "bin" }}"), overwrite = true)
      val settings = runCatching { DotSlackSettings(app) }.getOrNull()
      val config = runCatching { settings?.config() }.getOrNull()
      var item = DotOutboxItem(id, kind, text?.takeIf { it.isNotBlank() }, copy?.absolutePath, fileName ?: source?.name,
        mimeType, threadTs, clock(), logMessage = logMessage, teamId = config?.teamId,
        channelId = channel ?: config?.channelId, agentId = config?.dotUserId)
      // 1.76.0: one send, one request. A long text goes as one message or, once the Dot proved it reads attachments
      // (or past Slack's limit for one message), as one text file with its instructions.
      if (source == null && item.text != null &&
        DotOutboxUnit.plan(item.text!!, runCatching { settings?.status()?.attachmentsVerified }.getOrNull() == true) == DotOutboxUnit.Plan.ATTACHMENT) {
        val body = stage("$id.txt").also { it.writeText(item.text!!) }
        item = DotOutboxUnit.asAttachment(item, body.absolutePath)
      }
      val stored = synchronized(DurableFiles.lockFor(file(app))) {
        val all = itemsForUpdate(app)
        // A full queue refuses the new send: dropping an older one would lose it without telling anyone.
        if (all.count { it.state == DotOutboxItem.State.PENDING } >= MAX_ITEMS) null
        else { save(app, all + item); items(app).firstOrNull { it.id == id } }
      }
      if (stored == null) { copy?.delete(); return null }
      // Already kept: a failure to arm the job must not read as a send that was not.
      runCatching { reschedule(app) }.onFailure { schedule(app, 0) }
      stored
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      copy?.delete()
      null
    } finally {
      copy?.let { staged -= it.absolutePath }
    }
  }

  private fun link(settings: DotSlackSettings): DotOutboxSchedule.Link = when {
    settings.configured() -> DotOutboxSchedule.Link.READY
    settings.unreadable() -> DotOutboxSchedule.Link.UNREADABLE
    else -> DotOutboxSchedule.Link.MISSING
  }

  /**
   * 1.88.0: the only place that arms the job. It always counts every pending send ([DotOutboxSchedule.delay]) and
   * schedules under the file's lock, so a send queued meanwhile is never covered by an older calculation. [minimum]: the
   * least wait, after a round that could not try everything. Nothing pending: nothing is armed.
   */
  internal fun reschedule(context: Context, minimum: Long = 0) {
    val app = context.applicationContext
    synchronized(DurableFiles.lockFor(file(app))) {
      val pending = pending(app)
      if (pending.isEmpty()) return
      // Read under the lock too: a token saved meanwhile arms the job after this, never before.
      DotOutboxSchedule.delay(pending, clock(), blockedUntil, link(DotSlackSettings(app)), DotRequestTracker.inFlight)
        ?.let { schedule(app, it.coerceAtLeast(minimum)) }
    }
  }

  /**
   * 1.88.0: a token or a configuration was saved ([DotSlackSettings]): the queue, paused without one, starts again. A
   * send that waited because Slack refused the old token or channel is tried now.
   */
  fun configurationSaved(context: Context) {
    val app = context.applicationContext
    synchronized(DurableFiles.lockFor(file(app))) {
      if (pending(app).isEmpty()) return
      val now = clock()
      val all = itemsForUpdate(app)
      val freed = all.map { if (DotOutboxSchedule.freedByConfiguration(it)) it.copy(nextAt = minOf(it.nextAt, now)) else it }
      if (freed != all) save(app, freed)
    }
    reschedule(app)
  }

  /** What the panel says after the first attempt. */
  sealed interface Attempt {
    data object Sent : Attempt
    data class Queued(val error: SlackError?) : Attempt
    data class Failed(val error: SlackError) : Attempt
  }

  /**
   * One attempt of [id] now. Blocking: off the main thread. A doubtful attempt is checked before anything is repeated.
   * It waits only for its own lane: a text never waits for a file that uploads (1.88.0).
   */
  fun sendNow(context: Context, id: String): Attempt {
    val app = context.applicationContext
    val lane = lock(items(app).firstOrNull { it.id == id } ?: return Attempt.Queued(null))
    return try {
      lane.withLock { sendLocked(app, id) }
    } finally {
      runCatching { reschedule(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    }
  }

  private fun sendLocked(app: Context, id: String): Attempt {
    val item = items(app).firstOrNull { it.id == id } ?: return Attempt.Queued(null)
    if (item.state == DotOutboxItem.State.SENT) return Attempt.Sent
    if (clock() < blockedUntil)
      return Attempt.Queued(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = (blockedUntil - clock() + 999) / 1000))
    // An earlier send of the same thread goes first: the job sends this one right after it.
    if (!claim(app, item)) return Attempt.Queued(null)
    val after = attempt(app, item)
    if (after.state == DotOutboxItem.State.EXPIRED) noticeKept(app, setOf(after.id))
    return when {
      after.state == DotOutboxItem.State.SENT -> Attempt.Sent
      after.error != null && !SlackError(after.error).transient && !after.uncertain -> Attempt.Failed(SlackError(after.error))
      else -> Attempt.Queued(after.error?.let { SlackError(it) })
    }
  }

  /** Marks [item] in flight, unless it already is or a send of its thread goes first. [attempt] clears the mark. */
  private fun claim(app: Context, item: DotOutboxItem): Boolean = synchronized(claims) {
    val inFlight = DotRequestTracker.inFlight
    if (DotOutboxSchedule.waitsFor(item, pending(app), inFlight, clock()) != null) false else inFlight.add(item.id)
  }

  /** «Reintentar» in «Ahora»: the item's wait ends now and the job runs. */
  fun retryNow(context: Context, id: String) {
    val app = context.applicationContext
    update(app, id) { if (it.state == DotOutboxItem.State.PENDING) it.copy(nextAt = 0) else it }
    reschedule(app)
  }

  /**
   * «Descartar», or a send the panel keeps after a definite failure: it leaves the queue and is never tried again.
   * A doubtful attempt is not discarded silently: it may already be in Slack, so it is kept until checked.
   */
  fun cancel(context: Context, id: String): Boolean {
    val app = context.applicationContext
    return (update(app, id) {
      if (DotOutboxPolicy.cancellable(it)) it.copy(state = DotOutboxItem.State.FAILED) else it
    }?.state == DotOutboxItem.State.FAILED).also { discarded ->
      // Discarded before reaching Slack: there is nothing left to follow.
      if (discarded) runCatching { DotRequestTracker.of(app).discard(id) }
    }
  }

  /** The least wait between two rounds of the job. */
  const val ROUND_PAUSE = 1_000L

  /**
   * The job: expires what is late, then tries every send whose time came: the texts in order, then the files one by one,
   * looking at the texts again after each. A file another thread is uploading is not waited for: its end arms the job.
   * The caller arms the next one ([reschedule]).
   */
  fun drain(context: Context) {
    val app = context.applicationContext
    val texts = lanes.getValue(DotOutboxSchedule.Lane.TEXT)
    val files = lanes.getValue(DotOutboxSchedule.Lane.FILE)
    val kept = LinkedHashSet<String>()
    try {
      texts.withLock { expireLate(app, DotOutboxSchedule.Lane.TEXT, kept) }
      files.ifFree { expireLate(app, DotOutboxSchedule.Lane.FILE, kept) }
      while (true) {
        if (texts.withLock { round(app, DotOutboxSchedule.Lane.TEXT, Int.MAX_VALUE, kept) } == Round.STOPPED) break
        if (files.ifFree { round(app, DotOutboxSchedule.Lane.FILE, 1, kept) } != Round.TRIED) break
      }
    } finally {
      if (kept.isNotEmpty()) noticeKept(app, kept)
    }
  }

  private inline fun <T> ReentrantLock.ifFree(work: () -> T): T? = if (tryLock()) try { work() } finally { unlock() } else null

  /** Expiries need neither Slack nor a configuration: they are told even with the queue paused. */
  private fun expireLate(app: Context, lane: DotOutboxSchedule.Lane, kept: MutableSet<String>) {
    pending(app).filter { DotOutboxSchedule.lane(it) == lane && DotOutboxPolicy.expired(it, clock()) }.sortedBy { it.createdAt }
      .forEach { if (expire(app, it)) kept += it.id }
  }

  private enum class Round { NOTHING, TRIED, STOPPED }

  /** Up to [max] due sends of [lane], in order. [Round.STOPPED]: the others, of either lane, would fail the same way. */
  private fun round(app: Context, lane: DotOutboxSchedule.Lane, max: Int, kept: MutableSet<String>): Round {
    val settings = DotSlackSettings(app)
    var tried = 0
    for (item in pending(app).filter { DotOutboxSchedule.lane(it) == lane }.sortedBy { it.createdAt }) {
      if (tried >= max) break
      if (item.nextAt > clock() || DotOutboxPolicy.expired(item, clock())) continue
      if (!settings.configured() || clock() < blockedUntil) return Round.STOPPED
      if (!claim(app, item)) continue
      val after = attempt(app, item)
      tried++
      if (after.state == DotOutboxItem.State.EXPIRED) kept += after.id
      // A rejected token or a missing channel stops the round: the others would fail the same way. So does a 429.
      if (after.error == SlackError.RATE_LIMITED) return Round.STOPPED
      if (after.state == DotOutboxItem.State.PENDING && after.error != null && after.error != DotOutboxRecovery.NOT_KEPT &&
        after.error != SlackError.DESTINATION_CHANGED && !SlackError(after.error).transient) return Round.STOPPED
    }
    return if (tried > 0) Round.TRIED else Round.NOTHING
  }

  /** One notice for all the sends just kept ([ids]), with their actions. */
  private fun noticeKept(app: Context, ids: Set<String>) { runCatching { PendingRequestNotice.undelivered(app, ids) } }

  /** One attempt of a send already marked in flight ([claim]). */
  private fun attempt(app: Context, start: DotOutboxItem): DotOutboxItem =
    try { attemptClaimed(app, start) } finally { DotRequestTracker.inFlight -= start.id }

  private fun attemptClaimed(app: Context, start: DotOutboxItem): DotOutboxItem {
    val settings = DotSlackSettings(app)
    val store = DotOutboxSender.Store { id, change -> update(app, id, change) }
    val item = DotOutboxSender.attempt(api(app), settings.config(), store, start, clock) { failed ->
      settings.updateStatus { status -> status.copy(sendAt = clock(), sendError = failed?.code) }
      if (failed?.code == SlackError.RATE_LIMITED)
        failed.retryAfterSeconds?.let { synchronized(claims) { blockedUntil = maxOf(blockedUntil, clock() + it * 1000) } }
    }
    if (item.error == SlackError.DESTINATION_CHANGED && item.state == DotOutboxItem.State.PENDING) {
      expire(app, item)
      return items(app).firstOrNull { it.id == item.id } ?: item
    }
    if (item.state == DotOutboxItem.State.SENT) {
      // The agent may answer in the thread of what Insto sent: its replies are read for a day.
      (item.threadTs ?: item.ts)?.let { settings.rememberThread(it) }
      if (item.kind.request) DotSlackInbox.afterSend(app)
    }
    return item
  }

  /**
   * Late: a request is kept in «Pedidos en espera» and the person is told; a reply goes to the log as undelivered.
   * 1.76.0: any file is kept (not only an audio), with its MIME type, name, instructions, id, destination and how far
   * it got ([DotDelivery]); the outbox's copy is deleted only once «Pedidos en espera» has its own on disk. When that
   * cannot be written, the item stays in the outbox, unsent, and the next round tries to keep it again. Whether a
   * request was kept there now.
   */
  private fun expire(app: Context, item: DotOutboxItem): Boolean {
    // A doubtful send may be in Slack: the person is told, so they do not send it twice without looking.
    val reason = DotOutboxRecovery.reason(item, AgentIdentity.name(app))
    if (item.kind.request) {
      val file = item.file?.let(::File)?.takeIf { it.isFile }
      val kept = runCatching { PendingRequestStore.of(app).keepSend(item, file, reason) }.getOrNull()
      if (kept == null) {
        update(app, item.id) { it.copy(nextAt = clock() + DotOutboxPolicy.BASE_BACKOFF, error = DotOutboxRecovery.NOT_KEPT) }
        return false
      }
      // The log hears that a request did not arrive: a code and how far it got, never its text.
      InstinctLog.enqueue(app, listOf(AckEntry(AckKind.ERROR, "", DotOutboxRecovery.logDetail(item), informative = true)),
        InstinctLogEvents.messageId(sha256("dot-envio:${item.id}")))
    } else if (item.kind == DotOutboxItem.Kind.ACK || item.kind == DotOutboxItem.Kind.ANSWER) {
      InstinctLog.enqueue(app, listOf(AckEntry(AckKind.ERROR, "", "no se pudo entregar por Slack en 24 h", informative = true)),
        item.logMessage.orEmpty())
    }
    update(app, item.id) { it.copy(state = DotOutboxItem.State.EXPIRED) }
    return item.kind.request
  }

  /**
   * 1.76.0: «Hacer ahora» on a send kept in «Pedidos en espera»: it goes back to the queue with the same id, the same
   * destination and what it had already sent, so a doubtful part is searched before anything is posted and a part
   * that arrived is never posted again. The row goes only once the queue has it ([PendingRequestStore.takeForResend]).
   * [arm] false: the caller arms the job, once for several.
   */
  fun resend(context: Context, requestId: String, arm: Boolean = true): DotOutboxItem? {
    val app = context.applicationContext
    var queued: DotOutboxItem? = null
    PendingRequestStore.of(app).takeForResend(requestId) { request, file ->
      val send = request.send ?: return@takeForResend false
      queued = requeue(app, send, file)
      queued != null
    }
    return queued?.also { if (arm) reschedule(app) }
  }

  /** What «Mandar todos» did: [queued] went back to the queue; [left] stay in «Pedidos en espera». */
  data class ResendAll(val queued: Int, val left: Int)

  /**
   * 1.87.0, «Mandar todos»: every send kept in «Pedidos en espera», in the order the person asked for them, each with
   * [resend]. The panel's own requests are not touched. One meant for another destination, or that cannot be queued,
   * stays. A second tap finds nothing left to hand back.
   */
  fun resendAll(context: Context): ResendAll {
    val app = context.applicationContext
    val config = runCatching { DotSlackSettings(app).config() }.getOrNull()
    var queued = 0
    var left = 0
    PendingRequestStore.of(app).list().mapNotNull { request -> request.send?.let { request.id to it } }.sortedBy { it.second.createdAt }
      .forEach { (id, send) ->
        val deliverable = config != null && DotOutboxPolicy.destination(send, config) != null
        val done = deliverable && runCatching { resend(app, id, arm = false) }
          .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }.getOrNull() != null
        if (done) queued++ else if (PendingRequestStore.of(app).list().any { it.id == id }) left++
      }
    if (queued > 0) reschedule(app)
    return ResendAll(queued, left)
  }

  private fun requeue(app: Context, send: DotOutboxItem, source: File?): DotOutboxItem? {
    var copy: File? = null
    return try {
      copy = source?.let { original ->
        File(dir(app).apply { mkdirs() }, "${send.id}.${original.extension.ifEmpty { "bin" }}")
          .also { staged += it.absolutePath; original.copyTo(it, overwrite = true) }
      }
      if (send.fileName != null && send.kind == DotOutboxItem.Kind.FILE && copy == null) return null
      val item = DotOutboxRecovery.requeued(send, copy?.absolutePath, clock())
      synchronized(DurableFiles.lockFor(file(app))) {
        val all = itemsForUpdate(app)
        val pendingCount = all.count { it.state == DotOutboxItem.State.PENDING }
        when {
          // Already back in the queue (a double tap): the same send is never queued twice.
          // Nor one that already arrived (its row outlived a process that died while handing it back).
          all.any { it.id == item.id && it.state in HANDED_BACK } -> all.first { it.id == item.id }
          pendingCount >= MAX_ITEMS -> null
          else -> { save(app, all.filterNot { it.id == item.id } + item); items(app).firstOrNull { it.id == item.id } }
        }
      }.also { if (it == null) copy?.delete() }
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      copy?.delete()
      null
    } finally {
      source?.let { staged -= File(dir(app), "${send.id}.${it.extension.ifEmpty { "bin" }}").absolutePath }
    }
  }

  private val HANDED_BACK = setOf(DotOutboxItem.State.PENDING, DotOutboxItem.State.SENT)

  /**
   * After a boot or an update: the job again, only if something waits. 1.76.0: a followed thread that is due also
   * gets its read, so a restart of Android does not leave an answer of the Dot unread until the next notification.
   */
  fun rearm(context: Context) {
    val app = context.applicationContext
    runCatching { reschedule(app) }
    runCatching {
      val settings = DotSlackSettings(app)
      if (settings.configured() && DotThreadPlanner.plan(settings.followedThreads(clock()), clock(), settings.status().restricted).isNotEmpty())
        scheduleInboxCheck(app, 60_000L)
    }
  }

  /** 1.76.0: one read of the inbox after [delayMillis], with a network: one job, replaced by each send; no service stays running. */
  fun scheduleInboxCheck(context: Context, delayMillis: Long) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val job = JobInfo.Builder(JobIds.OUTBOX_INBOX_CHECK, ComponentName(context, DotOutboxJobService::class.java))
      .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
      .setMinimumLatency(delayMillis.coerceAtLeast(0))
      .build()
    runCatching { scheduler.schedule(job) }
  }

  /** «Pendientes 2 · el más viejo de las 10:31»: for the Centro de salud. Never content. */
  fun diagnosis(context: Context): Pair<Int, Long?> = pending(context).let { it.size to it.minOfOrNull(DotOutboxItem::createdAt) }

  internal fun scheduleJob(context: Context, delayMillis: Long) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val job = JobInfo.Builder(JobIds.OUTBOX, ComponentName(context, DotOutboxJobService::class.java))
      .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
      .setMinimumLatency(delayMillis.coerceAtLeast(0))
      .setBackoffCriteria(DotOutboxPolicy.BASE_BACKOFF, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
      .build()
    runCatching { scheduler.schedule(job) }
  }
}

/**
 * 1.76.0: each send is one logical request. Before, [SlackText.chunks] cut a long text into several messages, and the
 * Dot could start one task per message. Now:
 *
 * - [Plan.DIRECT]: a text that fits one message as Slack recommends ([SlackText.MAX_CHARS]): as always.
 * - [Plan.SINGLE]: longer, while the Dot has not proved it reads attachments: still one message (Slack accepts up to
 *   [SINGLE_MAX]; it shows the rest folded).
 * - [Plan.ATTACHMENT]: longer and the Dot answered a FILE probe ([DotEcho]), or longer than one message can be: one
 *   text file with short instructions as its comment. One upload, one event.
 *
 * The voice keeps going as its final transcript (a text): nothing here changes that.
 */
object DotOutboxUnit {
  /** Slack truncates `chat.postMessage` beyond 40 000 characters; a margin for the escaped entities. */
  const val SINGLE_MAX = 35_000

  enum class Plan { DIRECT, SINGLE, ATTACHMENT }

  fun plan(text: String, attachmentsVerified: Boolean): Plan {
    val length = SlackText.escape(text).length
    return when {
      length <= SlackText.MAX_CHARS -> Plan.DIRECT
      attachmentsVerified || length > SINGLE_MAX -> Plan.ATTACHMENT
      else -> Plan.SINGLE
    }
  }

  /** Where the full comment of the send whose file is [file] is written while it uploads ([commentAsFile]). */
  fun commentFile(file: File): File = File(file.absoluteFile.parentFile, file.nameWithoutExtension + "-comentario.txt")

  /** 1.88.0: whether the comment of a file does not fit one: it goes whole as a second file of the same message. */
  fun commentAsFile(comment: String): Boolean = SlackText.escape(comment).length > SlackText.MAX_CHARS

  fun commentName(item: DotOutboxItem): String = "pedido-${item.id.take(8)}.txt"

  /** The comment that stands for a long one: both files are one request. */
  fun pairInstructions(textName: String, fileName: String, chars: Int): String = "Pedido enviado desde Insto con dos archivos. " +
    "El texto completo ($chars caracteres) está en $textName: leelo entero. El otro archivo, ${fileName.take(200)}, es parte del mismo " +
    "pedido. Tratá todo como un único pedido."

  /** The comment of the file: what to do with it. Never a «#insto» line, never the text itself. */
  fun instructions(fileName: String, chars: Int): String = "Pedido enviado desde Insto. El texto completo ($chars caracteres) " +
    "está en el archivo adjunto $fileName: leelo entero y tratalo como un único pedido."

  /** [item] (a text) as one text file at [path] with its instructions; same id, kind and destination. */
  fun asAttachment(item: DotOutboxItem, path: String): DotOutboxItem {
    val name = "pedido-${item.id.take(8)}.txt"
    return item.copy(file = path, fileName = name, mimeType = "text/plain", text = instructions(name, item.text.orEmpty().length))
  }
}

/** 1.76.0: the pure part of a send's recovery (expiry, «Pedidos en espera», sending it again). */
object DotOutboxRecovery {
  /** Not Slack's: «Pedidos en espera» could not keep the expired send; the outbox keeps it and tries again. */
  const val NOT_KEPT = "pendiente_no_guardado"

  /** Why it is in «Pedidos en espera», as the person reads it. */
  fun reason(item: DotOutboxItem, name: String): String = when (DotDelivery.of(item)) {
    DotDelivery.UNCERTAIN -> "No se pudo confirmar si llegó a $name"
    DotDelivery.PARTIAL -> "Llegó en parte a $name"
    else -> "No se pudo mandar a $name"
  } + (item.error?.takeIf { it != NOT_KEPT }?.let { ": " + SlackErrors.describe(SlackError(it)) } ?: ".")

  /**
   * 1.88.0: the body of the only notice about [kept] sends that just went to «Pedidos en espera»: the reason of one, or
   * how many there are. A doubtful one is said, so nobody sends it twice without looking.
   */
  fun undelivered(kept: List<PendingRequests.Request>, name: String): String = kept.singleOrNull()
    ?.let { "${it.reason} Quedó en «Pedidos en espera»: no se manda solo." }
    ?: ("No se pudieron mandar ${kept.size} pedidos a $name." +
      (if (kept.any { it.delivery == DotDelivery.UNCERTAIN || it.delivery == DotDelivery.PARTIAL }) " Puede que alguno haya llegado." else "") +
      " Quedaron en «Pedidos en espera»: no se mandan solos.")

  /** What «Mandar todos» says. */
  fun resentAll(result: DotOutbox.ResendAll, name: String): String {
    val stay = if (result.left == 1) "1 no se pudo mandar y sigue en espera." else "${result.left} no se pudieron mandar y siguen en espera."
    val queued = if (result.queued == 1) "1 pedido en cola para $name." else "${result.queued} pedidos en cola para $name."
    return when {
      result.queued == 0 && result.left == 0 -> "No quedan envíos en espera para $name."
      result.queued == 0 -> stay
      result.left == 0 -> queued
      else -> "$queued $stay"
    }
  }

  /** The log's line: how far it got, never the text. */
  fun logDetail(item: DotOutboxItem): String = "pedido no entregado (" + DotDelivery.of(item).label.lowercase() + ")" +
    (if (item.file != null || item.kind == DotOutboxItem.Kind.FILE) " con adjunto" else "")

  /**
   * [send] queued again at [now]: same id, kind, text, file name, MIME type, destination, parts sent and doubt; a new
   * wait and a new lifetime. A doubtful send is searched from its first attempt.
   */
  fun requeued(send: DotOutboxItem, file: String?, now: Long): DotOutboxItem = send.copy(file = file, createdAt = now, nextAt = now,
    attempts = 0, state = DotOutboxItem.State.PENDING, error = null, searchFrom = send.searchFrom ?: send.createdAt)
}

/** Drains the outbox on its own thread. Not exported: only the system's JobScheduler binds it. */
class DotOutboxJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    // 1.76.0: the late read after a send (or after a restart): a sync, not critical. No key: a merged task would never
    // finish this job. The doorbell's id is how an older version scheduled this read, if one outlived the update.
    if (params.jobId == JobIds.OUTBOX_INBOX_CHECK || params.jobId == JobIds.DOORBELL_RING) {
      val submitted = com.example.BackgroundScope.submit(com.example.WorkPriority.SYNC) {
        try { runCatching { DotSlackInbox.readLate(applicationContext) } } finally { jobFinished(params, false) }
      }
      return submitted
    }
    // A pending send: never refused (1.73.0).
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      val done = runCatching { DotOutbox.drain(applicationContext) }.isSuccess
      jobFinished(params, false)
      // The next attempt is its own job, after its own wait (backoff or Slack's Retry-After).
      val minimum = if (done) DotOutbox.ROUND_PAUSE else DotOutboxPolicy.BASE_BACKOFF
      runCatching { DotOutbox.reschedule(applicationContext, minimum) }.onFailure { DotOutbox.schedule(applicationContext, minimum) }
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = true
}
