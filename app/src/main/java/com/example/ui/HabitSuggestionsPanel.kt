package com.example.ui

import android.app.AlarmManager
import android.app.Application
import com.example.ambient.AmbientSignals
import com.example.ambient.AmbientStore
import com.example.phone.DayBriefingSources
import com.example.phone.HabitSuggestions
import com.example.phone.LastMediaStore
import com.example.phone.LocalCounters
import com.example.phone.PanelHistory
import com.example.phone.ProactiveScheduler
import com.example.phone.TemporaryModeManager
import com.example.runCatchingCancellable
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Sugerencias según tus hábitos» on the panel (1.39.0), with Insto Ambient (1.47.0): computed off the main thread
 * when the panel opens (it never waits for them). The cache is selective: it holds for the current 15-minute slot
 * ([HabitSuggestions.slot]) and the same cheap circumstances ([AmbientSignals.quick]: headphones, music, charge), so
 * connecting headphones recomputes and reopening the panel does not; feedback removes only its own chip. No polling
 * and no listener. Nothing goes to the network, the log or a backup; only the keys of «No sugerir esto» are kept in
 * the preferences, and what Ambient learns in [AmbientStore].
 */
internal class HabitSuggestionsPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val enabled: () -> Boolean,
  private val muted: () -> Set<String>,
  private val show: (List<HabitSuggestions.Suggestion>) -> Unit,
) {
  @Volatile private var cached: Pair<String, List<HabitSuggestions.Suggestion>>? = null
  private var job: Job? = null
  /** Keys snoozed in this process, gone from the cache at once (the store keeps them too). */
  private val snoozed = HashSet<String>()

  /** The suggested scene still valid (1.46.0), first and on its own: never cached, never muted like a habit. */
  private var proactive: HabitSuggestions.Suggestion? = null

  fun choose(suggestion: HabitSuggestions.Suggestion, state: kotlinx.coroutines.flow.MutableStateFlow<FloatingAssistantState>,
    canStart: () -> Boolean, run: (com.example.phone.PhoneCommand) -> Boolean,
    review: (com.example.phone.PhoneCommand) -> Boolean, briefing: () -> Unit) {
    if (suggestion !in state.value.habits) return
    scope.launch {
      if (!stillValid(suggestion)) {
        stale(suggestion.key)
        state.value = state.value.copy(status = "Esa sugerencia ya no aplica.", error = null)
        return@launch
      }
      if (suggestion !in state.value.habits) return@launch
      val command = suggestion.command
      if (suggestion.kind == HabitSuggestions.Kind.PROACTIVE && command != null) {
        if (!canStart()) return@launch
        scope.launch(Dispatchers.IO) { runCatching { ProactiveScheduler.accepted(app) } }
        mute(suggestion.key)
        run(command)
      } else {
        val started = if (command == null) canStart().also { if (it) briefing() } else review(command)
        if (started) used(suggestion.key)
      }
    }
  }

  fun snoozeSuggestion(suggestion: HabitSuggestions.Suggestion, saveMute: suspend (String) -> Unit) {
    if (suggestion.kind == HabitSuggestions.Kind.PROACTIVE) muteSuggestion(suggestion, saveMute)
    else snooze(suggestion.key)
  }

  fun muteSuggestion(suggestion: HabitSuggestions.Suggestion, saveMute: suspend (String) -> Unit) {
    mute(suggestion.key)
    if (suggestion.kind == HabitSuggestions.Kind.PROACTIVE) {
      val scene = (suggestion.command as? com.example.phone.PhoneCommand.Scene)?.name ?: return
      scope.launch(Dispatchers.IO) { runCatching { ProactiveScheduler.dismissed(app, scene) } }
    } else scope.launch { runCatchingCancellable { saveMute(suggestion.key) } }
  }

  /** The panel opened: the chips of this slot and circumstances, from the cache or computed now in the background. */
  fun refresh() {
    val habitsOn = enabled()
    val now = System.currentTimeMillis()
    val muted = muted()
    job?.cancel()
    job = scope.launch {
      val chip = withContext(Dispatchers.IO) {
        AmbientStore.setEnabled(app, habitsOn)
        runCatching { ProactiveScheduler.chip(app, now) }.getOrNull()
      }
      val habits = if (!habitsOn) emptyList() else withContext(Dispatchers.IO) {
        val quick = runCatching { AmbientSignals.quick(app, now) }.getOrNull()
        val cacheKey = "${HabitSuggestions.slot(now)}|${quick?.signature().orEmpty()}|${AmbientStore.generation}"
        val kept = cached?.takeIf { it.first == cacheKey }?.second
        if (kept != null) {
          LocalCounters.add(LocalCounters.Key.AMBIENT_CACHE_HIT)
          kept.filter { it.key !in muted && it.key !in snoozed }
        } else runCatching { compute(now, muted) }.getOrDefault(emptyList()).also {
          cached = cacheKey to it
          LocalCounters.add(LocalCounters.Key.AMBIENT_COMPUTED)
        }
      }
      // A scene suggested and the same scene learned: one chip.
      proactive = chip
      present(habits.filter { habit -> chip == null || habit.command != chip.command })
    }
  }

  /** «No sugerir esto»: gone at once, here and in the cache; Ambient counts it against the suggestion. */
  fun mute(key: String) {
    if (key == proactive?.key) proactive = null
    drop(key)
    if (enabled()) scope.launch(Dispatchers.IO) { AmbientStore.dismiss(app, key, snooze = false) }
    LocalCounters.add(LocalCounters.Key.AMBIENT_BLOCKED)
  }

  /** «Ahora no» (1.47.0): hidden for the next hours, and counted against it; enough of them and it stops coming. */
  fun snooze(key: String) {
    snoozed += key
    drop(key)
    scope.launch(Dispatchers.IO) { AmbientStore.dismiss(app, key, snooze = true) }
    LocalCounters.add(LocalCounters.Key.AMBIENT_SNOOZED)
  }

  /** A chip tapped no longer applies ([HabitSuggestions.stillValid]): it goes, and the cache is recomputed next time. */
  fun stale(key: String) {
    drop(key)
    cached = null
    LocalCounters.add(LocalCounters.Key.AMBIENT_STALE)
  }

  /** «Reiniciar aprendizaje» or the switch: the cache is rebuilt from scratch. */
  fun invalidate() { cached = null; snoozed.clear() }

  private fun drop(key: String) {
    cached = cached?.let { (slot, chips) -> slot to chips.filter { it.key != key } }
    show(listOfNotNull(proactive) + cached?.second.orEmpty().filter { it.key !in snoozed })
  }

  /** A chip was used: Ambient learns it as accepted, never as a habit of its own. */
  fun used(key: String) {
    LocalCounters.add(LocalCounters.Key.HABIT_USED)
    LocalCounters.add(LocalCounters.Key.AMBIENT_ACCEPTED)
    if (enabled()) scope.launch(Dispatchers.IO) { AmbientStore.accept(app, key) }
  }

  /** The circumstances of a tap, read again (off the main thread) to revalidate the chip. */
  suspend fun stillValid(suggestion: HabitSuggestions.Suggestion): Boolean = withContext(Dispatchers.IO) {
    runCatching { HabitSuggestions.stillValid(suggestion, now(System.currentTimeMillis(), emptySet(), light = true)) }.getOrDefault(false)
  }

  private fun present(chips: List<HabitSuggestions.Suggestion>) {
    if (chips.isNotEmpty()) LocalCounters.add(LocalCounters.Key.HABIT_SHOWN, chips.size.toLong())
    if (enabled()) scope.launch(Dispatchers.IO) { AmbientStore.shown(app, chips.map { it.key }) }
    show(listOfNotNull(proactive) + chips)
  }

  private fun compute(now: Long, muted: Set<String>): List<HabitSuggestions.Suggestion> =
    HabitSuggestions.suggest(PanelHistory.recent(app, HISTORY_ROWS), now(now, muted, light = false))

  /** What the phone is doing now. [light]: for a tap's revalidation, no calendar, place or journal. */
  private fun now(now: Long, muted: Set<String>, light: Boolean): HabitSuggestions.Now {
    val zone = TimeZone.getDefault()
    val nextAlarm = runCatching { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime }.getOrNull()
    val mode = runCatching { TemporaryModeManager(app).read()?.takeIf { it.expiresAt > now }?.kind }.getOrNull()
    val event = if (light) null else AmbientSignals.nextEvent(app, now, zone)
    val circumstances = runCatching { if (light) AmbientSignals.quick(app, now, zone) else AmbientSignals.full(app, now, zone, event) }.getOrNull()
    return HabitSuggestions.Now(now, zone, nextAlarm, setOfNotNull(mode), event,
      if (light) emptySet() else DayBriefingSources.askedDays(app), muted,
      circumstances = circumstances,
      ambient = if (light) com.example.ambient.AmbientModel.State() else AmbientStore.state(app),
      lastMediaKnown = runCatching { LastMediaStore.read(app) != null }.getOrDefault(false),
      quietAllowed = AmbientSignals.quietAllowed(app))
  }

  private companion object {
    /** Four weeks of the panel's rows (the journal keeps 28 days of them, at most its row limit). */
    const val HISTORY_ROWS = 1_000
  }
}
