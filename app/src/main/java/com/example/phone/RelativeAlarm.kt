package com.example.phone

import java.util.Calendar

/**
 * 1.90.0: «despertame en 20 minutos», «poné una alarma para dentro de 8 horas». The Reloj only takes an hour and a
 * minute, so the moment is computed here and rounded up to the next whole minute. Pure.
 */
internal object RelativeAlarm {
  const val MAX_SECONDS = 24 * 60 * 60
  const val TOO_FAR = "El Reloj solo pone la próxima vez que llega una hora, así que no puedo asegurar una alarma a más de 24 horas. No la puse."

  private val phrase = Regex("^(?:para )?(?:en|dentro de|de aca a) (${CommandDuration.PATTERN})$")

  /** The seconds of «en 20 minutos», «para dentro de 8 horas»; null when [clock] is not only that. */
  fun seconds(clock: String): Int? = phrase.matchEntire(clock)?.let { CommandDuration.seconds(it.groupValues[1]) }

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
