package com.example.phone

import com.example.phone.DotOutboxSchedule.Lane
import com.example.phone.DotOutboxSchedule.Link
import com.example.phone.DotOutboxItem.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.88.0: when the outbox's job runs next, and what may go at the same time. JVM only. */
class DotOutboxScheduleTest {
  private val now = 1_800_000_000_000L
  private val minute = 60_000L
  private fun item(id: String, kind: Kind = Kind.REQUEST, age: Long = 0, nextAt: Long = now, thread: String? = null, error: String? = null) =
    DotOutboxItem(id, kind, "x", threadTs = thread, createdAt = now - age, nextAt = nextAt, error = error)
  private fun delay(vararg items: DotOutboxItem, link: Link = Link.READY, blocked: Long = 0, inFlight: Set<String> = emptySet()) =
    DotOutboxSchedule.delay(items.toList(), now, blocked, link, inFlight)

  @Test fun `a new acknowledgement does not wait for another send's backoff, but every send respects a 429`() {
    val waiting = item("viejo", nextAt = now + 15 * minute)
    val ack = item("acuse", Kind.ACK)
    assertEquals(0L, delay(ack, waiting))
    assertEquals(0L, delay(waiting, ack))
    assertEquals(42_000L, delay(waiting, ack, blocked = now + 42_000))
    assertNull(delay())
  }

  @Test fun `without a token only the next expiry counts, and it is never a loop`() {
    val request = item("pedido", age = 30 * minute)
    val ack = item("acuse", Kind.ACK)
    assertEquals(DotOutbox.REQUEST_TTL - 30 * minute, delay(request, ack, link = Link.MISSING))
    assertEquals(DotOutbox.REPLY_TTL, delay(ack, link = Link.MISSING))
    assertEquals("already late: told now", 0L, delay(item("tarde", age = DotOutbox.REQUEST_TTL), link = Link.MISSING))
    assertEquals("a token that cannot be read now is looked at again", DotOutboxPolicy.MAX_BACKOFF, delay(request, link = Link.UNREADABLE))
  }

  @Test fun `a send that could not be kept waits for its retry`() {
    val late = item("tarde", age = DotOutbox.REQUEST_TTL, nextAt = now + 30_000, error = DotOutboxRecovery.NOT_KEPT)
    assertEquals(30_000L, delay(late))
  }

  @Test fun `an upload in flight leaves a guard, not a loop, and holds only the other files`() {
    val upload = item("foto", Kind.FILE)
    val next = item("otra", Kind.FILE)
    assertEquals(DotOutboxSchedule.IN_FLIGHT_GUARD, delay(upload, next, inFlight = setOf("foto")))
    assertEquals(0L, delay(upload, next, item("texto"), inFlight = setOf("foto")))
  }

  @Test fun `a long text that travels as a file keeps its place among the texts`() {
    val long = DotOutboxUnit.asAttachment(item("largo"), "/x/largo.txt")
    assertEquals(Lane.TEXT, DotOutboxSchedule.lane(long))
    assertEquals(Lane.FILE, DotOutboxSchedule.lane(item("foto", Kind.FILE)))
  }

  @Test fun `the order inside a thread holds between files and texts`() {
    val file = item("foto", Kind.FILE, age = 1_000, thread = "1.0")
    val text = item("texto", thread = "1.0")
    val elsewhere = item("otro", thread = "2.0")
    val all = listOf(file, text, elsewhere)
    fun waits(item: DotOutboxItem, items: List<DotOutboxItem> = all, inFlight: Set<String> = emptySet()) =
      DotOutboxSchedule.waitsFor(item, items, inFlight, now)?.id
    assertEquals("foto", waits(text))
    assertNull(waits(file))
    assertNull(waits(elsewhere))
    assertEquals("texto", waits(file, inFlight = setOf("texto")))
    // As always, one that waits for its own retry holds nobody.
    assertNull(waits(text, listOf(file.copy(nextAt = now + minute), text)))
    assertEquals(DotOutboxSchedule.IN_FLIGHT_GUARD, delay(file, text, inFlight = setOf("foto")))
  }

  @Test fun `a new token frees what the old one stopped, not what waits for the network`() {
    assertTrue(DotOutboxSchedule.freedByConfiguration(item("a", error = "invalid_auth")))
    assertTrue(DotOutboxSchedule.freedByConfiguration(item("a", error = SlackError.NOT_CONFIGURED)))
    for (error in listOf(null, SlackError.NETWORK, SlackError.RATE_LIMITED, SlackError.DESTINATION_CHANGED, DotOutboxRecovery.NOT_KEPT))
      assertFalse(DotOutboxSchedule.freedByConfiguration(item("a", error = error)))
  }

  @Test fun `a network counts when it gets validated, not when its signal changes`() {
    val networks = ValidatedNetworks<String>()
    assertFalse(networks.changed("wifi", false))
    assertTrue(networks.changed("wifi", true))
    repeat(5) { assertFalse(networks.changed("wifi", true)) }
    assertTrue(networks.changed("datos", true))
    networks.lost("wifi")
    assertTrue(networks.changed("wifi", true))
    assertFalse(networks.changed("datos", false))
    assertTrue(networks.changed("datos", true))
  }

  @Test fun `one body for one send or for several, and a doubtful one is said`() {
    fun kept(id: String, uncertain: Boolean = false) = PendingRequests.Request(id, now, "No se pudo mandar a Dot.", text = "x",
      send = item(id).copy(uncertain = uncertain))
    assertEquals("No se pudo mandar a Dot. Quedó en «Pedidos en espera»: no se manda solo.", DotOutboxRecovery.undelivered(listOf(kept("a")), "Dot"))
    assertEquals("No se pudieron mandar 2 pedidos a Dot. Puede que alguno haya llegado. Quedaron en «Pedidos en espera»: no se mandan solos.",
      DotOutboxRecovery.undelivered(listOf(kept("a"), kept("b", true)), "Dot"))
  }
}
