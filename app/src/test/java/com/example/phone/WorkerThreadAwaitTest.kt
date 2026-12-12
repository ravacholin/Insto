package com.example.phone

import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerThreadAwaitTest {
  private val original = WorkerThreadAwait.onMainThread

  @After fun restore() { WorkerThreadAwait.onMainThread = original }

  @Test fun aWorkerThreadGetsTheSuspendingResult() {
    WorkerThreadAwait.onMainThread = { false }
    assertEquals(42, WorkerThreadAwait.await { delay(1); 42 })
  }

  @Test fun theMainThreadIsRefusedWithoutRunningTheBlock() {
    WorkerThreadAwait.onMainThread = { true }
    var ran = false
    val failure = runCatching { WorkerThreadAwait.await { ran = true } }.exceptionOrNull()
    assertTrue(failure is IllegalStateException)
    assertFalse(ran)
  }
}
