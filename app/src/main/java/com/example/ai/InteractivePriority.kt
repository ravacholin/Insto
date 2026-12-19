package com.example.ai

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Interactive requests first (docs/RENDIMIENTO-DECISIONS.md, «Prioridad»): while a request the person is waiting for
 * is being interpreted, the Lab's comparisons and the shadow mode start no request of their own. They share the key
 * and the per-minute quota, and a request the person waits for should never queue behind an experiment.
 *
 * The mark covers the whole interpretation ([com.example.ui.PanelInterpreter.interpret]), not only one stage: between
 * the classification and the extraction an experiment would otherwise slip in. Experimental work runs inside
 * [background]; [com.example.phone.GeminiTransport] admits each of its HTTP requests only while no interactive
 * request is in progress ([admitBackground]), so the check and the send are not separated by a whole classification.
 *
 * Only counts; never holds a request, a model or a key.
 */
object InteractivePriority {
  private val active = MutableStateFlow(0)

  /** How long a background request waits at most: an interactive request has its own, shorter budget anyway. */
  const val MAX_WAIT_MILLIS = 30_000L

  /** Runs [block], an interactive request, marking it so background work waits for it. Nested marks count once each. */
  suspend fun <T> interactive(block: suspend () -> T): T {
    active.update(+1)
    try {
      return block()
    } finally {
      active.update(-1)
    }
  }

  /**
   * Suspends while an interactive request is in progress, up to [maxWaitMillis]. True when none is, so the caller may
   * start its request now; false when the wait ran out with one still in progress: the caller must not start it (the
   * shadow mode skips the comparison, the Lab waits again). Before 2026-12 it returned either way and the experiment
   * went ahead next to the interactive request.
   */
  suspend fun awaitIdle(maxWaitMillis: Long = MAX_WAIT_MILLIS): Boolean {
    if (active.value == 0) return true
    return withTimeoutOrNull(maxWaitMillis) { active.first { it == 0 } } != null
  }

  /** Marks [block]'s provider calls as experimental: each one is admitted by [admitBackground]. */
  suspend fun <T> background(block: suspend () -> T): T = withContext(Background()) { block() }

  /**
   * Called by the transport right before an HTTP request leaves. Inside [background], waits for interactive requests
   * to end and throws [Busy] when they did not within [maxWaitMillis]: nothing was sent. Outside, returns at once.
   */
  suspend fun admitBackground(maxWaitMillis: Long = MAX_WAIT_MILLIS) {
    if (currentCoroutineContext()[Background.Key] == null) return
    if (!awaitIdle(maxWaitMillis)) throw Busy()
  }

  /** Interactive requests in progress now; for tests and diagnostics. */
  val inFlight: Int get() = active.value

  /** The context mark of experimental calls ([background]). */
  class Background : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Background>
  }

  /** An experimental request not sent because an interactive one kept the provider busy. Says nothing of the phrase. */
  class Busy : com.example.phone.DecisionException(
    "Un pedido en curso tiene prioridad. No se envió nada.", com.example.phone.GeminiFailureKind.TIMEOUT)

  private fun MutableStateFlow<Int>.update(delta: Int) {
    while (true) {
      val current = value
      if (compareAndSet(current, maxOf(0, current + delta))) return
    }
  }
}
