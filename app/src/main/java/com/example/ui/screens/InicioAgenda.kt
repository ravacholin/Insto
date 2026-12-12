package com.example.ui.screens

import com.example.phone.DayBriefing
import com.example.phone.InfoAction
import com.example.phone.InfoActions
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import com.example.ui.NowStrip
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 1.66.0: what Insto Main opens when its day is touched. Each one is a typed [InfoAction] built from data HOY and AHORA
 * already read (a real event id, the next alarm, the SMN), run through [com.example.ui.MainViewModel.runInicioAction]:
 * the same local paths a card's action takes (lock, missing app and permission checks included). Nothing is read from
 * text again and nothing here touches Android.
 */
internal object InicioLinks {
  fun event(event: DayBriefing.Event): InfoAction = InfoActions.event(event.id, event.begin, event.end)

  val calendar: InfoAction = InfoAction.Run("Abrir calendario", PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA))

  /** The clock's alarms (Android's Reloj): the same order as «mostrá mis alarmas». */
  val alarms: InfoAction = InfoAction.Run("Ver alarmas", PhoneCommand.ClockList(true))

  /**
   * The weather on Insto Main opens Insto's own SMN cards, never the SMN app straight away: the temperature opens the
   * «¿qué temperatura hace?» card, each forecast line its day's forecast. The SMN app stays one touch away, on the
   * card's datum ([InfoActions.weatherApp]).
   */
  val weather: InfoAction = InfoAction.Run("Ver el clima", PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE))

  val forecastToday: InfoAction =
    InfoAction.Run("Ver el pronóstico de hoy", WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY))

  val forecastTomorrow: InfoAction =
    InfoAction.Run("Ver el pronóstico de mañana", WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW))

  /**
   * «Clima de hoy» / «Clima de mañana» under «Tu día»: they used to only refresh the cover's lines in the background,
   * so touching them showed nothing. They open the day's forecast card, asking the SMN again instead of the cache.
   */
  val refreshForecastToday: InfoAction =
    InfoAction.Run("Clima de hoy", WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), refreshWeather = true)

  val refreshForecastTomorrow: InfoAction =
    InfoAction.Run("Clima de mañana", WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW), refreshWeather = true)

  val reminders: InfoAction = InfoAction.ShowReminders("Ver recordatorios")

  /**
   * What touching an AHORA row opens besides its own control: the clock sheet for a timer or the stopwatch (handled
   * by the screen, it is Insto's own activity), the reminders for a reminder; null when there is nothing to open.
   */
  fun forNow(kind: NowStrip.Kind): InfoAction? = when (kind) {
    NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> reminders
    else -> null
  }
}

/**
 * 1.66.0, «Lo próximo» on HOY's cover: today's events still to come (or going on) and the next alarm. The rows only
 * show them: what opens an event or the alarms is in «Tu día» (the briefing card under the cover). Pure: built from [DayBriefing.Sources], the same data the 24-hour rule and the briefing read.
 */
internal object InicioAgenda {
  const val MAX = 3

  sealed interface Entry {
    val key: String
    val at: Long
    /** «Todo el día» or «18:05». */
    val time: String
    val title: String
    /** What TalkBack reads, as one sentence. */
    val spoken: String

    data class Event(
      val event: DayBriefing.Event, override val time: String, val current: Boolean,
    ) : Entry {
      override val key = "event:${event.id}:${event.begin}"
      override val at = event.begin
      override val title = event.title.ifBlank { "Sin título" }
      override val spoken = buildString {
        append(if (event.allDay) "Todo el día" else if (current) "Ahora, hasta las ${time.substringAfter("–")}" else "A las $time")
        append(", ").append(title)
      }
    }

    data class Alarm(override val at: Long, override val time: String, val tomorrow: Boolean) : Entry {
      override val key = "alarm:$at"
      override val title = if (tomorrow) "Alarma de mañana" else "Alarma"
      override val spoken = "$title a las $time"
    }
  }

  /** What touching a row of «Lo próximo» opens: the event itself in the calendar, or the clock's alarms. */
  fun action(entry: Entry): InfoAction = when (entry) {
    is Entry.Event -> InicioLinks.event(entry.event)
    is Entry.Alarm -> InicioLinks.alarms
  }

  fun build(sources: DayBriefing.Sources?, date: LocalDate, zone: ZoneId, now: Long, max: Int = MAX): List<Entry> {
    sources ?: return emptyList()
    val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    // Android keeps all-day events at UTC midnight with an exclusive end (as [DayBriefing] reads them).
    val allDayStart = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val allDayEnd = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val events = (sources.agenda as? DayBriefing.Agenda.Events)?.events.orEmpty()
      .filter { if (it.allDay) it.begin < allDayEnd && it.end > allDayStart else it.begin < end && it.end > now && it.end > start }
      .sortedWith(compareBy<DayBriefing.Event>({ !it.allDay }, { it.begin }))
      .map { event ->
        val current = !event.allDay && event.begin <= now
        val time = when {
          event.allDay -> "Todo el día"
          current -> "ahora–" + InicioText.clock(event.end, zone)
          else -> InicioText.clock(event.begin, zone)
        }
        Entry.Event(event, time, current)
      }
    val alarm = sources.nextAlarm?.takeIf { it > now && it - now <= DAY }?.let { at ->
      val tomorrow = Instant.ofEpochMilli(at).atZone(zone).toLocalDate() != date
      Entry.Alarm(at, InicioText.clock(at, zone), tomorrow)
    }
    // The alarm takes its place by time among the timed events; it is never left out for a later event.
    val timed = events.filter { !it.event.allDay }
    val allDay = events.filter { it.event.allDay }
    val merged = allDay + (timed + listOfNotNull(alarm)).sortedBy { it.at }
    if (merged.size <= max || alarm == null) return merged.take(max)
    return (merged.filter { it !== alarm }.take(max - 1) + alarm).sortedWith(compareBy<Entry>({ it !is Entry.Event || !it.event.allDay }, { it.at }))
  }

  /** What is left out of [build], for «+2 en el calendario». */
  fun hidden(sources: DayBriefing.Sources?, date: LocalDate, zone: ZoneId, now: Long, max: Int = MAX): Int =
    (build(sources, date, zone, now, Int.MAX_VALUE).size - max).coerceAtLeast(0)

  /**
   * What a touch at [x] (a fraction of HOY's 24-hour rule) opens: the alarm when it is within [tolerance] of its
   * notch, else the timed event under the touch (the nearest within [tolerance]), else the calendar.
   */
  fun pointed(
    x: Float, date: LocalDate, zone: ZoneId, events: List<DayBriefing.Event>, alarm: Long?, tolerance: Float,
  ): InfoAction {
    alarm?.takeIf { InicioDayScale.today(it, date, zone) }?.let { at ->
      if (kotlin.math.abs(InicioDayScale.fraction(at, date, zone) - x) <= tolerance) return InicioLinks.alarms
    }
    val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val hit = events.filter { !it.allDay && it.end > start && it.begin < end }.map { event ->
      val from = InicioDayScale.fraction(event.begin, date, zone)
      val to = InicioDayScale.fraction(maxOf(event.end, event.begin), date, zone)
      val distance = when {
        x < from -> from - x
        x > to -> x - to
        else -> 0f
      }
      event to distance
    }.filter { it.second <= tolerance }.minByOrNull { it.second }?.first
    return hit?.let(InicioLinks::event) ?: InicioLinks.calendar
  }

  private const val DAY = 86_400_000L
}
