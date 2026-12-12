package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkQueueTest {
  private var now = 0L
  private val nothing = Runnable {}

  private fun queue(plan: WorkPlan = WorkPlan(workers = 4, lowSlots = 2, capacity = 3, agingMillis = 30_000)) =
    WorkQueue(plan) { now }

  private fun WorkQueue.queued(priority: WorkPriority, key: String? = null): WorkQueue.Task =
    (offer(priority, key, nothing) as WorkQueue.Offer.Queued).task

  @Test fun urgentWorkGoesFirstAndEachPriorityKeepsItsOrder() {
    val q = queue()
    val sync = q.queued(WorkPriority.SYNC)
    val maintenance = q.queued(WorkPriority.MAINTENANCE)
    val critical1 = q.queued(WorkPriority.CRITICAL)
    val immediate = q.queued(WorkPriority.IMMEDIATE)
    val critical2 = q.queued(WorkPriority.CRITICAL)
    assertEquals(listOf(immediate, critical1, critical2, sync), List(4) { q.take() })
    // Four running: the fifth waits for a worker.
    assertNull(q.take())
    q.finished(immediate)
    assertSame(maintenance, q.take())
  }

  @Test fun lowWorkNeverTakesTheThreadsKeptForUrgentWork() {
    val q = queue()
    repeat(3) { q.queued(WorkPriority.SYNC) }
    val first = q.take()!!
    q.take()!!
    // Two low tasks run: the third waits even with free workers, which stay for alarms and taps.
    assertNull(q.take())
    val critical = q.queued(WorkPriority.CRITICAL)
    assertSame(critical, q.take())
    q.finished(first)
    assertEquals(WorkPriority.SYNC, q.take()!!.priority)
  }

  @Test fun aLowTaskThatWaitedTooLongGoesBeforeUrgentOnes() {
    val q = queue()
    val maintenance = q.queued(WorkPriority.MAINTENANCE)
    now = 10_000
    q.queued(WorkPriority.CRITICAL)
    now = 30_000
    q.queued(WorkPriority.CRITICAL)
    assertSame(maintenance, q.take())
    assertEquals(30_000L, maintenance.startedAt - maintenance.queuedAt)
  }

  @Test fun aKeyMergesWithTheSameWorkStillWaitingButNotWithOneRunning() {
    val q = queue()
    val read = q.queued(WorkPriority.SYNC, "dot.slack.read")
    assertEquals(WorkQueue.Offer.Merged, q.offer(WorkPriority.SYNC, "dot.slack.read", nothing))
    assertEquals(1, q.waiting)
    assertSame(read, q.take())
    // It runs now: what it reads may have changed, so a new one waits behind it.
    assertTrue(q.offer(WorkPriority.SYNC, "dot.slack.read", nothing) is WorkQueue.Offer.Queued)
  }

  @Test fun aFullQueueRefusesLowWorkAndHandsUrgentWorkBackSoItIsNeverLost() {
    val q = queue()
    repeat(3) { q.queued(WorkPriority.MAINTENANCE) }
    assertEquals(WorkQueue.Offer.Refused, q.offer(WorkPriority.MAINTENANCE, null, nothing))
    repeat(3) { q.queued(WorkPriority.CRITICAL) }
    val overflow = q.offer(WorkPriority.CRITICAL, null, nothing)
    assertTrue(overflow is WorkQueue.Offer.Overflow)
    // A full queue of one priority does not touch the others.
    assertTrue(q.offer(WorkPriority.IMMEDIATE, null, nothing) is WorkQueue.Offer.Queued)
    assertEquals(7, q.waiting)
  }

  @Test fun aWorkerIsWantedOnlyWhenItWouldFindWork() {
    val q = queue(WorkPlan(workers = 2, lowSlots = 1, capacity = 8))
    assertTrue(!q.wantsWorker())
    q.queued(WorkPriority.SYNC)
    q.queued(WorkPriority.SYNC)
    assertTrue(q.wantsWorker())
    q.take()
    // One low slot, taken: the second low task does not need another thread yet.
    assertTrue(!q.wantsWorker())
    q.queued(WorkPriority.IMMEDIATE)
    assertTrue(q.wantsWorker())
    q.take()
    assertTrue(!q.wantsWorker())
    assertEquals(2, q.busy)
  }
}
