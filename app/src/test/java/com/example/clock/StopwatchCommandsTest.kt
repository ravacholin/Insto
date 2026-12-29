package com.example.clock

import com.example.phone.StopwatchOp
import org.junit.Assert.assertEquals
import org.junit.Test

class StopwatchCommandsTest {
  private val idle = LocalStopwatch()
  private val running = LocalStopwatch(running = true, startedElapsed = 1L, startedWall = 1L, boot = 1)
  private val paused = LocalStopwatch(accumulatedMs = 5_000L)

  /** 1.106.0, on purpose the opposite of 1.60.5: asking changes nothing. */
  @Test fun aQueryOnlyAnswers() {
    listOf(idle, running, paused).forEach { assertEquals(StopwatchOp.STATUS, StopwatchCommands.effective(StopwatchOp.STATUS, it)) }
    val now = ClockNow(5_001L, 5_001L, 1)
    assertEquals("El cronómetro está en cero.", ClockSpeech.stopwatch(idle, now))
    assertEquals("El cronómetro lleva 5 segundos.", ClockSpeech.stopwatch(running, now))
    assertEquals("El cronómetro está en pausa: lleva 5 segundos.", ClockSpeech.stopwatch(paused, now))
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
