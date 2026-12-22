package com.example.phone

import java.util.Calendar

/**
 * 1.90.0: «despertame en 20 minutos», «poné una alarma para dentro de 8 horas». The Reloj only takes an hour and a
 * minute, so the moment is computed here and rounded up to the next whole minute. Pure.
 */
internal object RelativeAlarm {
  const val MAX_SECONDS = 24 * 60 * 60
  const val TOO_FAR = "El Reloj solo pone la próxima vez que llega una hora, así que no puedo asegurar una alarma a más de 24 horas. No la puse."

  /** «El sábado a las 9» when that hour comes first on another day. */
  fun notThatDay(day: String): String {
    val name = day.split(' ').first { it in accented }
    return "No puse la alarma: el Reloj solo pone la próxima vez que llega esa hora, y no sería el ${accented.getValue(name)}."
  }

  private val accented = mapOf("domingo" to "domingo", "lunes" to "lunes", "martes" to "martes", "miercoles" to "miércoles",
    "jueves" to "jueves", "viernes" to "viernes", "sabado" to "sábado")

  private val phrase = Regex("^(?:para )?(?:en|dentro de|de aca a) (${CommandDuration.PATTERN})$")

  /** The seconds of «en 20 minutos», «para dentro de 8 horas»; null when [clock] is not only that. */
  fun seconds(clock: String): Int? = phrase.matchEntire(clock)?.let { CommandDuration.seconds(it.groupValues[1]) }

  /** The day (ISO) on which [hour]:[minute] comes next: the only one the Reloj can be trusted with. */
  fun nextDate(now: Calendar, hour: Int, minute: Int): String {
    val next = (now.clone() as Calendar).apply {
      set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
      set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
      if (timeInMillis <= now.timeInMillis) add(Calendar.DAY_OF_MONTH, 1)
    }
    return CalendarSelection.iso(next)
  }

  /**
   * The alarm [seconds] after [now], or null beyond 24 hours. The date is said only past midnight: an hour of today is
   * already the next one, and an hour of tomorrow would otherwise be asked as «esa hora ya pasó hoy».
   */
  fun at(now: Calendar, seconds: Int, label: String = ""): PhoneCommand.Alarm? {
    if (seconds !in 1..MAX_SECONDS) return null
    val start = now.timeInMillis
    val exact = start + seconds * 1000L
    val up = Math.floorDiv(exact + 59_999, 60_000L) * 60_000
    // Rounding up a whole day would name a minute that comes earlier, today.
    val millis = if (up - start > MAX_SECONDS * 1000L) up - 60_000 else up
    val target = (now.clone() as Calendar).apply { timeInMillis = millis }
    val date = CalendarSelection.iso(target).takeIf { it != CalendarSelection.iso(now) }
    return PhoneCommand.Alarm(target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE), label = label, date = date)
  }
}
