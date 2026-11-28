package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthObservationsTest {
  @Test fun coalescesRepeatedSuccessAndAppliesCriticalBeforeUnrelatedWork() {
    val queue = HealthObservations(capacity = 2)
    queue.offer(event("voice", HealthCode.VERIFIED, 2))
    queue.offer(event("voice", HealthCode.VERIFIED, 8))
    queue.offer(event("instinct", HealthCode.NO_RESULT))
    assertEquals(HealthCode.NO_RESULT, queue.next().code)
    val ordinary = queue.next()
    assertEquals(2L, ordinary.count)
    assertEquals(listOf(2L, 8L), ordinary.samples)
    assertEquals(1L, queue.stats().consolidated)
    assertEquals(0L, queue.stats().dropped)
  }

  @Test fun acceptsCriticalIncidentsDuringSaturationAndDrainsAfterward() {
    val queue = HealthObservations(capacity = 2)
    repeat(20) { queue.offer(event("metric${it}", HealthCode.VERIFIED)) }
    repeat(20) { queue.offer(event("remote", HealthCode.NO_RESULT)) }
    queue.offer(event("authorization", HealthCode.PROVIDER_UNTRUSTED))
    assertEquals(20L, generateSequence { queue.poll() }.filterIsInstance<HealthObservations.Item.Observation>()
      .sumOf { if (it.value.id == "remote") it.value.count else 0 })
    assertEquals(18L, queue.stats().dropped)
    assertEquals(17L, queue.stats().criticalCompacted)
    assertTrue(queue.stats().peak <= 6)
    queue.offer(event("remote", HealthCode.VERIFIED))
    assertEquals(HealthCode.VERIFIED, queue.next().code)
  }

  @Test fun compactedLossAfterRestoredAuthorizationTakesPrecedence() {
    val queue = HealthObservations(capacity = 1)
    queue.offer(event("another", HealthCode.TIMEOUT))
    val authorization = "omniremote.authorization"
    queue.offer(event(authorization, HealthCode.PROVIDER_UNTRUSTED))
    queue.offer(event(authorization, HealthCode.VERIFIED))
    queue.offer(event(authorization, HealthCode.PROVIDER_UNTRUSTED))

    assertEquals(HealthCode.TIMEOUT, queue.next().code)
    assertEquals(HealthCode.VERIFIED, queue.next().code)
    val expired = queue.next()
    assertEquals(HealthCode.PROVIDER_UNTRUSTED, expired.code)
    assertEquals(2L, expired.count)
  }

  @Test fun ordinaryAndCriticalEvidenceForTheSameCapabilityRetainTheirOrder() {
    val queue = HealthObservations(capacity = 2)
    queue.offer(event("remote", HealthCode.VERIFIED))
    queue.offer(event("remote", HealthCode.NO_RESULT))
    assertEquals(HealthCode.VERIFIED, queue.next().code)
    assertEquals(HealthCode.NO_RESULT, queue.next().code)
    queue.invalidate(setOf("remote"))
    queue.offer(event("remote", HealthCode.VERIFIED))
    assertEquals(HealthObservations.Item.Invalidation(setOf("remote")), queue.poll())
    assertEquals(HealthCode.VERIFIED, queue.next().code)
  }

  private fun event(id: String, code: HealthCode, duration: Long? = null) =
    PendingHealthObservation(id, code, HealthEvidence.EXECUTION, duration)

  private fun HealthObservations.next() = (poll() as HealthObservations.Item.Observation).value
}
