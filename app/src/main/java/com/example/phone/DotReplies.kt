package com.example.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * 1.68.0: the Dot's answers inside Insto, the Android side of [DotConversation]. It only shows text: nothing here
 * runs an order (the inbox does, as in 1.67.0), silences Slack, reads Slack's notifications or keeps a connection.
 *
 * - A request of text sent from an open panel opens a wait ([request]); the outbox gives it its `ts` ([confirmed]).
 * - Every read of the inbox ([DotSlackInbox.read]) hands its messages here ([ingest]): one read serves the orders and
 *   the answers. Answers are matched, edited and deleted as [DotConversation] says.
 * - Kept only in [Context.getNoBackupFilesDir], written atomically: the last 20 conversations or 7 days. Never in the
 *   log, the logs, the Centro de salud (only numbers, [stats]), the Lab, a backup or the learning history.
 */
object DotReplies {
  const val FILE = "dot-conversations.json"
  const val STATS_FILE = "dot-replies-stats.json"
  const val SETTINGS_FILE = "dot-replies-settings.json"
  private const val CHANNEL_ID = "agent-replies"
  private const val NOTIFICATION_BASE = 7_400

  internal var clock: () -> Long = System::currentTimeMillis
  private val lock = Any()
  private val state = MutableStateFlow<List<DotChat>>(emptyList())
  @Volatile private var loaded = false

  /** Every conversation, the most recent first. Read [load] first (off the main thread). */
  val chats: StateFlow<List<DotChat>> = state

  /** An answer of the Dot that just arrived (or changed): the chat's id. */
  data class Arrival(val chatId: String, val ts: String, val edited: Boolean)
  private val arrivalFlow = MutableSharedFlow<Arrival>(extraBufferCapacity = 16)
  val arrivals: SharedFlow<Arrival> = arrivalFlow

  /** The conversation a panel or Inicio shows right now: its answers are not «late». */
  @Volatile var showing: String? = null

  /** «Ver todo», a row of «Ahora» or a notification: Inicio opens this conversation. */
  val openRequest = MutableStateFlow<String?>(null)

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)
  private fun statsFile(context: Context) = File(context.applicationContext.noBackupFilesDir, STATS_FILE)
  private fun settingsFile(context: Context) = File(context.applicationContext.noBackupFilesDir, SETTINGS_FILE)

  /** Reads the file once per process. Small; any thread but the main one. */
  fun load(context: Context): List<DotChat> {
    if (loaded) return state.value
    synchronized(lock) {
      if (!loaded) {
        val read = runCatching {
          DurableFiles.readOrSetAside(file(context), emptyList()) { DotChat.list(it) }
        }.getOrDefault(emptyList())
        state.value = DotConversation.retain(read, clock())
        runCatching { remember(DotSlackSettings(context).config()) }
        loaded = true
      }
    }
    return state.value
  }

  private fun change(context: Context, block: (List<DotChat>) -> Pair<List<DotChat>, Boolean>): Boolean = synchronized(lock) {
    load(context)
    val (next, changed) = block(state.value)
    if (!changed) return false
    val kept = DotConversation.retain(next, clock())
    state.value = kept
    runCatching { DurableFiles.writeAtomically(file(context), DotChat.json(kept)) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    true
  }

  fun chat(context: Context, id: String): DotChat? = load(context).firstOrNull { it.id == id }

  /**
   * A request of text sent from an open panel ([session]): a new conversation, or, with [chatId], a line of that
   * conversation's thread (the follow-up, the field under an answer). Never an acknowledgement, an instruction or
   * something shared from another app: the callers are the panel's text sends only.
   */
  fun request(context: Context, outboxId: String, text: String, session: Long, chatId: String? = null) {
    change(context) { chats -> DotConversation.request(chats, outboxId, text.take(4_000), clock(), session, chatId) to true }
    // Slack may have answered before the panel got here: the `ts` the outbox already has.
    runCatching { DotOutbox.items(context).firstOrNull { it.id == outboxId }?.ts }.getOrNull()
      ?.takeIf { it.isNotBlank() }?.let { confirmed(context, outboxId, it) }
  }

  /** The outbox sent [outboxId] and Slack gave it [ts]. */
  fun confirmed(context: Context, outboxId: String, ts: String) {
    if (ts.isBlank()) return
    change(context) { DotConversation.confirmed(it, outboxId, ts) }
  }

  /** The person saw [chatId]'s answers: it leaves «Ahora» and its notification goes. */
  fun seen(context: Context, chatId: String) {
    val app = context.applicationContext
    change(app) { chats ->
      val chat = chats.firstOrNull { it.id == chatId } ?: return@change chats to false
      val last = chat.lastReplyAt ?: return@change chats to false
      if (chat.seenAt >= last) chats to false else chats.map { if (it === chat) it.copy(seenAt = last) else it } to true
    }
    runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(notificationId(chatId)) }
  }

  /** «Borrar conversaciones guardadas»: every conversation and their notifications. The numbers stay. */
  fun clear(context: Context) {
    val app = context.applicationContext
    synchronized(lock) {
      state.value.forEach { chat -> runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(notificationId(chat.id)) } }
      state.value = emptyList()
      loaded = true
      DurableFiles.delete(file(app))
    }
  }

  /** What one read of the inbox saw: the conversation's history and the threads it read, with how complete. */
  data class Reads(
    val history: List<SlackMessage>,
    /** The `oldest` of the history read; [historyComplete] when Slack had nothing more after it. */
    val historyFrom: String?,
    val historyComplete: Boolean,
    /** Thread root → its replies (without the root) and whether they are all. */
    val threads: Map<String, Pair<List<SlackMessage>, Boolean>>,
  )

  /** The oldest `ts` the history must be read from for the answers outside a thread; null when none waits. */
  fun historyFrom(context: Context): String? = DotConversation.oldestOutsideThread(load(context), clock())

  /** Thread roots of the requests of the last day: read from their root, so edits and deletions are seen. */
  fun threadRoots(context: Context): Set<String> =
    DotConversation.open(load(context), clock()).mapNotNull { it.rootTs }.toSet()

  /**
   * One read of the inbox: the Dot's messages (same author filter as the orders) go to their conversations. Called by
   * [DotSlackInbox.read] after the orders were admitted; it never runs or admits anything. Never throws.
   */
  fun ingest(context: Context, config: DotSlackConfig, reads: Reads) {
    runCatching { ingestNow(context.applicationContext, config, reads) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.BITACORA, it) }
  }

  private fun fromDot(m: SlackMessage, config: DotSlackConfig): Boolean =
    m.user == config.dotUserId || (config.dotBotId != null && m.botId == config.dotBotId)

  private val SHOWN_SUBTYPES = setOf(null, "bot_message", "file_share", "thread_broadcast", "message_changed", "message_deleted")

  private fun ingestNow(app: Context, config: DotSlackConfig, reads: Reads) {
    remember(config)
    val now = clock()
    val names = names(app, config)
    val mine = reads.history.filter { it.user == config.myUserId && (it.threadTs == null || it.threadTs == it.ts) }.map { it.ts }
    val incoming = ArrayList<DotIncoming>()
    fun take(m: SlackMessage, root: String?) {
      if (!fromDot(m, config) || m.subtype !in SHOWN_SUBTYPES) return
      val at = SlackText.millis(m.ts) ?: return
      if (now - at > DotReplyTimings.LATE_MILLIS) return
      val thread = root ?: m.threadTs
      // A message left with nothing but orders shows nothing: as if it were not there.
      val empty = DotRichText.of(m.text, names) == null && m.files.isEmpty()
      incoming += DotIncoming(m.ts, thread, m.text, at, m.files, edited = m.edited,
        deleted = m.subtype == "message_deleted" || empty)
    }
    reads.history.forEach { take(it, null) }
    reads.threads.forEach { (root, page) -> page.first.filter { it.ts != root }.forEach { take(it, root) } }
    val added = ArrayList<Arrival>()
    var numbers: DotReplyStats? = null
    change(app) { start ->
      var chats = start
      var changed = false
      for (message in incoming.distinctBy { it.ts }.sortedWith { a, b -> SlackText.compareTs(a.ts, b.ts) }) {
        val before = chats
        val (next, moved) = DotConversation.apply(message, chats, mine)
        if (!moved) continue
        chats = next
        changed = true
        if (message.deleted) continue
        val chat = chats.firstOrNull { c -> c.lines.any { !it.mine && it.ts == message.ts } } ?: continue
        val existed = before.any { c -> c.lines.any { !it.mine && it.ts == message.ts } }
        added += Arrival(chat.id, message.ts, edited = existed)
        if (!existed && !chat.loose) {
          // The first answer after a request of mine: its time, for the p50/p95.
          val index = chat.lines.indexOfFirst { !it.mine && it.ts == message.ts }
          val previous = chat.lines.getOrNull(index - 1)
          if (previous?.mine == true) {
            val seconds = (message.at - (previous.ts?.let(SlackText::millis) ?: previous.at)) / 1000
            numbers = (numbers ?: stats(app)).add(seconds, thread = message.threadTs != null && message.threadTs != message.ts, at = now)
          }
        }
      }
      // A complete read: an answer that is no longer there was deleted.
      chats = chats.map { chat ->
        var c = chat
        val root = c.rootTs
        if (root != null && !c.loose) reads.threads[root]?.takeIf { it.second }?.let { (messages, _) ->
          c = DotConversation.reconcile(c, messages.map { it.ts }.toSet(), root, inThread = true)
        }
        if (reads.historyComplete && reads.historyFrom != null) {
          c = DotConversation.reconcile(c, reads.history.map { it.ts }.toSet(), reads.historyFrom, inThread = false)
        }
        if (c != chat) changed = true
        c
      }.filter { !(it.loose && it.lines.isEmpty()) }
      chats to changed
    }
    numbers?.let { saveStats(app, it) }
    added.forEach { arrival ->
      arrivalFlow.tryEmit(arrival)
      if (!arrival.edited && showing != arrival.chatId) late(app, arrival.chatId)
    }
  }

  // Names

  private val nameCache = java.util.concurrent.ConcurrentHashMap<String, String>()

  /** The visible name of a Slack id for mentions: the Dot's and mine from the config, others from users.info. */
  private fun names(app: Context, config: DotSlackConfig): (String) -> String? = { id ->
    when (id) {
      config.dotUserId -> config.dotName
      config.myUserId -> "vos"
      else -> nameCache[id] ?: if (nameCache.size < 200) {
        (DotSlackInbox.api(app).userInfo(id) as? SlackApi.Result.Ok)?.value?.name?.takeIf { it.isNotBlank() }
          ?.also { nameCache[id] = it }
      } else null
    }
  }

  /** The Dot's and my ids with the Dot's name, kept once read: the screen's names read no file. */
  private data class Ids(val dot: String, val me: String, val name: String)
  @Volatile private var ids: Ids? = null

  private fun remember(config: DotSlackConfig?) { if (config != null) ids = Ids(config.dotUserId, config.myUserId, config.dotName) }

  /**
   * The same names without the network, for the screen (a mention never read yet shows its own label). Reads no file
   * once [load] or a read ran in this process.
   */
  fun localNames(context: Context): (String) -> String? {
    val known = ids ?: runCatching { DotSlackSettings(context).config() }.getOrNull()?.let { remember(it); ids }
    return { id ->
      when (id) {
        known?.dot -> known.name
        known?.me -> "vos"
        else -> nameCache[id]
      }
    }
  }

  // «Abrir en Slack»

  /** The app's deep link to [ts] (in its thread when it has one), then the web client's. Pure. */
  fun messageUris(config: DotSlackConfig, ts: String, threadTs: String? = null): List<String> = listOf(
    "slack://channel?team=${config.teamId}&id=${config.channelId}&message=$ts" + (threadTs?.let { "&thread_ts=$it" } ?: ""),
    "https://app.slack.com/client/${config.teamId}/${config.channelId}" + (threadTs?.let { "/thread/${config.channelId}-$it" } ?: ""),
  )

  /** Opens [ts] in Slack: the deep link, else the permalink (chat.getPermalink), else the conversation. Off the main thread. */
  fun openInSlack(context: Context, ts: String, threadTs: String?): Boolean {
    val app = context.applicationContext
    val config = DotSlackSettings(app).config() ?: return false
    fun open(uri: String) = runCatching {
      app.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    val uris = messageUris(config, ts, threadTs)
    if (open(uris[0])) return true
    (DotSlackInbox.api(app).permalink(config.channelId, ts) as? SlackApi.Result.Ok)?.value?.let { if (open(it)) return true }
    return open(uris[1])
  }

  // Late answers

  /** «Avisarme con Insto cuando conteste tarde»: off by default. */
  fun notifyLate(context: Context): Boolean =
    DurableFiles.readSetting(settingsFile(context), false) { runCatching { JSONObject(it).optBoolean("notify_late") }.getOrDefault(false) }

  fun setNotifyLate(context: Context, value: Boolean) =
    DurableFiles.writeSetting(settingsFile(context), JSONObject().put("notify_late", value).toString())

  /**
   * An answer nobody was looking at: it waits in Inicio and «Ahora» (Slack already notified). With «Avisarme con
   * Insto cuando conteste tarde», one notification per answer, its text only as the lock screen rule allows.
   */
  private fun late(app: Context, chatId: String) {
    if (!notifyLate(app)) return
    val chat = chat(app, chatId) ?: return
    if (!InstinctProposalCenter.canNotify(app, InstinctProposalCenter.NOTICE_CHANNEL_ID)) return
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    val name = AgentIdentity.name(app)
    manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Insto · respuestas del agente", NotificationManager.IMPORTANCE_DEFAULT)
      .apply { description = "Una respuesta de $name que llegó cuando ya no la esperabas en Insto." })
    val title = if (chat.loose) "$name te escribió" else "$name respondió"
    val text = chat.dotLines.lastOrNull()?.let { DotRichText.of(it.text, localNames(app))?.plain() ?: it.files.firstOrNull()?.let { f -> "Adjunto: $f" } }
      ?.take(400).orEmpty()
    val open = PendingIntent.getActivity(app, notificationId(chatId),
      Intent(app, com.example.MainActivity::class.java).putExtra(EXTRA_OPEN_CHAT, chatId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val publicVersion = InstinctProposalCenter.builder(app, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_dialog_email)
      .setContentTitle(title).setContentIntent(open).setAutoCancel(true).build()
    val showContent = InstinctAutonomySettings(app).showQuestionsOnLockScreen()
    val notification = InstinctProposalCenter.builder(app, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_dialog_email)
      .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
      .setContentIntent(open).setAutoCancel(true)
      .setVisibility(if (showContent) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion).build()
    runCatching { manager.notify(notificationId(chatId), notification) }
  }

  const val EXTRA_OPEN_CHAT = "extra_open_dot_chat"

  private fun notificationId(chatId: String) = NOTIFICATION_BASE + (chatId.hashCode() and 0x3ff)

  /** Answers not seen yet, of the last [DotReplyTimings.NOW_STRIP_MILLIS]: «<nombre> respondió · hace X min». */
  fun unseen(context: Context, now: Long = clock()): List<DotChat> = load(context).filter { chat ->
    chat.unseen() && chat.id != showing && (chat.lastReplyAt ?: 0L).let { now - it in 0..DotReplyTimings.NOW_STRIP_MILLIS }
  }

  // Numbers for the Centro de salud

  fun stats(context: Context): DotReplyStats =
    DurableFiles.readSetting(statsFile(context), DotReplyStats()) { DotReplyStats.from(JSONObject(it)) }

  /** The Centro de salud's numbers, or null without the agent on Slack. */
  fun healthLine(context: Context, now: Long = clock()): String? {
    val app = context.applicationContext
    if (DotSlackSettings(app).config() == null) return null
    return stats(app).line(AgentIdentity.name(app), now, DotLiveWait.available(DotSlackInbox.restricted(app)))
  }

  private fun saveStats(context: Context, stats: DotReplyStats) = runCatching {
    DurableFiles.writeSetting(statsFile(context), stats.json().toString())
  }

  /** Tests only. */
  internal fun reset() = synchronized(lock) { state.value = emptyList(); loaded = false; showing = null; openRequest.value = null }
}
