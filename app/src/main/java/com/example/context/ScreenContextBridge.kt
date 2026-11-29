package com.example.context

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Hands the screen read by the voice interaction session to the floating panel. Process memory only: never
 * persisted, logged or backed up, and gone with the process. One value at a time, tagged with its invocation.
 */
object ScreenContextBridge {
  /** A context older than this, or from another invocation, is discarded. */
  const val MAX_AGE_MS = 15_000L

  sealed interface Capture {
    data class Read(val context: ScreenContext) : Capture
    /** The system sent no structure: «Usar texto de la pantalla» is off for the default assistant, or it timed out. */
    data object Unavailable : Capture
    /** Insto did not look: the switch is off, the app is excluded or it was Insto itself. No hint is shown. */
    data object Skipped : Capture
  }

  data class Delivery(val invocationId: String, val capture: Capture, val deliveredAt: Long) {
    override fun toString(): String = "Delivery($invocationId, ${capture::class.simpleName})"
  }

  private val state = MutableStateFlow<Delivery?>(null)
  val deliveries: StateFlow<Delivery?> = state

  fun publish(invocationId: String, capture: Capture, now: Long) {
    state.value = Delivery(invocationId, capture, now)
  }

  /** Clears the value if it belongs to [invocationId], or always when null (the panel closed). */
  fun clear(invocationId: String? = null) {
    val current = state.value ?: return
    if (invocationId == null || current.invocationId == invocationId) state.compareAndSet(current, null)
  }

  /** Pure check shared by the panel and the tests. */
  fun accepts(delivery: Delivery, expectedInvocation: String?, now: Long): Boolean =
    expectedInvocation != null && delivery.invocationId == expectedInvocation &&
      now - delivery.deliveredAt in 0..MAX_AGE_MS &&
      (delivery.capture !is Capture.Read || now - delivery.capture.context.capturedAt in 0..MAX_AGE_MS)
}
