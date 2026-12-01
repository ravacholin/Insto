package com.example.phone

import android.content.Context
import java.io.File

/**
 * Which panel actions the history keeps and how one comes back, the pure part. The history is not a diagnostic log:
 * it keeps the structured command of a finished action so it can be run again without audio, transcription,
 * Decisions, extraction or a semantic check. Kept only for commands worth repeating and only what they need: no
 * messages, calls, contacts, files, notifications or shared text, no audio, screenshots or conversation.
 */
object PanelHistoryPolicy {
  /** How many actions the history shows; the journal's own retention (7 days, bounded rows) prunes the rest. */
  const val LIMIT = 20

  fun recordable(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Volume, is PhoneCommand.Torch, is PhoneCommand.Media, is PhoneCommand.TemporaryMode, PhoneCommand.EndMode,
    is PhoneCommand.Timer, is PhoneCommand.Alarm, is PhoneCommand.ClockList, is PhoneCommand.Stopwatch, is PhoneCommand.OpenApp,
    is PhoneCommand.Navigate, is PhoneCommand.MapSearch, is PhoneCommand.Camera, is PhoneCommand.YouTubeSearch,
    is PhoneCommand.SpotifySearch, is PhoneCommand.MusicSearch, is PhoneCommand.Settings, is PhoneCommand.CalendarEvent -> true
    // A place's address, a number to call: personal, and nothing a quick repeat needs.
    is PhoneCommand.SavePlace, is PhoneCommand.Dial -> false
    is PhoneCommand.Platform -> when (command.action) {
      PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF,
      PlatformAction.BATTERY, PlatformAction.BRIGHTNESS, PlatformAction.DISPLAY_SETTINGS, PlatformAction.CALENDAR_AGENDA,
      PlatformAction.CALENDAR_QUERY, PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN,
      PlatformAction.RECORDER_OPEN, PlatformAction.FILES_BROWSE, PlatformAction.DIALER_OPEN -> true
      PlatformAction.INSTINCT_CAPABILITY -> InstinctCapabilities.isOmniremote(command)
      // Messages, calls, files, notifications, contacts, shared text, routines, health, app shortcuts: not kept.
      else -> false
    }
  }

  /** How a recorded command comes back. */
  sealed interface Replay {
    /** Runs as it is: a relative value (a 12-minute timer is a new 12-minute timer) or a state to set. */
    data class Run(val command: PhoneCommand) : Replay
    /**
     * Absolute dates and times, or an alarm that may already exist: shown for review and run only after «Confirmar»,
     * so nothing duplicates silently. [note] says what to check.
     */
    data class Review(val command: PhoneCommand, val note: String = REVIEW_DATE) : Replay
    /** Its moment already passed: never moved silently to another day. It can still be edited and run. */
    data class Stale(val reason: String) : Replay
  }

  const val REVIEW_DATE = "Revisá la fecha y la hora antes de confirmar"

  /**
   * How [command] comes back at [now], in the device's [zone] (read at each call: a change of time zone or of the
   * system clock is seen the next time). Dates are compared with their time, never by the day alone: an alarm for
   * today at 07:30 is stale at 08:00. Durations are relative (a timer, a mode «for 30 minutes»): they run as they
   * were. Called again when a review is confirmed, so a moment that passed while it was on screen is refused.
   */
  fun replay(command: PhoneCommand, now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Replay = when (command) {
    is PhoneCommand.Alarm -> when {
      // A repeating alarm has no date to expire; confirming avoids a second copy of one that is still set.
      command.days.isNotEmpty() -> Replay.Review(command, "Es una alarma que se repite: revisá que no esté ya puesta")
      // Without a date the Clock sets the next time it is that hour: never stale, reviewed for the same reason.
      command.date == null -> Replay.Review(command, "Se pone para la próxima vez que sean esas horas. Revisá antes de confirmar")
      else -> when (val at = alarmMillis(command, zone)) {
        null -> Replay.Stale("No pude leer la fecha de esa alarma. Editala antes de repetirla.")
        else -> if (at <= now) Replay.Stale("La fecha y hora de esa alarma ya pasaron. Editala para elegir otra.")
          else Replay.Review(command)
      }
    }
    is PhoneCommand.CalendarEvent -> if (command.beginMillis <= now)
      Replay.Stale("Ese evento ya empezó o pasó. Editalo para elegir otra fecha.") else Replay.Review(command)
    is PhoneCommand.TemporaryMode -> when (val deadline = command.deadlineMillis) {
      null -> Replay.Run(command)
      else -> if (deadline <= now) Replay.Stale("Ese modo temporal terminaba a una hora que ya pasó. Editalo para elegir otra.")
        else Replay.Review(command, "Termina a una hora fija. Revisá la hora antes de confirmar")
    }
    else -> Replay.Run(command)
  }

  fun stale(command: PhoneCommand, now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Boolean =
    replay(command, now, zone) is Replay.Stale

  /** The moment of a dated alarm in [zone]; null when its date does not read as «yyyy-MM-dd». */
  fun alarmMillis(alarm: PhoneCommand.Alarm, zone: java.util.TimeZone): Long? {
    val date = alarm.date ?: return null
    val match = Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(date) ?: return null
    val (y, m, d) = match.destructured
    return runCatching {
      java.util.Calendar.getInstance(zone).apply {
        isLenient = false
        clear()
        set(y.toInt(), m.toInt() - 1, d.toInt(), alarm.hour, alarm.minute, 0)
      }.timeInMillis
    }.getOrNull()
  }

  /**
   * Whether it can be pinned as a quick action: no fixed date (it would expire) and nothing routines refuse (an SMN
   * query, a nested routine).
   */
  fun pinnable(command: PhoneCommand): Boolean = recordable(command) && when (command) {
    is PhoneCommand.Alarm -> command.date == null
    is PhoneCommand.CalendarEvent -> false
    is PhoneCommand.TemporaryMode -> command.deadlineMillis == null
    is PhoneCommand.Platform -> !WorkflowRunner.isWeatherQuery(command) &&
      (command.action != PlatformAction.CALENDAR_QUERY || runCatching { CalendarSelection.decode(command).from == null }.getOrDefault(false))
    else -> true
  }

  /** A clear name for a quick action, within the routines' 100 characters. */
  fun name(command: PhoneCommand): String =
    runCatching { PhoneCommandCodec.summary(command) }.getOrDefault("Acción").trim().ifBlank { "Acción" }.take(100)

  /** The verdict a journal state stands for, for the history's wording. */
  fun verdict(state: ExecutionState): OutcomeVerdict = when (state) {
    ExecutionState.VERIFIED -> OutcomeVerdict.VERIFIED
    ExecutionState.HANDED_OFF -> OutcomeVerdict.NOT_OBSERVABLE
    ExecutionState.FAILED, ExecutionState.CANCELLED, ExecutionState.EXPIRED -> OutcomeVerdict.NOT_ACHIEVED
    else -> OutcomeVerdict.INDETERMINATE
  }
}

/**
 * The panel's history in the execution journal ([ExecutionTransport.PANEL] rows: no second database) and its quick
 * actions in the configured routines (no second store). Blocking: off the main thread.
 */
object PanelHistory {
  data class Entry(val id: String, val command: PhoneCommand, val summary: String, val at: Long, val verdict: OutcomeVerdict)

  /** Records a finished panel action; nothing for commands the history does not keep. Never throws. */
  fun record(context: Context, command: PhoneCommand, observation: Observation): Boolean = runCatching {
    if (!PanelHistoryPolicy.recordable(command)) return false
    InstinctExecutions.journal(context.applicationContext).recordEnded(ExecutionTransport.PANEL, PanelHistoryPolicy.name(command),
      PhoneCommandCodec.encode(command).toString(), ActionOutcomeRules.state(observation),
      result = ResultCardText.title(observation.verdict),
      attribution = observation.attribution.takeIf { observation.verdict == OutcomeVerdict.VERIFIED }) != null
  }.getOrDefault(false)

  /** The latest actions, newest first; a row whose command no longer decodes is skipped, never guessed. */
  fun recent(context: Context, limit: Int = PanelHistoryPolicy.LIMIT): List<Entry> = runCatching {
    InstinctExecutions.journal(context.applicationContext).recentOf(ExecutionTransport.PANEL, limit).mapNotNull { row ->
      val command = row.command?.let { runCatching { PhoneCommandCodec.decode(org.json.JSONObject(it)) }.getOrNull() } ?: return@mapNotNull null
      Entry(row.executionId, command, row.line, row.updatedAt, PanelHistoryPolicy.verdict(row.state))
    }
  }.getOrDefault(emptyList())

  fun entry(context: Context, id: String): Entry? = recent(context, PanelHistoryPolicy.LIMIT * 5).firstOrNull { it.id == id }

  /** Deletes the whole history (the quick actions stay). */
  fun clear(context: Context): Boolean =
    runCatching { InstinctExecutions.journal(context.applicationContext).deleteTransport(ExecutionTransport.PANEL); true }.getOrDefault(false)

  // Quick actions: the configured routines, the same file the panel's «ejecutá la rutina …» reads.

  fun routines(context: Context): ConfiguredRoutineStore =
    ConfiguredRoutineStore(File(context.applicationContext.noBackupFilesDir, "configured-routines.json"))

  fun quickActions(context: Context): List<ConfiguredRoutine> = runCatching { routines(context).read() }.getOrDefault(emptyList())

  sealed interface Pin {
    data class Pinned(val name: String) : Pin
    data class Refused(val reason: String) : Pin
  }

  fun pin(context: Context, command: PhoneCommand): Pin = synchronized(this) {
    if (!PanelHistoryPolicy.pinnable(command)) return Pin.Refused("Esta acción no se puede fijar: tiene una fecha o no se repite como acceso rápido.")
    val store = routines(context)
    val current = runCatching { store.read() }.getOrElse { return Pin.Refused("No se pudieron leer los accesos rápidos.") }
    if (current.any { it.commands == listOf(command) }) return Pin.Refused("Ya está fijada.")
    if (current.size >= MAX_ROUTINES) return Pin.Refused("Ya hay $MAX_ROUTINES accesos y rutinas. Quitá alguno primero.")
    val base = PanelHistoryPolicy.name(command)
    val taken = current.map { PhoneCommandParser.normalize(it.name) }.toSet()
    val name = (sequenceOf(base) + (2..MAX_ROUTINES).asSequence().map { "$base ($it)".takeLast(100) })
      .first { PhoneCommandParser.normalize(it) !in taken }
    runCatching { store.save(current + ConfiguredRoutine(name, listOf(command))) }
      .getOrElse { return Pin.Refused("No se pudo guardar el acceso rápido.") }
    Pin.Pinned(name)
  }

  fun unpin(context: Context, name: String): Boolean = synchronized(this) {
    val store = routines(context)
    runCatching {
      val current = store.read()
      val kept = current.filterNot { it.name == name }
      if (kept.size == current.size) return false
      store.save(kept)
      true
    }.getOrDefault(false)
  }

  private const val MAX_ROUTINES = 50
}
