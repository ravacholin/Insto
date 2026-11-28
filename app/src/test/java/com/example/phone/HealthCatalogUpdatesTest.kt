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
      val now = 1 + testScheduler.currentTime
      val id = "capability-$index"
      latest = latest + (id to HealthDiagnostic(id, HealthObservation(HealthCode.VERIFIED), now, now + 1000))
      updates.observe(latest, now)
      advanceTimeBy(10)
    }
    runCurrent()
    assertEquals(listOf(latest), published)

    val now = 1 + testScheduler.currentTime
    latest = latest.mapValues { (_, row) -> row.copy(successes = 100, latencyMillis = 2) }
    updates.observe(latest, now)
    advanceTimeBy(100)
    runCurrent()
    assertEquals(1, published.size)

    latest = latest + ("capability-0" to latest.getValue("capability-0").copy(
      observation = HealthObservation(HealthCode.PERMISSION, authorized = false)))
    updates.observe(latest, 1 + testScheduler.currentTime)
    runCurrent()
    assertEquals(latest, published.last())
    assertEquals(2, published.size)
  }
}
