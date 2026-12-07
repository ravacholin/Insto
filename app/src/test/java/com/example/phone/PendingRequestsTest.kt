package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Requests kept while offline: six hours of life, three at most, and nothing runs without the person's tap. */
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
}
