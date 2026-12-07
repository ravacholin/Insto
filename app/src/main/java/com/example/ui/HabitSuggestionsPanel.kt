package com.example.ui

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.pm.PackageManager
import com.example.phone.CalendarSelection
import com.example.phone.DayBriefingSources
import com.example.phone.DeviceCalendar
import com.example.phone.HabitSuggestions
import com.example.phone.LocalCounters
import com.example.phone.PanelHistory
import com.example.phone.ProactiveScheduler
import com.example.phone.TemporaryModeManager
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Sugerencias según tus hábitos» on the panel (1.39.0): computed off the main thread when the panel opens (it never
 * waits for them), kept for the current 15-minute slot ([HabitSuggestions.slot]). Nothing goes to the network, the
 * log or a backup; only the keys of «No sugerir esto» are kept, in the preferences.
 */
internal class HabitSuggestionsPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val enabled: () -> Boolean,
  private val muted: () -> Set<String>,
  private val show: (List<HabitSuggestions.Suggestion>) -> Unit,
) {
  private var cached: Pair<Long, List<HabitSuggestions.Suggestion>>? = null
  private var job: Job? = null

  /** The suggested scene still valid (1.46.0), first and on its own: never cached, never muted like a habit. */
  private var proactive: HabitSuggestions.Suggestion? = null

  /** The panel opened: the chips of this slot, from the cache or computed now in the background. */
  fun refresh() {
    val habitsOn = enabled()
    val now = System.currentTimeMillis()
    val slot = HabitSuggestions.slot(now)
    val muted = muted()
    job?.cancel()
    job = scope.launch {
      val chip = withContext(Dispatchers.IO) { runCatching { ProactiveScheduler.chip(app, now) }.getOrNull() }
      val kept = cached?.takeIf { it.first == slot }?.second
      val habits = when {
        !habitsOn -> emptyList()
        kept != null -> kept.filter { it.key !in muted }
        else -> withContext(Dispatchers.IO) { runCatching { compute(now, muted) }.getOrDefault(emptyList()) }
          .also { cached = slot to it }
      }
      proactive = chip
      present(habits)
    }
  }

  /** «No sugerir esto»: gone at once, here and in the cache. */
  fun mute(key: String) {
    if (key == proactive?.key) proactive = null
    cached = cached?.let { (slot, chips) -> slot to chips.filter { it.key != key } }
    show(listOfNotNull(proactive) + cached?.second.orEmpty())
  }

  fun used() = LocalCounters.add(LocalCounters.Key.HABIT_USED)

  private fun present(chips: List<HabitSuggestions.Suggestion>) {
    if (chips.isNotEmpty()) LocalCounters.add(LocalCounters.Key.HABIT_SHOWN, chips.size.toLong())
    show(listOfNotNull(proactive) + chips)
  }

  private fun compute(now: Long, muted: Set<String>): List<HabitSuggestions.Suggestion> {
    val zone = TimeZone.getDefault()
    val entries = PanelHistory.recent(app, HISTORY_ROWS)
    val nextAlarm = runCatching { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime }.getOrNull()
    val mode = runCatching { TemporaryModeManager(app).read()?.takeIf { it.expiresAt > now }?.kind }.getOrNull()
    return HabitSuggestions.suggest(entries, HabitSuggestions.Now(now, zone, nextAlarm, setOfNotNull(mode),
      nextEvent(now, zone), DayBriefingSources.askedDays(app), muted))
  }

  /** The next timed event that starts within the lead time, if the calendar may be read. */
  private fun nextEvent(now: Long, zone: TimeZone): HabitSuggestions.Event? {
    if (app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching {
      val today = Calendar.getInstance(zone).apply { timeInMillis = now }
      val from = CalendarSelection.iso(today)
      val until = CalendarSelection.iso((today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) })
      DeviceCalendar(app.contentResolver, today).find(CalendarSelection(from = from, until = until))
        .filter { !it.allDay && it.begin > now && it.begin - now <= HabitSuggestions.EVENT_LEAD_MINUTES * 60_000L }
        .minByOrNull { it.begin }?.let { HabitSuggestions.Event(it.title, it.begin, it.end) }
    }.getOrNull()
  }

  private companion object {
    /** Four weeks of the panel's rows (the journal keeps 28 days of them, at most its row limit). */
    const val HISTORY_ROWS = 1_000
  }
}
