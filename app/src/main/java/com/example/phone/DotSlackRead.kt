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
      val NORMAL = Budget(historyPages = 5, threadReads = 20, pagesPerThread = 3)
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
  )

  /**
   * [threads] are the threads to follow, newest first; [due] says whether a thread whose parent is not in the page
   * may be read now. [maxAgeMillis]: a message older than this is dropped anyway, so the history need not be read
   * further back.
   */
  fun run(slack: SlackPort, state: DotReadState, threads: List<String>, budget: Budget, now: Long, maxAgeMillis: Long,
    due: (String) -> Boolean = { true }): Outcome {
    val read = ArrayList<SlackMessage>()
    var error: SlackError? = null
    var restricted = false
    var complete = false
    var pageCursor: String? = null
    val latest = state.gap?.below
    for (page in 0 until budget.historyPages) {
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
        when (val result = slack.replies(state.channel, thread, from, replyPage)) {
          is SlackApi.Result.Err -> { if (result.error.code == SlackError.RATE_LIMITED) error = result.error; stop = true }
          is SlackApi.Result.Ok -> {
            val replies = result.value.messages.filter { it.ts != thread && SlackText.millis(it.ts) != null && SlackText.compareTs(it.ts, from) > 0 }
            replies.forEach { candidates.putIfAbsent(it.ts, Candidate(it, thread, from)) }
            // Oldest first: the thread's cursor is the newest reply read, never past one that was not.
            replies.map { it.ts }.maxWithOrNull(SlackText::compareTs)?.let { if (SlackText.compareTs(it, cursor) > 0) cursor = it }
            if (!result.value.hasMore || result.value.cursor == null) stop = true else replyPage = result.value.cursor
          }
        }
        if (stop) break
      }
      threadCursors[thread] = cursor
      if (error?.code == SlackError.RATE_LIMITED) break
    }
    // Threads no longer followed are forgotten with their cursors.
    val followed = threads.toSet()
    val kept = threadCursors.filterKeys { it in followed }
    val ordered = candidates.values.sortedWith { a, b -> SlackText.compareTs(a.message.ts, b.message.ts) }
    return Outcome(ordered, next.copy(threads = kept), error, restricted, threadsRead)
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
