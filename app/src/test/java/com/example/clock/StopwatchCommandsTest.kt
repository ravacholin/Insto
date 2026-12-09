package com.example.clock

import com.example.phone.StopwatchOp
import org.junit.Assert.assertEquals
import org.junit.Test

class StopwatchCommandsTest {
  private val idle = LocalStopwatch()
  private val running = LocalStopwatch(running = true, startedElapsed = 1L, startedWall = 1L, boot = 1)
  private val paused = LocalStopwatch(accumulatedMs = 5_000L)

  @Test fun aQueryStartsIt() {
    listOf(idle, running, paused).forEach { assertEquals(StopwatchOp.START, StopwatchCommands.effective(StopwatchOp.STATUS, it)) }
  }

  @Test fun resettingAStopwatchInZeroStartsIt() {
    assertEquals(StopwatchOp.START, StopwatchCommands.effective(StopwatchOp.RESET, idle))
    assertEquals(StopwatchOp.RESET, StopwatchCommands.effective(StopwatchOp.RESET, running))
    assertEquals(StopwatchOp.RESET, StopwatchCommands.effective(StopwatchOp.RESET, paused))
  }

  @Test fun theRestIsUnchanged() {
    listOf(StopwatchOp.START, StopwatchOp.PAUSE, StopwatchOp.RESUME).forEach {
      assertEquals(it, StopwatchCommands.effective(it, idle))
    }
  }
}
