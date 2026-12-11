package com.example.ui.screens

import com.example.phone.DayBriefing
import com.example.phone.InfoAnswer
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 1.67.0, HOY's cover as an editorial front page: what it says, apart from how it is drawn. Pure (no Android), from the
 * data the cover already reads ([DayBriefing.Sources], the SMN's forecast).
 */
internal object InicioCover {

  /** The day's headline in two parts: «La tarde está libre.» over «Próxima actividad: Clase, a las 19:00.». */
  data class Headline(val title: String, val detail: String?)

  /**
   * What the rest of today looks like, from the timed events still ahead: the one going on, else how long the person is
   * free (the whole part of the day, or until the next event), else that nothing is left (with the next alarm, if any).
   * Null until the sources arrive.
   */
  fun headline(sources: DayBriefing.Sources?, date: LocalDate, zone: ZoneId, now: Long): Headline? {
    sources ?: return null
    val alarm = alarmDetail(sources.nextAlarm, date, zone, now)
    when (sources.agenda) {
      DayBriefing.Agenda.NoAccess -> return Headline("Sin acceso al calendario.", alarm)
      DayBriefing.Agenda.Unavailable -> return Headline("No pude leer el calendario.", alarm)
      is DayBriefing.Agenda.Events -> Unit
    }
    val endOfDay = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val timed = (sources.agenda as DayBriefing.Agenda.Events).events
      .filter { !it.allDay && it.end > now && it.begin < endOfDay }
      .sortedBy { it.begin }
    val current = timed.firstOrNull { it.begin <= now }
    if (current != null) {
      val after = timed.firstOrNull { it !== current && it.begin >= current.end }
      return Headline("En curso: ${title(current)}.", buildString {
        append("Hasta las ${InicioText.clock(current.end, zone)}.")
        if (after != null) append(" Después, ${title(after)} a las ${InicioText.clock(after.begin, zone)}.")
      })
    }
    val next = timed.firstOrNull()
    val hour = Instant.ofEpochMilli(now).atZone(zone).hour
    val part = Part.of(hour)
    if (next == null) {
      val title = if (part == Part.NIGHT) "La noche está libre." else "El resto del día está libre."
      return Headline(title, alarm ?: "Nada más en el calendario.")
    }
    val nextDetail = "Próxima actividad: ${title(next)}, a las ${InicioText.clock(next.begin, zone)}."
    val partEnd = part.end(date, hour).atZone(zone).toInstant().toEpochMilli()
    return if (next.begin >= partEnd) Headline("${part.article} está libre.", nextDetail)
    else Headline("Libre hasta las ${InicioText.clock(next.begin, zone)}.", "Después: ${title(next)}.")
  }

  private fun title(event: DayBriefing.Event) = event.title.ifBlank { "Sin título" }

  private fun alarmDetail(alarm: Long?, date: LocalDate, zone: ZoneId, now: Long): String? {
    alarm?.takeIf { it > now && it - now <= DAY } ?: return null
    val day = Instant.ofEpochMilli(alarm).atZone(zone).toLocalDate()
    return "Alarma " + (if (day == date) "hoy" else "mañana") + " a las ${InicioText.clock(alarm, zone)}."
  }

  private enum class Part(val article: String) {
    MORNING("La mañana"), AFTERNOON("La tarde"), NIGHT("La noche");

    /** When this part ends: mañana at 12, tarde at 20, the night (after midnight too) at 6 the next morning. */
    fun end(date: LocalDate, hour: Int): java.time.LocalDateTime = when (this) {
      MORNING -> date.atTime(12, 0)
      AFTERNOON -> date.atTime(20, 0)
      NIGHT -> if (hour < 6) date.atTime(6, 0) else date.plusDays(1).atTime(6, 0)
    }

    companion object {
      fun of(hour: Int): Part = when (hour) {
        in 6..11 -> MORNING
        in 12..19 -> AFTERNOON
        else -> NIGHT
      }
    }
  }

  /** «18° / 28°» from the forecast's minimum and maximum; one alone when the other is missing; null with neither. */
  fun range(min: BigDecimal?, max: BigDecimal?): String? {
    fun degrees(value: BigDecimal): String {
      val rounded = value.setScale(0, RoundingMode.HALF_UP)
      return (if (rounded.signum() < 0) "−" + rounded.abs().toPlainString() else rounded.toPlainString()) + "°"
    }
    return when {
      min != null && max != null -> "${degrees(min)} / ${degrees(max)}"
      max != null -> "Máx ${degrees(max)}"
      min != null -> "Mín ${degrees(min)}"
      else -> null
    }
  }

  /** The place under the temperature, short: «Ciudad Autónoma de Buenos Aires» → «Buenos Aires». */
  fun shortPlace(place: String?): String? {
    val trimmed = place?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return trimmed.removePrefix("Ciudad Autónoma de ").substringBefore(',').trim().ifEmpty { trimmed }
  }

  /** «SMN · actualizado 11/12 05:43»: where the forecast comes from and when it was published, in one line. */
  fun sourceLine(source: String?, publishedAt: Long?, zone: ZoneId): String? {
    val published = publishedAt?.let {
      val time = Instant.ofEpochMilli(it).atZone(zone)
      String.format(java.util.Locale.ROOT, "actualizado %02d/%02d %02d:%02d", time.dayOfMonth, time.monthValue, time.hour,
        time.minute)
    }
    return listOfNotNull(source?.takeIf { it.isNotBlank() }, published).joinToString(" · ").ifEmpty { null }
  }

  /**
   * «Tu día» opened under the cover: the briefing without its «Clima» row, which the cover already shows (the
   * temperature, the range, the forecast lines). The weather notes (a warning, the rain) stay.
   */
  fun tuDia(answer: InfoAnswer): InfoAnswer {
    val rows = answer.rows.filterNot { it.lead == WEATHER_LEAD }
    if (rows.size == answer.rows.size) return answer
    return answer.copy(rows = rows.ifEmpty { listOf(InfoAnswer.Row(null, "No tengo nada anotado para hoy.")) })
  }

  private const val WEATHER_LEAD = "Clima"
  private const val DAY = 86_400_000L
}
