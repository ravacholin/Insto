package com.example.phone

import android.content.Context
import com.example.speech.GroqKeyStore
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What «Probar conexión» learned from Slack (1.67.0): the workspace, the person's own user, the agent (the Dot) and
 * the DM between them. Ids and a display name only: no token, no message. Kept in [Context.getNoBackupFilesDir].
 */
data class DotSlackConfig(
  val teamId: String,
  val myUserId: String,
  val dotUserId: String,
  val dotBotId: String?,
  val dmChannelId: String,
  val dotName: String,
  val testedAt: Long,
) {
  fun json(): JSONObject = JSONObject().put("team_id", teamId).put("my_user_id", myUserId).put("dot_user_id", dotUserId)
    .put("dot_bot_id", dotBotId ?: "").put("dm_channel_id", dmChannelId).put("dot_name", dotName).put("tested_at", testedAt)

  /** The new identity of the agent, as [ProposalBook.fingerprint] hashes it. */
  val address: String get() = "$teamId/$dotUserId"

  companion object {
    private val ID = Regex("^[A-Z0-9]{2,32}$")

    fun from(o: JSONObject): DotSlackConfig? {
      val config = DotSlackConfig(o.optString("team_id"), o.optString("my_user_id"), o.optString("dot_user_id"),
        o.optString("dot_bot_id").takeIf { it.isNotEmpty() }, o.optString("dm_channel_id"), o.optString("dot_name"), o.optLong("tested_at"))
      return config.takeIf { listOf(it.teamId, it.myUserId, it.dotUserId, it.dmChannelId).all(ID::matches) &&
        (it.dotBotId == null || ID.matches(it.dotBotId)) && it.dotName.isNotBlank() }
    }
  }
}

/** The last result of each Slack operation, for the Centro de salud: times and short reasons, never content. */
data class DotSlackStatus(
  val authAt: Long = 0, val authError: String? = null,
  val sendAt: Long = 0, val sendError: String? = null,
  val inboxAt: Long = 0, val inboxError: String? = null,
  /** `conversations.history` answered with Slack's 15-object cap for apps that are not internal. */
  val restricted: Boolean = false,
) {
  fun json(): JSONObject = JSONObject().put("auth_at", authAt).put("auth_error", authError ?: "").put("send_at", sendAt)
    .put("send_error", sendError ?: "").put("inbox_at", inboxAt).put("inbox_error", inboxError ?: "").put("restricted", restricted)

  companion object {
    fun from(o: JSONObject) = DotSlackStatus(o.optLong("auth_at"), o.optString("auth_error").takeIf { it.isNotEmpty() },
      o.optLong("send_at"), o.optString("send_error").takeIf { it.isNotEmpty() }, o.optLong("inbox_at"),
      o.optString("inbox_error").takeIf { it.isNotEmpty() }, o.optBoolean("restricted"))
  }
}

/**
 * Slack's settings. The token is encrypted with the Keystore ([GroqKeyStore], provider «slack»), never logged and only
 * shown masked ([maskedToken]); every other file is small JSON written atomically. All in noBackupFilesDir: a copy
 * of the configuration carries them only as [com.example.backup.InstinctSection] decides.
 */
class DotSlackSettings(context: Context) {
  private val app = context.applicationContext
  private val keys = GroqKeyStore(app, "slack")
  private fun file(name: String) = File(app.noBackupFilesDir, name)

  internal fun token(): String? = keys.readValue()?.takeIf(::validToken)
  fun hasToken(): Boolean = token() != null
  fun maskedToken(): String = mask(token())

  /** False when [value] is not a user token: nothing is saved then. A new token invalidates the last test. */
  fun saveToken(value: String): Boolean {
    val clean = value.trim()
    if (!validToken(clean)) return false
    keys.save(clean)
    return true
  }

  fun clearToken() = keys.clear()

  fun config(): DotSlackConfig? = DurableFiles.readSetting<DotSlackConfig?>(file(CONFIG), null) { DotSlackConfig.from(JSONObject(it)) }

  /**
   * Saves what «Probar conexión» found. The first time (or with another DM) the inbox's cursor starts now: the DM's
   * history before this moment is never read as orders.
   */
  fun saveConfig(config: DotSlackConfig, now: Long = System.currentTimeMillis()) {
    val before = config()
    DurableFiles.writeSetting(file(CONFIG), config.json().toString())
    if (before?.dmChannelId != config.dmChannelId || cursor() == null) setCursor(SlackText.ts(now))
    AgentIdentity.refresh(app)
  }

  /** Slack is usable for sending: a token and a tested DM. */
  fun configured(): Boolean = config() != null && hasToken()

  fun cursor(): String? = DurableFiles.readSetting<String?>(file(CURSOR), null) { it.trim().takeIf { ts -> SlackText.millis(ts) != null } }
  fun setCursor(ts: String) { if (SlackText.millis(ts) != null) DurableFiles.writeSetting(file(CURSOR), ts) }

  /** Threads Insto opened or answered in, with when: the inbox reads their replies for [THREAD_MILLIS]. */
  fun threads(now: Long = System.currentTimeMillis()): List<String> = synchronized(DurableFiles.lockFor(file(THREADS))) {
    readThreads().filter { now - it.second in 0..THREAD_MILLIS }.sortedByDescending { it.second }.map { it.first }.take(MAX_THREADS)
  }

  fun rememberThread(ts: String, now: Long = System.currentTimeMillis()) = synchronized(DurableFiles.lockFor(file(THREADS))) {
    val kept = readThreads().filter { now - it.second in 0..THREAD_MILLIS && it.first != ts } + (ts to now)
    val array = JSONArray()
    kept.sortedByDescending { it.second }.take(MAX_THREADS * 2).forEach { array.put(JSONObject().put("ts", it.first).put("at", it.second)) }
    DurableFiles.writeAtomically(file(THREADS), array.toString())
  }

  private fun readThreads(): List<Pair<String, Long>> = DurableFiles.readOrSetAside(file(THREADS), emptyList()) { text ->
    val array = JSONArray(text)
    (0 until array.length()).map { array.getJSONObject(it) }.map { it.getString("ts") to it.getLong("at") }
  }

  fun status(): DotSlackStatus = DurableFiles.readSetting(file(STATUS), DotSlackStatus()) { DotSlackStatus.from(JSONObject(it)) }

  internal fun updateStatus(change: (DotSlackStatus) -> DotSlackStatus) = synchronized(STATUS_LOCK) {
    runCatching { DurableFiles.writeSetting(file(STATUS), change(status()).json().toString()) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.BITACORA, it) }
  }

  /** Forgets the agent, the DM and the token. The move ([DotMigration]) is not undone: it stays recorded. */
  fun clear() {
    clearToken()
    listOf(CONFIG, CURSOR, THREADS, STATUS).forEach { DurableFiles.delete(file(it)) }
    AgentIdentity.refresh(app)
  }

  companion object {
    const val CONFIG = "dot-slack.json"
    const val CURSOR = "dot-slack-cursor"
    const val THREADS = "dot-slack-threads.json"
    const val STATUS = "dot-slack-status.json"
    const val THREAD_MILLIS = 24 * 60 * 60_000L
    const val MAX_THREADS = 20
    private val STATUS_LOCK = Any()
    private val TOKEN = Regex("^xoxp-[A-Za-z0-9-]{10,250}$")

    fun validToken(value: String): Boolean = TOKEN.matches(value)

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
