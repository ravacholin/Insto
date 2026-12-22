package com.example.phone

import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.76.0: a failed or expired send kept in «Pedidos en espera» with any file, and sent again with the same id
 * ([DotOutboxRecovery], [PendingRequestStore.keepSend], [PendingRequestStore.takeForResend]). Restarts are a new
 * store on the same folder; the outbox is the in-memory store of [DotOutboxSender]. JVM only.
 */
class DotRecoveryTest {
  private val dir: File = Files.createTempDirectory("insto-recovery").toFile()
  private var now = 1_800_000_000_000L
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0DM", "Dot", 0L, agentChannelId = "C0CANAL")
  private val slack = FakeSlack()

  private class MemoryStore : DotOutboxSender.Store {
    val items = ConcurrentHashMap<String, DotOutboxItem>()
    override fun update(id: String, change: (DotOutboxItem) -> DotOutboxItem): DotOutboxItem? = synchronized(this) {
      val current = items[id] ?: return null
      change(current).also { items[id] = it }
    }
  }

  private fun store() = PendingRequestStore(dir) { now }

  private fun send(kind: DotOutboxItem.Kind = DotOutboxItem.Kind.FILE, text: String? = "Revisá esto", fileName: String? = "informe.pdf",
    mime: String? = "application/pdf") = DotOutboxItem("envio-1", kind, text, fileName = fileName, mimeType = mime, createdAt = now,
    teamId = "T0TEAM", channelId = "C0CANAL", agentId = "U0DOT")

  private fun file(name: String, body: String) = File(dir.parentFile, "${dir.name}-$name").apply { writeText(body) }

  @Test fun `any file is kept with its MIME type, name, instructions, id and destination, and survives a restart`() {
    val pdf = file("informe.pdf", "%PDF")
    val kept = store().keepSend(send(), pdf, "No se pudo mandar a Dot.")
    assertNotNull(kept)
    pdf.delete() // the outbox deletes its own copy only after this
    val back = store().list().single()
    assertEquals("application/pdf", back.mimeType)
    assertEquals("Revisá esto", back.text)
    assertEquals("envio-1", back.send!!.id)
    assertEquals("informe.pdf", back.send!!.fileName)
    assertEquals("C0CANAL", back.send!!.channelId)
    assertNull("the outbox's path is not kept", back.send!!.file)
    assertEquals("%PDF", store().audioOf(back)!!.readText())
    assertEquals(DotDelivery.FAILED, back.delivery)
  }

  @Test fun `keeping the same send twice (an expiry that ran again after a crash) is one row`() {
    val first = store().keepSend(send(), file("a.png", "png"), "x")
    val second = store().keepSend(send(), file("b.png", "png"), "x")
    assertEquals(first!!.id, second!!.id)
    assertEquals(1, store().list().size)
  }

  @Test fun `five sends that expire together are all kept with their files, and the panel's limit is still three`() {
    (1..4).forEach { store().add(null, null, "pedido del panel $it", "Sin conexión"); now += 1_000 }
    (1..5).forEach { assertNotNull(store().keepSend(send().copy(id = "envio-$it"), file("$it.pdf", "pdf $it"), "x")) }
    val rows = store().list()
    assertEquals(listOf("pedido del panel 2", "pedido del panel 3", "pedido del panel 4"), rows.filter { it.send == null }.map { it.text })
    val sends = rows.filter { it.send != null }
    assertEquals((1..5).map { "envio-$it" }, sends.map { it.send!!.id })
    assertEquals((1..5).map { "pdf $it" }, sends.map { store().audioOf(it)!!.readText() })
    // Six hours later the panel's are gone and the sends, with their files, are not.
    now += PendingRequests.TTL_MILLIS
    assertEquals((1..5).map { "pdf $it" }, store().list().map { store().audioOf(it)!!.readText() })
  }

  @Test fun `a file that cannot be read keeps the sends and their files`() {
    val kept = store().keepSend(send(), file("d.pdf", "pdf"), "x")!!
    val record = File(dir, PendingRequestStore.FILE)
    val aside = File(dir, "aside")
    assertTrue(record.renameTo(aside) && record.mkdir()) // exists but cannot be read as a file
    assertNull(store().keepSend(send().copy(id = "otro"), file("e.pdf", "otro"), "x"))
    assertTrue(store().list().isEmpty())
    store().markWarned(setOf(kept.id))
    assertTrue(record.delete() && aside.renameTo(record))
    assertEquals("pdf", store().audioOf(store().list().single())!!.readText())
  }

  @Test fun `rows of 1_73_0 without a send still read and run as panel requests`() {
    File(dir, PendingRequestStore.FILE).writeText(JSONArray().put(JSONObject().put("id", "r1").put("at", now).put("reason", "x")
      .put("text", "poné música")).toString())
    val row = store().list().single()
    assertNull(row.send)
    assertNull(row.delivery)
    assertFalse("not a send: resend leaves it", store().takeForResend("r1") { _, _ -> true })
    assertEquals(1, store().list().size)
  }

  @Test fun `the row goes only once the outbox took it back`() {
    val kept = store().keepSend(send(), file("c.jpg", "jpg"), "x")!!
    assertFalse(store().takeForResend(kept.id) { _, _ -> false })
    assertEquals("a refused hand-back keeps the row and its file", "jpg", store().audioOf(store().list().single())!!.readText())
    var got: String? = null
    // The outbox copies the file inside the hand-back; afterwards the row and its copy go.
    assertTrue(store().takeForResend(kept.id) { _, file -> got = file?.readText(); true })
    assertEquals("jpg", got)
    assertTrue(store().list().isEmpty())
  }

  @Test fun `the four states of a delivery`() {
    val item = send(kind = DotOutboxItem.Kind.REQUEST, fileName = null)
    assertEquals(DotDelivery.FAILED, DotDelivery.of(item))
    assertEquals(DotDelivery.UNCERTAIN, DotDelivery.of(item.copy(uncertain = true)))
    assertEquals(DotDelivery.PARTIAL, DotDelivery.of(item.copy(sentParts = 1)))
    assertEquals(DotDelivery.CONFIRMED, DotDelivery.of(item.copy(state = DotOutboxItem.State.SENT)))
    assertTrue(DotOutboxRecovery.reason(item.copy(uncertain = true), "Dot").startsWith("No se pudo confirmar"))
    assertFalse("the log never carries the text", DotOutboxRecovery.logDetail(item).contains("Revisá"))
  }

  @Test fun `an uncertain send handed back is searched from its first attempt and never posted twice`() {
    val memory = MemoryStore()
    val first = send(kind = DotOutboxItem.Kind.REQUEST, fileName = null, mime = null)
    memory.items[first.id] = first
    // It reached Slack, but the process died before the answer.
    slack.afterPost = { throw IllegalStateException("proceso muerto") }
    runCatching { DotOutboxSender.attempt(slack, config, memory, first, { now }) }
    slack.afterPost = null
    val kept = memory.items.getValue(first.id)
    assertEquals(DotDelivery.UNCERTAIN, DotDelivery.of(kept))
    // Expired in the outbox, kept, and sent again much later: the search still covers the first attempt.
    now += 2 * DotOutbox.REQUEST_TTL
    val again = DotOutboxRecovery.requeued(kept, null, now)
    assertEquals(first.createdAt, again.searchFrom)
    assertEquals(first.id, again.id)
    memory.items[again.id] = again
    val after = DotOutboxSender.attempt(slack, config, memory, again, { now })
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(1, slack.count("post"))
  }

  @Test fun `a send handed back after the destination changed is not sent elsewhere`() {
    val memory = MemoryStore()
    val again = DotOutboxRecovery.requeued(send(kind = DotOutboxItem.Kind.REQUEST, fileName = null), null, now)
    memory.items[again.id] = again
    val after = DotOutboxSender.attempt(slack, config.copy(agentChannelId = "C0NUEVO"), memory, again, { now })
    assertEquals(SlackError.DESTINATION_CHANGED, after.error)
    assertEquals(0, slack.count("post"))
  }

  @Test fun `open in Slack needs a valid ts and opens the thread`() {
    assertNull(DotSlackLinks.of(send()))
    val sent = send().copy(ts = "1800000000.000100")
    assertEquals("https://app.slack.com/client/T0TEAM/C0CANAL/thread/C0CANAL-1800000000.000100", DotSlackLinks.of(sent))
    assertEquals("https://app.slack.com/client/T0TEAM/C0CANAL/thread/C0CANAL-1700000000.000001",
      DotSlackLinks.message("T0TEAM", "C0CANAL", "1800000000.000100", "1700000000.000001"))
    assertNull(DotSlackLinks.message("T0TEAM", "C0CANAL", "no-ts"))
    assertNull(DotSlackLinks.message("t0/../x", "C0CANAL", "1800000000.000100"))
  }
}
