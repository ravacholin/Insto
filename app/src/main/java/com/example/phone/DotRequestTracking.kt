package com.example.phone

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * One request to the agent followed from Insto (1.80.0, docs/DOT-SLACK.md «Seguimiento de pedidos»). Its [id] is the
 * operation id of the send in [DotOutbox] (the same one Slack's metadata carries), so a retry keeps it. Only what was
 * verified is kept: how far the outbox got, the `ts`, thread, workspace and channel Slack returned, and when the agent
 * (by its id, never its name) first answered in that request's own thread. Never Slack's text, never a token.
 */
data class DotTrackedRequest(
  val id: String,
  /** What the person asked, shortened: local only (no backup, never exported nor logged). */
  val title: String,
  val createdAt: Long,
  val outbox: DotOutboxItem.State = DotOutboxItem.State.PENDING,
  val uncertain: Boolean = false,
  val attempts: Int = 0,
  val error: String? = null,
  val sentAt: Long? = null,
  val ts: String? = null,
  val threadTs: String? = null,
  val teamId: String? = null,
  val channelId: String? = null,
  val replyAt: Long? = null,
  val replyTs: String? = null,
  /** The last time Insto read this request's thread to the end. */
  val checkedAt: Long? = null,
  val archived: Boolean = false,
) {
  /** The thread a reply to this request is in: its own, or the one it was sent in. */
  val thread: String? get() = threadTs ?: ts

  fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("created_at", createdAt)
    .put("outbox", outbox.name).put("uncertain", uncertain).put("attempts", attempts).put("error", error ?: JSONObject.NULL)
    .put("sent_at", sentAt ?: JSONObject.NULL).put("ts", ts ?: JSONObject.NULL).put("thread_ts", threadTs ?: JSONObject.NULL)
    .put("team_id", teamId ?: JSONObject.NULL).put("channel_id", channelId ?: JSONObject.NULL)
    .put("reply_at", replyAt ?: JSONObject.NULL).put("reply_ts", replyTs ?: JSONObject.NULL)
    .put("checked_at", checkedAt ?: JSONObject.NULL).put("archived", archived)

  companion object {
    fun from(o: JSONObject): DotTrackedRequest {
      fun s(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
      fun l(key: String) = if (o.isNull(key)) null else o.optLong(key)
      return DotTrackedRequest(o.getString("id"), o.optString("title"), o.getLong("created_at"),
        DotOutboxItem.State.valueOf(o.getString("outbox")), o.optBoolean("uncertain"), o.optInt("attempts"), s("error"),
        l("sent_at"), s("ts"), s("thread_ts"), s("team_id"), s("channel_id"), l("reply_at"), s("reply_ts"), l("checked_at"),
        o.optBoolean("archived"))
    }
  }
}

/**
 * The state of a followed request, only from evidence. «Respuesta detectada» says that the agent wrote in the request's
 * thread, not that the task was done; nothing here says «trabajando», «leído» or «completado». «Preparado, sin
 * enviar» is the panel's own card («¿Se lo mando a…?»): nothing is followed before it is saved in the outbox.
 */
enum class DotTrackState(val label: String) {
  QUEUED("Guardado en cola"),
  SENDING("Enviando"),
  /** Slack accepted it, and its thread cannot be read now (reading off, or older than a day). */
  DELIVERED("Entregado a Slack"),
  /** Slack accepted it and its thread is read: no answer of the agent there yet. */
  AWAITING_REPLY("Pendiente de respuesta"),
  REPLIED("Respuesta detectada"),
  FAILED("Error de entrega"),
  UNCERTAIN("Entrega incierta"),
}

/** The tracking's decisions, pure. */
object DotTracking {
  const val DEFAULT_DELAY_MINUTES = 10
  val DELAY_CHOICES = listOf(5, 10, 30)
  /** Followed requests are kept this long, then dropped with their local record. */
  const val RETENTION_MILLIS = 7 * 24 * 60 * 60_000L
  const val MAX_ENTRIES = 30
  /** A sent request's thread is read for a day ([DotThreadPlanner]); past it no answer can be verified. */
  const val THREAD_WINDOW_MILLIS = 24 * 60 * 60_000L
  private const val TITLE = 80

  enum class Action { OPEN_SLACK, REFRESH, RETRY, REVIEW, DISCARD, ARCHIVE }

  fun title(item: DotOutboxItem): String =
    (item.text?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim() ?: item.fileName ?: "Archivo").take(TITLE)

  /** [item] as the outbox holds it now, over what was followed of it (its reply and checks stay). */
  fun merge(previous: DotTrackedRequest?, item: DotOutboxItem, now: Long): DotTrackedRequest {
    val base = previous ?: DotTrackedRequest(item.id, title(item), item.createdAt)
    return base.copy(outbox = item.state, uncertain = item.uncertain, attempts = item.attempts, error = item.error,
      sentAt = base.sentAt ?: now.takeIf { item.state == DotOutboxItem.State.SENT },
      ts = item.ts ?: base.ts, threadTs = item.threadTs ?: base.threadTs, teamId = item.teamId ?: base.teamId,
      channelId = item.channelId ?: base.channelId)
  }

  /**
   * [inFlight]: the outbox is talking to Slack about it right now. [readingReplies]: the agent's thread replies are
   * read («Recibir órdenes» on and Slack configured).
   */
  fun state(entry: DotTrackedRequest, now: Long, inFlight: Boolean, readingReplies: Boolean): DotTrackState = when (entry.outbox) {
    DotOutboxItem.State.PENDING -> when {
      inFlight -> DotTrackState.SENDING
      entry.uncertain -> DotTrackState.UNCERTAIN
      else -> DotTrackState.QUEUED
    }
    DotOutboxItem.State.SENT -> when {
      entry.replyAt != null -> DotTrackState.REPLIED
      readingReplies && entry.thread != null && entry.sentAt != null && now - entry.sentAt < THREAD_WINDOW_MILLIS ->
        DotTrackState.AWAITING_REPLY
      else -> DotTrackState.DELIVERED
    }
    // Expired or failed: whether it may be in Slack decides between an error and an uncertain delivery.
    DotOutboxItem.State.EXPIRED, DotOutboxItem.State.FAILED ->
      if (entry.uncertain) DotTrackState.UNCERTAIN else DotTrackState.FAILED
  }

  /** Delivered without a verified answer for longer than [delayMillis]: a discreet note, never a guess about why. */
  fun delayed(entry: DotTrackedRequest, state: DotTrackState, now: Long, delayMillis: Long): Boolean =
    (state == DotTrackState.AWAITING_REPLY || state == DotTrackState.DELIVERED) &&
      entry.sentAt != null && now - entry.sentAt >= delayMillis

  /** The card's lines, in order: what is verified and when. */
  fun lines(entry: DotTrackedRequest, state: DotTrackState, now: Long, delayMillis: Long, time: (Long) -> String): List<String> {
    val lines = mutableListOf("Guardado localmente.")
    when (state) {
      DotTrackState.QUEUED -> lines += if (entry.attempts > 0) "En cola: Slack todavía no lo aceptó; se vuelve a intentar." else "En cola para Slack."
      DotTrackState.SENDING -> lines += "Enviando a Slack."
      DotTrackState.FAILED -> lines += "No llegó a Slack."
      DotTrackState.UNCERTAIN -> lines += "No se sabe si llegó a Slack: revisalo antes de mandarlo de nuevo."
      DotTrackState.DELIVERED, DotTrackState.AWAITING_REPLY, DotTrackState.REPLIED -> {
        lines += "Entregado a Slack" + (entry.sentAt?.let { " · ${time(it)}" } ?: "") + "."
        lines += when {
          state == DotTrackState.REPLIED -> "Respuesta detectada en el hilo" + (entry.replyAt?.let { " · ${time(it)}" } ?: "") + "."
          delayed(entry, state, now, delayMillis) -> "Entregado a Slack hace ${minutes(now - entry.sentAt!!)}. " +
            "Todavía no hay una respuesta verificada."
          state == DotTrackState.AWAITING_REPLY -> "Pendiente de respuesta verificable."
          else -> "Sin respuesta verificada."
        }
      }
    }
    return lines
  }

  fun actions(entry: DotTrackedRequest, state: DotTrackState): List<Action> = buildList {
    if (entry.ts != null && entry.channelId != null) add(Action.OPEN_SLACK)
    when (state) {
      DotTrackState.AWAITING_REPLY, DotTrackState.DELIVERED, DotTrackState.QUEUED -> add(Action.REFRESH)
      DotTrackState.FAILED -> add(Action.RETRY)
      DotTrackState.UNCERTAIN -> add(Action.REVIEW)
      else -> Unit
    }
    // Only what never reached Slack can be discarded here; the outbox refuses a send still in flight.
    if (state == DotTrackState.QUEUED) add(Action.DISCARD)
    if (state != DotTrackState.SENDING && state != DotTrackState.QUEUED) add(Action.ARCHIVE)
  }

  /**
   * The first answer of the agent in each followed request's own thread: same conversation, same thread, written by
   * the agent's id ([DotInboxFilter.fromDot]), unedited, after the request. Never matched by time alone.
   */
  fun replies(entries: List<DotTrackedRequest>, channel: String, read: List<Pair<SlackMessage, String?>>,
    config: DotSlackConfig, now: Long): List<DotTrackedRequest> = entries.map { entry ->
    val thread = entry.thread
    if (entry.replyAt != null || thread == null || entry.channelId != channel || entry.outbox != DotOutboxItem.State.SENT) return@map entry
    val answer = read.filter { (message, inThread) ->
      inThread == thread && message.ts != thread && SlackText.compareTs(message.ts, entry.ts ?: thread) > 0 &&
        !message.edited && (message.subtype == null || message.subtype == "bot_message") && DotInboxFilter.fromDot(message, config)
    }.map { it.first.ts }.minWithOrNull(SlackText::compareTs)
    if (answer == null) entry else entry.copy(replyAt = SlackText.millis(answer) ?: now, replyTs = answer)
  }

  /** What is kept: the last [MAX_ENTRIES], none older than [RETENTION_MILLIS]; a send still queued is never dropped. */
  fun retain(entries: List<DotTrackedRequest>, now: Long): List<DotTrackedRequest> {
    val (open, done) = entries.partition { it.outbox == DotOutboxItem.State.PENDING }
    val kept = done.filter { now - it.createdAt < RETENTION_MILLIS }.sortedByDescending { it.createdAt }
      .take((MAX_ENTRIES - open.size).coerceAtLeast(0))
    return (open + kept).sortedByDescending { it.createdAt }
  }

  private fun minutes(millis: Long): String {
    val m = (millis / 60_000L).coerceAtLeast(1)
    return if (m < 60) (if (m == 1L) "1 minuto" else "$m minutos")
    else (m / 60).let { h -> if (h == 1L) "1 hora" else "$h horas" }
  }
}

/**
 * The followed requests on disk (`dot-tracking.json`, no backup), next to the outbox. Not another queue: it never
 * sends, polls nor retries; [DotOutbox] tells it what happened to a send ([sync]) and the Slack reader what it read
 * ([replies]). Its own retention ([DotTracking.retain]); «Ocultar» only hides an entry.
 */
class DotRequestTracker(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
  fun list(): List<DotTrackedRequest> = synchronized(DurableFiles.lockFor(file)) {
    DurableFiles.readOrSetAside(file, emptyList(), ::decode)
  }

  private fun decode(text: String): List<DotTrackedRequest> {
    val array = JSONArray(text)
    return (0 until array.length()).map { DotTrackedRequest.from(array.getJSONObject(it)) }
  }

  fun visible(): List<DotTrackedRequest> = list().filterNot { it.archived }

  private fun change(block: (List<DotTrackedRequest>) -> List<DotTrackedRequest>) = synchronized(DurableFiles.lockFor(file)) {
    val before = DurableFiles.readForUpdate(file, emptyList(), ::decode)
    val after = DotTracking.retain(block(before), clock())
    if (after != before) DurableFiles.writeAtomically(file, JSONArray(after.map { it.json() }).toString())
  }

  /** The outbox wrote these sends: only requests are followed. */
  fun sync(items: List<DotOutboxItem>) {
    val requests = items.filter { it.kind.request }
    if (requests.isEmpty()) return
    change { entries ->
      val byId = entries.associateBy { it.id }.toMutableMap()
      requests.forEach { item -> byId[item.id] = DotTracking.merge(byId[item.id], item, clock()) }
      byId.values.toList()
    }
  }

  /** «Descartar» on a send that never reached Slack: nothing is left to follow. */
  fun discard(id: String) = change { entries -> entries.filterNot { it.id == id } }

  fun archive(id: String) = change { entries -> entries.map { if (it.id == id) it.copy(archived = true) else it } }

  /** A read of [channel]: answers in followed threads, and when each thread read to the end was checked. */
  fun replies(channel: String, read: List<Pair<SlackMessage, String?>>, threadsRead: List<String>, config: DotSlackConfig) {
    val now = clock()
    change { entries ->
      DotTracking.replies(entries, channel, read, config, now).map { entry ->
        if (entry.channelId == channel && entry.thread in threadsRead) entry.copy(checkedAt = now) else entry
      }
    }
  }

  companion object {
    private const val FILE = "dot-tracking.json"
    /** Sends the outbox is talking to Slack about right now: «Enviando», in memory only. */
    val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun of(context: Context) = DotRequestTracker(File(context.applicationContext.noBackupFilesDir, FILE))

    private const val PREFS = "dot-tracking"
    fun delayMinutes(context: Context): Int = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getInt("delay_minutes", DotTracking.DEFAULT_DELAY_MINUTES).takeIf { it in DotTracking.DELAY_CHOICES }
      ?: DotTracking.DEFAULT_DELAY_MINUTES

    fun setDelayMinutes(context: Context, minutes: Int) {
      if (minutes !in DotTracking.DELAY_CHOICES) return
      context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("delay_minutes", minutes).apply()
    }
  }
}
