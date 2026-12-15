package com.example

import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Background work of the process that no screen owns, in one bounded place instead of a thread or a scope per task
 * ([InstoApplication.background]):
 *
 * - [scope]: coroutines with a [SupervisorJob] (one failure does not cancel the others) on at most
 *   [PARALLELISM] threads of the IO pool;
 * - [submit]: blocking work by [WorkPriority] on at most [PARALLELISM] daemon threads (1.73.0, [WorkQueue]): bounded
 *   queues, keys that merge repeated work, two threads kept for urgent work. Urgent work past its queue's capacity
 *   still waits in order and [EMERGENCY_WORKERS] more threads help drain it (no thread per overflowing task). A thread waits 30 s for more and ends;
 *   nothing polls. [executor] is [submit] at [WorkPriority.CRITICAL], for code that takes an [Executor];
 * - [afterStartup]: housekeeping of the start, once, [STARTUP_DEFER_MILLIS] later on one thread of its own, so it
 *   does not compete with the first screen, the alarms and the pending sends.
 *
 * Wait and run times reach the Centro de salud's local counters ([com.example.phone.LocalCounters], «Fondo: …»).
 * Owned scopes with their own lifecycle (services, the accessibility service, Omniremote's binding) keep theirs.
 */
object BackgroundScope {
  const val PARALLELISM = 4
  /** Extra threads, for urgent work only, while an urgent queue is past its capacity. */
  const val EMERGENCY_WORKERS = 2
  const val STARTUP_DEFER_MILLIS = 5_000L
  /** A wait longer than this is counted as slow. */
  const val SLOW_WAIT_MILLIS = 1_000L
  private const val IDLE_SECONDS = 30L

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(PARALLELISM))

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val maintenance: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

  private val lock = Object()
  // Monotonic and plain JVM, so code reached from JVM tests can still submit.
  private fun clock(): Long = System.nanoTime() / 1_000_000L
  private val queue = WorkQueue(WorkPlan(workers = PARALLELISM, emergencyWorkers = EMERGENCY_WORKERS), ::clock)
  private val threads = AtomicInteger()
  // Under [lock]: worker threads alive, and those of them waiting for work.
  private var alive = 0
  private var idleWorkers = 0

  /** Urgent work that must not be lost: [submit] at [WorkPriority.CRITICAL]. */
  val executor: Executor = Executor { work -> submit(WorkPriority.CRITICAL, null, work::run) }

  /**
   * Runs [work] off the caller's thread, by [priority]. With a [key], a task with the same key that still waits makes
   * this one unnecessary. False only when a [WorkPriority.SYNC] or [WorkPriority.MAINTENANCE] queue is full: the
   * work did not run and will not; the caller decides (a system job finishes with a retry).
   */
  fun submit(priority: WorkPriority, key: String? = null, work: () -> Unit): Boolean {
    val offer = synchronized(lock) {
      val offer = queue.offer(priority, key, Runnable { work() })
      if (offer is WorkQueue.Offer.Queued || offer is WorkQueue.Offer.Overflow) wake()
      offer
    }
    return when (offer) {
      is WorkQueue.Offer.Queued -> true
      WorkQueue.Offer.Merged -> { count(Metric.MERGED); true }
      // Queued past capacity: never lost, and the threads stay bounded (wake() may add an emergency one).
      is WorkQueue.Offer.Overflow -> { count(Metric.OVERFLOW); true }
      WorkQueue.Offer.Refused -> { count(Metric.REFUSED); false }
    }
  }

  /** Housekeeping of the start, once, [STARTUP_DEFER_MILLIS] later; a failure of one step does not stop the next. */
  fun afterStartup(vararg steps: () -> Unit) {
    maintenance.launch {
      delay(STARTUP_DEFER_MILLIS)
      steps.forEach { step -> runCatching(step) }
    }
  }

  /** Under [lock]: an idle worker takes the new task, or a new one starts if the queue lets it. */
  private fun wake() {
    if (idleWorkers > 0) lock.notify() else if (alive < queue.workerLimit && queue.wantsWorker()) startWorker()
  }

  private fun startWorker() {
    alive++
    Thread(::work, "insto-fondo-" + threads.incrementAndGet()).apply { isDaemon = true }.start()
  }

  private fun work() {
    while (true) {
      val task = synchronized(lock) {
        var next = queue.take()
        if (next == null) {
          idleWorkers++
          try { lock.wait(TimeUnit.SECONDS.toMillis(IDLE_SECONDS)) } catch (_: InterruptedException) {}
          idleWorkers--
          next = queue.take()
        }
        if (next == null) alive--
        next
      } ?: return
      runCatching { task.work.run() }
      val ended = clock()
      synchronized(lock) {
        queue.finished(task)
        // A low task may have waited for this slot: wake a worker for it.
        if (queue.wantsWorker()) wake()
      }
      measure(task, ended)
    }
  }

  private enum class Metric { MERGED, OVERFLOW, REFUSED }

  private fun count(metric: Metric) = runCatching {
    com.example.phone.LocalCounters.add(when (metric) {
      Metric.MERGED -> com.example.phone.LocalCounters.Key.BACKGROUND_MERGED
      Metric.OVERFLOW -> com.example.phone.LocalCounters.Key.BACKGROUND_OVERFLOW
      Metric.REFUSED -> com.example.phone.LocalCounters.Key.BACKGROUND_REFUSED
    })
  }

  private fun measure(task: WorkQueue.Task, ended: Long) = runCatching {
    val counters = com.example.phone.LocalCounters
    val waited = (task.startedAt - task.queuedAt).coerceAtLeast(0)
    counters.add(com.example.phone.LocalCounters.Key.BACKGROUND_TASKS)
    counters.add(com.example.phone.LocalCounters.Key.BACKGROUND_WAIT_MS, waited)
    counters.add(com.example.phone.LocalCounters.Key.BACKGROUND_RUN_MS, (ended - task.startedAt).coerceAtLeast(0))
    if (waited > SLOW_WAIT_MILLIS) counters.add(com.example.phone.LocalCounters.Key.BACKGROUND_SLOW_WAIT)
  }
}
