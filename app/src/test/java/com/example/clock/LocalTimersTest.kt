package com.example.clock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTimersTest {
  private val t0 = ClockNow(elapsed = 10_000L, wall = 1_800_000_000_000L, boot = 4)
  private fun later(ms: Long, boot: Int = 4) = ClockNow(t0.elapsed + ms, t0.wall + ms, boot)

  private fun done(change: LocalTimers.Change) = change as LocalTimers.Change.Done
  private fun rejected(change: LocalTimers.Change) = (change as LocalTimers.Change.Rejected).message

  @Test fun `a running timer counts down and keeps what is left while paused`() {
    val started = done(LocalTimers.start(emptyList(), "a", 600, "pasta", t0))
    assertEquals(600_000L, started.timer.remaining(t0))
    assertEquals(480_000L, started.timer.remaining(later(120_000L)))

    val paused = done(LocalTimers.pause(started.timers, "a", later(120_000L)))
    assertEquals(LocalTimerState.PAUSED, paused.timer.state)
    // Time goes by while paused; nothing is lost.
    assertEquals(480_000L, paused.timer.remaining(later(3_600_000L)))

    val resumed = done(LocalTimers.resume(paused.timers, "a", later(3_600_000L)))
    assertEquals(480_000L, resumed.timer.remaining(later(3_600_000L)))
    assertEquals(470_000L, resumed.timer.remaining(later(3_610_000L)))
    assertEquals("El temporizador «pasta» ya está corriendo.", rejected(LocalTimers.resume(resumed.timers, "a", later(3_610_000L))))
  }

  @Test fun `adding time works while running, while paused and on a ringing timer`() {
    val started = done(LocalTimers.start(emptyList(), "a", 60, "", t0))
    assertEquals(180_000L, done(LocalTimers.add(started.timers, "a", 120_000L, t0)).timer.remaining(t0))

    val paused = done(LocalTimers.pause(started.timers, "a", later(30_000L)))
    assertEquals(90_000L, done(LocalTimers.add(paused.timers, "a", 60_000L, later(30_000L))).timer.remainingMs)

    val ringing = done(LocalTimers.ring(started.timers, "a", later(60_000L)))
    assertEquals(LocalTimerState.RINGING, ringing.timer.state)
    val snoozed = done(LocalTimers.add(ringing.timers, "a", 60_000L, later(70_000L)))
    assertEquals(LocalTimerState.RUNNING, snoozed.timer.state)
    assertEquals(60_000L, snoozed.timer.remaining(later(70_000L)))
  }

  @Test fun `a timer rings only once it ends, a second early at most`() {
    val started = done(LocalTimers.start(emptyList(), "a", 60, "", t0))
    assertTrue(LocalTimers.ring(started.timers, "a", later(30_000L)) is LocalTimers.Change.Rejected)
    assertTrue(LocalTimers.ring(started.timers, "a", later(59_500L)) is LocalTimers.Change.Done)
  }

  @Test fun `after a reboot the wall clock decides`() {
    val started = done(LocalTimers.start(emptyList(), "a", 600, "", t0))
    // A new boot restarts the elapsed clock near zero: only the wall clock still means something.
    val rebooted = ClockNow(elapsed = 5_000L, wall = t0.wall + 100_000L, boot = 5)
    assertEquals(500_000L, started.timer.remaining(rebooted))
    assertEquals(-100_000L + 600_000L, -started.timer.overdue(rebooted))
  }

  @Test fun `limits`() {
    assertEquals("Puedo poner temporizadores de hasta 24 horas.", rejected(LocalTimers.start(emptyList(), "a", 86_401, "", t0)))
    val full = (1..LocalTimers.MAX_TIMERS).fold(emptyList<LocalTimer>()) { list, i -> done(LocalTimers.start(list, "$i", 60, "", t0)).timers }
    assertTrue(LocalTimers.start(full, "x", 60, "", t0) is LocalTimers.Change.Rejected)
    assertTrue(LocalTimers.add(full, "1", 86_400_000L, t0) is LocalTimers.Change.Rejected)
    assertEquals(LocalTimers.GONE, rejected(LocalTimers.cancel(full, "nope")))
  }

  @Test fun `a request picks its timer by name, by duration, the only one or the ringing one`() {
    var timers = done(LocalTimers.start(emptyList(), "a", 600, "la pasta", t0)).timers
    assertEquals("a", (LocalTimers.select(timers) as LocalTimers.Selection.One).timer.id)
    timers = done(LocalTimers.start(timers, "b", 300, "huevos", t0)).timers
    timers = done(LocalTimers.start(timers, "c", 120, "", t0)).timers

    assertTrue(LocalTimers.select(timers) is LocalTimers.Selection.Many)
    assertEquals("a", (LocalTimers.select(timers, "de la Pasta") as LocalTimers.Selection.One).timer.id)
    assertEquals("b", (LocalTimers.select(timers, "los huevos") as LocalTimers.Selection.One).timer.id)
    assertEquals("c", (LocalTimers.select(timers, "2 minutos") as LocalTimers.Selection.One).timer.id)
    assertEquals("b", (LocalTimers.select(timers, id = "b") as LocalTimers.Selection.One).timer.id)
    assertEquals(LocalTimers.Selection.None, LocalTimers.select(timers, "arroz"))

    val ringing = done(LocalTimers.ring(timers, "c", later(120_000L))).timers
    assertEquals("c", (LocalTimers.select(ringing) as LocalTimers.Selection.One).timer.id)
  }

  @Test fun `a correction replaces the previous timer, ringing or not, and keeps it when the new one is refused`() {
    val first = done(LocalTimers.start(emptyList(), "a", 600, "pasta", t0)).timers
    val replaced = done(LocalTimers.replace(first, "a", "b", 900, "pasta", later(5_000L)))
    assertEquals(listOf("b"), replaced.timers.map { it.id })
    assertEquals(900_000L, replaced.timer.remaining(later(5_000L)))

    val ringing = done(LocalTimers.ring(first, "a", later(600_000L))).timers
    assertEquals(listOf("c"), done(LocalTimers.replace(ringing, "a", "c", 60, "", later(600_000L))).timers.map { it.id })

    assertEquals("gone: only the new one", listOf("a", "d"), done(LocalTimers.replace(first, "x", "d", 60, "", t0)).timers.map { it.id })
    assertEquals(listOf("a", "e"), done(LocalTimers.replace(first, null, "e", 60, "", t0)).timers.map { it.id })
    assertTrue(LocalTimers.replace(first, "a", "f", 0, "", t0) is LocalTimers.Change.Rejected)
  }

  @Test fun `starting the app repairs only running or ringing timers, and a timer past its end is not armed`() {
    val running = done(LocalTimers.start(emptyList(), "a", 60, "", t0))
    assertTrue(LocalTimers.needsRearm(running.timers))
    val paused = done(LocalTimers.pause(running.timers, "a", later(1_000L))).timers
    assertFalse(LocalTimers.needsRearm(paused))
    assertFalse(LocalTimers.needsRearm(emptyList()))
    assertTrue(LocalTimers.needsRearm(done(LocalTimers.ring(running.timers, "a", later(60_000L))).timers))

    assertFalse(LocalTimers.pastDue(running.timer, later(59_000L)))
    assertTrue("its alarm already went off", LocalTimers.pastDue(running.timer, later(60_000L)))
    assertFalse("paused", LocalTimers.pastDue(paused.single(), later(120_000L)))
  }
}
