package com.example.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.70.0: the inbox's pagination and its cursors per conversation and per thread ([DotInboxRound]). Each test is a
 * case the reader before 1.70.0 lost an order in: a history of more than one page, Slack's 15-object cap, a 429 in
 * the middle, a thread read after the channel's cursor had moved past its reply. JVM only.
 */
class DotInboxRoundTest {
  private val maxAge = 15 * 60_000L
  private val slack = FakeSlack(pageSize = 3)
  private val start = slack.ts(1_800_000_000L)
  private fun now() = (SlackText.millis(slack.newTs()) ?: 0L) + 1_000

  /** Every message the reads returned, in the order the inbox would handle them, across [rounds] reads. */
  private fun drain(state0: DotReadState, rounds: Int, budget: DotInboxRound.Budget, threads: List<String> = emptyList(),
    between: (Int) -> Unit = {}): Pair<List<String>, DotReadState> {
    var state = state0
    val seen = ArrayList<String>()
    repeat(rounds) { round ->
      between(round)
      val outcome = DotInboxRound.run(slack, state, threads, budget, now(), maxAge)
      seen += outcome.candidates.map { it.message.text }
      state = outcome.state
    }
    return seen to state
  }

  @Test fun `a history of several pages is read whole and the cursor reaches its newest message`() {
    repeat(7) { slack.say("#insto orden $it") }
    val outcome = DotInboxRound.run(slack, DotReadState("D0DM", start), emptyList(), DotInboxRound.Budget.NORMAL, now(), maxAge)
    assertEquals((0 until 7).map { "#insto orden $it" }, outcome.candidates.map { it.message.text })
    assertEquals(slack.channel.last().ts, outcome.state.cursor)
    assertNull(outcome.state.gap)
    assertEquals(3, slack.count("history"))
  }

  @Test fun `with one page per read the gap is filled before newer messages, and nothing is skipped or read twice`() {
    repeat(7) { slack.say("#insto orden $it") }
    val (seen, state) = drain(DotReadState("D0DM", start), rounds = 5, budget = DotInboxRound.Budget.RESTRICTED) { round ->
      if (round == 1) slack.say("#insto nueva")
    }
    assertEquals(((0 until 7).map { "#insto orden $it" } + "#insto nueva").sorted(), seen.sorted())
    assertEquals(seen.size, seen.toSet().size)
    assertEquals(slack.channel.last().ts, state.cursor)
    assertNull(state.gap)
  }

  @Test fun `a 429 on the second page keeps the first and leaves a gap, never a jump`() {
    repeat(5) { slack.say("#insto orden $it") }
    var calls = 0
    val limited = object : SlackPort by slack {
      override fun history(channel: String, oldest: String?, limit: Int, allMetadata: Boolean, cursor: String?, latest: String?) =
        if (++calls == 2) SlackApi.Result.Err(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = 30))
        else slack.history(channel, oldest, limit, allMetadata, cursor, latest)
    }
    val first = DotInboxRound.run(limited, DotReadState("D0DM", start), emptyList(), DotInboxRound.Budget.NORMAL, now(), maxAge)
    assertEquals(SlackError.RATE_LIMITED, first.error?.code)
    assertEquals(listOf(2, 3, 4).map { "#insto orden $it" }, first.candidates.map { it.message.text })
    assertEquals(start, first.state.cursor)
    assertNotNull(first.state.gap)
    val second = DotInboxRound.run(slack, first.state, emptyList(), DotInboxRound.Budget.NORMAL, now(), maxAge)
    assertEquals(listOf(0, 1).map { "#insto orden $it" }, second.candidates.map { it.message.text })
    assertEquals(slack.channel.last().ts, second.state.cursor)
    assertNull(second.state.gap)
  }

  @Test fun `a thread keeps its own cursor, a reply older than the channel's newest message is still read`() {
    val parent = slack.say("pedido de Insto", user = "U0ME")
    val state = DotReadState("D0DM", start)
    // The thread is not due this round (read once a minute): the reply waits while the channel moves on.
    slack.say("#insto respuesta en el hilo", thread = parent.ts)
    slack.channel[0] = slack.channel[0].copy(latestReply = null)
    slack.say("#insto en el canal")
    val first = DotInboxRound.run(slack, state, listOf(parent.ts), DotInboxRound.Budget.NORMAL, now(), maxAge) { false }
    assertEquals(listOf("pedido de Insto", "#insto en el canal"), first.candidates.map { it.message.text })
    assertTrue(SlackText.compareTs(first.state.cursor, slack.threads[parent.ts]!!.single().ts) > 0)
    val second = DotInboxRound.run(slack, first.state, listOf(parent.ts), DotInboxRound.Budget.NORMAL, now(), maxAge)
    assertEquals(listOf("#insto respuesta en el hilo"), second.candidates.map { it.message.text })
    val reply = second.candidates.single()
    assertEquals(parent.ts, reply.thread)
    assertEquals(reply.message.ts, second.state.threads[parent.ts])
    // The filter compares a reply with its thread's cursor, not the channel's (which would drop it as seen).
    assertTrue(SlackText.compareTs(reply.message.ts, reply.after) > 0)
  }

  @Test fun `a thread of several pages advances its cursor page by page`() {
    val parent = slack.say("pedido", user = "U0ME")
    val base = DotReadState("D0DM", slack.channel.last().ts)
    repeat(8) { slack.say("#insto r$it", thread = parent.ts) }
    val one = DotInboxRound.Budget(historyPages = 1, threadReads = 1, pagesPerThread = 2)
    val (seen, state) = drain(base, rounds = 3, budget = one, threads = listOf(parent.ts))
    assertEquals((0 until 8).map { "#insto r$it" }, seen)
    assertEquals(slack.threads[parent.ts]!!.last().ts, state.threads[parent.ts])
  }

  @Test fun `messages older than an order may live stop the pagination`() {
    repeat(9) { slack.say("#insto viejo $it") }
    val now = (SlackText.millis(slack.channel.last().ts) ?: 0L) + maxAge + 60_000
    val outcome = DotInboxRound.run(slack, DotReadState("D0DM", start), emptyList(), DotInboxRound.Budget.NORMAL, now, maxAge)
    assertEquals(1, slack.count("history"))
    assertNull(outcome.state.gap)
    assertEquals(slack.channel.last().ts, outcome.state.cursor)
  }

  @Test fun `threads no longer followed are forgotten and a failed thread read keeps its cursor`() {
    val parent = slack.say("pedido", user = "U0ME")
    slack.say("#insto r", thread = parent.ts)
    slack.errors["replies"] = ArrayDeque(listOf(SlackError(SlackError.SERVER)))
    val state = DotReadState("D0DM", start, threads = mapOf("1700000000.000100" to "1700000000.000100"))
    val outcome = DotInboxRound.run(slack, state, listOf(parent.ts), DotInboxRound.Budget.NORMAL, now(), maxAge)
    assertEquals(listOf("pedido"), outcome.candidates.map { it.message.text })
    assertEquals(mapOf(parent.ts to parent.ts), outcome.state.threads)
  }

  @Test fun `the state's file round trips and drops what is not valid`() {
    val state = DotReadState("C0CANAL", "1800000001.000100", "1800000000.000100", DotReadState.Gap("1800000005.000100", "1800000009.000100"),
      mapOf("1800000002.000100" to "1800000003.000100"))
    assertEquals(state, DotReadState.from(JSONObject(state.json().toString())))
    val broken = JSONObject().put("channel", "C0CANAL").put("cursor", "1800000001.000100")
      .put("gap", JSONObject().put("below", "1700000000.000100").put("top", "x"))
      .put("threads", JSONObject().put("no", "1800000003.000100").put("1800000002.000100", "nada"))
    assertEquals(DotReadState("C0CANAL", "1800000001.000100"), DotReadState.from(broken))
    assertNull(DotReadState.from(JSONObject().put("channel", "C0CANAL")))
  }

  @Test fun `a thread without its own cursor starts at the legacy cursor or its parent, whichever is later`() {
    val state = DotReadState("D0DM", "1800000010.000100", since = "1800000005.000100")
    assertEquals("1800000005.000100", state.threadCursor("1800000001.000100"))
    assertEquals("1800000007.000100", state.threadCursor("1800000007.000100"))
  }

  @Test fun `historyState never moves the cursor past an unread message`() {
    val s0 = DotReadState("D0DM", "10.000000")
    assertEquals(s0.copy(cursor = "15.000000"), DotInboxRound.historyState(s0, listOf("12.000000", "15.000000"), complete = true))
    assertEquals(s0, DotInboxRound.historyState(s0, emptyList(), complete = true))
    assertEquals(s0, DotInboxRound.historyState(s0, emptyList(), complete = false))
    val gap = DotInboxRound.historyState(s0, listOf("14.000000", "18.000000"), complete = false)
    assertEquals(DotReadState.Gap("14.000000", "18.000000"), gap.gap)
    assertEquals("10.000000", gap.cursor)
    val lower = DotInboxRound.historyState(gap, listOf("12.000000"), complete = false)
    assertEquals(DotReadState.Gap("12.000000", "18.000000"), lower.gap)
    assertEquals(s0.copy(cursor = "18.000000"), DotInboxRound.historyState(lower, listOf("11.000000"), complete = true))
  }
}
