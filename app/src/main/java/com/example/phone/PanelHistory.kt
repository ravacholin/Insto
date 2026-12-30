package com.example.phone

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Which panel actions the history keeps and how one comes back, the pure part. The history is not a diagnostic log:
 * it keeps the structured command of a finished action so it can be run again without audio, transcription,
 * Decisions, extraction or a semantic check. Kept only for commands worth repeating and only what they need: no
 * messages, calls, contacts, files, notifications or shared text, no audio, screenshots or conversation.
 */
object PanelHistoryPolicy {
  /**
   * How many runs the history reads (grouped, they show as fewer lines; the suggestions count them); the journal's
   * own retention (7 days, bounded rows) prunes the rest.
   */
  const val LIMIT = 60

  fun recordable(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Volume, is PhoneCommand.Torch, is PhoneCommand.Media, is PhoneCommand.TemporaryMode, PhoneCommand.EndMode,
    is PhoneCommand.Timer, is PhoneCommand.Alarm, is PhoneCommand.ClockList, is PhoneCommand.Stopwatch, is PhoneCommand.OpenApp,
    is PhoneCommand.Navigate, is PhoneCommand.MapSearch, is PhoneCommand.Camera, is PhoneCommand.YouTubeSearch,
    is PhoneCommand.SpotifySearch, is PhoneCommand.MusicSearch, is PhoneCommand.Settings, is PhoneCommand.CalendarEvent,
    is PhoneCommand.Scene, is PhoneCommand.Route -> true
    // A place's address, a number to call: personal, and nothing a quick repeat needs.
    // A note or a reminder is the person's own text, kept only in its store.
    is PhoneCommand.SavePlace, is PhoneCommand.Dial, is PhoneCommand.Notes, is PhoneCommand.Reminder -> false
    // 1.51.0: pausing or cancelling a timer acts on one that may no longer exist; nothing to repeat.
    is PhoneCommand.TimerControl -> false
    // «Avisale a X que llego» (1.46.0) is a draft: what is sent is the message, never repeated without its card.
    is PhoneCommand.Arrival -> false
    is PhoneCommand.Platform -> when (command.action) {
      PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF,
      PlatformAction.BATTERY, PlatformAction.BRIGHTNESS, PlatformAction.DISPLAY_SETTINGS, PlatformAction.CALENDAR_AGENDA,
      PlatformAction.CALENDAR_QUERY, PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST, PlatformAction.WEATHER_LOCATION,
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
    is PhoneCommand.CalendarEvent -> if (command.days.isNotEmpty()) {
      // One that repeats has a next time: the same days and hour, from the next one on.
      val next = if (command.beginMillis > now) command else EventRepetition.next(command, now, zone)
      next?.let { Replay.Review(it, "Es un evento que se repite: revisá que no esté ya en tu calendario") }
        ?: Replay.Stale("Esa hora no existe el próximo día del evento. Editalo para elegir otra.")
    } else if (AllDay.passed(command, now, zone))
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

  /**
   * How long a row this process is still dispatching or checking reads as «en curso». The longest check (a Spotify
   * playback) takes seconds; past this the row reads as unconfirmed, as it would after a process death, so a check
   * that never settled (a failed write) never shows as running forever.
   */
  const val RUNNING_MILLIS = 120_000L

  /**
   * Whether a journal row is an execution still under way (dispatching or verifying) rather than an unconfirmed one:
   * not terminal, owned by this process (another process's unfinished row was interrupted: recovery makes it
   * «incierta») and recent.
   */
  fun running(state: ExecutionState, ownedHere: Boolean, updatedAt: Long, now: Long): Boolean =
    !state.terminal && ownedHere && now - updatedAt in 0 until RUNNING_MILLIS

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
  data class Entry(val id: String, val command: PhoneCommand, val summary: String, val at: Long, val verdict: OutcomeVerdict,
    /** A step of a chained request (1.39.0): the chain's id, this step's position (0-based) and how many it had. */
    val chain: ChainStep? = null,
    /** Still dispatching or verifying in this process ([PanelHistoryPolicy.running]): not yet a verdict. */
    val running: Boolean = false)

  /** Where a history row sits in a chained request (1.39.0), read from its message id ([chainTicket]). */
  data class ChainStep(val id: String, val index: Int, val size: Int)

  /**
   * One execution's identity in the history, taken when it ran: its row is written once with it, and a later check
   * updates that same row ([settle]), never a newer one. [epoch] is the history's at that moment: after a «Borrar
   * historial», a write still pending for an earlier execution is dropped instead of bringing it back.
   */
  class Ticket internal constructor(val messageId: String, internal val epoch: Long, val command: PhoneCommand, val at: Long,
    /** A voice correction (1.38.0): the history row of the action it corrects. That row is never rewritten. */
    val parent: String? = null,
    /**
     * «¿Por qué?» (1.63.0): what was understood and who resolved it. 1.71.0: handed in by whoever issues the ticket,
     * from its own request ([ActionTrace.Request]), never picked up from whatever request ran last.
     */
    internal val trace: ActionTrace.Trace? = null) {
    /** The execution's id: the history row's, and the one [ActionTrace] files the trace under. */
    val id: String get() = ExecutionIds.of(messageId, 0)
    /** The request this execution belongs to, when the issuer gave one. */
    val requestId: String? get() = trace?.requestId
  }

  private val lock = Any()
  @Volatile private var epoch = 0L
  // 1.63.0: Inicio observes journal changes while its tab is visible.
  private val revisions = MutableStateFlow(0L)
  val updates: StateFlow<Long> get() = revisions
  val revision: Long get() = revisions.value

  private fun changed() { revisions.update { it + 1 } }

  /** A ticket for [command], or null for commands the history does not keep. */
  fun ticket(command: PhoneCommand, at: Long = System.currentTimeMillis(), trace: ActionTrace.Trace? = null): Ticket? {
    if (!PanelHistoryPolicy.recordable(command)) return null
    val parent = synchronized(lock) { link?.takeIf { it.first == command }?.second.also { link = null } }
    return Ticket("panel-" + java.util.UUID.randomUUID(), epoch, command, at, parent, trace).also { lastIssued = it }
  }

  /**
   * A step of a chained request (1.39.0): its message id says which chain, which step and how many there are, so
   * «otra vez» finds the whole chain; [parent] links every step after the first to the first one's row.
   */
  fun chainTicket(command: PhoneCommand, chain: String, index: Int, size: Int, parent: String?, at: Long = System.currentTimeMillis(),
    trace: ActionTrace.Trace? = null): Ticket? {
    if (!PanelHistoryPolicy.recordable(command)) return null
    return Ticket("$CHAIN_PREFIX$chain-$index-$size", epoch, command, at, parent, trace).also { lastIssued = it }
  }

  const val CHAIN_PREFIX = "panel-chain-"

  /** The chain a message id belongs to, or null for a single action. */
  fun chainOf(messageId: String): ChainStep? {
    if (!messageId.startsWith(CHAIN_PREFIX)) return null
    val parts = messageId.removePrefix(CHAIN_PREFIX).split('-')
    if (parts.size < 3) return null
    val size = parts.last().toIntOrNull() ?: return null
    val index = parts[parts.size - 2].toIntOrNull() ?: return null
    val id = parts.dropLast(2).joinToString("-").takeIf { it.isNotEmpty() } ?: return null
    return ChainStep(id, index, size).takeIf { index in 0 until size }
  }

  /** The next ticket for [command] is a correction of the row [parent] (1.38.0): linked, as a new execution. */
  private var link: Pair<PhoneCommand, String>? = null
  fun linkNext(command: PhoneCommand, parent: String?) { synchronized(lock) { link = parent?.let { command to it } } }

  /** The last ticket handed out: which history row the action the panel just ran has. */
  @Volatile var lastIssued: Ticket? = null
    private set

  fun needsWriteAhead(command: PhoneCommand): Boolean =
    command is PhoneCommand.Alarm || command is PhoneCommand.Timer || command is PhoneCommand.CalendarEvent

  /** Persist admission and dispatch identity before handing off a command that could create a duplicate. */
  fun begin(context: Context, ticket: Ticket): Boolean = runCatching {
    synchronized(lock) {
      if (ticket.epoch != epoch) return false
      val encoded = PhoneCommandCodec.encode(ticket.command)
      PhoneCommandCodec.decode(encoded)
      InstinctExecutions.journal(context.applicationContext).beginPanel(ticket, encoded.toString()).also { if (it) changed() }
    }.also { if (it) ActionTrace.stamp(context, ticket.id, ticket.trace) }
  }.getOrDefault(false)

  fun finishDispatch(context: Context, ticket: Ticket, result: PhoneActionResult?) {
    if (result == null || result.outcome == PhoneActionOutcome.NEEDS_INPUT) {
      delete(context, listOf(ticket.id))
      return
    }
    val observation = ActionOutcomeRules.judge(ticket.command, null, null, result)
    settle(context, ticket, observation)
  }

  /**
   * Writes [ticket]'s row with what was observed so far: still unconfirmed, it is «incierta» (never «Hecho» by
   * default), and [settle] completes it. Once per execution; nothing after a later «Borrar historial». Never throws.
   */
  fun record(context: Context, ticket: Ticket, observation: Observation): Boolean = runCatching {
    synchronized(lock) {
      if (ticket.epoch != epoch) return false
      InstinctExecutions.journal(context.applicationContext).recordEnded(ExecutionTransport.PANEL, PanelHistoryPolicy.name(ticket.command),
        PhoneCommandCodec.encode(ticket.command).toString(), ActionOutcomeRules.state(observation),
        result = ResultCardText.title(observation.verdict),
        attribution = observation.attribution.takeIf { observation.verdict == OutcomeVerdict.VERIFIED },
        messageId = ticket.messageId, at = ticket.at, parent = ticket.parent)?.let { changed() } != null
    }.also { written -> if (written) { learn(context, ticket, observation); ActionTrace.stamp(context, ticket.id, ticket.trace) } }
  }.getOrDefault(false)

  /**
   * The row of [ticket] while its effect is still being checked: «verificando», not a verdict. If the process dies
   * before [settle], recovery makes it «incierta» ([InstinctExecutionRecoveryManager]); if the check never settles,
   * it reads as unconfirmed after [PanelHistoryPolicy.RUNNING_MILLIS]. Once per execution. Never throws.
   */
  fun recordVerifying(context: Context, ticket: Ticket): Boolean = runCatching {
    synchronized(lock) {
      if (ticket.epoch != epoch) return false
      InstinctExecutions.journal(context.applicationContext).recordEnded(ExecutionTransport.PANEL, PanelHistoryPolicy.name(ticket.command),
        PhoneCommandCodec.encode(ticket.command).toString(), ExecutionState.VERIFYING, result = null,
        messageId = ticket.messageId, at = ticket.at, parent = ticket.parent)?.let { changed() } != null
    }.also { written -> if (written) ActionTrace.stamp(context, ticket.id, ticket.trace) }
  }.getOrDefault(false)

  /** Insto Ambient (1.47.0) learns a finished action: keys and coarse circumstances only, in the background. */
  private fun learn(context: Context, ticket: Ticket, observation: Observation) {
    val finished = observation.verdict == OutcomeVerdict.VERIFIED || observation.verdict == OutcomeVerdict.NOT_OBSERVABLE
    runCatching { com.example.ambient.AmbientStore.recorded(context, ticket.id, ticket.command, ticket.at, finished) }
  }

  /** What a later check of [ticket]'s execution observed: its own row only, if it still exists. Never throws. */
  fun settle(context: Context, ticket: Ticket, observation: Observation): Boolean = runCatching {
    synchronized(lock) {
      if (ticket.epoch != epoch) return false
      InstinctExecutions.journal(context.applicationContext).settlePanel(ticket.id, ActionOutcomeRules.state(observation),
        ResultCardText.title(observation.verdict), observation.attribution.takeIf { observation.verdict == OutcomeVerdict.VERIFIED })
        .also { if (it) changed() }
    }.also { written -> if (written) learn(context, ticket, observation) }
  }.getOrDefault(false)

  /** Records a finished panel action in one write; nothing for commands the history does not keep. Never throws. */
  fun record(context: Context, command: PhoneCommand, observation: Observation): Boolean =
    ticket(command)?.let { record(context, it, observation) } ?: false

  /** The latest actions, newest first; a row whose command no longer decodes is skipped, never guessed. */
  fun recent(context: Context, limit: Int = PanelHistoryPolicy.LIMIT): List<Entry> =
    InstinctExecutions.journal(context.applicationContext).recentOf(ExecutionTransport.PANEL, limit).mapNotNull(::entryOf)

  private fun entryOf(row: ExecutionRecord): Entry? {
    if (row.transport != ExecutionTransport.PANEL) return null
    val command = row.command?.let { runCatching { PhoneCommandCodec.decode(org.json.JSONObject(it)) }.getOrNull() } ?: return null
    return Entry(row.executionId, command, row.line, row.receivedAt, PanelHistoryPolicy.verdict(row.state), chainOf(row.messageId),
      PanelHistoryPolicy.running(row.state, row.owner == InstinctExecutionJournal.owner, row.updatedAt, System.currentTimeMillis()))
  }

  /** One entry by its id, read from the journal (only the panel's rows). */
  fun entry(context: Context, id: String): Entry? =
    runCatching { InstinctExecutions.journal(context.applicationContext).get(id)?.let(::entryOf) }.getOrNull()

  /** Deletes the whole history (the quick actions stay); writes still pending for earlier executions are dropped. */
  fun clear(context: Context): Boolean = runCatching {
    synchronized(lock) {
      epoch++
      InstinctExecutions.journal(context.applicationContext).deleteTransport(ExecutionTransport.PANEL)
      changed()
    }
    true
  }.getOrDefault(false)

  /** Deletes some entries (one, or a group of repeats). */
  fun delete(context: Context, ids: Collection<String>): Boolean = runCatching {
    synchronized(lock) {
      if (InstinctExecutions.journal(context.applicationContext).deletePanel(ids) > 0) changed()
    }
    true
  }.getOrDefault(false)

  fun routines(context: Context): ConfiguredRoutineStore =
    ConfiguredRoutineStore(File(context.applicationContext.noBackupFilesDir, "configured-routines.json"))

  fun quickActions(context: Context): List<ConfiguredRoutine> = quickActions(routines(context))

  internal fun quickActions(store: ConfiguredRoutineStore): List<ConfiguredRoutine> {
    val snapshot = store.readState()
    val byId = snapshot.routines.associateBy { it.id }
    return snapshot.quick.mapNotNull { byId[it.routineId] }
  }

  sealed interface Pin {
    data class Pinned(val name: String) : Pin
    data class Refused(val reason: String) : Pin
  }

  /**
   * Pins [command]. A routine that already is exactly this one step is marked, not duplicated; otherwise a one-step
   * routine is created and marked as made by the pin. The read, the check and write hold the routines' lock,
   * so an import or a restore in between cannot be overwritten.
   */
  fun pin(context: Context, command: PhoneCommand): Pin =
    pin(routines(context), command).also { if (it is Pin.Pinned) changed() }

  internal fun pin(store: ConfiguredRoutineStore, command: PhoneCommand): Pin = synchronized(ConfiguredRoutineStore.LOCK) {
    if (!PanelHistoryPolicy.pinnable(command)) return Pin.Refused("Esta acción no se puede fijar: tiene una fecha o no se repite como acceso rápido.")
    val snapshot = runCatching { store.readState() }.getOrElse { return Pin.Refused("No se pudieron leer los accesos rápidos.") }
    val (current, marked) = snapshot
    val existing = current.firstOrNull { it.commands == listOf(command) }
    if (existing != null) {
      if (marked.any { it.routineId == existing.id }) return Pin.Refused("Ya está fijada.")
      runCatching { store.replace(snapshot.copy(quick = marked + QuickActionMarks.mark(existing, created = false))) }
        .getOrElse { return Pin.Refused("No se pudo guardar el acceso rápido.") }
      return Pin.Pinned(existing.name)
    }
    if (current.size >= MAX_ROUTINES) return Pin.Refused("Ya hay $MAX_ROUTINES accesos y rutinas. Quitá alguno primero.")
    val base = PanelHistoryPolicy.name(command)
    val taken = current.map { PhoneCommandParser.normalize(it.name) }.toSet()
    val name = (sequenceOf(base) + (2..MAX_ROUTINES).asSequence().map { "${base.take(90)} ($it)" })
      .first { PhoneCommandParser.normalize(it) !in taken }
    val routine = ConfiguredRoutine(name, listOf(command))
    runCatching { store.replace(ConfiguredRoutineStore.Snapshot(current + routine, marked + QuickActionMarks.mark(routine, created = true))) }
      .getOrElse { return Pin.Refused("No se pudo guardar el acceso rápido.") }
    Pin.Pinned(name)
  }

  internal fun pinRoutine(context: Context, id: String): Pin = synchronized(ConfiguredRoutineStore.LOCK) {
    val store = routines(context)
    val snapshot = runCatching { store.readState() }
      .getOrElse { return Pin.Refused("No se pudieron leer los accesos rápidos.") }
    val routine = snapshot.routines.firstOrNull { it.id == id } ?: return Pin.Refused("Esa rutina ya no existe.")
    if (snapshot.quick.any { it.routineId == id }) return Pin.Refused("Ya está fijada.")
    if (snapshot.quick.size >= QuickActionMarks.MAX) return Pin.Refused("No hay lugar para otro acceso rápido.")
    if (routine.commands.isEmpty() || routine.commands.any { !PanelHistoryPolicy.pinnable(it) })
      return Pin.Refused("Esa rutina tiene pasos que no se pueden fijar.")
    runCatching { store.replace(snapshot.copy(quick = snapshot.quick + QuickActionMarks.mark(routine, created = false))) }
      .getOrElse { return Pin.Refused("No se pudo fijar la rutina.") }
    changed()
    Pin.Pinned(routine.name)
  }

  /**
   * Unpins [id]: its mark goes. The routine goes too only when the pin created it and it still is one step; a
   * routine that existed before, a migrated one or one changed since (several steps) stays as a routine.
   */
  fun unpin(context: Context, id: String): Boolean =
    unpin(routines(context), id).also { if (it) changed() }

  internal fun unpin(store: ConfiguredRoutineStore, id: String): Boolean = synchronized(ConfiguredRoutineStore.LOCK) {
    runCatching {
      val (routines, marks) = store.readState()
      val mark = marks.firstOrNull { it.routineId == id } ?: return false
      val kept = if (mark.created) routines.filterNot { it.id == id } else routines
      store.replace(ConfiguredRoutineStore.Snapshot(kept, marks - mark))
      true
    }.getOrDefault(false)
  }

  private const val MAX_ROUTINES = 50
}
