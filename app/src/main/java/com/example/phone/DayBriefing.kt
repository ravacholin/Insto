package com.example.phone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Which day «¿Cómo viene el día?» is about. */
enum class BriefingDay { TODAY, TOMORROW }

/**
 * «¿Cómo viene el día?», «resumen del día», «¿qué me espera hoy?», «¿cómo viene mañana?», «resumen de mañana» (1.39.0).
 * The whole phrase only (a courtesy word before it is fine); «¿qué tengo hoy?» stays the agenda query it was.
 */
object DayBriefingParser {
  private val courtesy = Regex("^(?:(?:che|dale|bueno|a ver|decime|contame|por favor|porfa)\\s+)+")
  private val today = setOf(
    "como viene el dia", "como viene el dia de hoy", "como viene hoy", "como viene mi dia", "resumen del dia",
    "resumen de hoy", "resumen del dia de hoy", "resumime el dia", "que me espera hoy", "que me espera el dia de hoy",
  )
  private val tomorrow = setOf(
    "como viene manana", "como viene el dia de manana", "como viene el dia manana", "resumen de manana",
    "resumen del dia de manana", "que me espera manana", "resumime manana",
  )

  fun parse(text: String): BriefingDay? {
    val s = PhoneCommandParser.normalize(text).replace(courtesy, "").removeSuffix(" por favor").trim()
    return when (s) {
      in today -> BriefingDay.TODAY
      in tomorrow -> BriefingDay.TOMORROW
      else -> null
    }
  }
}

/**
 * The day's briefing (1.39.0): one card, no AI, built on the phone from what the phone already knows. Pure: the caller
 * reads the sources (SMN weather, the calendar, [android.app.AlarmManager.getNextAlarmClock], the panel's journal,
 * Insto's temporary mode and the person's reminders) and passes them here. Empty sections are left out.
 */
object DayBriefing {
  const val LABEL_TODAY = "Tu día"
  const val LABEL_TOMORROW = "Mañana"
  const val MAX_EVENTS = 5
  /** From this hour, «hoy» shows what is left of the day and a line with tomorrow's first item. */
  const val EVENING_HOUR = 18
  /** The weather may arrive later than this: the card is shown without it and completed when it comes. */
  const val WEATHER_WAIT_MILLIS = 2_000L
  private const val DAY = 86_400_000L

  data class Event(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean = false)

  /** The parts of the card the person can hide (Ajustes › Inicio y Mi día); all of them by default. */
  enum class Part { WEATHER, WEATHER_NOTES, AGENDA, ALARM, RUNNING, REMINDERS, TOMORROW }

  /** Something Insto left running: a timer, or a temporary mode until [until]. */
  data class Running(val label: String, val until: Long, val timer: Boolean,
    /** 1.51.0: the Insto timer it is, for its «Cancelar»; [paused] is what is left of a paused one ([until] is then open). */
    val id: String? = null, val paused: Long? = null,
    /** 1.55.0: a timer's whole duration, «+1 min» included; null when unknown. */
    val total: Long? = null)

  sealed interface Agenda {
    data object NoAccess : Agenda
    data object Unavailable : Agenda
    data class Events(val events: List<Event>) : Agenda
  }

  data class Sources(
    /** One line of the SMN's forecast or reading; null when there is none (yet). */
    val weather: String? = null,
    /** 1.50.0: an SMN warning in force, the rain hour by hour, gusts; each a short line naming its source. */
    val weatherNotes: List<String> = emptyList(),
    /** All events from the start of today to the end of tomorrow; [Agenda.NoAccess] without the permission. */
    val agenda: Agenda = Agenda.Events(emptyList()),
    val nextAlarm: Long? = null,
    val running: List<Running> = emptyList(),
    /** The person's reminders for today and for tomorrow ([reminders]). */
    val reminders: List<String> = emptyList(),
    val remindersTomorrow: List<String> = emptyList(),
  )

  /**
   * The reminders [day]'s briefing names (1.101.0: each day its own): [byState] (title and expiry), unless they expire
   * before it, and those of [timed] still to be told that day, in the order of their hour.
   */
  internal fun reminders(day: BriefingDay, now: Long, zone: TimeZone, byState: List<Pair<String, Long>>, timed: List<TimeReminder>): List<String> {
    val here = zone.toZoneId()
    val date = dateOf(day, now, zone)
    val from = maxOf(now, bounds(date, here).first)
    return byState.filter { it.second > from }.map { it.first } +
      timed.mapNotNull { reminder -> reminder.occurrences(date, here).filter { it >= now }.takeIf { it.isNotEmpty() }?.let { reminder to it } }.sortedBy { it.second.first() }
        .map { (reminder, told) ->
          val hours = told.map { java.time.Instant.ofEpochMilli(it).atZone(here).run { ClockTime.Exact(hour, minute) } }
          "${reminder.text} " + if (reminder.repeats && hours.size > 1) TimeReminderText.hours(hours) else "a las ${hours.first().canonical()}"
        }
  }

  private val openCalendar = InfoAction.Run("Abrir calendario", PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA))

  fun isBriefing(answer: InfoAnswer): Boolean = answer.label == LABEL_TODAY || answer.label == LABEL_TOMORROW

  fun build(day: BriefingDay, now: Long, zone: TimeZone, sources: Sources, parts: Set<Part> = Part.entries.toSet()): InfoAnswer {
    val rows = ArrayList<InfoAnswer.Row>()
    val spoken = ArrayList<String>()
    val evening = day == BriefingDay.TODAY && hour(now, zone) >= EVENING_HOUR
    val date = dateOf(day, now, zone)
    val (start, end) = bounds(date, zone.toZoneId())
    val (allDayStart, allDayEnd) = bounds(date, ZoneOffset.UTC)
    val forecast = WeatherIntentParser.forecastCommand(if (day == BriefingDay.TODAY) WeatherIntentParser.TODAY else WeatherIntentParser.TOMORROW)

    sources.weather?.trim()?.takeIf { it.isNotEmpty() && Part.WEATHER in parts }?.let {
      val seeForecast = InfoAction.Run("Ver pronóstico", forecast)
      rows += InfoAnswer.Row("Clima", it, action = seeForecast)
      spoken += it.trimEnd('.') + "."
      // A warning, the rain or the gusts open the same forecast card that carries them.
      if (Part.WEATHER_NOTES in parts) sources.weatherNotes.forEach { note ->
        rows += InfoAnswer.Row(null, note, action = seeForecast)
        spoken += note.replace("~", "").trimEnd('.') + "."
      }
    }

    if (Part.AGENDA in parts) when (val agenda = sources.agenda) {
      Agenda.NoAccess -> {
        rows += InfoAnswer.Row("Agenda", NO_CALENDAR, action = openCalendar)
        spoken += "$NO_CALENDAR."
      }
      Agenda.Unavailable -> {
        rows += InfoAnswer.Row("Agenda", "No pude leer el calendario.", action = openCalendar)
        spoken += "No pude leer el calendario."
      }
      is Agenda.Events -> {
        // In the evening, only what is left of today.
        // Android stores all-day event dates at UTC midnight, with an exclusive end date.
        val events = agenda.events.filter {
          if (it.allDay) it.begin < allDayEnd && it.end > allDayStart
          else it.begin < end && it.end > start && (!evening || it.end > now)
        }
          .sortedWith(compareBy<Event>({ !it.allDay }, { it.begin }))
        events.take(MAX_EVENTS).forEach { event ->
          rows += InfoAnswer.Row(if (event.allDay) "Todo el día" else clock(event.begin, zone), event.title,
            action = InfoAction.OpenEvent("Abrir", event.id, event.begin, event.end))
        }
        if (events.size > MAX_EVENTS) rows += InfoAnswer.Row(null, "y ${events.size - MAX_EVENTS} más",
          action = openCalendar)
        if (events.isNotEmpty()) spoken += when (events.size) {
          1 -> "Tenés ${eventPhrase(events.first(), zone)}."
          else -> "Tenés ${events.size} eventos" + events.take(2).joinToString(", ", prefix = ": ") { eventPhrase(it, zone) } +
            (if (events.size > 2) " y más" else "") + "."
        }
      }
    }

    sources.nextAlarm?.takeIf { Part.ALARM in parts && it > now && it - now <= DAY && (day == BriefingDay.TODAY || it in start until end) }?.let { at ->
      val sameDay = dayOf(at, zone) == dayOf(now, zone)
      val text = "Alarma " + (if (sameDay) "hoy" else "mañana") + " a las ${clock(at, zone)}"
      rows += InfoAnswer.Row("Alarma", text, action = InfoAction.Run("Ver alarmas", PhoneCommand.ClockList(true)))
      spoken += "$text."
    }

    if (day == BriefingDay.TODAY && Part.RUNNING in parts) sources.running.filter { it.until > now }.forEach { running ->
      val text = running.paused?.let { "${running.label}, pausado" } ?: "${running.label} hasta las ${clock(running.until, zone)}"
      rows += InfoAnswer.Row("En curso", text,
        action = if (running.timer) InfoAction.Run("Ver temporizadores", PhoneCommand.ClockList(false)) else null)
      spoken += "$text."
    }

    val reminders = if (day == BriefingDay.TODAY) sources.reminders else sources.remindersTomorrow
    if (Part.REMINDERS in parts && reminders.isNotEmpty()) {
      val text = if (reminders.size == 1) reminders.single() else "${reminders.size} recordatorios activos"
      rows += InfoAnswer.Row("Recordatorios", text, action = InfoAction.ShowReminders("Ver recordatorios"))
      spoken += if (reminders.size == 1) "Recordatorio: $text." else "Tenés $text."
    }

    if (evening && Part.TOMORROW in parts) firstTomorrow(date.plusDays(1), zone, sources)?.let {
      rows += InfoAnswer.Row("Mañana", it.first, action = it.second)
      spoken += "Mañana: ${it.first}."
    }

    val label = if (day == BriefingDay.TODAY) LABEL_TODAY else LABEL_TOMORROW
    if (rows.isEmpty()) {
      val nothing = if (day == BriefingDay.TODAY) "No tengo nada anotado para hoy." else "No tengo nada anotado para mañana."
      return InfoAnswer(InfoAnswer.Kind.TEXT, label, rows = listOf(InfoAnswer.Row(null, nothing)), spoken = nothing)
    }
    return InfoAnswer(InfoAnswer.Kind.TEXT, label, rows = rows, spoken = spoken.joinToString(" "))
  }

  /** After 18:00: tomorrow's first event, or else the alarm if it rings tomorrow. */
  private fun firstTomorrow(date: LocalDate, zone: TimeZone, sources: Sources): Pair<String, InfoAction?>? {
    val (start, end) = bounds(date, zone.toZoneId())
    val (allDayStart, allDayEnd) = bounds(date, ZoneOffset.UTC)
    val event = (sources.agenda as? Agenda.Events)?.events?.filter {
      if (it.allDay) it.begin in allDayStart until allDayEnd else it.begin in start until end
    }
      ?.sortedWith(compareBy<Event>({ !it.allDay }, { it.begin }))?.firstOrNull()
    if (event != null) return (if (event.allDay) event.title else "${event.title} a las ${clock(event.begin, zone)}") to
      InfoAction.OpenEvent("Abrir", event.id, event.begin, event.end)
    return sources.nextAlarm?.takeIf { it in start until end }?.let {
      "Alarma a las ${clock(it, zone)}" to InfoAction.Run("Ver alarmas", PhoneCommand.ClockList(true))
    }
  }

  /** What Insto left running now: its own timers (1.51.0) and its temporary mode. */
  fun running(timers: List<Running>, mode: Pair<ModeKind, Long>?, now: Long): List<Running> {
    val temporary = mode?.takeIf { it.second > now }?.let { (kind, until) ->
      Running(when (kind) {
        ModeKind.DND -> "No molestar"
        ModeKind.SILENT -> "Silencio"
        ModeKind.MEDIA_VOLUME -> "Volumen temporal"
      }, until, timer = false)
    }
    return (timers.filter { it.until > now } + listOfNotNull(temporary)).sortedBy { it.until }
  }

  /**
   * Insto's timers as the strip and the briefing show them: a running one until its end, a paused one open with what is
   * left. A ringing one has ended: its own screen shows it.
   */
  fun timers(timers: List<com.example.clock.LocalTimer>, now: com.example.clock.ClockNow): List<Running> = timers.mapNotNull { t ->
    val label = t.label.ifBlank { null }?.let { "Temporizador «$it»" } ?: CompoundChainPolicy.label(PhoneCommand.Timer((t.durationMs / 1000).toInt()))
    when (t.state) {
      com.example.clock.LocalTimerState.RUNNING -> Running(label, t.wallEnd(now), timer = true, id = t.id,
        total = t.durationMs.coerceAtLeast(t.remaining(now)))
      com.example.clock.LocalTimerState.PAUSED -> Running(label, Long.MAX_VALUE, timer = true, id = t.id, paused = t.remainingMs,
        total = t.durationMs.coerceAtLeast(t.remainingMs))
      com.example.clock.LocalTimerState.RINGING -> null
    }
  }

  /** [start, end) of the day asked, in [zone]. */
  fun bounds(day: BriefingDay, now: Long, zone: TimeZone): Pair<Long, Long> =
    bounds(dateOf(day, now, zone), zone.toZoneId())

  private fun dateOf(day: BriefingDay, now: Long, zone: TimeZone): LocalDate =
    Instant.ofEpochMilli(now).atZone(zone.toZoneId()).toLocalDate()
      .plusDays(if (day == BriefingDay.TOMORROW) 1 else 0)

  private fun bounds(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
    date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

  private fun eventPhrase(event: Event, zone: TimeZone) =
    if (event.allDay) "${event.title}, todo el día" else "${event.title} a las ${clock(event.begin, zone)}"

  private fun hour(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }.get(Calendar.HOUR_OF_DAY)
  private fun dayOf(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { it.get(Calendar.YEAR) * 400 + it.get(Calendar.DAY_OF_YEAR) }
  private fun clock(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }

  const val NO_CALENDAR = "Sin acceso al calendario"
}
