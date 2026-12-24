package com.example.phone

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * The Android side of «¿Cómo viene el día?» (1.39.0): reads what [DayBriefing] needs, off the main thread, without the
 * network (the weather is read apart, by the panel, with its own 2-second wait). Nothing read here is kept or sent.
 */
internal object DayBriefingSources {
  private val lock = Any()

  fun read(context: Context, now: Long = System.currentTimeMillis()): DayBriefing.Sources {
    val app = context.applicationContext
    val zone = TimeZone.getDefault()
    val agenda = if (app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
      DayBriefing.Agenda.NoAccess
    else runCatching {
      val today = Calendar.getInstance(zone).apply { timeInMillis = now }
      val from = CalendarSelection.iso(today)
      val until = CalendarSelection.iso((today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 2) })
      DayBriefing.Agenda.Events(DeviceCalendar(app.contentResolver, today).find(CalendarSelection(from = from, until = until))
        .map { DayBriefing.Event(it.id, it.title, it.begin, it.end, it.allDay) })
    }.getOrElse { error ->
      if (error is SecurityException) DayBriefing.Agenda.NoAccess else DayBriefing.Agenda.Unavailable
    }
    val nextAlarm = runCatching { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime }.getOrNull()
    val mode = runCatching { TemporaryModeManager(app).read()?.let { it.kind to it.expiresAt } }.getOrNull()
    val timers = runCatching {
      DayBriefing.timers(com.example.clock.LocalClockController.timers(app), com.example.clock.LocalClockController.now(app))
    }.getOrDefault(emptyList())
    val byState = runCatching {
      UserReminders.rules(app).filter { !it.completed && it.enabled }.map { UserReminders.title(it) to it.expiresAt }
    }.getOrDefault(emptyList())
    val timed = TimeReminders.all(app)
    fun reminders(day: BriefingDay) = DayBriefing.reminders(day, now, zone, byState, timed)
    return DayBriefing.Sources(agenda = agenda, nextAlarm = nextAlarm, running = DayBriefing.running(timers, mode, now),
      reminders = reminders(BriefingDay.TODAY), remindersTomorrow = reminders(BriefingDay.TOMORROW))
  }

  /** Notes that the briefing was asked today (the last 28 days are kept), for the morning suggestion. */
  fun noteAsked(context: Context, now: Long = System.currentTimeMillis()) = synchronized(lock) {
    val zone = TimeZone.getDefault()
    val keep = (0 until HabitSuggestions.WINDOW_DAYS).map { HabitSuggestions.dayOf(now - it * 86_400_000L, zone) }.toSet()
    val days = (askedDays(context) + HabitSuggestions.dayOf(now, zone)).filter { it in keep }.sorted()
    runCatching { DurableFiles.writeAtomically(file(context), days.joinToString("\n")) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }

  fun askedDays(context: Context): Set<String> = synchronized(lock) {
    runCatching {
      DurableFiles.readOrSetAside(file(context), emptySet()) { text -> text.lines().map { it.trim() }.filter { it.length == 10 }.toSet() }
    }.getOrNull() ?: emptySet()
  }

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, "day-briefing-days.txt")
}
