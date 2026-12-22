package com.example.phone

import android.content.Context
import com.example.speech.GroqKeyStore
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What «Probar conexión» learned from Slack (1.67.0): the workspace, the person's own user, the agent (the Dot) and
 * the DM between them. Ids and a display name only: no token, no message. Kept in [Context.getNoBackupFilesDir].
 *
 * 1.67.1: [agentChannelId] is a channel the person chose («Dónde le escribe Insto»): the Dot ignores app messages in
 * its DM, but reads a channel it was asked to watch. Everything Insto posts, uploads, reads and opens uses
 * [channelId]; [dmChannelId] stays as the fallback. A file saved without it still reads.
 */
data class DotSlackConfig(
  val teamId: String,
  val myUserId: String,
  val dotUserId: String,
  val dotBotId: String?,
  val dmChannelId: String,
  val dotName: String,
  val testedAt: Long,
  val agentChannelId: String? = null,
  /** The channel's name without «#», when Slack gave it (conversations.info): for the text to paste to the Dot. */
  val agentChannelName: String? = null,
) {
  fun json(): JSONObject = JSONObject().put("team_id", teamId).put("my_user_id", myUserId).put("dot_user_id", dotUserId)
    .put("dot_bot_id", dotBotId ?: "").put("dm_channel_id", dmChannelId).put("dot_name", dotName).put("tested_at", testedAt)
    .apply { agentChannelId?.let { put("agent_channel_id", it) }; agentChannelName?.let { put("agent_channel_name", it) } }

  /** Where Insto writes to and reads from the agent: the chosen channel, or the DM. */
  val channelId: String get() = agentChannelId ?: dmChannelId

  /** «Canal de Slack» is on. */
  val usesChannel: Boolean get() = agentChannelId != null

  /** The new identity of the agent, as [ProposalBook.fingerprint] hashes it. */
  val address: String get() = "$teamId/$dotUserId"

  companion object {
    private val ID = Regex("^[A-Z0-9]{2,32}$")

    fun from(o: JSONObject): DotSlackConfig? {
      val config = DotSlackConfig(o.optString("team_id"), o.optString("my_user_id"), o.optString("dot_user_id"),
        o.optString("dot_bot_id").takeIf { it.isNotEmpty() }, o.optString("dm_channel_id"), o.optString("dot_name"), o.optLong("tested_at"),
        // A channel that does not look like one is dropped: Insto falls back to the DM rather than lose the config.
        o.optString("agent_channel_id").takeIf { ID.matches(it) },
        o.optString("agent_channel_name").trim().takeIf { it.isNotEmpty() && it.length <= 80 })
      return config.takeIf { listOf(it.teamId, it.myUserId, it.dotUserId, it.dmChannelId).all(ID::matches) &&
        (it.dotBotId == null || ID.matches(it.dotBotId)) && it.dotName.isNotBlank() }
    }
  }
}

/**
 * 1.76.0: what the reads of Slack cost and how they went, kept locally (never sent anywhere): reads, requests, 429s,
 * the last read's duration and the latency of the Dot's last answer read (from its message to the read).
 */
data class DotReadMetrics(
  val since: Long = 0, val reads: Int = 0, val requests: Int = 0, val threadReads: Int = 0, val limited: Int = 0,
  val lastRoundMillis: Long = 0, val lastAnswerLatencyMillis: Long = -1,
) {
  fun json(): JSONObject = JSONObject().put("since", since).put("reads", reads).put("requests", requests)
    .put("thread_reads", threadReads).put("limited", limited).put("last_round", lastRoundMillis).put("answer_latency", lastAnswerLatencyMillis)

  /** One read more. A week of counts at most: then they start again, so they stay readable. */
  fun plus(now: Long, requests: Int, threadReads: Int, limited: Boolean, roundMillis: Long, answerLatency: Long?): DotReadMetrics {
    val base = if (since == 0L || now - since > 7 * 24 * 60 * 60_000L || now < since) DotReadMetrics(since = now) else this
    return base.copy(reads = base.reads + 1, requests = base.requests + requests, threadReads = base.threadReads + threadReads,
      limited = base.limited + if (limited) 1 else 0, lastRoundMillis = roundMillis.coerceAtLeast(0),
      lastAnswerLatencyMillis = answerLatency ?: base.lastAnswerLatencyMillis)
  }

  companion object {
    fun from(o: JSONObject?): DotReadMetrics = o?.let {
      DotReadMetrics(it.optLong("since"), it.optInt("reads"), it.optInt("requests"), it.optInt("thread_reads"), it.optInt("limited"),
        it.optLong("last_round"), it.optLong("answer_latency", -1))
    } ?: DotReadMetrics()
  }
}

/** The last result of each Slack operation, for the Centro de salud: times and short reasons, never content. */
data class DotSlackStatus(
  val authAt: Long = 0, val authError: String? = null,
  val sendAt: Long = 0, val sendError: String? = null,
  val inboxAt: Long = 0, val inboxError: String? = null,
  /** `conversations.history` answered with Slack's 15-object cap for apps that are not internal. */
  val restricted: Boolean = false,
  /**
   * 1.67.2: the last «Guardar canal» that failed, so Ajustes still says why after leaving the screen. [channelError] is
   * Slack's code (or [DotSlackChannel.BAD_INPUT]); [channelNeeded], the scope Slack named for `missing_scope`.
   */
  val channelAt: Long = 0, val channelError: String? = null, val channelNeeded: String? = null,
  /** 1.76.0: the end-to-end probe waiting for the Dot's answer ([DotEcho]); one at a time. */
  val echo: DotEchoProbe? = null,
  /** 1.76.0: the last probe's outcome (date, result, latency; never content). */
  val echoResult: DotEchoResult? = null,
  /** 1.76.0: when the Dot last proved it reads an attached file (a FILE probe verified); 0 never. */
  val attachmentVerifiedAt: Long = 0,
  /** 1.76.0: the last read that ended without an error: the way back works. */
  val inboxOkAt: Long = 0,
  /** 1.76.0: Slack's Retry-After for reading, on the wall clock: kept across a restart of Android. */
  val inboxBlockedUntil: Long = 0,
  /** 1.76.0: local metrics of the reads since [DotReadMetrics.since]; counts and times, never content. */
  val metrics: DotReadMetrics = DotReadMetrics(),
) {
  fun json(): JSONObject = JSONObject().put("auth_at", authAt).put("auth_error", authError ?: "").put("send_at", sendAt)
    .put("send_error", sendError ?: "").put("inbox_at", inboxAt).put("inbox_error", inboxError ?: "").put("restricted", restricted)
    .put("channel_at", channelAt).put("channel_error", channelError ?: "").put("channel_needed", channelNeeded ?: "")
    .put("attachment_verified_at", attachmentVerifiedAt).put("inbox_ok_at", inboxOkAt).put("inbox_blocked_until", inboxBlockedUntil)
    .put("metrics", metrics.json())
    .apply { echo?.let { put("echo", it.json()) }; echoResult?.let { put("echo_result", it.json()) } }

  /** The Dot answered a FILE probe: long texts may go as one attached file (1.76.0, [DotOutboxUnit]). */
  val attachmentsVerified: Boolean get() = attachmentVerifiedAt > 0

  companion object {
    fun from(o: JSONObject) = DotSlackStatus(o.optLong("auth_at"), o.optString("auth_error").takeIf { it.isNotEmpty() },
      o.optLong("send_at"), o.optString("send_error").takeIf { it.isNotEmpty() }, o.optLong("inbox_at"),
      o.optString("inbox_error").takeIf { it.isNotEmpty() }, o.optBoolean("restricted"), o.optLong("channel_at"),
      o.optString("channel_error").takeIf { it.isNotEmpty() }, o.optString("channel_needed").takeIf { it.isNotEmpty() },
      DotEchoProbe.from(o.optJSONObject("echo")), DotEchoResult.from(o.optJSONObject("echo_result")),
      o.optLong("attachment_verified_at"), o.optLong("inbox_ok_at"), o.optLong("inbox_blocked_until"),
      DotReadMetrics.from(o.optJSONObject("metrics")))
  }
}

/**
 * Slack's settings. The token is encrypted with the Keystore ([GroqKeyStore], provider «slack»), never logged and only
 * shown masked ([maskedToken]); every other file is small JSON written atomically. All in noBackupFilesDir: a copy
 * of the configuration carries them only as [com.example.backup.InstinctSection] decides.
 */
class DotSlackSettings(context: Context) {
  private val app = context.applicationContext
  private val keys = keyStore(app)
  private fun file(name: String) = File(app.noBackupFilesDir, name)

  internal fun token(): String? = keys.readValue()?.takeIf(::validToken)
  fun hasToken(): Boolean = token() != null
  fun maskedToken(): String = mask(token())

  /** False when [value] is not a user token: nothing is saved then. A new token invalidates the last test. */
  fun saveToken(value: String): Boolean {
    val clean = value.trim()
    if (!validToken(clean)) return false
    keys.save(clean)
    queueAgain()
    return true
  }

  fun clearToken() = keys.clear()

  fun config(): DotSlackConfig? = DurableFiles.readSetting<DotSlackConfig?>(file(CONFIG), null) { DotSlackConfig.from(JSONObject(it)) }

  /**
   * Saves what «Probar conexión» found, or the channel chosen in «Dónde le escribe Insto». The first time, or when the
   * conversation Insto uses changes (another DM, a channel, back to the DM), the inbox's cursor starts now and the
   * threads of the old one are forgotten: history before this moment is never read as orders.
   */
  fun saveConfig(config: DotSlackConfig, now: Long = System.currentTimeMillis()) {
    val before = config()
    DurableFiles.writeSetting(file(CONFIG), config.json().toString())
    if (restartsCursor(before, config) || cursor() == null) {
      setCursor(SlackText.ts(now))
      if (before != null) { DurableFiles.delete(file(THREADS)); DurableFiles.delete(file(READ)) }
    }
    AgentIdentity.refresh(app)
    queueAgain()
  }

  /** 1.88.0: the sends that waited for a token or a configuration go on. */
  private fun queueAgain() {
    runCatching { DotOutbox.configurationSaved(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }

  /** «Dónde le escribe Insto»: [channel] (an id already checked with Slack) or, with null, the DM. */
  fun setAgentChannel(channel: String?, name: String? = null, now: Long = System.currentTimeMillis()): Boolean {
    val current = config() ?: return false
    saveConfig(current.copy(agentChannelId = channel, agentChannelName = name?.takeIf { channel != null }), now)
    return true
  }

  /** Slack is usable for sending: a token and a tested DM. */
  fun configured(): Boolean = config() != null && hasToken()

  /**
   * 1.88.0: not configured only because something saved cannot be read right now (the Keystore, the file): the queue
   * looks again later on its own, instead of waiting for the person to save it again.
   */
  internal fun unreadable(): Boolean =
    keys.read() is com.example.speech.StoredKey.Unreadable || (config() == null && file(CONFIG).exists())

  fun cursor(): String? = DurableFiles.readSetting<String?>(file(CURSOR), null) { it.trim().takeIf { ts -> SlackText.millis(ts) != null } }
  fun setCursor(ts: String) { if (SlackText.millis(ts) != null) DurableFiles.writeSetting(file(CURSOR), ts) }

  /**
   * The inbox's place in [channel] (1.70.0, [DotReadState]). A file of another conversation, a missing or unreadable
   * one, starts from the legacy cursor (the one 1.67–1.69 kept), and from «now» without it: an update reads exactly
   * from where the old version stopped.
   */
  fun readState(channel: String, now: Long = System.currentTimeMillis()): DotReadState = synchronized(DurableFiles.lockFor(file(READ))) {
    val saved = DurableFiles.readSetting<DotReadState?>(file(READ), null) { DotReadState.from(JSONObject(it)) }
    val legacy = cursor()
    when {
      saved != null && saved.channel == channel && (legacy == null || SlackText.compareTs(saved.cursor, legacy) >= 0) -> saved
      // The legacy cursor moved on its own (a new conversation restarts it): it wins, without a gap or threads.
      else -> DotReadState(channel, legacy ?: SlackText.ts(now).also(::setCursor))
    }
  }

  /** Saves [state] and the legacy cursor with it (so an older version, after a downgrade, goes on from there). */
  fun writeState(state: DotReadState) = synchronized(DurableFiles.lockFor(file(READ))) {
    DurableFiles.writeSetting(file(READ), state.json().toString())
    if (cursor() != state.cursor) setCursor(state.cursor)
  }

  /**
   * Threads Insto opened or answered in, still followed ([DotThreadPlanner.followed]), the most recently active first.
   * 1.76.0: each with its activity, last read and pending pages ([followedThreads]), kept across restarts.
   */
  fun threads(now: Long = System.currentTimeMillis()): List<String> = followedThreads(now).map { it.ts }

  fun followedThreads(now: Long = System.currentTimeMillis()): List<DotThread> = synchronized(DurableFiles.lockFor(file(THREADS))) {
    DotThreadPlanner.kept(readThreads(), now)
  }

  /** Insto sent to [ts] (or opened it) now: followed again, read soon, its activity is now. */
  fun rememberThread(ts: String, now: Long = System.currentTimeMillis()) = synchronized(DurableFiles.lockFor(file(THREADS))) {
    if (SlackText.millis(ts) == null) return@synchronized
    val before = readThreads().firstOrNull { it.ts == ts }
    val thread = before?.copy(activity = now) ?: DotThread(ts, now)
    writeThreads(DotThreadPlanner.kept(readThreads().filter { it.ts != ts } + thread, now))
  }

  /** The threads after a read ([DotThreadPlanner.after]). */
  fun updateThreads(now: Long, change: (List<DotThread>) -> List<DotThread>) = synchronized(DurableFiles.lockFor(file(THREADS))) {
    writeThreads(change(DotThreadPlanner.kept(readThreads(), now)))
  }

  private fun writeThreads(threads: List<DotThread>) {
    DurableFiles.writeAtomically(file(THREADS), JSONArray().apply { threads.forEach { put(it.json()) } }.toString())
  }

  private fun readThreads(): List<DotThread> = DurableFiles.readOrSetAside(file(THREADS), emptyList()) { text ->
    val array = JSONArray(text)
    (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(DotThread::from) }
  }

  fun status(): DotSlackStatus = DurableFiles.readSetting(file(STATUS), DotSlackStatus()) { DotSlackStatus.from(JSONObject(it)) }

  internal fun updateStatus(change: (DotSlackStatus) -> DotSlackStatus) = synchronized(STATUS_LOCK) {
    runCatching { DurableFiles.writeSetting(file(STATUS), change(status()).json().toString()) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.BITACORA, it) }
  }

  /** Forgets the agent, the DM and the token. The move ([DotMigration]) is not undone: it stays recorded. */
  fun clear() {
    clearToken()
    listOf(CONFIG, CURSOR, THREADS, STATUS, READ).forEach { DurableFiles.delete(file(it)) }
    AgentIdentity.refresh(app)
  }

  companion object {
    const val CONFIG = "dot-slack.json"
    const val CURSOR = "dot-slack-cursor"
    const val THREADS = "dot-slack-threads.json"
    const val STATUS = "dot-slack-status.json"
    const val READ = "dot-slack-read.json"
    /** 1.76.0: see [DotThreadPlanner] (followed a day after the last activity, three days at most; 30 threads). */
    const val THREAD_MILLIS = DotThreadPlanner.QUIET_MILLIS
    const val MAX_THREADS = DotThreadPlanner.MAX_THREADS
    /** Allows Android flow tests to use the same encrypted store with a software key. */
    internal var keyStore: (Context) -> GroqKeyStore = { GroqKeyStore(it, "slack") }
    private val STATUS_LOCK = Any()
    private val TOKEN = Regex("^xoxp-[A-Za-z0-9-]{10,250}$")

    fun validToken(value: String): Boolean = TOKEN.matches(value)

    /** Pure: a new conversation (not only a new DM) starts the cursor at «now». */
    fun restartsCursor(before: DotSlackConfig?, after: DotSlackConfig): Boolean = before?.channelId != after.channelId

    /** «••••abcd»: the last four characters only; nothing when there is no token. */
    fun mask(token: String?): String = token?.takeLast(4)?.let { "••••$it" } ?: "sin token"
  }
}

/**
 * The agent's visible name (1.67.0): the Dot's name in Slack once Insto moved to it ([DotMigration]), «Instinct»
 * before. Every text the person reads uses it; identifiers, files, prompts and what the agent reads do not.
 * [current] is the cached value for code without a context (pure objects, tests): «Instinct» until [refresh].
 */
object AgentIdentity {
  const val LEGACY = "Instinct"
  @Volatile private var cached: String? = null

  val current: String get() = cached ?: LEGACY

  fun name(context: Context): String = cached ?: refresh(context)

  /** Reads the settings again: after «Probar», a move or a restore. Small files; safe on any thread. */
  fun refresh(context: Context): String {
    val app = context.applicationContext
    val name = runCatching {
      if (DotMigration.done(app)) DotSlackSettings(app).config()?.dotName?.takeIf { it.isNotBlank() } else null
    }.getOrNull() ?: LEGACY
    cached = name
    return name
  }

  /** Tests only. */
  internal fun set(value: String?) { cached = value }
}
