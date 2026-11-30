package com.example.speech

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/** The one Vosk instance shared by the alarm, the transcription fallback and the Centro de salud, with a fake model. */
class SharedModelTest {
  private class FakeModel(val id: Int) { @Volatile var closed = false }

  private class Fixture {
    val loads = AtomicInteger()
    val closes = AtomicInteger()
    var now = 0L
    val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
    val shared = SharedModel<FakeModel>(
      closer = { check(!it.closed) { "closed twice" }; it.closed = true; closes.incrementAndGet() },
      clock = { now },
      schedule = { delay, action -> synchronized(scheduled) { scheduled += delay to action } },
    )
    val load: () -> FakeModel? = { FakeModel(loads.incrementAndGet()) }
    fun runScheduled() { val due = synchronized(scheduled) { scheduled.toList().also { scheduled.clear() } }; due.forEach { it.second() } }
  }

  @Test fun theModelIsNeverClosedWhileALeaseUsesIt() {
    val f = Fixture()
    val alarm = f.shared.acquire(f.load)!!
    val transcription = f.shared.acquire(f.load)!!
    assertSame("One instance in memory", alarm.model, transcription.model)
    assertEquals(1, f.loads.get())
    // The alarm ends and releases while a transcription still decodes with the same model.
    f.shared.unpin()
    alarm.close()
    f.shared.trim()
    assertFalse("Closed under a recognizer", transcription.model.closed)
    transcription.close()
    assertTrue(transcription.model.closed)
    assertEquals(1, f.closes.get())
  }

  @Test fun aLingerKeepsItForTheNextCommandAndAnyNewUseCancelsTheDelayedClose() {
    val f = Fixture()
    val first = f.shared.acquire(f.load)!!
    first.close(lingerMillis = 30_000)
    assertTrue(f.shared.isLoaded)
    assertEquals(30_000L, f.scheduled.single().first)
    val second = f.shared.acquire(f.load)!!
    f.runScheduled()
    assertFalse("The delayed close of the first use is stale", second.model.closed)
    assertEquals(1, f.loads.get())
    second.close(lingerMillis = 30_000)
    f.runScheduled()
    assertTrue(second.model.closed)
    assertFalse(f.shared.isLoaded)
  }

  @Test fun trimClosesAnIdleModelAtOnce() {
    val f = Fixture()
    val lease = f.shared.acquire(f.load)!!
    lease.close(lingerMillis = 30_000)
    f.shared.trim()
    assertTrue(lease.model.closed)
    f.runScheduled()
    assertEquals("Closed once", 1, f.closes.get())
  }

  @Test fun closingALeaseTwiceCountsOnce() {
    val f = Fixture()
    val a = f.shared.acquire(f.load)!!
    val b = f.shared.acquire(f.load)!!
    a.close(); a.close()
    assertEquals(1, f.shared.activeLeases)
    assertFalse(b.model.closed)
    b.close()
    assertEquals(0, f.shared.activeLeases)
  }

  @Test fun anUnpinDuringThePreloadClosesTheLoadedModelUnlessSomeoneWaitsForIt() {
    val f = Fixture()
    var task: (() -> Unit)? = null
    f.shared.preload(f.load) { task = it }
    f.shared.unpin() // The alarm was turned off by hand while the model loaded.
    task!!()
    assertEquals(1, f.loads.get())
    assertFalse("Nobody needs it: closed", f.shared.isLoaded)

    val g = Fixture()
    g.shared.preload(g.load) { task = it }
    val leases = Executors.newSingleThreadExecutor()
    try {
      val waiting = leases.submit<SharedModel<FakeModel>.Lease?> { g.shared.acquire(g.load) }
      Thread.sleep(50) // The transcription waits for the load in progress.
      g.shared.unpin()
      task!!()
      val lease = waiting.get(5, TimeUnit.SECONDS)!!
      assertFalse("A waiting transcription keeps it", lease.model.closed)
      assertEquals("Loaded once for both", 1, g.loads.get())
      lease.close()
    } finally { leases.shutdownNow() }
  }

  @Test fun concurrentUsesLoadOnceAndCloseOnce() {
    val f = Fixture()
    val pool = Executors.newFixedThreadPool(8)
    try {
      val start = CountDownLatch(1)
      val leases = List(8) { pool.submit<SharedModel<FakeModel>.Lease?> { start.await(); f.shared.acquire(f.load) } }
      start.countDown()
      val got = leases.map { it.get(5, TimeUnit.SECONDS)!! }
      assertEquals(1, f.loads.get())
      assertEquals(1, got.map { it.model }.toSet().size)
      got.forEach { it.close() }
      assertEquals(1, f.closes.get())
    } finally { pool.shutdownNow() }
  }

  @Test fun aFailedLoadReturnsNullAndTheNextUseTriesAgain() {
    val f = Fixture()
    var fail = true
    assertNull(f.shared.acquire { if (fail) throw IllegalStateException("modelo ilegible") else FakeModel(9) })
    fail = false
    assertEquals(9, f.shared.acquire { if (fail) null else FakeModel(9) }!!.model.id)
  }

  @Test fun theLoadIsTimed() {
    val f = Fixture()
    f.shared.acquire { f.now += 1_234; FakeModel(1) }!!.let { lease ->
      assertEquals(1_234L, lease.loadMillis)
      assertEquals(1_234L, f.shared.lastLoadMillis)
      lease.close(lingerMillis = 30_000)
    }
    assertNull("Already in memory: no load for this use", f.shared.acquire { FakeModel(2) }!!.loadMillis)
  }
}
