package com.example.phone

import android.app.AlarmManager
import android.content.Context
import android.os.Handler
import android.os.Looper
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
        logMessage = record.logMessage, channel = thread.channel)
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
    if (!fromDot(message, config)) return Decision.Drop(Skip.AUTHOR)
    if (now - at > InstinctMailboxSignature.MAX_AGE_MILLIS) return Decision.Drop(Skip.EXPIRED)
    val orders = SlackText.orders(message.text)
    if (orders.isEmpty()) return Decision.Drop(Skip.NO_ORDER)
    return Decision.Accept(orders)
  }

  /** Written by the Dot: its user id or its bot id, as Slack returns them, never a name. */
  fun fromDot(message: SlackMessage, config: DotSlackConfig): Boolean =
    message.user == config.dotUserId || (config.dotBotId != null && message.botId == config.dotBotId)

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
  /**
   * 1.76.0: after a send, reads at 15 s, 30 s, 1, 2, 4 and 8 minutes (about 16 minutes, the same six reads that
   * 1.67–1.73 spent in 3 minutes), and one late check by JobScheduler 30 minutes after, for long tasks of the Dot. No
   * service stays running: a notification of Slack also triggers a read.
   */
  val FOLLOW_DELAYS = listOf(15_000L, 15_000L, 30_000L, 60_000L, 120_000L, 240_000L)
  const val LATE_CHECK_MILLIS = 30 * 60_000L

  internal var clock: () -> Long = System::currentTimeMillis
  internal var api: (Context) -> SlackPort = { context -> SlackApi({ DotSlackSettings(context).token() }) }
  private val lock = Any()
  /** 1.95.0: one timer for the pending read; it wakes the phone, so the wait ends on time with the screen off. */
  private val gate = DotReadGate(SystemClock::elapsedRealtime, { clock() }, { delay, work -> wakeAfter(delay, work) })
  @Volatile private var appContext: Context? = null
  @Volatile private var follow: Job? = null
  internal var scheduleLate: (Context, Long) -> Unit = { context, delay -> DotOutbox.scheduleInboxCheck(context, delay) }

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
    // 1.76.0: four layers, told apart: the token, publishing, the Dot itself and the way back.
    if (status.authAt > 0) lines += "Autenticación (${ago(status.authAt)}): " +
      (status.authError?.let { SlackErrors.describe(SlackError(it)) } ?: "correcta.")
    if (settings.config() != null) lines += DotEcho.line(AgentIdentity.name(app), status.echo, status.echoResult, clock(), ::ago)
    if (status.inboxAt > 0) lines += "Lectura de Slack (${ago(status.inboxAt)}): " +
      (status.inboxError?.let { SlackErrors.describe(SlackError(it)) } ?: "correcta.") +
      (if (status.restricted) " Slack limita la lectura de esta app: Insto lee como mucho una vez por minuto." else "")
    if (status.sendAt > 0) lines += "Último envío a Slack (${ago(status.sendAt)}): " +
      (status.sendError?.let { SlackErrors.describe(SlackError(it)) } ?: "correcto.")
    // 1.76.0: what reading costs and how far behind it is; counts and times only.
    val metrics = status.metrics
    if (metrics.reads > 0) lines += "Lecturas de Slack desde ${ago(metrics.since)}: ${metrics.reads} (${metrics.requests} pedidos a " +
      "Slack, ${metrics.threadReads} de hilos, ${metrics.limited} con límite 429); la última tardó ${metrics.lastRoundMillis} ms" +
      (if (metrics.lastAnswerLatencyMillis >= 0) "; la última respuesta de ${AgentIdentity.name(app)} se leyó ${metrics.lastAnswerLatencyMillis / 1000} s después de escrita." else ".")
    val threads = settings.followedThreads(clock())
    DotThreadPlanner.oldestPending(threads, clock(), status.restricted)?.let {
      lines += "Hilos seguidos: ${threads.size}; el pendiente más viejo tuvo actividad ${ago(it)}."
    }
    if (clock() < status.inboxBlockedUntil) lines += "Slack pidió esperar: Insto vuelve a leer en ${(status.inboxBlockedUntil - clock() + 999) / 1000} s."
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

  /**
   * Reads soon, off the main thread. 1.95.0: inside the wait since the last read (10 s; once a minute when Slack caps
   * the app) or Slack's Retry-After, one read stays pending for its end ([DotReadGate]) instead of being dropped.
   */
  fun readSoon(context: Context) = request(context.applicationContext) { work ->
    // A read already waiting covers this one.
    com.example.BackgroundScope.submit(com.example.WorkPriority.SYNC, "dot.slack.read") { work() }
  }

  /** The late check of a send ([scheduleLate]), already on a worker thread: with the same waits as any other read. */
  internal fun readLate(context: Context) = request(context.applicationContext) { work -> work(); true }

  private fun request(app: Context, run: (() -> Unit) -> Boolean) {
    if (!InstinctProposalSettings(app).isEnabled() || blocker(app) != null) return
    appContext = app
    val status = DotSlackSettings(app).status()
    val spacing = if (status.restricted) RESTRICTED_SPACING_MILLIS else MIN_SPACING_MILLIS
    // Slack's Retry-After is kept on the wall clock, so it holds after a restart too.
    gate.request(spacing, status.inboxBlockedUntil, again = { readSoon(app) }) {
      run {
        val result = runCatching { read(app) }.getOrNull()
        if (gate.finished((result as? Result.Failed)?.error?.code == SlackError.RATE_LIMITED)) readSoon(app)
      }
    }
  }

  /** An alarm of this process (no permission, nothing stored); without it, a plain delay. */
  private fun wakeAfter(delayMillis: Long, work: () -> Unit) {
    val armed = runCatching {
      appContext!!.getSystemService(AlarmManager::class.java)!!.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
        SystemClock.elapsedRealtime() + delayMillis, "insto:dot-read",
        { InstinctStatePublisher.background(Runnable { runCatching(work) }) }, Handler(Looper.getMainLooper()))
    }.isSuccess
    if (!armed) com.example.BackgroundScope.scope.launch { delay(delayMillis); runCatching(work) }
  }

  /** After each send of the person to the agent: reads that space out ([FOLLOW_DELAYS]) and one late check. */
  fun afterSend(context: Context) {
    val app = context.applicationContext
    if (!InstinctProposalSettings(app).isEnabled()) return
    follow?.cancel()
    follow = com.example.BackgroundScope.scope.launch {
      for (wait in FOLLOW_DELAYS) {
        delay(wait)
        readSoon(app)
      }
    }
    runCatching { scheduleLate(app, LATE_CHECK_MILLIS) }
  }

  sealed interface Result {
    data class Done(val accepted: Int) : Result
    data class Failed(val error: SlackError) : Result
    data object Off : Result
  }

  /**
   * One read of the conversation and the open threads ([DotInboxRound], 1.70.0). Blocking: a worker thread only.
   * Every message read is decided and, when accepted, admitted in the journal before the state moves; if the
   * journal fails, nothing moves and the next read sees the same messages (the journal never runs one twice).
   */
  fun read(context: Context): Result = synchronized(lock) {
    val app = context.applicationContext
    if (!InstinctProposalSettings(app).isEnabled() || blocker(app) != null) return Result.Off
    val settings = DotSlackSettings(app)
    val config = settings.config() ?: return Result.Off
    val started = clock()
    val state = settings.readState(config.channelId, started)
    val restrictedBefore = settings.status().restricted
    val budget = if (restrictedBefore) DotInboxRound.Budget.RESTRICTED else DotInboxRound.Budget.NORMAL
    // 1.76.0: the planner chooses which threads are due, fairly ([DotThreadPlanner]); the others keep their cursors.
    val followed = settings.followedThreads(started)
    val outcome = DotInboxRound.run(api(app), state, DotThreadPlanner.plan(followed, started, restrictedBefore), budget, started,
      InstinctMailboxSignature.MAX_AGE_MILLIS, followed = followed.map { it.ts })
    settings.updateThreads(started) { DotThreadPlanner.after(it, outcome.threadsRead, outcome.threadsPending, outcome.threadsWithReplies, started) }
    recordMetrics(settings, config, outcome, started)
    val seen = HashSet<String>()
    var accepted = 0
    val now = clock()
    for (candidate in outcome.candidates) {
      val message = candidate.message
      when (val decision = DotInboxFilter.decide(message, config, candidate.after, now, seen)) {
        is DotInboxFilter.Decision.Drop -> diagnoseDrop(decision.why)
        is DotInboxFilter.Decision.Accept -> {
          // Admitted first: a failure to record it leaves the state where it was.
          // 1.76.0: the operation id of Protocolo Insto v12, shared with the mailbox ([RemoteOperation]).
          val lines = SlackText.plain(message.text).lines()
          if (!admit(app, SlackThread(config.channelId, candidate.thread ?: message.ts), message.ts, decision.orders,
              RemoteOperation.id(lines), RemoteOperation.malformed(lines), RemoteOperation.identity(config))) {
            return failed(app, SlackError(SlackError.JOURNAL))
          }
          accepted++
        }
      }
      seen += message.ts
    }
    if (outcome.state != state) settings.writeState(outcome.state)
    observeEcho(settings, config, outcome, now)
    // 1.80.0: «Seguimiento de pedidos»: an answer of the agent in a request's own thread is evidence, never an order.
    runCatching {
      DotRequestTracker.of(app).replies(outcome.state.channel, outcome.candidates.map { it.message to it.thread },
        if (outcome.error == null) outcome.threadsRead else emptyList(), config)
    }
    // Slack's cap for apps outside the workspace shows as a short page with more, or as a 429.
    val restricted = outcome.restricted || outcome.error?.code == SlackError.RATE_LIMITED
    outcome.error?.let { return failed(app, it, restricted) }
    settings.updateStatus { it.copy(inboxAt = clock(), inboxError = null, restricted = restricted, inboxOkAt = clock()) }
    return Result.Done(accepted)
  }

  /** 1.76.0: whether this read answers the pending probe ([DotEcho]). Only its date, outcome and latency are kept. */
  private fun observeEcho(settings: DotSlackSettings, config: DotSlackConfig, outcome: DotInboxRound.Outcome, now: Long) {
    val probe = settings.status().echo ?: return
    // A thread whose read stopped on an error was not read to the end: it cannot confirm a failure.
    val read = if (outcome.error == null) outcome.threadsRead else emptyList()
    val result = DotEcho.settle(probe, outcome.candidates.map { it.message to it.thread }, read, outcome.state.channel, config, now) ?: return
    settings.updateStatus { status ->
      if (status.echo?.code != probe.code) status
      else status.copy(echo = null, echoResult = result, attachmentVerifiedAt =
        if (result.outcome == DotEchoResult.Outcome.VERIFIED && probe.kind == DotEchoProbe.Kind.FILE) result.at else status.attachmentVerifiedAt)
    }
  }

  private fun failed(app: Context, error: SlackError, restricted: Boolean? = null): Result {
    val until = error.retryAfterSeconds?.let { clock() + it * 1000 }
    DotSlackSettings(app).updateStatus {
      it.copy(inboxAt = clock(), inboxError = error.code, restricted = restricted ?: it.restricted, inboxBlockedUntil = until ?: it.inboxBlockedUntil)
    }
    return Result.Failed(error)
  }

  /** 1.76.0: the read's local metrics; the Dot's latest answer read gives the latency from its message to now. */
  private fun recordMetrics(settings: DotSlackSettings, config: DotSlackConfig, outcome: DotInboxRound.Outcome, started: Long) {
    val answer = outcome.candidates.filter { DotInboxFilter.fromDot(it.message, config) }.mapNotNull { SlackText.millis(it.message.ts) }.maxOrNull()
    settings.updateStatus {
      it.copy(metrics = it.metrics.plus(clock(), outcome.requests, outcome.threadsRead.size,
        outcome.error?.code == SlackError.RATE_LIMITED, clock() - started, answer?.let { at -> (clock() - at).coerceAtLeast(0) }))
    }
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
  internal fun admit(app: Context, thread: SlackThread, ts: String, orders: List<String>, operation: String? = null,
    malformed: Boolean = false, identity: String = RemoteOperation.identity(null)): Boolean {
    val reply = SlackThread(thread.channel, thread.ts)
    val messageId = "slack:${thread.channel}:$ts".lowercase()
    val logMessage = InstinctLogEvents.messageId(sha256(messageId))
    val records = try {
      val journal = InstinctExecutions.journal(app)
      if (malformed) {
        // Claimed so it is never read again; nothing runs, and only the log hears why (no message to the channel).
        if (journal.claimIds(listOf(messageId), ExecutionTransport.SLACK).isNotEmpty()) refuse(app, RemoteOperation.MALFORMED_DETAIL, logMessage)
        return true
      }
      val key = operation?.let { RemoteOperation.key(it, orders, identity) }
      when (val admission = journal.admit(messageId, ExecutionTransport.SLACK, orders, logMessage, operation = key)) {
        is InstinctExecutionJournal.Admission.Admitted -> admission.records
        is InstinctExecutionJournal.Admission.Conflict -> { refuse(app, RemoteOperation.conflictDetail(admission.operation), logMessage); return true }
        InstinctExecutionJournal.Admission.Repeated -> { InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.DUPLICATE); return true }
      }
    } catch (_: Throwable) {
      InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.FAILED, InstinctProposalIntake.JOURNAL_FAILED)
      return false
    }
    InstinctProposalIntake.onSlack(app, records, logMessage, reply)
    return true
  }

  /** A refused operation id: diagnosed, and the log hears why. Never a message to the channel (it would wake the Dot). */
  private fun refuse(app: Context, detail: String, logMessage: String) {
    InstinctProposalIntake.diagnose(InstinctProposalIntake.Diagnosis.DUPLICATE)
    InstinctLog.enqueue(app, listOf(AckEntry(AckKind.ERROR, "", detail, informative = true)), logMessage)
  }
}
