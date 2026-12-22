package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Requests kept while offline: six hours of life and three at most for the panel's, a day for the sends to the agent. */
class PendingRequestsTest {
  private fun req(id: String, at: Long) = PendingRequests.Request(id, at, "sin internet", text = "t")

  @Test fun `requests expire, only three stay and none runs without a tap`() {
    val hour = 60 * 60_000L
    val now = 100 * hour
    val old = req("viejo", now - PendingRequests.TTL_MILLIS)
    assertEquals(emptyList<PendingRequests.Request>(), PendingRequests.live(listOf(old), now))

    var list = emptyList<PendingRequests.Request>()
    for (i in 1..4) list = PendingRequests.add(list, req("p$i", now - (5 - i) * hour), now).first
    val (kept, dropped) = PendingRequests.add(list + old, req("p5", now), now)
    assertEquals(listOf("p3", "p4", "p5"), kept.map { it.id })
    assertEquals(setOf("p2", "viejo"), dropped.map { it.id }.toSet())

    assertNull(PendingRequests.toRun(kept, "p5", now, confirmedByTap = false))
    assertNotNull(PendingRequests.toRun(kept, "p5", now, confirmedByTap = true))
    assertNull(PendingRequests.toRun(kept, "p3", now + PendingRequests.TTL_MILLIS, confirmedByTap = true))
  }

  private val hour = 60 * 60_000L
  private fun send(id: String, at: Long) = req(id, at).copy(send = DotOutboxItem("envio-$id", DotOutboxItem.Kind.REQUEST, "t", createdAt = at))

  @Test fun `sends to the agent and panel requests never push each other out`() {
    val now = 100 * hour
    var list = (1..3).map { req("p$it", now - 5 * hour + it) }
    for (i in 1..5) list = PendingRequests.add(list, send("e$i", now), now).first
    assertEquals(8, list.size)
    val (kept, dropped) = PendingRequests.add(list, req("p4", now), now)
    assertEquals(listOf("p1"), dropped.map { it.id })
    assertEquals(5, kept.count { it.send != null })
  }

  @Test fun `a send lives a day and a panel request six hours`() {
    val list = listOf(req("p", 0), send("e", 0))
    assertEquals(listOf("p", "e"), PendingRequests.live(list, 6 * hour - 1).map { it.id })
    assertEquals(listOf("e"), PendingRequests.live(list, 24 * hour - 1).map { it.id })
    assertEquals(emptyList<String>(), PendingRequests.live(list, 24 * hour).map { it.id })
  }

  @Test fun `one notice an hour before, for everything about to expire, once each`() {
    val list = listOf(send("a", 0), send("b", 10 * 60_000L), send("c", 5 * hour))
    val at = PendingRequests.nextWarning(list, 0)!!
    assertEquals(23 * hour, at)
    assertEquals(emptyList<PendingRequests.Request>(), PendingRequests.expiring(list, at - 1))
    val told = PendingRequests.expiring(list, at)
    assertEquals(listOf("a", "b"), told.map { it.id })
    assertEquals("2 pedidos en espera empiezan a vencer a las 24", PendingRequests.expirySentence(told) { "${it / hour}" })
    val warned = list.map { if (it in told) it.copy(warned = true) else it }
    assertEquals(28 * hour, PendingRequests.nextWarning(warned, at))
    assertEquals(emptyList<PendingRequests.Request>(), PendingRequests.expiring(warned, at))
    assertNull(PendingRequests.nextWarning(warned.map { it.copy(warned = true) }, at))
  }

  @Test fun `a file written before still reads, and the new mark survives a write`() {
    val old = PendingRequests.decode("[{\"id\":\"r\",\"at\":5,\"reason\":\"x\",\"text\":\"hola\",\"notified\":true}]").single()
    assertEquals(PendingRequests.Request("r", 5, "x", text = "hola", notified = true), old)
    val marked = listOf(send("e", 1).copy(warned = true))
    assertEquals(true, PendingRequests.decode(PendingRequests.encode(marked)).single().warned)
  }
}
