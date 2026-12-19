package com.example.phone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The reliability records' writes (2026-12 consolidation): with the maintenance queue full they never run on the
 * caller's thread (it may be the main one); they run once, later, off it, and repeated writes of the same file merge.
 */
class ReliabilityFilesTest {
  private val originalSubmit = ReliabilityFiles.submit
  private val originalDefer = ReliabilityFiles.defer
  private val deferred = mutableListOf<() -> Unit>()

  @Before fun setUp() {
    ReliabilityFiles.submit = { _, _ -> false }
    ReliabilityFiles.defer = { deferred += it }
  }

  @After fun tearDown() {
    ReliabilityFiles.submit = originalSubmit
    ReliabilityFiles.defer = originalDefer
  }

  @Test fun aFullQueueNeverWritesOnTheCallersThread() {
    val caller = Thread.currentThread()
    val ranOn = mutableListOf<Thread>()
    repeat(3) { ReliabilityFiles.later("file.json") { ranOn += Thread.currentThread() } }
    assertTrue("nothing ran inline", ranOn.isEmpty())
    // Three refused writes of the same file: one deferred write, which saves what is in memory when it runs.
    assertEquals(1, deferred.size)
    val worker = Thread { deferred.single()() }
    worker.start(); worker.join()
    assertEquals(1, ranOn.size)
    assertTrue(ranOn.single() !== caller)
    // Once it ran, a later refusal defers again.
    ReliabilityFiles.later("file.json") { ranOn += Thread.currentThread() }
    assertEquals(2, deferred.size)
  }

  @Test fun differentFilesAreDeferredApartAndAFailureIsDropped() {
    ReliabilityFiles.later("a.json") { error("disk") }
    ReliabilityFiles.later("b.json") {}
    assertEquals(2, deferred.size)
    deferred.forEach { it() }
  }

  @Test fun anAcceptedWriteRunsInTheQueueAndIsNeverDeferred() {
    val queued = mutableListOf<String>()
    ReliabilityFiles.submit = { key, work -> queued += key; work(); true }
    var ran = 0
    ReliabilityFiles.later("file.json") { ran++ }
    assertEquals(listOf("file.json"), queued)
    assertEquals(1, ran)
    assertTrue(deferred.isEmpty())
  }
}
