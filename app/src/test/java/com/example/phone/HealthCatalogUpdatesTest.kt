package com.example.phone

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HealthCatalogUpdatesTest {
  @Test fun continuousChangesHaveADeadlineAndLossesAreImmediate() = runTest {
    val updates = HealthCatalogUpdates(intervalMillis = 100)
    var latest = emptyMap<String, HealthDiagnostic>()
    val published = mutableListOf<Map<String, HealthDiagnostic>>()
    backgroundScope.launch { updates.publish { published.add(latest) } }

    repeat(10) { index ->
      // Problems that end, one after the other: a change each, and none of them a loss.
      latest = (index until 10).associate { "capability-$it" to problem("capability-$it") }
      updates.observe(latest)
      advanceTimeBy(10)
    }
    advanceTimeBy(100); runCurrent()
    // The first one was a loss and did not wait; the rest shared one window.
    assertEquals(2, published.size)

    latest = mapOf("volume" to HealthDiagnostic("volume", HealthObservation(HealthCode.VERIFIED), 1, 1000))
    updates.observe(latest)
    advanceTimeBy(200); runCurrent()
    val quiet = published.size
    // Its dates, its expiry and verified or available are not a change.
    latest = mapOf("volume" to HealthDiagnostic("volume", HealthObservation(HealthCode.PREFLIGHT, HealthEvidence.PREFLIGHT), 900, 2000, successes = 100))
    updates.observe(latest)
    updates.observe(emptyMap())
    advanceTimeBy(200); runCurrent()
    assertEquals(quiet, published.size)

    latest = mapOf("volume" to HealthDiagnostic("volume", HealthObservation(HealthCode.PERMISSION, authorized = false)))
    updates.observe(latest)
    runCurrent()
    assertEquals("A loss does not wait", latest, published.last())
    assertEquals(quiet + 1, published.size)
  }

  private fun problem(id: String) = HealthDiagnostic(id, HealthObservation(HealthCode.REJECTED, HealthEvidence.EXECUTION))
}
