package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.68.0: the Dot's answers inside Insto. This file holds the pure part: the times ([DotReplyTimings]), the model of a
 * conversation ([DotChat], [DotLine]), how a message of the Dot is matched to the request it answers
 * ([DotConversation]), and how long the panel waits for it ([DotLiveWait]). Nothing here reads Slack, runs an order,
 * logs or persists: the Android side is [DotReplies]. See docs/DOT-SLACK.md, «Respuestas en Insto».
 */
object DotReplyTimings {
  // Every time below is a first guess, to be tuned with the numbers of `agent.replies` in the Centro de salud (the
  // Dot's p50/p95 answer time and the share of answers in the thread), not with the content of any message.
  /** The live wait reads every 3 s during its first 20 s… */
  const val FAST_EVERY_MILLIS = 3_000L
  const val FAST_FOR_MILLIS = 20_000L
  /** …and every 5 s after that… */
  const val SLOW_EVERY_MILLIS = 5_000L
  /** …up to 75 s. Each new answer stretches it 20 s more, never past 3 minutes in all. */
  const val WAIT_MILLIS = 75_000L
  const val STRETCH_MILLIS = 20_000L
  const val MAX_WAIT_MILLIS = 3 * 60_000L
  /** An answer outside the thread goes to my last request only while that request is younger than this. */
  const val OUT_OF_THREAD_MILLIS = 30 * 60_000L
  /** Late answers are still collected for the requests of the last day. */
  const val LATE_MILLIS = 24 * 60 * 60_000L
  /** «<nombre> respondió · hace X min» stays in «Ahora» this long. */
  const val NOW_STRIP_MILLIS = 2 * 60 * 60_000L
  /** What is kept: the last 20 conversations or 7 days, whichever ends first. */
  const val KEEP_CONVERSATIONS = 20
  const val KEEP_MILLIS = 7 * 24 * 60 * 60_000L
  /** Answer times kept for the p50/p95 of the Centro de salud: numbers only. */
  const val STATS_SAMPLES = 50
}

/**
 * One message of a conversation. Mine: what I sent (my own words, as typed or said), with the outbox's [outboxId]
 * until Slack confirms its [ts]. The Dot's: its raw Slack text (escaped mrkdwn), read on screen through [DotRichText].
 */
data class DotLine(
  val ts: String?,
  val mine: Boolean,
  val text: String,
  val at: Long,
  val outboxId: String? = null,
  /** The names of the files the Dot attached: shown as «Adjunto: <nombre>», never downloaded. */
  val files: List<String> = emptyList(),
  val edited: Boolean = false,
  /** Mine: it went outside the thread (a new topic) and opened its own wait. */
  val root: Boolean = false,
  /** The Dot's: it came in the thread of a request (rule 1), not outside it (rule 2). */
  val inThread: Boolean = false,
) {
  fun json(): JSONObject = JSONObject().put("ts", ts ?: JSONObject.NULL).put("mine", mine).put("text", text).put("at", at)
    .put("outbox", outboxId ?: JSONObject.NULL).put("files", JSONArray(files)).put("edited", edited).put("root", root)
    .put("thread", inThread)

  companion object {
    fun from(o: JSONObject): DotLine {
      fun s(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
      val files = o.optJSONArray("files")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
      return DotLine(s("ts"), o.getBoolean("mine"), o.optString("text"), o.getLong("at"), s("outbox"), files,
        o.optBoolean("edited"), o.optBoolean("root"), o.optBoolean("thread"))
    }
  }
}

/**
 * One conversation with the Dot: a request of mine from an open panel and everything after it in its thread, or a
 * loose message of the Dot ([loose]) that answers no request. [rootTs] is the thread: the `ts` Slack gave my first
 * request (null while it waits in the outbox). [session] is the panel session that asked ([0] for none).
 */
data class DotChat(
  val id: String,
  val rootTs: String?,
  val session: Long,
  val startedAt: Long,
  val lines: List<DotLine>,
  val loose: Boolean = false,
  /** The last time the person saw the conversation's answers: what came after is «respondió». */
  val seenAt: Long = 0,
) {
  val dotLines: List<DotLine> get() = lines.filter { !it.mine }
  val lastActivity: Long get() = lines.maxOfOrNull { it.at } ?: startedAt
  /** The last answer of the Dot, by arrival. */
  val lastReplyAt: Long? get() = dotLines.maxOfOrNull { it.at }
  /** My requests, in order: each opened a wait. */
  val requests: List<DotLine> get() = lines.filter { it.mine }
  /** Answers the person has not seen yet. */
  fun unseen(): Boolean = dotLines.any { it.at > seenAt }
  /** No answer after my last request yet. */
  val waiting: Boolean get() = !loose && lines.lastOrNull()?.mine == true

  fun json(): JSONObject = JSONObject().put("id", id).put("root", rootTs ?: JSONObject.NULL).put("session", session)
    .put("started", startedAt).put("loose", loose).put("seen", seenAt).put("lines", JSONArray(lines.map { it.json() }))

  companion object {
    fun from(o: JSONObject): DotChat {
      val lines = o.getJSONArray("lines").let { a -> (0 until a.length()).map { DotLine.from(a.getJSONObject(it)) } }
      return DotChat(o.getString("id"), if (o.isNull("root")) null else o.optString("root").takeIf { it.isNotEmpty() },
        o.optLong("session"), o.getLong("started"), lines, o.optBoolean("loose"), o.optLong("seen"))
    }

    fun list(text: String): List<DotChat> = JSONArray(text).let { a -> (0 until a.length()).map { from(a.getJSONObject(it)) } }
    fun json(chats: List<DotChat>): String = JSONArray(chats.map { it.json() }).toString()
  }
}

/** A message of the Dot as the conversation sees it: what the inbox read, after the author filter. */
data class DotIncoming(
  val ts: String,
  val threadTs: String?,
  val text: String,
  val at: Long,
  val files: List<String> = emptyList(),
  val edited: Boolean = false,
  val deleted: Boolean = false,
)

/**
 * Matches the Dot's messages to my requests (pure). A message of the Dot goes:
 *  1. in the thread of a request (`thread_ts` is its `ts`), to that request;
 *  2. outside any thread, to my last request before it, only if that request is younger than
 *     [DotReplyTimings.OUT_OF_THREAD_MILLIS] and no other message of mine sits between the two;
 *  3. anywhere else, nowhere: it is loose («<nombre> te escribió»).
 * Several answers to one request add up in `ts` order; an edit replaces the text shown and a deletion takes it out.
 */
object DotConversation {
  sealed interface Target {
    data class Chat(val id: String) : Target
    data object Loose : Target
  }

  /**
   * Where [message] goes. [mine] is the `ts` of every message of mine read in the conversation outside threads (the
   * ones Insto sent and any I wrote in Slack), so that one in between breaks rule 2.
   */
  fun assign(message: DotIncoming, chats: List<DotChat>, mine: Collection<String>): Target {
    val thread = message.threadTs?.takeIf { it != message.ts }
    if (thread != null) {
      return chats.firstOrNull { !it.loose && (it.rootTs == thread || it.requests.any { r -> r.ts == thread }) }
        ?.let { Target.Chat(it.id) } ?: Target.Loose
    }
    // My last message before this one, wherever it came from: a request Insto tracks, or anything else of mine.
    val requests = chats.filter { !it.loose }.flatMap { chat -> chat.requests.filter { it.root && it.ts != null }.map { chat to it } }
    val known = requests.mapNotNull { it.second.ts } + mine
    val last = known.filter { SlackText.compareTs(it, message.ts) < 0 }.maxWithOrNull(SlackText::compareTs) ?: return Target.Loose
    val request = requests.firstOrNull { it.second.ts == last } ?: return Target.Loose
    val age = message.at - (SlackText.millis(last) ?: request.second.at)
    return if (age in 0 until DotReplyTimings.OUT_OF_THREAD_MILLIS) Target.Chat(request.first.id) else Target.Loose
  }

  /**
   * [chats] with [message] in place: a new answer is added in `ts` order, an edit replaces the text of the same `ts`,
   * a deletion takes it out (a loose conversation left empty goes). Returns the chats and whether something changed.
   */
  fun apply(message: DotIncoming, chats: List<DotChat>, mine: Collection<String>, looseId: (String) -> String = { "loose:$it" }):
    Pair<List<DotChat>, Boolean> {
    val holder = chats.firstOrNull { chat -> chat.lines.any { !it.mine && it.ts == message.ts } }
    if (holder != null) {
      val current = holder.lines.first { !it.mine && it.ts == message.ts }
      val lines = when {
        message.deleted -> holder.lines.filter { it !== current }
        current.text == message.text && current.files == message.files -> return chats to false
        else -> holder.lines.map { if (it === current) it.copy(text = message.text, files = message.files, edited = true) else it }
      }
      val next = holder.copy(lines = lines)
      return (if (next.loose && next.lines.isEmpty()) chats - holder else chats.map { if (it === holder) next else it }) to true
    }
    if (message.deleted) return chats to false
    val line = DotLine(message.ts, mine = false, text = message.text, at = message.at, files = message.files, edited = message.edited,
      inThread = message.threadTs != null && message.threadTs != message.ts)
    return when (val target = assign(message, chats, mine)) {
      is Target.Chat -> chats.map { chat ->
        if (chat.id != target.id) chat
        else chat.copy(lines = (chat.lines + line).sortedWith(::compareLines))
      } to true
      Target.Loose -> chats + DotChat(looseId(message.ts), message.ts, 0, message.at, listOf(line), loose = true) to true
    }
  }

  /**
   * A read saw every message after [from] in the thread ([inThread]) or outside threads: an answer of the Dot of
   * [chat] in that range, of that kind, that is no longer there was deleted.
   */
  fun reconcile(chat: DotChat, present: Set<String>, from: String, inThread: Boolean): DotChat {
    val gone = chat.dotLines.filter { line ->
      val ts = line.ts ?: return@filter false
      line.inThread == inThread && SlackText.compareTs(ts, from) > 0 && ts !in present
    }.toSet()
    return if (gone.isEmpty()) chat else chat.copy(lines = chat.lines.filter { it !in gone })
  }

  /** My new request: a new conversation, or a line of [chatId]'s thread. */
  fun request(chats: List<DotChat>, outboxId: String, text: String, at: Long, session: Long, chatId: String?): List<DotChat> {
    val line = DotLine(null, mine = true, text = text, at = at, outboxId = outboxId, root = chatId == null)
    val chat = chatId?.let { id -> chats.firstOrNull { it.id == id } }
    return if (chat == null) chats + DotChat(outboxId, null, session, at, listOf(line.copy(root = true)))
      else chats.map { if (it === chat) it.copy(lines = it.lines + line, session = session) else it }
  }

  /** Slack confirmed [outboxId] with [ts]: the line gets it and, for a first request, the conversation its thread. */
  fun confirmed(chats: List<DotChat>, outboxId: String, ts: String): Pair<List<DotChat>, Boolean> {
    var changed = false
    val next = chats.map { chat ->
      if (chat.lines.none { it.outboxId == outboxId && it.ts == null }) chat
      else {
        changed = true
        val lines = chat.lines.map { if (it.outboxId == outboxId) it.copy(ts = ts) else it }
        chat.copy(lines = lines, rootTs = chat.rootTs ?: ts.takeIf { chat.id == outboxId })
      }
    }
    return next to changed
  }

  /** The `ts` of every request still waiting for an answer within [DotReplyTimings.LATE_MILLIS]. */
  fun open(chats: List<DotChat>, now: Long): List<DotChat> =
    chats.filter { !it.loose && it.rootTs != null && now - it.lastActivity in 0..DotReplyTimings.LATE_MILLIS }

  /** The oldest request outside a thread that rule 2 may still answer: history is read from there. */
  fun oldestOutsideThread(chats: List<DotChat>, now: Long): String? = chats.filter { !it.loose }
    .flatMap { it.requests.filter { r -> r.root && r.ts != null && now - r.at in 0 until DotReplyTimings.OUT_OF_THREAD_MILLIS } }
    .mapNotNull { it.ts }.minWithOrNull(SlackText::compareTs)

  /** The last 20 conversations or 7 days, whichever ends first; the most recent first. */
  fun retain(chats: List<DotChat>, now: Long): List<DotChat> = chats
    .filter { now - it.lastActivity < DotReplyTimings.KEEP_MILLIS && it.lastActivity - now < 60_000L }
    .sortedByDescending { it.lastActivity }
    .take(DotReplyTimings.KEEP_CONVERSATIONS)

  private fun compareLines(a: DotLine, b: DotLine): Int {
    val x = a.ts; val y = b.ts
    // A line of mine still in the outbox goes after everything Slack already has.
    if (x == null || y == null) return if (x == y) a.at.compareTo(b.at) else if (x == null) 1 else -1
    return SlackText.compareTs(x, y)
  }
}

/** How long the panel reads the chat while it waits for the Dot (pure). */
object DotLiveWait {
  /**
   * When the wait ends: 75 s after [startedAt], 20 s more for each answer that came, never past 3 minutes.
   */
  fun deadline(startedAt: Long, replies: Int): Long =
    startedAt + (DotReplyTimings.WAIT_MILLIS + replies * DotReplyTimings.STRETCH_MILLIS).coerceAtMost(DotReplyTimings.MAX_WAIT_MILLIS)

  /** The wait before the next read, or null when the wait is over. */
  fun next(startedAt: Long, replies: Int, now: Long): Long? {
    val end = deadline(startedAt, replies)
    if (now >= end) return null
    val every = if (now - startedAt < DotReplyTimings.FAST_FOR_MILLIS) DotReplyTimings.FAST_EVERY_MILLIS else DotReplyTimings.SLOW_EVERY_MILLIS
    return every.coerceAtMost(end - now)
  }

  /** With Slack's restricted limit (one read a minute) there is no live wait: the answer goes to Inicio. */
  fun available(restricted: Boolean): Boolean = !restricted
}

/** The numbers of `agent.replies` (pure): answer times and where the answers came. Never any text. */
data class DotReplyStats(
  /** Seconds from my request to the Dot's first answer, the last [DotReplyTimings.STATS_SAMPLES]. */
  val seconds: List<Long> = emptyList(),
  val inThread: Int = 0,
  val outside: Int = 0,
  val lastAt: Long = 0,
) {
  fun add(seconds: Long?, thread: Boolean, at: Long): DotReplyStats = copy(
    seconds = (this.seconds + listOfNotNull(seconds?.coerceAtLeast(0))).takeLast(DotReplyTimings.STATS_SAMPLES),
    inThread = inThread + if (thread) 1 else 0, outside = outside + if (thread) 0 else 1, lastAt = maxOf(lastAt, at))

  /** The [p]th percentile (0..100) by nearest rank; null without samples. */
  fun percentile(p: Int): Long? {
    if (seconds.isEmpty()) return null
    val sorted = seconds.sorted()
    val rank = Math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
  }

  /** Share of answers in the thread, 0..100; null without answers. */
  val threadPercent: Int? get() = (inThread + outside).takeIf { it > 0 }?.let { Math.round(inThread * 100.0 / it).toInt() }

  /**
   * The Centro de salud's line (`agent.replies`): numbers only, never a text. «Respuestas de Dot: la última hace 12 min ·
   * p50 35 s · p95 58 s (de 4) · 75 % en el hilo · espera en vivo disponible».
   */
  fun line(name: String, now: Long, live: Boolean): String {
    val parts = ArrayList<String>()
    parts += if (lastAt > 0) "la última hace ${((now - lastAt).coerceAtLeast(0)) / 60_000} min" else "todavía ninguna"
    percentile(50)?.let { p50 -> parts += "p50 $p50 s · p95 ${percentile(95)} s (de ${seconds.size})" }
    threadPercent?.let { parts += "$it % en el hilo" }
    parts += if (live) "espera en vivo disponible" else "sin espera en vivo (Slack limita la lectura)"
    return "Respuestas de $name: " + parts.joinToString(" · ")
  }

  fun json(): JSONObject = JSONObject().put("seconds", JSONArray(seconds)).put("in_thread", inThread).put("outside", outside).put("last_at", lastAt)

  companion object {
    fun from(o: JSONObject) = DotReplyStats(o.optJSONArray("seconds")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty(),
      o.optInt("in_thread"), o.optInt("outside"), o.optLong("last_at"))
  }
}
