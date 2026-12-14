package com.example.ui

import com.example.speech.DictationController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Pill → Insto Main's transcriber (1.86.0). The dictation is a working tool (a long text, editing, «IA», the keyboard):
 * it lives only in Insto Main. The pill's pencil does not dictate there; it hands the session to Main with an [Order]
 * ([com.example.MainActivity.EXTRA_DICTATION]) and Main, once resumed, consumes it here: one order at a time, consumed
 * once, decided by the one [DictationController] of the process (no second controller, recorder or session).
 *
 * Nothing records before Main consumes a [Order.START]: the controller exists already (one [MainViewModel] per process),
 * but the microphone opens only where the dictation will be seen, after its permission. An order that arrives while a
 * dictation is listening, finishing or waiting to be read never starts another one nor replaces its text: it shows it.
 *
 * Main thread only. A JVM test checks it ([DictationHandoffTest]).
 */
class DictationHandoff {
  /** What the pill asked: [START] (its pencil) or [OPEN] (a dictation already going, as «respondele a Juan»). */
  enum class Order { OPEN, START;
    companion object {
      fun of(name: String?): Order? = entries.firstOrNull { it.name == name }
    }
  }

  /** What Main does with the order now. */
  enum class Step {
    /** Show the dictation as it is (listening, finishing, done or failed). */
    SHOW,
    /** Start listening: no dictation yet and the microphone is allowed. */
    START,
    /** Ask for the microphone once; allowed, it starts ([startAfterPermission]). */
    ASK_PERMISSION,
  }

  private val waiting = MutableStateFlow<Order?>(null)
  /** The order waiting for Main ([consume]); Main collects it while resumed. */
  val pending: StateFlow<Order?> = waiting

  /** Main received an order. A second one before it is consumed adds nothing: a [START] already waiting stays. */
  fun arrive(order: Order) {
    if (waiting.value != Order.START) waiting.value = order
  }

  /** Main is resumed: the order, consumed once, as a [Step]; null without one. */
  fun consume(phase: DictationController.Phase, microphoneAllowed: Boolean): Step? {
    val order = waiting.value ?: return null
    waiting.value = null
    return when {
      order == Order.OPEN || phase != DictationController.Phase.OFF -> Step.SHOW
      !microphoneAllowed -> Step.ASK_PERMISSION
      else -> Step.START
    }
  }

  /** The handoff failed or was cancelled: nothing waits. */
  fun drop() { waiting.value = null }

  companion object {
    /**
     * The microphone was allowed after [Step.ASK_PERMISSION]: start only if still nothing is dictated (a dictation that
     * started meanwhile, or a text waiting to be read, is never replaced).
     */
    fun startAfterPermission(granted: Boolean, phase: DictationController.Phase): Boolean =
      granted && phase == DictationController.Phase.OFF

    /**
     * The pill keeps no dictation of its own: while one listens or finishes there (its pencil was already handed over,
     * or «respondele a Juan» started one), it goes to Main at once ([Order.OPEN]). A finished text waits in Main, and
     * the pill goes on as the assistant.
     */
    fun pillHandsOver(state: DictationController.State): Boolean = state.active

    /** The pill's pencil, whatever the dictation's phase: Main decides by it ([consume]). */
    val PENCIL = Order.START
  }
}
