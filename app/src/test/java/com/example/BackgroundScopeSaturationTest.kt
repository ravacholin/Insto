package com.example

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real threads: a burst of urgent work past the queue's capacity used to start one «insto-fondo-extra» thread
 * per task. Now every task still runs, once, and the threads alive at once stay within the workers plus the
 * emergency ones, even with every one of them blocked.
 */
class BackgroundScopeSaturationTest {
  @Test fun aBlockedBurstOfUrgentWorkRunsEveryTaskOnBoundedThreads() {
    val tasks = 300
    val release = CountDownLatch(1)
    val done = CountDownLatch(tasks)
    val runs = AtomicInteger()
    val running = AtomicInteger()
    var peak = 0
    val threads = Collections.synchronizedSet(HashSet<String>())
    repeat(tasks) {
      assertTrue(BackgroundScope.submit(WorkPriority.CRITICAL) {
        val now = running.incrementAndGet()
        synchronized(threads) { peak = maxOf(peak, now) }
        threads += Thread.currentThread().name
        release.await(10, TimeUnit.SECONDS)
        runs.incrementAndGet()
        running.decrementAndGet()
        done.countDown()
      })
    }
    // Every thread is blocked now, the queue is far past its capacity: no task may have got a thread of its own.
    Thread.sleep(200)
    val limit = BackgroundScope.PARALLELISM + BackgroundScope.EMERGENCY_WORKERS
    assertTrue("running ${running.get()}", running.get() <= limit)
    release.countDown()
    assertTrue(done.await(20, TimeUnit.SECONDS))
    assertEquals(tasks, runs.get())
    assertTrue("peak $peak", peak <= limit)
    assertTrue(threads.none { it == "insto-fondo-extra" })
  }
}
