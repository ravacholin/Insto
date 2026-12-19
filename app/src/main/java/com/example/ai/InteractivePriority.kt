package com.example.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Interactive requests first (docs/RENDIMIENTO-DECISIONS.md, «Prioridad»): while a request the person is waiting for
 * is asking a provider, the Lab's comparisons and the shadow mode hold their own next request. They share the key and
 * the per-minute quota, and a request the person waits for should never queue behind an experiment.
 *
 * Only counts; never holds a request, a model or a key.
 */
object InteractivePriority {
  private val active = MutableStateFlow(0)

  /** How long a background request waits at most: an interactive request has its own, shorter budget anyway. */
  const val MAX_WAIT_MILLIS = 30_000L

  /** Runs [block], an interactive provider call, marking it so background work waits for it. */
  suspend fun <T> interactive(block: suspend () -> T): T {
    active.update(+1)
    try {
      return block()
    } finally {
      active.update(-1)
    }
  }

  /** Suspends while an interactive call is in flight, up to [MAX_WAIT_MILLIS]; returns at once when none is. */
  suspend fun awaitIdle(maxWaitMillis: Long = MAX_WAIT_MILLIS) {
    if (active.value == 0) return
    withTimeoutOrNull(maxWaitMillis) { active.first { it == 0 } }
  }

  /** Interactive calls in flight now; for tests and diagnostics. */
  val inFlight: Int get() = active.value

  private fun MutableStateFlow<Int>.update(delta: Int) {
    while (true) {
      val current = value
      if (compareAndSet(current, maxOf(0, current + delta))) return
    }
  }
}
