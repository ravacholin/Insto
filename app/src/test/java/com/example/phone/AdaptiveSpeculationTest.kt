package com.example.phone

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The policy's evidence: memory first, debounced atomic writes, restarts and damaged files. No disk on the caller. */
class AdaptiveSpeculationTest {
  private val executor = Executors.newSingleThreadScheduledExecutor()
  @After fun stop() { executor.shutdownNow() }

  /** In memory, counting what touches it and on which thread. */
  private class FakeStorage(var text: String? = null) : AdaptiveSpeculation.Storage {
    var reads = 0
    var writes = 0
    var asideCalls = 0
    val threads = mutableSetOf<Thread>()
    @Synchronized override fun read(): String? { reads++; threads += Thread.currentThread(); return text }
    @Synchronized override fun write(text: String) { writes++; threads += Thread.currentThread(); this.text = text }
    @Synchronized override fun setAside() { asideCalls++; text = null }
  }

  private val sample = SpeculationSample(used = true, call = true, savedMillis = 300, at = 1)

  @Test fun `deciding never touches the disk, before or after loading`() {
    val storage = FakeStorage()
    val policy = AdaptiveSpeculation(storage, { 0 }, executor, writeDelayMillis = 60_000)
    assertTrue("not loaded yet: today's behaviour", policy.allow(SpeculativeOp.EARLY_INTERPRETATION))
    policy.report(SpeculativeOp.EARLY_INTERPRETATION, sample)
    assertEquals(0, storage.reads + storage.writes)
    policy.preload()
    executor.submit {}.get(5, TimeUnit.SECONDS)
    assertTrue(policy.loaded)
    assertEquals("a sample reported before loading is kept", 1, policy.snapshot().getValue(SpeculativeOp.EARLY_INTERPRETATION).samples.size)
    repeat(20) { policy.allow(SpeculativeOp.EARLY_TRANSCRIPTION) }
    assertEquals(1, storage.reads)
    assertFalse("only the background thread touches the disk", Thread.currentThread() in storage.threads)
  }

  @Test fun `a burst of samples is one write of the newest state, and a restart reads it back`() {
    val storage = FakeStorage()
    val policy = AdaptiveSpeculation(storage, { 0 }, executor, writeDelayMillis = 60_000)
    policy.preload()
    repeat(10) { policy.report(SpeculativeOp.PARALLEL_EXTRACTION, sample.copy(at = it.toLong())) }
    assertEquals("debounced: nothing written yet", 0, storage.writes)
    executor.submit { policy.write() }.get(5, TimeUnit.SECONDS)
    assertEquals(1, storage.writes)
    executor.submit { policy.write() }.get(5, TimeUnit.SECONDS)
    assertEquals("nothing newer: no second write", 1, storage.writes)
    val restarted = AdaptiveSpeculation(storage, { 0 }, executor)
    restarted.preload()
    executor.submit {}.get(5, TimeUnit.SECONDS)
    assertEquals(policy.snapshot(), restarted.snapshot())
  }

  @Test fun `concurrent reports are all kept and the last write is the newest state`() {
    val storage = FakeStorage()
    val policy = AdaptiveSpeculation(storage, { 0 }, executor, writeDelayMillis = 0)
    policy.preload()
    val threads = Executors.newFixedThreadPool(4)
    val done = CountDownLatch(40)
    repeat(40) { i ->
      threads.execute {
        policy.report(if (i % 2 == 0) SpeculativeOp.EARLY_TRANSCRIPTION else SpeculativeOp.FALLBACK_EXTRACTION, sample.copy(at = i.toLong()))
        done.countDown()
      }
    }
    assertTrue(done.await(5, TimeUnit.SECONDS))
    threads.shutdown()
    // Let every scheduled write run, then check the file holds exactly the memory's state.
    repeat(3) { executor.submit {}.get(5, TimeUnit.SECONDS) }
    executor.submit { policy.write() }.get(5, TimeUnit.SECONDS)
    val snapshot = policy.snapshot()
    assertEquals(20, snapshot.getValue(SpeculativeOp.EARLY_TRANSCRIPTION).samples.size)
    assertEquals(20, snapshot.getValue(SpeculativeOp.FALLBACK_EXTRACTION).samples.size)
    assertEquals(snapshot.filterValues { it.samples.isNotEmpty() }, SpeculationPolicy.decode(storage.text!!).filterValues { it.samples.isNotEmpty() })
  }

  @Test fun `failed writes retry finitely and a background flush writes the latest samples`() {
    val scheduled = java.util.concurrent.ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    val failed = CountDownLatch(4)
    val saved = CountDownLatch(1)
    val writes = java.util.concurrent.atomic.AtomicInteger()
    var persisted: String? = null
    var writer: Thread? = null
    val storage = object : AdaptiveSpeculation.Storage {
      override fun read(): String? = null
      override fun setAside() = Unit
      override fun write(text: String) {
        if (writes.incrementAndGet() <= 4) {
          failed.countDown()
          throw java.io.IOException("disco no disponible")
        }
        persisted = text
        writer = Thread.currentThread()
        saved.countDown()
      }
    }
    try {
      val policy = AdaptiveSpeculation(storage, { 0 }, scheduled, writeDelayMillis = 0)
      policy.preload()
      policy.report(SpeculativeOp.PARALLEL_EXTRACTION, sample)
      assertTrue(failed.await(5, TimeUnit.SECONDS))
      scheduled.submit {}.get(5, TimeUnit.SECONDS)
      assertTrue(scheduled.queue.isEmpty())
      policy.report(SpeculativeOp.PARALLEL_EXTRACTION, sample.copy(at = 2))
      policy.flush()
      assertTrue(saved.await(5, TimeUnit.SECONDS))
      assertTrue(writer != Thread.currentThread())
      assertEquals(5, writes.get())
      assertEquals(listOf(1L, 2L), SpeculationPolicy.decode(checkNotNull(persisted)).getValue(SpeculativeOp.PARALLEL_EXTRACTION).samples.map { it.at })
    } finally {
      scheduled.shutdownNow()
    }
  }

  @Test fun `a damaged file is set aside and the policy starts as today`() {
    val storage = FakeStorage("{\"early_transcription\": {\"active\": fal")
    val policy = AdaptiveSpeculation(storage, { 0 }, executor)
    policy.preload()
    executor.submit {}.get(5, TimeUnit.SECONDS)
    assertEquals(1, storage.asideCalls)
    assertTrue(policy.snapshot().values.all { it.active && it.samples.isEmpty() })
    assertTrue(policy.allow(SpeculativeOp.EARLY_TRANSCRIPTION))
  }

  @Test fun `an old file that reduced the early interpretation no longer reduces it`() {
    val reduced = SpeculationPolicy.encode(mapOf(SpeculativeOp.EARLY_INTERPRETATION to SpeculationState(active = false, opportunities = 3),
      SpeculativeOp.EARLY_TRANSCRIPTION to SpeculationState(active = false, opportunities = 3)))
    val policy = AdaptiveSpeculation(FakeStorage(reduced), { 0 }, executor)
    policy.preload()
    executor.submit {}.get(5, TimeUnit.SECONDS)
    // Every chance: the interpretation always runs (what Insto recognizes never depends on the policy).
    assertTrue((1..10).all { policy.allow(SpeculativeOp.EARLY_INTERPRETATION) })
    // An adaptive one keeps its policy: one probe in five while reduced.
    assertEquals(2, (1..10).count { policy.allow(SpeculativeOp.EARLY_TRANSCRIPTION) })
  }
}
