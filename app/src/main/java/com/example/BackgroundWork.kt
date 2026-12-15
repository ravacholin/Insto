package com.example

/**
 * What kind of background work a task is (1.73.0): the order in which [WorkQueue] hands it to a thread.
 *
 * - [IMMEDIATE]: what a person waits for right now (a tap on a notification, an answer being shown).
 * - [CRITICAL]: what must not be lost or late: alarms and timers, a pending order or send, a system job's outbox.
 * - [SYNC]: exchanges with the outside that can wait a moment (the agent's DM, published state, the catalog).
 * - [MAINTENANCE]: housekeeping and diagnostics.
 *
 * [IMMEDIATE] and [CRITICAL] are never refused (past their queue's capacity they still wait, in order, and a bounded
 * number of emergency threads help drain them); [SYNC] and [MAINTENANCE] can be, when their queue is full, and the
 * caller says what happens then (a system job is finished with a retry, a record is written where it is).
 */
enum class WorkPriority { IMMEDIATE, CRITICAL, SYNC, MAINTENANCE;
  val low: Boolean get() = this == SYNC || this == MAINTENANCE
}

/**
 * The bounds of [WorkQueue]: [workers] threads at most; [lowSlots] of them at most on [WorkPriority.SYNC] and
 * [WorkPriority.MAINTENANCE] together, so two are always left for what a person or an alarm waits for; at most
 * [capacity] tasks waiting per priority; and a low task that waited [agingMillis] goes before the others, so a busy
 * stretch of urgent work does not starve it.
 *
 * Urgent work past [capacity] is not refused and does not get a thread of its own each (before, every such task
 * started an «insto-fondo-extra» thread, without limit): it waits in order, and while an urgent queue is past its
 * capacity up to [emergencyWorkers] more threads run urgent work only. Threads stay bounded by
 * `workers + emergencyWorkers`; memory, not threads, holds a burst.
 */
data class WorkPlan(
  val workers: Int = 4,
  val lowSlots: Int = 2,
  val capacity: Int = 64,
  val agingMillis: Long = 30_000L,
  val emergencyWorkers: Int = 2,
) {
  init { require(workers > 0 && lowSlots in 1..workers && capacity > 0 && agingMillis >= 0 && emergencyWorkers >= 0) }
}

/**
 * The scheduling of [BackgroundScope.executor], without threads (so it is tested on the JVM with a clock): bounded
 * queues per [WorkPriority], first in first out within each, and a [key] that merges a task with the same one still
 * waiting (two «read the DM soon» become one read). A task already running is not merged: a new one waits behind it,
 * because what it reads may have changed.
 *
 * Not thread-safe by itself: [BackgroundScope] calls it under one lock.
 */
class WorkQueue(private val plan: WorkPlan = WorkPlan(), private val clock: () -> Long) {
  class Task internal constructor(
    val priority: WorkPriority,
    val key: String?,
    val work: Runnable,
    val queuedAt: Long,
  ) {
    /** When a thread took it; set by [WorkQueue.take]. */
    var startedAt: Long = -1L
      internal set
  }

  sealed interface Offer {
    /** Waiting for a thread. */
    data class Queued(val task: Task) : Offer
    /** The same work (by key) was already waiting: this one is not needed. */
    data object Merged : Offer
    /**
     * Its queue was full. Urgent work: it waits anyway, in order, so it is never lost, and the emergency threads
     * ([WorkPlan.emergencyWorkers]) may take it. Counted apart because it means the queue is saturated.
     */
    data class Overflow(val task: Task) : Offer
    /** Its queue was full and it can wait for a later chance: the caller decides what that means. */
    data object Refused : Offer
  }

  private val queues = WorkPriority.entries.associateWith { ArrayDeque<Task>() }
  private val waitingKeys = HashSet<String>()
  private var running = 0
  private var runningLow = 0

  val waiting: Int get() = queues.values.sumOf { it.size }
  val busy: Int get() = running

  fun offer(priority: WorkPriority, key: String?, work: Runnable): Offer {
    if (key != null && key in waitingKeys) return Offer.Merged
    val task = Task(priority, key, work, clock())
    val queue = queues.getValue(priority)
    val full = queue.size >= plan.capacity
    if (full && priority.low) return Offer.Refused
    queue.addLast(task)
    key?.let { waitingKeys += it }
    return if (full) Offer.Overflow(task) else Offer.Queued(task)
  }

  /** Whether an urgent queue holds more than its capacity: the emergency threads may run. */
  val overloaded: Boolean
    get() = WorkPriority.entries.any { !it.low && queues.getValue(it).size > plan.capacity }

  /** How many threads may run now: [WorkPlan.workers], plus [WorkPlan.emergencyWorkers] while [overloaded]. */
  val workerLimit: Int get() = plan.workers + if (overloaded) plan.emergencyWorkers else 0

  /** Whether a new thread would find work now: there is a free worker and a task it may take. */
  fun wantsWorker(): Boolean = next() != null

  /** The next task for a free worker, or null; the worker then calls [finished] with it. */
  fun take(): Task? {
    val (priority, task) = next() ?: return null
    queues.getValue(priority).removeFirst()
    task.key?.let { waitingKeys -= it }
    task.startedAt = clock()
    running++
    if (task.priority.low) runningLow++
    return task
  }

  fun finished(task: Task) {
    running--
    if (task.priority.low) runningLow--
  }

  /** What a free thread would take: any task within [WorkPlan.workers]; past them, urgent work only, while overloaded. */
  private fun next(): Pair<WorkPriority, Task>? {
    if (running < plan.workers) return peek()
    if (running >= workerLimit) return null
    for (p in WorkPriority.entries) {
      if (p.low) continue
      queues.getValue(p).firstOrNull()?.let { return p to it }
    }
    return null
  }

  private fun peek(): Pair<WorkPriority, Task>? {
    val lowAllowed = runningLow < plan.lowSlots
    if (lowAllowed) {
      val now = clock()
      WorkPriority.entries.filter { it.low }
        .mapNotNull { p -> queues.getValue(p).firstOrNull()?.let { p to it } }
        .filter { now - it.second.queuedAt >= plan.agingMillis }
        .minByOrNull { it.second.queuedAt }
        ?.let { return it }
    }
    for (p in WorkPriority.entries) {
      if (p.low && !lowAllowed) continue
      queues.getValue(p).firstOrNull()?.let { return p to it }
    }
    return null
  }
}
