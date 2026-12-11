package com.example.phone

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where an acknowledgement for a Slack order goes: the thread of the agent's message (1.67.0). */
data class SlackThread(val channel: String, val ts: String) {
  /** The journal's message id of the order: the same `ts` never runs twice, not even after a process death. */
  val messageId: String get() = "slack:$channel:$ts".lowercase()

  companion object {
    private val ID = Regex("^slack:([a-z0-9]{2,32}):(\\d{1,12}\\.\\d{1,6})$")

    /** The thread of a journal row admitted from Slack, so a recovered order can still be answered there. */
    fun fromMessageId(id: String): SlackThread? = ID.matchEntire(id.lowercase())?.let {
      SlackThread(it.groupValues[1].uppercase(), it.groupValues[2])
    }
  }
}

/**
 * «Instinct pregunta» answered (1.67.1). With «Canal de Slack» the acknowledgements go to the log only, but the Dot
 * waits for the answer to its question: it goes to the question's thread too, besides the log. Only for a question
 * that came by Slack in the channel Insto uses now.
 */
object DotQuestionReply {
  const val PREFIX = "#insto-respuesta"

  /** The thread to answer in, or null: not «Canal de Slack», not from Slack, or from another conversation. Pure. */
  fun target(messageId: String, config: DotSlackConfig?): SlackThread? {
    if (config == null || !config.usesChannel) return null
    return SlackThread.fromMessageId(messageId)?.takeIf { it.channel == config.channelId }
  }

  /** «#insto-respuesta ¿Prendo la luz? → Sí». [response] is the chosen option, «vencida» or «descartada». Pure. */
  fun text(question: String, response: String): String = "$PREFIX $question → $response"

  /** Queues the answer of question [id] in its thread when [target] allows it. Never throws. */
  fun send(context: Context, id: String) {
    runCatching {
      val app = context.applicationContext
      val settings = DotSlackSettings(app)
      if (!settings.hasToken()) return
      val record = InstinctExecutions.journal(app).get(id) ?: return
      val thread = target(record.messageId, settings.config()) ?: return
      val question = InstinctQuestion.decode(record.command, record.deadline) ?: return
      val response = record.result ?: return
      DotOutbox.enqueue(app, DotOutboxItem.Kind.ANSWER, text(question.text, response), threadTs = thread.ts,
        logMessage = record.logMessage)
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.BITACORA, it) }
  }
}

/**
 * What the inbox does with each message of the conversation (the DM or, 1.67.1, the chosen channel) or of a thread Insto opened, pure. Only the agent's own messages
 * (its user or bot id, as Slack returns them: never a name), new, unedited and at most 15 minutes old reach
 * [InstinctProposalProtocol.orders]. A message that fails is dropped without reading further.
 */
object DotInboxFilter {
  enum class Skip { SEEN, MINE, SUBTYPE, EDITED, AUTHOR, EXPIRED, NO_ORDER, DUPLICATE }

  sealed interface Decision {
    data class Accept(val orders: List<String>) : Decision
    data class Drop(val why: Skip) : Decision
  }

  fun decide(message: SlackMessage, config: DotSlackConfig, cursor: String?, now: Long, seen: Set<String> = emptySet()): Decision {
    val at = SlackText.millis(message.ts) ?: return Decision.Drop(Skip.SEEN)
    if (cursor != null && SlackText.compareTs(message.ts, cursor) <= 0) return Decision.Drop(Skip.SEEN)
    if (message.ts in seen) return Decision.Drop(Skip.DUPLICATE)
    if (message.user != null && message.user == config.myUserId) return Decision.Drop(Skip.MINE)
    // An edited text never runs: neither the edit event nor the edited message.
    if (message.subtype == "message_changed" || message.subtype == "message_deleted" || message.edited) return Decision.Drop(Skip.EDITED)
    if (message.subtype != null && message.subtype != "bot_message") return Decision.Drop(Skip.SUBTYPE)
    val fromDot = message.user == config.dotUserId || (config.dotBotId != null && message.botId == config.dotBotId)
    if (!fromDot) return Decision.Drop(Skip.AUTHOR)
    if (now - at > InstinctMailboxSignature.MAX_AGE_MILLIS) return Decision.Drop(Skip.EXPIRED)
    val orders = SlackText.orders(message.text)
    if (orders.isEmpty()) return Decision.Drop(Skip.NO_ORDER)
    return Decision.Accept(orders)
  }

  /** The cursor after a round: the newest `ts` handled, never earlier than [cursor]. */
  fun advance(cursor: String?, handled: List<String>): String? =
    (handled + listOfNotNull(cursor)).maxWithOrNull(SlackText::compareTs)
}

/**
 * The agent's orders by Slack (1.67.0). Read through the Web API ([SlackApi.history], and [SlackApi.replies] of the
 * threads Insto opened in the last day), never from a notification: Slack's notification is only a reason to read,
 * and nothing of it but its package is looked at. Each accepted message is admitted in the journal with id
 * `slack:<canal>:<ts>` before anything runs; the cursor moves only after that.
 */
object DotSlackInbox {
  const val SLACK_PACKAGE = "com.Slack"
  private const val MIN_SPACING_MILLIS = 10_000L
  private const val RESTRICTED_SPACING_MILLIS = 60_000L
  private const val FOLLOW_EVERY_MILLIS = 30_000L
  private const val FOLLOW_FOR_MILLIS = 3 * 60_000L

  internal var clock: () -> Long = System::currentTimeMillis
  internal var api: (Context) -> SlackApi = { context -> SlackApi({ DotSlackSettings(context).token() }) }
  private val lock = Any()
  @Volatile private var lastReadAt = 0L
  @Volatile private var blockedUntil = 0L
  @Volatile private var follow: Job? = null
  private val threadReadAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

  /** Why the inbox did not read, for Settings and the Centro de salud; null when it can. */
  fun blocker(context: Context): InstinctProposalIntake.Diagnosis? {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    return when {
      !settings.hasToken() -> InstinctProposalIntake.Diagnosis.NO_TOKEN
      settings.config() == null -> InstinctProposalIntake.Diagnosis.NO_DM
      InstinctMailboxSettings(app).accept() == InstinctMailboxAccept.SOLO_BUZON -> InstinctProposalIntake.Diagnosis.ONLY_MAILBOX
      else -> null
    }
  }

  /** The Slack lines of the diagnosis: reading, sending and the outbox. Never the token nor any text. */
  fun diagnosis(context: Context): List<String> {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    val status = settings.status()
    fun ago(at: Long) = ((clock() - at) / 60_000L).let { if (it < 1) "hace menos de un minuto" else "hace $it min" }
    val lines = ArrayList<String>()
    blocker(app)?.let { lines += "Slack: ${it.label}" }
    if (status.inboxAt > 0) lines += "Lectura de Slack (${ago(status.inboxAt)}): " +
      (status.inboxError?.let { SlackErrors.describe(SlackError(it)) } ?: "correcta.") +
      (if (status.restricted) " Slack limita la lectura de esta app: Insto lee como mucho una vez por minuto." else "")
    if (status.sendAt > 0) lines += "Último envío a Slack (${ago(status.sendAt)}): " +
      (status.sendError?.let { SlackErrors.describe(SlackError(it)) } ?: "correcto.")
    val (waiting, oldest) = DotOutbox.diagnosis(app)
    if (waiting > 0) lines += "En cola para Slack: $waiting" + (oldest?.let { ", el más viejo ${ago(it)}." } ?: ".")
    return lines
  }

  /**
   * A notification was posted. Only its package is read: Slack's is a reason to read the DM (and the mailbox, as any
   * notification of the agent always was). Nothing else of it is touched.
   */
  fun onNotification(context: Context, packageName: String) {
    if (packageName != SLACK_PACKAGE) return
    val app = context.applicationContext
    if (!InstinctProposalSettings(app).isEnabled()) return
    runCatching { InstinctMailbox.pollSoon(app, MailboxPollOrigin.NOTIFICATION) }
    readSoon(app)
  }

  /** Reads soon, off the main thread, unless a read ran a moment ago (once a minute when Slack caps the app). */
  fun readSoon(context: Context) {
    val app = context.applicationContext
    if (!InstinctProposalSettings(app).isEnabled() || blocker(app) != null) return
    val now = SystemClock.elapsedRealtime()
    val spacing = if (DotSlackSettings(app).status().restricted) RESTRICTED_SPACING_MILLIS else MIN_SPACING_MILLIS
    if (lastReadAt != 0L && now - lastReadAt < spacing || now < blockedUntil) return
    lastReadAt = now
    com.example.BackgroundScope.executor.execute { runCatching { read(app) } }
  }

  /** After each send of the person to the agent: a read every 30 s for 3 minutes, so its answer is seen soon. */
  fun afterSend(context: Context) {
    val app = context.applicationContext
    if (!InstinctProposalSettings(app).isEnabled()) return
    follow?.cancel()
    follow = com.example.BackgroundScope.scope.launch {
      var waited = 0L
      while (waited < FOLLOW_FOR_MILLIS) {
        delay(FOLLOW_EVERY_MILLIS)
        waited += FOLLOW_EVERY_MILLIS
        readSoon(app)
      }
    }
  }

  sealed interface Result {
    data class Done(val accepted: Int) : Result
    data class Failed(val error: SlackError) : Result
    data object Off : Result
  }

  /**
   * 1.68.0: one read now for the live wait of an answer ([DotReplies]): the history and [root]'s thread, without the
   * usual spacing (the wait sets its own, every 3 to 5 s), never while Slack asked to wait. Blocking: a worker thread.
   */
  fun readLive(context: Context, root: String?): Result {
    if (SystemClock.elapsedRealtime() < blockedUntil) return Result.Off
    lastReadAt = SystemClock.elapsedRealtime()
    return read(context, live = root)
  }

  /** Slack caps this app's reads (one a minute): the live wait of an answer does not start. */
  fun restricted(context: Context): Boolean = DotSlackSettings(context).status().restricted

  /**
   * One read of the DM and the open threads. Blocking: a worker thread only. 1.68.0: the same read hands the Dot's
   * messages to [DotReplies] (one read for orders and answers); the history goes back to the oldest request an answer
   * outside the thread may still match, and a request's thread is read from its root, so edits and deletions show.
   * Neither changes the orders: what is not after the cursor is [DotInboxFilter.Skip.SEEN].
   */
  fun read(context: Context, live: String? = null): Result = synchronized(lock) {
    val app = context.applicationContext
    if (!InstinctProposalSettings(app).isEnabled() || blocker(app) != null) return Result.Off
    val settings = DotSlackSettings(app)
    val config = settings.config() ?: return Result.Off
    val slack = api(app)
    val cursor = settings.cursor() ?: SlackText.ts(clock()).also(settings::setCursor)
    val candidates = LinkedHashMap<String, Pair<SlackMessage, String?>>()
    val answersFrom = runCatching { DotReplies.historyFrom(app) }.getOrNull()
    val oldest = listOfNotNull(cursor, answersFrom).minWithOrNull(SlackText::compareTs) ?: cursor
    val history = when (val page = slack.history(config.channelId, oldest)) {
      is SlackApi.Result.Ok -> page.value
      is SlackApi.Result.Err -> return failed(app, page.error)
    }
    // Apps outside the workspace's own get at most 15 objects per read: then once a minute is enough.
    val restricted = history.hasMore && history.messages.size <= 15
    history.messages.forEach { candidates[it.ts] = it to null }
    val requestRoots = runCatching { DotReplies.threadRoots(app) }.getOrDefault(emptySet())
    val threadReads = HashMap<String, Pair<List<SlackMessage>, Boolean>>()
    val threads = (settings.threads(clock()) + listOfNotNull(live)).distinct()
    for (thread in threads) {
      val parent = history.messages.firstOrNull { it.ts == thread }
      // A parent in this page says whether its thread moved; one outside it is read at most once a minute. The thread
      // the live wait watches is read every time.
      if (thread != live) {
        if (parent != null) {
          if (parent.latestReply == null || SlackText.compareTs(parent.latestReply, cursor) <= 0) continue
        } else {
          val last = threadReadAt[thread]
          if (last != null && SystemClock.elapsedRealtime() - last < RESTRICTED_SPACING_MILLIS) continue
        }
      }
      threadReadAt[thread] = SystemClock.elapsedRealtime()
      val from = if (thread in requestRoots) thread else cursor
      when (val replies = slack.replies(config.channelId, thread, from)) {
        is SlackApi.Result.Ok -> {
          val messages = replies.value.messages.filter { it.ts != thread }
          messages.forEach { candidates.putIfAbsent(it.ts, it to thread) }
          if (thread in requestRoots) threadReads[thread] = messages to !replies.value.hasMore
        }
        is SlackApi.Result.Err -> if (replies.error.code == SlackError.RATE_LIMITED) return failed(app, replies.error)
      }
    }
    val handled = ArrayList<String>()
    val seen = HashSet<String>()
    var accepted = 0
    val now = clock()
    for ((message, thread) in candidates.values.sortedWith { a, b -> SlackText.compareTs(a.first.ts, b.first.ts) }) {
      when (val decision = DotInboxFilter.decide(message, config, cursor, now, seen)) {
        is DotInboxFilter.Decision.Drop -> diagnoseDrop(decision.why)
        is DotInboxFilter.Decision.Accept -> {
          // Admitted first: a failure to record it stops the round and the cursor stays before it.
          if (!admit(app, SlackThread(config.channelId, thread ?: message.ts), message.ts, decision.orders)) break
          accepted++
        }
      }
      seen += message.ts
      handled += message.ts
    }
    DotInboxFilter.advance(cursor, handled)?.takeIf { it != cursor }?.let(settings::setCursor)
    settings.updateStatus { it.copy(inboxAt = clock(), inboxError = null, restricted = restricted) }
    // The answers shown in Insto: after the orders, from the same read. It never runs or admits anything.
    DotReplies.ingest(app, config, DotReplies.Reads(history.messages, oldest, !history.hasMore, threadReads))
    return Result.Done(accepted)
  }

  private fun failed(app: Context, error: SlackError): Result {
    error.retryAfterSeconds?.let { blockedUntil = SystemClock.elapsedRealtime() + it * 1000 }
    DotSlackSettings(app).updateStatus { it.copy(inboxAt = clock(), inboxError = error.code) }
    return Result.Failed(error)
  }

  private fun diagnoseDrop(why: DotInboxFilter.Skip) {
    val diagnosis = when (why) {
      DotInboxFilter.Skip.AUTHOR -> InstinctProposalIntake.Diagnosis.AUTHOR
      DotInboxFilter.Skip.EXPIRED -> InstinctProposalIntake.Diagnosis.EXPIRED
      DotInboxFilter.Skip.NO_ORDER -> InstinctProposalIntake.Diagnosis.NO_PROPOSAL
      DotInboxFilter.Skip.DUPLICATE -> InstinctProposalIntake.Diagnosis.DUPLICATE
      DotInboxFilter.Skip.EDITED -> InstinctProposalIntake.Diagnosis.EDITED
      else -> return
    }
    InstinctProposalIntake.diagnose(diagnosis)
  }

  /**
   * One accepted message of the agent: journal first, then the same validation, autonomy, brake and execution as
   * any order, with [ProposalSource.SLACK]. False only when the journal could not record it.
   */
  internal fun admit(app: Context, thread: SlackThread, ts: String, orders: List<String>): Boolean {
    val reply = SlackThread(thread.channel, thread.ts)
    val messageId = "slack:${thread.channel}:$ts".lowercase()
    val logMessage = InstinctLogEvents.messageId(sha256(messageId))
    val records = try {
      when (val admission = InstinctExecutions.journal(app).admit(messageId, ExecutionTransport.SLACK, orders, logMessage)) {
        is InstinctExecutionJournal.Admission.Admitted -> admission.records
        else -> { InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.DUPLICATE); return true }
      }
    } catch (_: Throwable) {
      InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.FAILED, InstinctProposalIntake.JOURNAL_FAILED)
      return false
    }
    InstinctProposalIntake.onSlack(app, records, logMessage, reply)
    return true
  }
}
