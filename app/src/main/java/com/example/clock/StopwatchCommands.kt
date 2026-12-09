package com.example.clock

import com.example.phone.StopwatchOp

/**
 * 1.60.5: what an order to the stopwatch does. There are no queries: the running stopwatch is seen in its notification.
 * A query («ver», «mostrar», «abrí el cronómetro», «¿cuánto lleva?») starts it (running, the reply says how long it has
 * run), and «ponelo en cero» with nothing to reset starts it too. Pure; [LocalClockController.stopwatch] applies it.
 */
object StopwatchCommands {
  fun effective(operation: StopwatchOp, current: LocalStopwatch): StopwatchOp = when {
    operation == StopwatchOp.STATUS -> StopwatchOp.START
    operation == StopwatchOp.RESET && current.idle -> StopwatchOp.START
    else -> operation
  }
}
