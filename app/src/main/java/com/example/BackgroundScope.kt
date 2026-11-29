package com.example

import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Background work of the process that no screen owns, in one bounded place instead of a thread or a scope per task
 * ([InstoApplication.background]):
 *
 * - [scope]: coroutines with a [SupervisorJob] (one failure does not cancel the others) on at most
 *   [PARALLELISM] threads of the IO pool;
 * - [executor]: blocking work of the system's jobs (JobScheduler), at most [PARALLELISM] daemon threads that end
 *   after 30 s idle. A job still calls `jobFinished` itself, from its task.
 *
 * Owned scopes with their own lifecycle (services, the accessibility service, Omniremote's binding) keep theirs.
 */
object BackgroundScope {
  const val PARALLELISM = 4

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(PARALLELISM))

  private val count = AtomicInteger()
  val executor: ExecutorService = ThreadPoolExecutor(PARALLELISM, PARALLELISM, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
    Thread(task, "insto-fondo-" + count.incrementAndGet()).apply { isDaemon = true }
  }.apply { allowCoreThreadTimeOut(true) }
}
