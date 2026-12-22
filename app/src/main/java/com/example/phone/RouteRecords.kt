package com.example.phone

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * The panel's access to [RoutedRequests], off the main thread and in the order it was asked for: every read and write
 * (each may end in an fsync) goes through one line of work of the process. That line is not the panel's: closing the
 * panel, or cancelling whoever waits, never drops what was already asked for.
 */
internal class RouteRecords(private val log: () -> RoutedRequests, private val lane: CoroutineScope) {
  /** Runs [block] after everything asked before, and waits for it. A failed write reaches the caller. */
  suspend fun <T> await(block: RoutedRequests.() -> T): T = lane.async { log().block() }.await()

  /** Runs [block] after everything asked before, without waiting. */
  fun post(block: RoutedRequests.() -> Unit) {
    lane.launch {
      runCatching { log().block() }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    }
  }

  /**
   * [await] for the panel's request in progress: null when that request ended while the record was being written
   * ([current] is false, or the wait was cancelled). Then nothing left the phone, and [abandoned] puts it on record.
   */
  suspend fun <T : Any> runWhile(current: () -> Boolean, abandoned: RoutedRequests.() -> Unit, block: RoutedRequests.() -> T): T? {
    val done = try { await(block) } catch (cancelled: kotlinx.coroutines.CancellationException) {
      post(abandoned)
      throw cancelled
    }
    if (current()) return done
    post(abandoned)
    return null
  }

  companion object {
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun lane(dispatcher: CoroutineDispatcher) = CoroutineScope(SupervisorJob() + dispatcher.limitedParallelism(1))
    private val process = lane(Dispatchers.IO)
    @Volatile private var testing: CoroutineScope? = null

    fun of(context: Context): RouteRecords {
      val app = context.applicationContext
      return RouteRecords({ RoutedRequests.of(app) }, testing ?: process)
    }

    /** Tests with virtual time run the line on their own dispatcher; null goes back to the process's. */
    @androidx.annotation.VisibleForTesting
    fun useForTest(dispatcher: CoroutineDispatcher?) { testing = dispatcher?.let(::lane) }
  }
}
