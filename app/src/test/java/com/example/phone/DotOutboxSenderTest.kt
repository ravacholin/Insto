package com.example.phone

import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.70.0: the outbox's attempt ([DotOutboxSender]) against a fake Slack. Process deaths between a request and its
 * answer, incomplete searches, a changed destination, rate limits and «Descartar» during a send. JVM only.
 */
class DotOutboxSenderTest {
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0DM", "Dot", 0L, agentChannelId = "C0CANAL")
  private val slack = FakeSlack()
  private var now = 1_800_000_000_000L
  private val clock = { now }

  /** The outbox's file: survives a «dead process» (an exception thrown out of [DotOutboxSender.attempt]). */
  private class MemoryStore : DotOutboxSender.Store {
    val items = ConcurrentHashMap<String, DotOutboxItem>()
    override fun update(id: String, change: (DotOutboxItem) -> DotOutboxItem): DotOutboxItem? = synchronized(this) {
      val current = items[id] ?: return null
      change(current).also { items[id] = it }
    }
  }

  private val store = MemoryStore()

  private fun queued(text: String = "prendé la luz", kind: DotOutboxItem.Kind = DotOutboxItem.Kind.REQUEST, channel: String? = "C0CANAL",
    thread: String? = null, team: String? = "T0TEAM", agent: String? = "U0DOT"): DotOutboxItem =
    DotOutboxItem("id-${store.items.size}", kind, text, threadTs = thread, createdAt = now, teamId = team, channelId = channel, agentId = agent)
      .also { store.items[it.id] = it }

  private fun attempt(item: DotOutboxItem) = DotOutboxSender.attempt(slack, config, store, store.items[item.id] ?: item, clock)

  @Test fun `a process that dies after Slack took the message never sends it twice`() {
    val item = queued()
    slack.afterPost = { throw IllegalStateException("proceso muerto") }
    runCatching { attempt(item) }
    assertTrue("marked before the request", store.items[item.id]!!.uncertain)
    slack.afterPost = null
    val after = attempt(item)
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(1, slack.count("post"))
    assertEquals(slack.channel.single().ts, after.ts)
  }

  @Test fun `a process that dies before the request reached Slack sends it once, after checking`() {
    val item = queued()
    slack.errors["post"] = ArrayDeque(listOf(SlackError(SlackError.TIMEOUT, uncertain = true)))
    attempt(item)
    assertTrue(store.items[item.id]!!.uncertain)
    val after = attempt(item)
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(2, slack.count("post"))
    assertEquals(1, slack.channel.size)
    assertEquals(1, slack.count("history"))
  }

  @Test fun `a doubtful reply in a thread is searched in the thread, with its metadata`() {
    val parent = slack.say("#insto prender la luz")
    val item = queued(text = "listo", kind = DotOutboxItem.Kind.ACK, thread = parent.ts)
    slack.afterPost = { throw IllegalStateException("proceso muerto") }
    runCatching { attempt(item) }
    slack.afterPost = null
    assertEquals(DotOutboxItem.State.SENT, attempt(item).state)
    assertEquals(1, slack.count("post"))
    assertEquals(1, slack.count("replies:${parent.ts}"))
  }

  @Test fun `an incomplete search is not not-found, nothing is posted until it can be read to the end`() {
    slack.pageSize = 1
    val item = queued()
    store.update(item.id) { it.copy(uncertain = true) }
    repeat(DotOutboxSearch.MAX_PAGES + 2) { slack.say("otro mensaje", user = "U0OTRO") }
    val after = attempt(item)
    assertEquals(DotOutboxItem.State.PENDING, after.state)
    assertTrue(after.uncertain)
    assertEquals(SlackError.SEARCH_INCOMPLETE, after.error)
    assertEquals(0, slack.count("post"))
    assertEquals(DotOutboxSearch.MAX_PAGES, slack.count("history"))
    assertFalse(DotOutboxPolicy.cancellable(after))
  }

  @Test fun `a failed search read waits too`() {
    val item = queued()
    store.update(item.id) { it.copy(uncertain = true) }
    slack.errors["history"] = ArrayDeque(listOf(SlackError(SlackError.NETWORK)))
    val after = attempt(item)
    assertTrue(after.uncertain)
    assertEquals(0, slack.count("post"))
  }

  @Test fun `an upload that died after its completion is found by name, not uploaded again`() {
    val file = Files.createTempFile("insto", ".m4a").toFile().apply { writeText("audio"); deleteOnExit() }
    val item = DotOutboxItem("id-file", DotOutboxItem.Kind.FILE, null, file = file.absolutePath, fileName = "nota.m4a",
      mimeType = "audio/mp4", createdAt = now, teamId = "T0TEAM", channelId = "C0CANAL", agentId = "U0DOT").also { store.items[it.id] = it }
    slack.afterPost = { throw IllegalStateException("proceso muerto") }
    runCatching { attempt(item) }
    slack.afterPost = null
    assertEquals(DotOutboxItem.State.SENT, attempt(item).state)
    assertEquals(1, slack.count("completeUpload"))
    assertEquals(1, slack.count("files"))
  }

  @Test fun `a send queued for another conversation, agent or workspace goes nowhere`() {
    for (item in listOf(queued(channel = "D0DM"), queued(agent = "U0OTRO"), queued(team = "T0OTRO"))) {
      val after = attempt(item)
      assertEquals(SlackError.DESTINATION_CHANGED, after.error)
      assertEquals(DotOutboxItem.State.PENDING, after.state)
    }
    assertEquals(0, slack.count("post"))
  }

  @Test fun `an item saved before 1_70_0 has no binding and goes to the configured conversation`() {
    val legacy = JSONObject().put("id", "viejo").put("kind", "REQUEST").put("text", "hola").put("created_at", now).put("state", "PENDING")
    val item = DotOutboxItem.from(legacy)
    assertNull(item.teamId); assertNull(item.channelId); assertNull(item.agentId)
    store.items[item.id] = item
    assertEquals(DotOutboxItem.State.SENT, attempt(item).state)
    assertEquals(listOf("post:C0CANAL"), slack.calls)
    val bound = queued()
    assertEquals(bound, DotOutboxItem.from(JSONObject(bound.json().toString())))
  }

  @Test fun `a 429 waits Slack's Retry-After and is not doubtful`() {
    val item = queued()
    slack.errors["post"] = ArrayDeque(listOf(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = 42)))
    val after = attempt(item)
    assertEquals(now + 42_000, after.nextAt)
    assertFalse(after.uncertain)
    assertTrue(DotOutboxPolicy.cancellable(after))
  }

  @Test fun `a definite refusal clears the mark, so Descartar works, and a long text goes on from the part that failed`() {
    // In parts: an item queued before 1.76.0 (one unit since, DotOutboxUnitTest).
    val item = queued(text = "x".repeat(SlackText.MAX_CHARS + 10)).copy(chunked = true).also { store.items[it.id] = it }
    var calls = 0
    val flaky = object : SlackPort by slack {
      override fun post(channel: String, text: String, id: String, threadTs: String?) =
        if (++calls == 2) SlackApi.Result.Err(SlackError("channel_not_found")) else slack.post(channel, text, id, threadTs)
    }
    val first = DotOutboxSender.attempt(flaky, config, store, store.items[item.id]!!, clock)
    assertEquals(1, first.sentParts)
    assertFalse(first.uncertain)
    assertFalse("a part is already in Slack", DotOutboxPolicy.cancellable(first))
    val second = DotOutboxSender.attempt(flaky, config, store, first, clock)
    assertEquals(DotOutboxItem.State.SENT, second.state)
    assertEquals(listOf(item.partId(0), item.partId(1)), slack.channel.map { it.instoId })
  }

  @Test fun `Descartar while a request is in flight does not drop it`() {
    val item = queued()
    val inFlight = CountDownLatch(1)
    val release = CountDownLatch(1)
    slack.afterPost = { inFlight.countDown(); release.await(5, TimeUnit.SECONDS) }
    val sender = Thread { attempt(item) }.apply { start() }
    assertTrue(inFlight.await(5, TimeUnit.SECONDS))
    // What DotOutbox.cancel does, on another thread while the post waits for its answer.
    val cancelled = store.update(item.id) { if (DotOutboxPolicy.cancellable(it)) it.copy(state = DotOutboxItem.State.FAILED) else it }
    assertEquals(DotOutboxItem.State.PENDING, cancelled?.state)
    release.countDown()
    sender.join(5_000)
    assertEquals(DotOutboxItem.State.SENT, store.items[item.id]!!.state)
  }
}
