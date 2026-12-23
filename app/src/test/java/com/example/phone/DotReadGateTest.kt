package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.95.0: a notice that arrives during the wait between reads leaves one read pending; none is dropped. JVM only. */
class DotReadGateTest {
  private class Timer(val at: Long, val work: () -> Unit)

  private var elapsed = 1_000_000L
  private var skew = 1_800_000_000_000L
  private val wall get() = elapsed + skew
  private val timers = ArrayList<Timer>()
  private var armed = 0
  private val gate = DotReadGate({ elapsed }, { wall }, { delay, work -> armed++; timers += Timer(elapsed + delay, work) })
  private var spacing = 10_000L
  private var blockedUntil = 0L
  private val reads = ArrayList<Long>()
  private var queueFull = false
  private var answer: () -> Boolean = { false }

  /** As [DotSlackInbox.readSoon]: a read, and another request when it ended in a 429 worth asking again. */
  private fun notice() {
    gate.request(spacing, blockedUntil, ::notice) {
      if (queueFull) false
      else { reads += elapsed; if (gate.finished(answer())) notice(); true }
    }
  }

  private fun pass(millis: Long) {
    val end = elapsed + millis
    while (true) {
      val next = timers.filter { it.at <= end }.minByOrNull { it.at } ?: break
      timers -= next
      elapsed = maxOf(elapsed, next.at)
      next.work()
    }
    elapsed = end
  }

  @Test fun `a burst inside the wait leaves one read for its end`() {
    val first = elapsed
    notice()
    repeat(5) { pass(1_000); notice() }
    assertEquals(listOf(first), reads)
    assertEquals(1, armed)
    pass(60 * 60_000)
    assertEquals(listOf(first, first + 10_000), reads)
    assertTrue("no polling afterwards", timers.isEmpty())
  }

  @Test fun `with Slack's limit the pending read waits the whole minute`() {
    spacing = 60_000
    val first = elapsed
    notice(); pass(20_000); notice()
    pass(39_000)
    assertEquals(1, reads.size)
    pass(1_000)
    assertEquals(listOf(first, first + 60_000), reads)
  }

  @Test fun `Retry-After holds even when the spacing is over`() {
    blockedUntil = wall + 45_000
    val start = elapsed
    notice(); pass(30_000); notice()
    assertTrue(reads.isEmpty())
    pass(60_000)
    assertEquals(listOf(start + 45_000), reads)
  }

  @Test fun `a Retry-After that grew while waiting is respected on waking`() {
    val first = elapsed
    notice(); pass(1_000); notice()
    blockedUntil = wall + 30_000
    pass(60_000)
    assertEquals(listOf(first, first + 31_000), reads)
  }

  @Test fun `a 429 is asked again when Slack allows it, and given up when an order would have expired`() {
    val start = elapsed
    answer = { blockedUntil = wall + 30_000; true }
    notice()
    pass(60_000)
    assertEquals(listOf(start, start + 30_000, start + 60_000), reads)
    pass(60 * 60_000)
    assertTrue(reads.last() - start <= InstinctMailboxSignature.MAX_AGE_MILLIS + 30_000)
    assertTrue(timers.isEmpty())
  }

  @Test fun `a full queue keeps the notice instead of losing it`() {
    queueFull = true
    notice()
    assertTrue(reads.isEmpty())
    queueFull = false
    pass(10_000)
    assertEquals(1, reads.size)
  }

  @Test fun `a timer that Android dropped does not hold the next notice`() {
    notice(); pass(1_000); notice()
    timers.clear()
    elapsed += 12_000
    notice()
    assertEquals(2, reads.size)
  }

  @Test fun `an order noticed during the wait is read in time and runs once`() {
    val slack = FakeSlack()
    var state = DotReadState("D0DM", slack.ts(1_800_000_000L))
    skew = 1_800_000_060_000L - elapsed
    val ran = LinkedHashMap<String, Int>()
    var limitedOnce = true
    answer = {
      if (limitedOnce && reads.size == 2) { limitedOnce = false; slack.errors["history"] = ArrayDeque(listOf(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = 20))) }
      val outcome = DotInboxRound.run(slack, state, emptyList(), DotInboxRound.Budget.NORMAL, wall, InstinctMailboxSignature.MAX_AGE_MILLIS)
      state = outcome.state
      outcome.candidates.forEach { ran.merge(it.message.text, 1, Int::plus) }
      (outcome.error?.code == SlackError.RATE_LIMITED).also { if (it) blockedUntil = wall + 20_000 }
    }
    slack.say("#insto primera"); notice()
    pass(2_000)
    slack.say("#insto segunda"); notice(); notice()
    pass(10 * 60_000)
    assertEquals(mapOf("#insto primera" to 1, "#insto segunda" to 1), ran)
    assertEquals("the first, the 429 and its retry", 3, reads.size)
    assertFalse(timers.isNotEmpty())
  }
}
