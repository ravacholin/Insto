package com.example.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.74.0: which threads a read asks Slack for ([DotThreadPlanner]), driven with [DotInboxRound] and a fake Slack: old
 * threads are not starved by recent ones, pending pages come first, a 429 stops the round, the state survives a
 * restart (a JSON round trip, also from a file of 1.73.0) and the metrics count without content. JVM only.
 */
class DotThreadPlannerTest {
  private val slack = FakeSlack()
  private var now = 1_800_000_000_000L

  private fun thread(ts: String, minutesAgo: Long, read: Long = 0L, more: Boolean = false) =
    DotThread(ts, now - minutesAgo * 60_000L, now - minutesAgo * 60_000L, read, more)

  @Test fun `the interval grows with the quiet time and respects Slack's cap`() {
    assertEquals(30_000L, DotThreadPlanner.interval(thread("1.1", 1), now, restricted = false))
    assertEquals(2 * 60_000L, DotThreadPlanner.interval(thread("1.1", 30), now, restricted = false))
    assertEquals(10 * 60_000L, DotThreadPlanner.interval(thread("1.1", 120), now, restricted = false))
    assertEquals(30 * 60_000L, DotThreadPlanner.interval(thread("1.1", 600), now, restricted = false))
    assertEquals(60_000L, DotThreadPlanner.interval(thread("1.1", 1), now, restricted = true))
  }

  @Test fun `a thread with pages left comes first, then the never read, then the most overdue`() {
    val threads = listOf(
      thread("1.000001", 1, read = now - 40_000L),           // recent, a little overdue
      thread("1.000002", 600, read = now - 3 * 60 * 60_000L), // old and very overdue
      thread("1.000003", 300, read = now - 60_000L, more = true),
      thread("1.000004", 2),                                 // never read
      thread("1.000005", 1, read = now - 5_000L),            // just read: not due
    )
    assertEquals(listOf("1.000003", "1.000004", "1.000002", "1.000001"), DotThreadPlanner.plan(threads, now, restricted = false))
  }

  @Test fun `threads stop being followed a day after their last activity and three days after they opened`() {
    assertFalse(DotThreadPlanner.followed(thread("1.1", 25 * 60), now))
    val active = DotThread("1.2", now - 70 * 60 * 60_000L, activity = now - 60_000L)
    assertTrue("a long task of the Dot keeps its thread", DotThreadPlanner.followed(active, now))
    assertFalse(DotThreadPlanner.followed(active.copy(at = now - 73 * 60 * 60_000L), now))
    val many = (1..50).map { thread("1.${100000 + it}", it.toLong()) }
    assertEquals(DotThreadPlanner.MAX_THREADS, DotThreadPlanner.kept(many, now).size)
  }

  @Test fun `many recent threads never starve an older one`() {
    val parents = (1..25).map { slack.say("pedido $it", user = "U0ME") }
    val old = parents.first()
    slack.say("#insto ver estado", thread = old.ts)
    // The old thread was opened hours ago; every other one is recent and active.
    var threads = parents.mapIndexed { i, p ->
      if (i == 0) DotThread(p.ts, now - 5 * 60 * 60_000L, now - 5 * 60 * 60_000L) else DotThread(p.ts, now - 60_000L, now - 60_000L)
    }
    var state = DotReadState("C0CANAL", SlackText.ts(now))
    val read = HashSet<String>()
    repeat(4) {
      val outcome = DotInboxRound.run(slack, state, DotThreadPlanner.plan(threads, now, false), DotInboxRound.Budget.NORMAL, now,
        Long.MAX_VALUE, followed = threads.map { it.ts })
      read += outcome.threadsRead
      threads = DotThreadPlanner.after(threads, outcome.threadsRead, outcome.threadsPending, outcome.threadsWithReplies, now)
      state = outcome.state
      now += 35_000L
    }
    assertTrue("the old thread was read", old.ts in read)
    assertEquals("every thread got a turn", parents.map { it.ts }.toSet(), read)
  }

  @Test fun `a thread whose pages ran out is pending, and its cursor is kept while others are read`() {
    slack.pageSize = 2
    val parent = slack.say("pedido", user = "U0ME")
    repeat(9) { slack.say("respuesta $it", thread = parent.ts) }
    val state = DotReadState("C0CANAL", SlackText.ts(now))
    val outcome = DotInboxRound.run(slack, state, listOf(parent.ts), DotInboxRound.Budget.NORMAL, now, Long.MAX_VALUE,
      followed = listOf(parent.ts, "1700000000.000001"))
    assertTrue(parent.ts in outcome.threadsPending)
    assertTrue(parent.ts in outcome.threadsWithReplies)
    val next = DotInboxRound.run(slack, outcome.state.copy(threads = outcome.state.threads + ("1700000000.000001" to "1700000000.000002")),
      emptyList(), DotInboxRound.Budget.NORMAL, now, Long.MAX_VALUE, followed = listOf(parent.ts, "1700000000.000001"))
    assertEquals("an unread followed thread keeps its cursor", "1700000000.000002", next.state.threads["1700000000.000001"])
    assertEquals(outcome.state.threads[parent.ts], next.state.threads[parent.ts])
  }

  @Test fun `a 429 stops the round, counts as limited and reads no more threads`() {
    val parents = (1..3).map { slack.say("pedido $it", user = "U0ME") }
    parents.forEach { slack.say("respuesta", thread = it.ts) }
    slack.errors["replies"] = ArrayDeque(listOf(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = 20)))
    val outcome = DotInboxRound.run(slack, DotReadState("C0CANAL", SlackText.ts(now)), parents.map { it.ts },
      DotInboxRound.Budget.NORMAL, now, Long.MAX_VALUE)
    assertEquals(SlackError.RATE_LIMITED, outcome.error?.code)
    assertEquals(1, outcome.threadsRead.size)
    val metrics = DotReadMetrics().plus(now, outcome.requests, outcome.threadsRead.size, limited = true, roundMillis = 120, answerLatency = null)
    assertEquals(1, metrics.limited)
    assertEquals(2, metrics.requests)
  }

  @Test fun `the threads and the metrics survive a restart, and a file of 1_73_0 still reads`() {
    val thread = DotThread("1800000000.000100", now - 1_000, now - 500, now - 100, more = true)
    assertEquals(thread, DotThread.from(JSONObject(thread.json().toString())))
    val legacy = DotThread.from(JSONObject().put("ts", "1800000000.000100").put("at", now))!!
    assertEquals(now, legacy.activity)
    assertEquals(0L, legacy.read)
    assertNull(DotThread.from(JSONObject().put("ts", "no").put("at", now)))
    val status = DotSlackStatus(inboxBlockedUntil = now + 30_000, metrics = DotReadMetrics(now, 3, 7, 4, 1, 900, 12_000))
    assertEquals(status, DotSlackStatus.from(JSONObject(status.json().toString())))
  }

  @Test fun `metrics start again after a week`() {
    val old = DotReadMetrics(since = now - 8 * 24 * 60 * 60_000L, reads = 100)
    assertEquals(1, old.plus(now, 1, 0, false, 10, null).reads)
  }
}
