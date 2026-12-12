package com.example.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.74.0: the end-to-end probe ([DotEcho]) against a fake Slack read through [DotInboxRound], as the inbox does. The
 * author, the channel, the thread, the code and the deadline are each checked; a late answer, a read that failed and
 * a changed conversation are not a verification. JVM only.
 */
class DotEchoTest {
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", "B0DOT", "D0DM", "Dot", 0L, agentChannelId = "C0CANAL")
  private val slack = FakeSlack()

  private fun millis(ts: String) = SlackText.millis(ts)!!

  /** The probe's parent message, as [DotSlackSetup.verify] posts it. */
  private fun probe(kind: DotEchoProbe.Kind = DotEchoProbe.Kind.TEXT): DotEchoProbe {
    val parent = slack.say("Prueba de Insto", user = "U0ME")
    return DotEchoProbe("eco-0a1b2c3d", kind, "C0CANAL", parent.ts, millis(parent.ts))
  }

  private fun read(probe: DotEchoProbe, now: Long, channel: String = "C0CANAL"): Pair<DotInboxRound.Outcome, DotEchoResult?> {
    val state = DotReadState(channel, SlackText.ts(probe.sentAt - 1_000))
    val outcome = DotInboxRound.run(slack, state, listOf(probe.threadTs), DotInboxRound.Budget.NORMAL, now, 3_600_000L)
    val threads = if (outcome.error == null) outcome.threadsRead else emptyList()
    return outcome to DotEcho.settle(probe, outcome.candidates.map { it.message to it.thread }, threads, channel, config, now)
  }

  @Test fun `the code answered by the Dot in the thread, in time, verifies it with its latency`() {
    val probe = probe()
    val reply = slack.say("eco-0a1b2c3d", thread = probe.threadTs)
    val (_, result) = read(probe, millis(reply.ts) + 5_000)
    assertEquals(DotEchoResult.Outcome.VERIFIED, result!!.outcome)
    assertEquals(millis(reply.ts) - probe.sentAt, result.latencyMillis)
  }

  @Test fun `the Dot's bot id counts, any other author does not`() {
    val probe = probe()
    slack.say("eco-0a1b2c3d", user = "U0OTRO", thread = probe.threadTs)
    slack.say("eco-0a1b2c3d", user = "U0ME", thread = probe.threadTs)
    assertNull(read(probe, probe.sentAt + 60_000).second)
    val bot = SlackMessage(slack.newTs(), null, "B0DOT", "bot_message", "eco-0a1b2c3d")
    assertTrue(DotEcho.answers(probe, bot, probe.threadTs, "C0CANAL", config))
  }

  @Test fun `the code outside the thread, in another channel or edited does not count`() {
    val probe = probe()
    val elsewhere = slack.say("eco-0a1b2c3d")
    assertFalse(DotEcho.answers(probe, elsewhere, null, "C0CANAL", config))
    val inThread = SlackMessage(slack.newTs(), "U0DOT", null, null, "eco-0a1b2c3d", threadTs = probe.threadTs)
    assertFalse(DotEcho.answers(probe, inThread, probe.threadTs, "C0OTRO", config))
    assertFalse(DotEcho.answers(probe, inThread.copy(edited = true), probe.threadTs, "C0CANAL", config))
    assertFalse("another code", DotEcho.answers(probe, inThread.copy(text = "eco-0a1b2c3e"), probe.threadTs, "C0CANAL", config))
    assertFalse("a longer code", DotEcho.answers(probe, inThread.copy(text = "eco-0a1b2c3d9"), probe.threadTs, "C0CANAL", config))
    assertTrue(DotEcho.answers(probe, inThread.copy(text = "Listo: `eco-0a1b2c3d`"), probe.threadTs, "C0CANAL", config))
  }

  @Test fun `an answer written after the deadline is a late answer, and the read thread confirms the failure`() {
    val probe = probe()
    // The reply's own ts is past the window, whatever time it is read at.
    slack.say("eco-0a1b2c3d", at = SlackText.ts(probe.expiresAt + 30_000), thread = probe.threadTs)
    val (_, result) = read(probe, probe.expiresAt + 60_000)
    assertEquals(DotEchoResult.Outcome.FAILED, result!!.outcome)
  }

  @Test fun `a read that failed is never a confirmed failure, and waits until it can read`() {
    val probe = probe()
    slack.errors["replies"] = ArrayDeque(listOf(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = 30)))
    slack.errors["history"] = ArrayDeque(listOf(SlackError(SlackError.NETWORK)))
    assertNull(read(probe, probe.expiresAt + 60_000).second)
    // A day later and still unread: unverified, not failed.
    assertEquals(DotEchoResult.Outcome.UNVERIFIED,
      DotEcho.settle(probe, emptyList(), emptyList(), "C0CANAL", config, probe.expiresAt + DotEcho.GIVE_UP_MILLIS + 1)!!.outcome)
  }

  @Test fun `before the deadline a missing answer still waits`() {
    val probe = probe()
    assertNull(read(probe, probe.sentAt + 60_000).second)
  }

  @Test fun `a changed conversation leaves the probe unverified`() {
    val probe = probe()
    val moved = config.copy(agentChannelId = "C0NUEVO")
    assertEquals(DotEchoResult.Outcome.UNVERIFIED, DotEcho.settle(probe, emptyList(), emptyList(), "C0NUEVO", moved, probe.sentAt)!!.outcome)
  }

  @Test fun `codes are random and valid, and the texts never carry an order line`() {
    val codes = (1..50).map { DotEcho.newCode() }.toSet()
    assertEquals(50, codes.size)
    assertTrue(codes.all(DotEcho::validCode))
    val probe = probe(DotEchoProbe.Kind.FILE)
    assertTrue(SlackText.orders(DotEcho.message(probe)).isEmpty())
    assertFalse("the file probe's message never shows the code", DotEcho.message(probe).contains(probe.code))
    assertTrue(DotEcho.fileContent(probe).contains(probe.code))
  }

  @Test fun `the probe and its result survive the status file, without content`() {
    val probe = probe()
    val status = DotSlackStatus(echo = probe, echoResult = DotEchoResult(5L, DotEchoResult.Outcome.VERIFIED, DotEchoProbe.Kind.FILE, 1_200L),
      attachmentVerifiedAt = 5L, inboxOkAt = 7L)
    val back = DotSlackStatus.from(JSONObject(status.json().toString()))
    assertEquals(status, back)
    assertTrue(back.attachmentsVerified)
    // A status file of 1.73.0 still reads, without a probe.
    assertNull(DotSlackStatus.from(JSONObject("{\"auth_at\":1}")).echo)
  }

  @Test fun `the line tells verified, waiting, failed and never tested apart`() {
    val ago = { _: Long -> "hace 1 min" }
    assertTrue(DotEcho.line("Dot", null, null, 0, ago).contains("sin verificar"))
    val probe = probe()
    assertTrue(DotEcho.line("Dot", probe, null, probe.sentAt, ago).contains("esperando"))
    assertTrue(DotEcho.line("Dot", null, DotEchoResult(1, DotEchoResult.Outcome.VERIFIED, DotEchoProbe.Kind.TEXT, 14_000), 2, ago)
      .contains("respondió en 14 s"))
    assertTrue(DotEcho.line("Dot", null, DotEchoResult(1, DotEchoResult.Outcome.FAILED, DotEchoProbe.Kind.TEXT, reason = "x"), 2, ago)
      .contains("falló"))
  }
}
