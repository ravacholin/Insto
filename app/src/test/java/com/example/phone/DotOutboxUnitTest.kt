package com.example.phone

import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.74.0: one send is one request ([DotOutboxUnit]). Short texts go as before; a long text is one message, or one text
 * file once the Dot proved it reads attachments; items queued in parts before the update finish in parts. JVM only.
 */
class DotOutboxUnitTest {
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0DM", "Dot", 0L, agentChannelId = "C0CANAL")
  private val slack = FakeSlack()
  private val now = 1_800_000_000_000L

  private class MemoryStore : DotOutboxSender.Store {
    val items = ConcurrentHashMap<String, DotOutboxItem>()
    override fun update(id: String, change: (DotOutboxItem) -> DotOutboxItem): DotOutboxItem? = synchronized(this) {
      val current = items[id] ?: return null
      change(current).also { items[id] = it }
    }
  }

  private val store = MemoryStore()
  private val long = (1..400).joinToString("\n") { "Renglón $it del pedido largo, con <signos> & detalles." }

  private fun queue(item: DotOutboxItem) = item.also { store.items[it.id] = it }
  private fun text(text: String, chunked: Boolean = false) = queue(DotOutboxItem("id-1", DotOutboxItem.Kind.REQUEST, text, createdAt = now,
    teamId = "T0TEAM", channelId = "C0CANAL", agentId = "U0DOT", chunked = chunked))

  @Test fun `the plan keeps short texts direct and a long one a single unit`() {
    assertEquals(DotOutboxUnit.Plan.DIRECT, DotOutboxUnit.plan("prendé la luz", attachmentsVerified = true))
    assertTrue(SlackText.escape(long).length > SlackText.MAX_CHARS)
    assertEquals(DotOutboxUnit.Plan.SINGLE, DotOutboxUnit.plan(long, attachmentsVerified = false))
    assertEquals(DotOutboxUnit.Plan.ATTACHMENT, DotOutboxUnit.plan(long, attachmentsVerified = true))
    assertEquals("past one message's limit, a file even unverified", DotOutboxUnit.Plan.ATTACHMENT,
      DotOutboxUnit.plan("x".repeat(DotOutboxUnit.SINGLE_MAX + 1), attachmentsVerified = false))
  }

  @Test fun `a long text is one message, never several`() {
    val after = DotOutboxSender.attempt(slack, config, store, text(long), { now })
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(1, slack.count("post"))
    assertEquals(SlackText.escape(long), slack.channel.single().text)
  }

  @Test fun `a long text that died in flight is found by its id and not sent again`() {
    val item = text(long)
    slack.afterPost = { throw IllegalStateException("proceso muerto") }
    runCatching { DotOutboxSender.attempt(slack, config, store, item, { now }) }
    slack.afterPost = null
    val after = DotOutboxSender.attempt(slack, config, store, store.items.getValue(item.id), { now })
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(1, slack.count("post"))
  }

  @Test fun `an item queued in parts before the update finishes in parts, from where it was`() {
    val legacy = DotOutboxItem.from(JSONObject(text(long).json().toString()).apply { remove("chunked") })
    assertTrue(legacy.chunked)
    val parts = SlackText.chunks(SlackText.escape(long)).size
    assertTrue(parts > 1)
    queue(legacy.copy(sentParts = 1))
    val after = DotOutboxSender.attempt(slack, config, store, store.items.getValue(legacy.id), { now })
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(parts - 1, slack.count("post"))
    assertFalse("new items are one unit", DotOutboxItem.from(JSONObject(text("x").json().toString())).chunked)
  }

  @Test fun `as an attachment it is one upload with instructions, and its thread is followed`() {
    val dir: File = Files.createTempDirectory("insto-unit").toFile()
    val body = File(dir, "id-1.txt").apply { writeText(long) }
    val item = queue(DotOutboxUnit.asAttachment(text(long), body.absolutePath))
    assertEquals("text/plain", item.mimeType)
    assertTrue(item.text!!.contains(item.fileName!!))
    assertTrue("the instructions are never an order", SlackText.orders(item.text!!).isEmpty())
    val after = DotOutboxSender.attempt(slack, config, store, item, { now })
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(0, slack.count("post"))
    assertEquals(1, slack.count("completeUpload"))
    assertEquals(item.text, slack.comments.single().second)
    assertTrue("the share's ts, for the replies in its thread", SlackText.millis(after.ts) != null)
  }

  @Test fun `an upload Slack had not shared yet has no thread rather than an empty one`() {
    val dir: File = Files.createTempDirectory("insto-unit").toFile()
    slack.shareTs = false
    val item = queue(DotOutboxUnit.asAttachment(text(long), File(dir, "b.txt").apply { writeText(long) }.absolutePath))
    val after = DotOutboxSender.attempt(slack, config, store, item, { now })
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertNull(after.ts)
  }
}
