package com.example.clock

/**
 * Insto's stopwatch (1.51.0): [accumulatedMs] counted in earlier runs, plus, while [running], the time since
 * [startedElapsed] in boot [boot] (or since [startedWall] after a reboot). Pure; [LocalClockController] persists it.
 */
data class LocalStopwatch(
  val running: Boolean = false,
  val accumulatedMs: Long = 0L,
  val startedElapsed: Long = 0L,
  val startedWall: Long = 0L,
  val boot: Int = -1,
) {
  val idle: Boolean get() = !running && accumulatedMs == 0L

  fun elapsed(now: ClockNow): Long = accumulatedMs + if (!running) 0L
    else (if (boot >= 0 && boot == now.boot) now.elapsed - startedElapsed else now.wall - startedWall).coerceAtLeast(0L)

  /** Starts it (or continues it, when paused). */
  fun start(now: ClockNow): LocalStopwatch =
    if (running) this else copy(running = true, startedElapsed = now.elapsed, startedWall = now.wall, boot = now.boot)

  fun pause(now: ClockNow): LocalStopwatch = if (!running) this else LocalStopwatch(accumulatedMs = elapsed(now))

  fun reset(): LocalStopwatch = LocalStopwatch()
}
