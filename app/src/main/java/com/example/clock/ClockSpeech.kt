package com.example.clock

/** How Insto says a duration (1.51.0): «4 minutos 12 segundos», «1 hora 2 minutos», «menos de un segundo». */
object ClockSpeech {
  fun duration(ms: Long): String {
    val s = (ms.coerceAtLeast(0L) + 999) / 1000
    if (s == 0L) return "menos de un segundo"
    val hours = s / 3600
    val minutes = s / 60 % 60
    val seconds = s % 60
    val parts = buildList {
      if (hours > 0) add(unit(hours, "hora", "horas"))
      if (minutes > 0) add(unit(minutes, "minuto", "minutos"))
      // Past an hour the seconds are noise.
      if (seconds > 0 && hours == 0L) add(unit(seconds, "segundo", "segundos"))
    }
    return parts.joinToString(" ")
  }

  /** «4:12», «1:02:05», counting down from [ms] rounded up, or [ms] elapsed rounded down with [up]. */
  fun clock(ms: Long, up: Boolean = false): String {
    val s = if (up) ms.coerceAtLeast(0L) / 1000 else (ms.coerceAtLeast(0L) + 999) / 1000
    return if (s >= 3600) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60)
  }

  /** «Al de la pasta le faltan 4 minutos.» for each timer; «No hay temporizadores.» with none. */
  fun timers(timers: List<LocalTimer>, now: ClockNow): String {
    if (timers.isEmpty()) return "No hay temporizadores."
    return timers.joinToString(" ") { status(it, now) }
  }

  fun status(timer: LocalTimer, now: ClockNow): String {
    val name = timer.label.ifBlank { null }?.let { "«$it»" } ?: "de ${duration(timer.durationMs)}"
    return when (timer.state) {
      LocalTimerState.RINGING -> "El temporizador $name está sonando."
      LocalTimerState.PAUSED -> "El temporizador $name está pausado; le faltan ${duration(timer.remainingMs)}."
      LocalTimerState.RUNNING -> "Al temporizador $name le faltan ${duration(timer.remaining(now))}."
    }
  }

  /** What a query about the stopwatch answers (1.106.0). */
  fun stopwatch(stopwatch: LocalStopwatch, now: ClockNow): String = when {
    stopwatch.idle -> "El cronómetro está en cero."
    stopwatch.running -> "El cronómetro lleva ${duration(stopwatch.elapsed(now))}."
    else -> "El cronómetro está en pausa: lleva ${duration(stopwatch.elapsed(now))}."
  }

  /** «¿Cuál? «pasta», «huevos» o el de 10 minutos.» */
  fun which(timers: List<LocalTimer>): String {
    val names = timers.map { t -> t.label.ifBlank { null }?.let { "«$it»" } ?: "el de ${duration(t.durationMs)}" }
    val list = if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " o " + names.last()
    return "Hay ${timers.size} temporizadores. ¿Cuál? $list."
  }

  private fun unit(n: Long, one: String, many: String) = if (n == 1L) "1 $one" else "$n $many"
}
