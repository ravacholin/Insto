package com.example.clock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalStopwatchTest {
  private fun at(ms: Long, boot: Int = 1) = ClockNow(elapsed = 1_000L + ms, wall = 1_800_000_000_000L + ms, boot = boot)

  @Test fun `counts while running, keeps its time while paused, and adds the runs`() {
    val idle = LocalStopwatch()
    assertTrue(idle.idle)
    val running = idle.start(at(0))
    assertEquals(65_000L, running.elapsed(at(65_000L)))
    val paused = running.pause(at(65_000L))
    assertFalse(paused.running)
    assertEquals(65_000L, paused.elapsed(at(500_000L)))
    val again = paused.start(at(500_000L))
    assertEquals(75_000L, again.elapsed(at(510_000L)))
    // Starting what already runs changes nothing.
    assertEquals(again, again.start(at(600_000L)))
    assertTrue(again.reset().idle)
  }

  @Test fun `after a reboot it counts by the wall clock`() {
    val running = LocalStopwatch().start(at(0))
    val rebooted = ClockNow(elapsed = 10L, wall = 1_800_000_000_000L + 90_000L, boot = 2)
    assertEquals(90_000L, running.elapsed(rebooted))
  }
}
