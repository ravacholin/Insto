package com.example.data

import com.example.data.AssistantPreferencesCache.Status
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.73.0: a failed read never ends the observation; the last valid value stays and the cache recovers by itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantPreferencesCacheRecoveryTest {
  private val stored = AssistantPreferences(pinnedContact = PinnedContact("Instinct", "+447700900123"))
  private val changed = stored.copy(preferredFlavor = WhatsAppFlavor.WHATSAPP_BUSINESS)

  /** A source that fails in the read numbers in [failing] (from 1) and otherwise emits what [values] gives. */
  private class Source(val failing: Set<Int>, val error: () -> Exception = { IllegalStateException("transient") },
    val values: (Int) -> List<AssistantPreferences>) {
    var reads = 0
    val flow = flow<AssistantPreferences> {
      val read = ++reads
      if (read in failing) throw error()
      values(read).forEach { emit(it) }
      if (read in failing.map { it - 1 }) throw error() // fails after emitting: a failure mid-observation
      kotlinx.coroutines.awaitCancellation()
    }
  }

  @Test fun aFailureAfterAValueKeepsItAsUnavailableAndTheNextReadRecovers() = runTest {
    val source = Source(failing = setOf(2)) { read -> if (read == 1) listOf(stored) else listOf(changed) }
    val health = mutableListOf<AssistantPreferencesCache.Health>()
    val scope = TestScope(StandardTestDispatcher(testScheduler))
    val cache = AssistantPreferencesCache(source.flow, scope, onHealth = { health += it })
    runCurrent()
    // Read 1 emitted, then failed: the last stored value stays, said as unavailable.
    assertSame(stored, cache.current)
    assertEquals(Status.UNAVAILABLE, cache.status.value)
    assertEquals(listOf(true), health.map { it.failed })
    advanceTimeBy(5_000)
    runCurrent()
    assertSame(changed, cache.current)
    assertEquals(Status.STORED, cache.status.value)
    assertEquals(3, source.reads)
    // One failure for the streak, one recovery: never one row per retry.
    assertEquals(listOf(true, false), health.map { it.failed })
    assertEquals(2, health.last().failures)
    scope.cancel()
  }

  @Test fun anUnreadableStoreBeforeAnyValueGivesTheDefaultsAndThenTheStoredOnes() = runTest {
    val source = Source(failing = setOf(1), error = { IOException("corrupt") }) { listOf(stored) }
    val scope = TestScope(StandardTestDispatcher(testScheduler))
    val cache = AssistantPreferencesCache(source.flow, scope)
    runCurrent()
    assertEquals(AssistantPreferences(), cache.current)
    assertEquals(Status.DEFAULTS, cache.status.value)
    advanceTimeBy(600)
    runCurrent()
    assertSame(stored, cache.current)
    assertEquals(Status.STORED, cache.status.value)
    scope.cancel()
  }

  @Test fun anotherErrorBeforeAnyValueNeverPassesTheDefaultsAsLoaded() = runTest {
    val source = Source(failing = (1..100).toSet()) { listOf(stored) }
    val scope = TestScope(StandardTestDispatcher(testScheduler))
    val cache = AssistantPreferencesCache(source.flow, scope, startupWaitMillis = 3_000)
    runCurrent()
    assertNull(cache.current)
    assertEquals(Status.UNAVAILABLE, cache.status.value)
    // A start waits at most the startup limit, then works with the defaults; nothing hangs.
    val waiting = async { cache.awaitCurrent() }
    advanceTimeBy(2_999)
    runCurrent()
    assertFalse(waiting.isCompleted)
    advanceTimeBy(2)
    runCurrent()
    assertTrue(waiting.isCompleted)
    assertEquals(AssistantPreferences(), waiting.await())
    assertNull("the cache itself still says nothing was loaded", cache.current)
    scope.cancel()
  }

  @Test fun retriesBackOffUpToTheCapAndNeverSpin() = runTest {
    val source = Source(failing = (1..1_000).toSet()) { listOf(stored) }
    val scope = TestScope(StandardTestDispatcher(testScheduler))
    AssistantPreferencesCache(source.flow, scope)
    runCurrent()
    advanceTimeBy(10 * 60_000L)
    runCurrent()
    // 0.5, 1, 2, 4, 8, 16 s, then every 30 s: about 26 reads in ten minutes, not thousands.
    assertTrue("reads: ${source.reads}", source.reads in 20..30)
    scope.cancel()
  }

  @Test fun backoffDoublesAndIsCapped() {
    val backoff = AssistantPreferencesCache.Backoff(initialMillis = 500, maxMillis = 30_000)
    assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L),
      (1..8).map(backoff::delayFor))
    assertEquals(30_000L, backoff.delayFor(Int.MAX_VALUE))
  }
}
