package com.example.clock

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedTimersTest {
  private val t0 = ClockNow(elapsed = 10_000L, wall = 1_800_000_000_000L, boot = 4)
  private fun minutes(n: Int) = n * 60_000L
  /** The phone was off: another boot, so only the wall clock says when it ended. */
  private fun reboot(ms: Long) = ClockNow(elapsed = 5_000L, wall = t0.wall + ms, boot = 5)
  private fun timer(id: String, minutes: Int, label: String = "") = LocalTimer(id, label, minutes(minutes),
    LocalTimerState.RUNNING, t0.elapsed + minutes(minutes), t0.wall + minutes(minutes), minutes(minutes), t0.boot)

  @Test fun `fourteen minutes late it still rings`() {
    val recovery = LocalTimers.recover(listOf(timer("a", 10)), reboot(minutes(24)))
    assertTrue(recovery.rings)
    assertEquals(LocalTimerState.RINGING, recovery.timers.single().state)
    assertTrue(recovery.missed.isEmpty())
  }

  @Test fun `twenty minutes late it is told once and does not ring`() {
    val now = reboot(minutes(30))
    val first = LocalTimers.recover(listOf(timer("a", 10, "pasta")), now)
    assertFalse(first.rings)
    assertEquals(t0.wall + minutes(10), first.missed.single().endedAt)
    // The second pass reads what the first one saved.
    val second = LocalTimers.recover(first.timers, now)
    assertTrue(second.missed.isEmpty())
    assertFalse(second.rings)
  }

  @Test fun `several missed timers go together and the others stay`() {
    val lost = timer("b", 5).copy(state = LocalTimerState.RINGING)
    val paused = timer("c", 5).copy(state = LocalTimerState.PAUSED)
    val running = timer("d", 120)
    val recovery = LocalTimers.recover(listOf(timer("a", 10, "pasta"), lost, paused, running), reboot(minutes(60)))
    assertEquals(listOf("a", "b"), recovery.missed.map { it.timer.id })
    assertEquals(listOf("c", "d"), recovery.timers.map { it.id })
    assertEquals(listOf("d"), recovery.arm.map { it.id })
    assertFalse(recovery.rings)
  }

  @Test fun `a timer the person cancelled is never told`() {
    val cancelled = LocalTimers.cancel(listOf(timer("a", 10)), "a") as LocalTimers.Change.Done
    assertTrue(LocalTimers.recover(cancelled.timers, reboot(minutes(60))).missed.isEmpty())
  }

  @Test fun `the notice says the label or the duration and when each one ended`() {
    val utc = ZoneId.of("UTC") // t0 is 2027-01-15 08:00.
    val missed = listOf(LocalTimers.Missed(timer("b", 5), t0.wall + minutes(20)), LocalTimers.Missed(timer("a", 10, "pasta"), t0.wall + minutes(10)))
    assertEquals("«pasta», a las 08:10\nDe 5 minutos, a las 08:20", MissedTimersNotice.text(missed, t0.wall + minutes(60), utc))
    assertEquals("«pasta», a las 08:10 del 15/1", MissedTimersNotice.text(missed.takeLast(1), t0.wall + minutes(24 * 60), utc))
    assertTrue(MissedTimersNotice.title(1).startsWith("Un temporizador terminó"))
    assertTrue(MissedTimersNotice.title(2).startsWith("2 temporizadores terminaron"))
  }
}
