package com.example.phone

import org.json.JSONObject

/**
 * Where the inbox is in each conversation (1.70.0). Before, one cursor served the channel and every thread: a thread
 * read late (once a minute, or after an error) used the channel's cursor, which had already moved past its replies,
 * and a history with more than one page moved the cursor past the messages it never read. Both lost orders.
 *
 * - [cursor]: every message of [channel]'s history up to here was read.
 * - [gap]: an earlier read of the history stopped before reaching [cursor] (more pages, a rate limit). What lies
 *   between [cursor] and [Gap.below] is still unread; what lies between [Gap.below] and [Gap.top] was read. The gap
 *   is filled before anything newer than [Gap.top] is read, so a message is never skipped.
 * - [threads]: each thread's own cursor. Replies come oldest first, so a thread's cursor never jumps a reply.
 * - [since]: where a thread with no cursor of its own starts (the legacy cursor for threads remembered before 1.70.0,
 *   so an update reads exactly what the old version would have).
 *
 * Pure: the file is [DotSlackSettings.readState]; the legacy `dot-slack-cursor` keeps being written with [cursor].
 */
data class DotReadState(
  val channel: String,
  val cursor: String,
  val since: String = cursor,
  val gap: Gap? = null,
  val threads: Map<String, String> = emptyMap(),
) {
  data class Gap(val below: String, val top: String)

  /** A thread's cursor: its own, or the later of its parent and [since]. */
  fun threadCursor(thread: String): String =
    threads[thread] ?: listOf(thread, since).maxWithOrNull(SlackText::compareTs) ?: thread

  fun json(): JSONObject = JSONObject().put("v", 1).put("channel", channel).put("cursor", cursor).put("since", since)
    .apply { gap?.let { put("gap", JSONObject().put("below", it.below).put("top", it.top)) } }
    .put("threads", JSONObject().apply { threads.forEach { (k, v) -> put(k, v) } })

  companion object {
    /** Null when the file is not one: the caller starts from the legacy cursor. Invalid parts are dropped. */
    fun from(o: JSONObject): DotReadState? {
      fun ts(value: String?) = value?.takeIf { SlackText.millis(it) != null }
      val channel = o.optString("channel").takeIf { it.isNotEmpty() } ?: return null
      val cursor = ts(o.optString("cursor")) ?: return null
      val gap = o.optJSONObject("gap")?.let { g ->
        val below = ts(g.optString("below")); val top = ts(g.optString("top"))
        if (below != null && top != null && SlackText.compareTs(below, cursor) > 0 && SlackText.compareTs(top, below) >= 0) Gap(below, top) else null
      }
      val threads = LinkedHashMap<String, String>()
      o.optJSONObject("threads")?.let { t -> t.keys().forEach { k -> if (ts(k) != null) ts(t.optString(k))?.let { threads[k] = it } } }
      return DotReadState(channel, cursor, ts(o.optString("since")) ?: cursor, gap, threads)
    }
  }
}

/**
 * One read of the conversation and its threads, pure apart from [SlackPort] (1.70.0). It returns what was read and
 * the state that holds once every message returned was handled; [DotSlackInbox] admits them and only then saves it.
 */
object DotInboxRound {
  /** How many requests one read may make. With Slack's cap for apps outside the workspace, one per method. */
  data class Budget(val historyPages: Int, val threadReads: Int, val pagesPerThread: Int) {
    companion object {
      // 1.76.0: at most 10 threads per read, chosen by [DotThreadPlanner]; the rest come in the next reads.
      val NORMAL = Budget(historyPages = 5, threadReads = 10, pagesPerThread = 3)
      val RESTRICTED = Budget(historyPages = 1, threadReads = 1, pagesPerThread = 1)
    }
  }

  /** A message read, with the thread it came from (null: the history) and the cursor it must be newer than. */
  data class Candidate(val message: SlackMessage, val thread: String?, val after: String)

  data class Outcome(
    val candidates: List<Candidate>,
    val state: DotReadState,
    /** The first error that stopped the read; what came before it is in [candidates] and [state]. */
    val error: SlackError?,
    /** The history answered with Slack's 15-object cap. */
    val restricted: Boolean,
    /** Threads actually read, for the spacing of reads of a thread outside the page. */
    val threadsRead: List<String>,
    /** 1.76.0: threads whose read stopped with pages left: they come first next time ([DotThreadPlanner]). */
    val threadsPending: Set<String> = emptySet(),
    /** 1.76.0: threads where new replies were read: their activity moves. */
    val threadsWithReplies: Set<String> = emptySet(),
    /** 1.76.0: requests made to Slack in this read (history pages and thread pages), for the local metrics. */
    val requests: Int = 0,
  )

  /**
   * [threads] are the threads to follow, newest first; [due] says whether a thread whose parent is not in the page
   * may be read now. [maxAgeMillis]: a message older than this is dropped anyway, so the history need not be read
   * further back.
   */
  fun run(slack: SlackPort, state: DotReadState, threads: List<String>, budget: Budget, now: Long, maxAgeMillis: Long,
    followed: Collection<String> = threads, due: (String) -> Boolean = { true }): Outcome {
    var requests = 0
    val read = ArrayList<SlackMessage>()
    var error: SlackError? = null
    var restricted = false
    var complete = false
    var pageCursor: String? = null
    val latest = state.gap?.below
    for (page in 0 until budget.historyPages) {
      requests++
      when (val result = slack.history(state.channel, state.cursor, cursor = pageCursor, latest = latest)) {
        is SlackApi.Result.Err -> { error = result.error; break }
        is SlackApi.Result.Ok -> {
          val value = result.value
          read += value.messages
          if (page == 0 && value.hasMore && value.messages.size <= 15) restricted = true
          val oldest = value.messages.minByOrNull { SlackText.millis(it.ts) ?: Long.MAX_VALUE }
          val tooOld = oldest != null && (SlackText.millis(oldest.ts) ?: now) < now - maxAgeMillis
          if (!value.hasMore || tooOld || value.cursor == null) { complete = true; break }
          pageCursor = value.cursor
        }
      }
    }
    val history = read.filter { SlackText.millis(it.ts) != null && SlackText.compareTs(it.ts, state.cursor) > 0 }
    val next = historyState(state, history.map { it.ts }, complete)

    val candidates = LinkedHashMap<String, Candidate>()
    // A message in the gap is checked against the channel's cursor; the filter's cursor is never one that hides it.
    history.forEach { candidates[it.ts] = Candidate(it, null, state.cursor) }

    val threadCursors = LinkedHashMap(state.threads)
    val threadsRead = ArrayList<String>()
    val pending = HashSet<String>()
    val withReplies = HashSet<String>()
    var reads = 0
    if (error?.code != SlackError.RATE_LIMITED) for (thread in threads) {
      if (reads >= budget.threadReads) break
      val from = state.threadCursor(thread)
      val parent = history.firstOrNull { it.ts == thread } ?: read.firstOrNull { it.ts == thread }
      if (parent != null) {
        // The parent says whether its thread moved since this thread's own cursor.
        if (parent.latestReply == null || SlackText.compareTs(parent.latestReply, from) <= 0) continue
      } else if (!due(thread)) continue
      reads++
      threadsRead += thread
      var cursor = from
      var replyPage: String? = null
      var stop = false
      for (page in 0 until budget.pagesPerThread) {
        requests++
        when (val result = slack.replies(state.channel, thread, from, replyPage)) {
          is SlackApi.Result.Err -> { if (result.error.code == SlackError.RATE_LIMITED) error = result.error; stop = true }
          is SlackApi.Result.Ok -> {
            val replies = result.value.messages.filter { it.ts != thread && SlackText.millis(it.ts) != null && SlackText.compareTs(it.ts, from) > 0 }
            replies.forEach { candidates.putIfAbsent(it.ts, Candidate(it, thread, from)) }
            if (replies.isNotEmpty()) withReplies += thread
            // Oldest first: the thread's cursor is the newest reply read, never past one that was not.
            replies.map { it.ts }.maxWithOrNull(SlackText::compareTs)?.let { if (SlackText.compareTs(it, cursor) > 0) cursor = it }
            if (!result.value.hasMore || result.value.cursor == null) stop = true else replyPage = result.value.cursor
          }
        }
        if (stop) break
      }
      // The page budget ran out with more replies: the next read starts with this thread.
      if (!stop) pending += thread
      threadCursors[thread] = cursor
      if (error?.code == SlackError.RATE_LIMITED) break
    }
    // Threads no longer followed are forgotten with their cursors; a followed thread not read now keeps its own.
    val keep = followed.toSet() + threads
    val kept = threadCursors.filterKeys { it in keep }
    val ordered = candidates.values.sortedWith { a, b -> SlackText.compareTs(a.message.ts, b.message.ts) }
    return Outcome(ordered, next.copy(threads = kept), error, restricted, threadsRead, pending, withReplies, requests)
  }

  /**
   * The history's state after reading [read] (the `ts` newer than the cursor, newest first or in any order). Pure.
   * Complete: the cursor reaches the newest message ever read ([DotReadState.Gap.top] when a gap was being filled).
   * Incomplete: what was read becomes (or extends downwards) the gap's upper part; nothing unread is jumped.
   */
  fun historyState(state: DotReadState, read: List<String>, complete: Boolean): DotReadState {
    val newest = read.maxWithOrNull(SlackText::compareTs)
    val oldest = read.minWithOrNull(SlackText::compareTs)
    val gap = state.gap
    return when {
      complete && gap != null -> state.copy(cursor = maxTs(gap.top, newest), gap = null)
      complete -> newest?.let { state.copy(cursor = maxTs(state.cursor, it)) } ?: state
      oldest == null -> state
      gap != null -> state.copy(gap = gap.copy(below = minTs(gap.below, oldest)))
      else -> state.copy(gap = DotReadState.Gap(oldest, newest ?: oldest))
    }
  }

  private fun maxTs(a: String, b: String?) = if (b != null && SlackText.compareTs(b, a) > 0) b else a
  private fun minTs(a: String, b: String) = if (SlackText.compareTs(b, a) < 0) b else a
}

/**
 * A thread Insto follows (1.76.0): when it was opened or answered in ([at]), its last activity (a send of Insto, a
 * reply read), its last read and whether that read stopped with pages left ([more]). Kept in `dot-slack-threads.json`,
 * so a restart of Android keeps what each thread needs; a file of 1.67–1.73 (only `ts` and `at`) still reads.
 */
data class DotThread(val ts: String, val at: Long, val activity: Long = at, val read: Long = 0L, val more: Boolean = false) {
  fun json(): JSONObject = JSONObject().put("ts", ts).put("at", at).put("activity", activity).put("read", read).put("more", more)

  companion object {
    fun from(o: JSONObject): DotThread? {
      val ts = o.optString("ts").takeIf { SlackText.millis(it) != null } ?: return null
      val at = o.optLong("at").takeIf { it > 0 } ?: return null
      return DotThread(ts, at, o.optLong("activity", at).coerceAtLeast(at), o.optLong("read"), o.optBoolean("more"))
    }
  }
}

/**
 * Which followed threads one read asks Slack for (1.76.0). Before, the newest 20 threads came first, every time: with
 * many recent threads the older ones were never read, and each was read at most once a minute whatever its activity.
 * Now each thread has an interval from its quiet time (30 s right after activity, up to 30 min after hours of
 * silence); a thread is due when its interval passed, when it was never read or when its last read left pages. Due
 * threads are ordered by how overdue they are (a pending cursor first), so an old thread is never starved by recent
 * ones. Pure.
 */
object DotThreadPlanner {
  /** Followed while there is activity in the last day; never past three days since it was opened (long tasks of the Dot). */
  const val QUIET_MILLIS = 24 * 60 * 60_000L
  const val MAX_AGE_MILLIS = 72 * 60 * 60_000L
  const val MAX_THREADS = 30
  /** With Slack's cap for apps outside the workspace, never more than once a minute per thread. */
  const val RESTRICTED_MIN_MILLIS = 60_000L

  fun interval(thread: DotThread, now: Long, restricted: Boolean): Long {
    val quiet = (now - thread.activity).coerceAtLeast(0)
    val base = when {
      quiet < 5 * 60_000L -> 30_000L
      quiet < 60 * 60_000L -> 2 * 60_000L
      quiet < 6 * 60 * 60_000L -> 10 * 60_000L
      else -> 30 * 60_000L
    }
    return if (restricted) maxOf(base, RESTRICTED_MIN_MILLIS) else base
  }

  /** Still followed at [now]. */
  fun followed(thread: DotThread, now: Long): Boolean =
    now - thread.activity in -60_000L..QUIET_MILLIS && now - thread.at in -60_000L..MAX_AGE_MILLIS

  /** The threads kept: followed ones, the most recently active first, at most [MAX_THREADS]. */
  fun kept(threads: List<DotThread>, now: Long): List<DotThread> =
    threads.filter { followed(it, now) }.distinctBy { it.ts }.sortedByDescending { it.activity }.take(MAX_THREADS)

  fun due(thread: DotThread, now: Long, restricted: Boolean): Boolean =
    thread.more || thread.read == 0L || now - thread.read >= interval(thread, now, restricted) || now < thread.read

  /** Due threads in the order they should be read: pending pages, never read, then the most overdue. */
  fun plan(threads: List<DotThread>, now: Long, restricted: Boolean): List<String> =
    kept(threads, now).filter { due(it, now, restricted) }.sortedWith(
      compareByDescending<DotThread> { it.more }
        .thenByDescending { it.read == 0L }
        .thenByDescending { (now - it.read).toDouble() / interval(it, now, restricted) }
        .thenByDescending { it.activity },
    ).map { it.ts }

  /**
   * The threads after a read: [read] were read at [now] ([pending] of them stopped with pages left); [replies] had
   * new messages (their activity moves). A thread not followed any more is dropped.
   */
  fun after(threads: List<DotThread>, read: Collection<String>, pending: Collection<String>, replies: Collection<String>,
    now: Long): List<DotThread> = kept(threads.map { t ->
    if (t.ts !in read) t else t.copy(read = now, more = t.ts in pending, activity = if (t.ts in replies) maxOf(t.activity, now) else t.activity)
  }, now)

  /** The oldest activity of a followed thread that still waits for a read (due), for the diagnosis; null when none. */
  fun oldestPending(threads: List<DotThread>, now: Long, restricted: Boolean): Long? =
    kept(threads, now).filter { due(it, now, restricted) }.minOfOrNull { it.activity }
}
