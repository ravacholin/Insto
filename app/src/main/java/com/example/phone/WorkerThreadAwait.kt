package com.example.phone

import android.os.Looper
import kotlinx.coroutines.runBlocking

/**
 * The one bridge from a worker thread that must return a value (Instinct's executor, a broadcast's own thread) to a
 * suspending function. It refuses the main thread: there a blocking wait is an ANR risk, so the caller must suspend or
 * read once instead. Production code calls this, never `runBlocking` directly (see NoBlockingCallsInProductionTest).
 */
object WorkerThreadAwait {
  /** Whether the current thread is Android's main thread; replaceable in JVM tests without a Looper. */
  @Volatile internal var onMainThread: () -> Boolean = { runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false) }

  /** Runs [block] to completion on this worker thread. Throws [IllegalStateException] on the main thread. */
  fun <T> await(block: suspend () -> T): T {
    check(!onMainThread()) { "WorkerThreadAwait.await on the main thread" }
    return runBlocking { block() }
  }
}
