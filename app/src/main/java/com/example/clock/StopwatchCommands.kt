package com.example.clock

import com.example.phone.StopwatchOp

/**
 * What an order to the stopwatch does. 1.106.0: a query («ver», «mostrame el cronómetro», «¿cuánto lleva?») only
 * answers, whatever the stopwatch is doing; from 1.60.5 it used to start it. «Cronómetro», «poné» and «abrí el
 * cronómetro» start it, and «ponelo en cero» with nothing to reset too. Pure; [LocalClockController.stopwatch] applies it.
 */
object StopwatchCommands {
  fun effective(operation: StopwatchOp, current: LocalStopwatch): StopwatchOp = when {
    operation == StopwatchOp.RESET && current.idle -> StopwatchOp.START
    else -> operation
  }
}
