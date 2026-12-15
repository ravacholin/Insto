package com.example.ui

import android.app.Application
import com.example.phone.CommandEditor
import com.example.phone.ConfiguredRoutine
import com.example.phone.ConfiguredRoutineStore
import com.example.phone.OutcomeVerdict
import com.example.phone.PhoneCommandCodec
import com.example.phone.PlatformAction
import com.example.phone.PanelHistory
import com.example.phone.PanelHistoryPolicy
import com.example.phone.PhoneCommand
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The panel's recent and quick actions, as shown. Null in the panel's state while closed. Built by
 * [RecentActionsModel] from the journal's rows; every button names an id the view model reads again from disk.
 */
data class RecentActions(
  val quick: List<Quick>,
  val days: List<Day>,
  val suggestions: List<Suggestion> = emptyList(),
  val message: String? = null,
  /**
   * Why nothing can run now (a request in progress, a draft, a confirmation), or null when a tap runs. Set by the view
   * model from the same rule its execution checks ([MainViewModel.structuredBlock]); never decided by the screen.
   */
  val blocked: String? = null,
  val readFailed: Boolean = false,
) {
  val empty: Boolean get() = days.isEmpty()

  data class Quick(val name: String, val icon: ActionIcon, val steps: Int, val id: String)

  /** A frequent action not pinned yet, offered to pin (never pinned without a tap). [id] is its latest run. */
  data class Suggestion(val id: String, val title: String, val icon: ActionIcon)

  data class Day(val label: String, val groups: List<Group>)

  /**
   * Structurally identical commands ([RecentActionsModel.canonical]) shown once, with how many times and when last;
   * each run stays a row of its own ([runs]) and can be listed. [id] is the latest run's.
   */
  data class Group(
    val id: String,
    val title: String,
    val icon: ActionIcon,
    val time: String,
    val status: Status,
    val runs: List<Run>,
    val primary: Primary,
    val canPin: Boolean,
    /** The quick action that runs exactly this command, if any: «Desfijar» in the menu. */
    val pinnedRoutineId: String?,
    val fields: List<com.example.phone.CommandEditor.Field>,
    /** Its date already passed: it is edited, never repeated as it was. */
    val stale: Boolean,
    val lastAt: Long = 0L,
    val query: Boolean = false,
  ) {
    val count: Int get() = runs.size
    val ids: List<String> get() = runs.map { it.id }
  }

  data class Run(val id: String, val time: String, val status: Status, val at: Long = 0L)

  /** What was observed, each with its own mark and words (never by colour alone). */
  enum class Status(val label: String) {
    DONE("Hecho"), HANDED_OFF("Se lo pasé a la app"), FAILED("No se pudo"), UNKNOWN("No pude confirmarlo"),
    /** Still dispatching or being checked: no verdict yet, so neither success nor failure nor «unconfirmed». */
    RUNNING("En curso");

    companion object {
      fun of(entry: PanelHistory.Entry): Status = if (entry.running) RUNNING else of(entry.verdict)

      fun of(verdict: OutcomeVerdict): Status = when (verdict) {
        OutcomeVerdict.VERIFIED -> DONE
        OutcomeVerdict.NOT_OBSERVABLE -> HANDED_OFF
        OutcomeVerdict.NOT_ACHIEVED -> FAILED
        OutcomeVerdict.INDETERMINATE -> UNKNOWN
      }
    }
  }

  /**
   * The group's main button. [REPEAT] runs it again; [RETRY] tries a failed one again; [CHECK] reads the phone's state
   * for one whose result is unknown and never runs it by itself; [EDIT] for one whose date passed.
   */
  enum class Primary(val label: String) { REPEAT("Repetir"), RETRY("Reintentar"), CHECK("Revisar"), EDIT("Editar") }
}

/** The kind of action, for its icon. */
enum class ActionIcon { TIMER, ALARM, VOLUME, BRIGHTNESS, TORCH, MEDIA, MODE, EVENT, WEATHER, CALENDAR, APP, MAP, REMOTE, ROUTINE, OTHER;
  companion object {
    fun of(command: PhoneCommand): ActionIcon = when (command) {
      is PhoneCommand.Timer, is PhoneCommand.Stopwatch -> TIMER
      is PhoneCommand.Alarm, is PhoneCommand.ClockList -> ALARM
      is PhoneCommand.Volume -> VOLUME
      is PhoneCommand.Torch -> TORCH
      is PhoneCommand.Media, is PhoneCommand.MusicSearch, is PhoneCommand.SpotifySearch, is PhoneCommand.YouTubeSearch -> MEDIA
      is PhoneCommand.TemporaryMode, PhoneCommand.EndMode, is PhoneCommand.Scene -> MODE
      is PhoneCommand.Route, is PhoneCommand.Arrival -> MAP
      is PhoneCommand.CalendarEvent -> EVENT
      is PhoneCommand.OpenApp, is PhoneCommand.Camera, is PhoneCommand.Settings -> APP
      is PhoneCommand.Navigate, is PhoneCommand.MapSearch -> MAP
      is PhoneCommand.Platform -> when {
        command.action == PlatformAction.BRIGHTNESS || command.action == PlatformAction.DISPLAY_SETTINGS -> BRIGHTNESS
        com.example.phone.WorkflowRunner.isWeatherQuery(command) -> WEATHER
        command.action == PlatformAction.CALENDAR_AGENDA || command.action == PlatformAction.CALENDAR_QUERY -> CALENDAR
        command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON,
          PlatformAction.DND_ON, PlatformAction.DND_OFF) -> MODE
        com.example.phone.InstinctCapabilities.isOmniremote(command) -> REMOTE
        command.action == PlatformAction.ROUTINE_RUN -> ROUTINE
        else -> OTHER
      }
      else -> OTHER
    }
  }
}

internal object RecentActionsText {
  fun time(at: Long, now: Long): String {
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
    val pattern = if (day.format(Date(at)) == day.format(Date(now))) "HH:mm" else "dd/MM HH:mm"
    return SimpleDateFormat(pattern, Locale.ROOT).format(Date(at))
  }

  fun clock(at: Long, zone: TimeZone): String = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = zone }.format(Date(at))

  /** «Hoy», «Ayer», or «lunes 30/11», in the device's zone. */
  fun day(at: Long, now: Long, zone: TimeZone): String {
    fun dayIndex(millis: Long): Long = (millis + zone.getOffset(millis)) / 86_400_000L
    return when (dayIndex(now) - dayIndex(at)) {
      0L -> "Hoy"
      1L -> "Ayer"
      else -> SimpleDateFormat("EEEE d/MM", Locale.forLanguageTag("es-AR")).apply { timeZone = zone }.format(Date(at))
    }
  }
}

/** The pure part of the list: grouping, days, statuses, the main button and the suggestions. Local and cheap. */
internal object RecentActionsModel {
  /** Suggestions: at least this many runs in [SUGGEST_DAYS] days, recency-weighted. */
  const val SUGGEST_MIN_RUNS = 3
  /** The journal keeps a week ([com.example.phone.ExecutionJournalPolicy]): the window cannot be longer. */
  const val SUGGEST_DAYS = 7
  const val SUGGEST_MAX = 2
  private const val HALF_LIFE_DAYS = 5.0

  /**
   * The command and its parameters in one canonical text: keys sorted at every level, so two commands are the same
   * group only when their structure and values are the same (not when their descriptions read alike).
   */
  fun canonical(command: PhoneCommand): String = canonical(PhoneCommandCodec.encode(command))

  private fun canonical(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { "\"$it\":" + canonical(value.opt(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
    // Embedded JSON (an Omniremote capability's parameters) is compared structurally too.
    is String -> runCatching { if (value.startsWith("{")) canonical(JSONObject(value)) else null }.getOrNull() ?: JSONObject.quote(value)
    null, JSONObject.NULL -> "null"
    else -> value.toString()
  }

  fun build(entries: List<PanelHistory.Entry>, quick: List<ConfiguredRoutine>, now: Long, zone: TimeZone = TimeZone.getDefault()): RecentActions {
    val pinned = quick.mapNotNull { routine -> routine.commands.singleOrNull()?.let { canonical(it) to routine.id } }.toMap()
    val groups = entries.sortedByDescending { it.at }.groupBy { canonical(it.command) }.map { (key, runs) ->
      val latest = runs.first()
      val status = RecentActions.Status.of(latest)
      val stale = PanelHistoryPolicy.stale(latest.command, now, zone)
      latest.at to RecentActions.Group(
        id = latest.id, title = latest.summary, icon = ActionIcon.of(latest.command), time = RecentActionsText.clock(latest.at, zone),
        status = status,
        runs = runs.map { RecentActions.Run(it.id, RecentActionsText.time(it.at, now), RecentActions.Status.of(it), it.at) },
        primary = when {
          stale -> RecentActions.Primary.EDIT
          status == RecentActions.Status.FAILED -> RecentActions.Primary.RETRY
          // Still under way: reading its state is safe, repeating it now could duplicate it.
          status == RecentActions.Status.UNKNOWN || status == RecentActions.Status.RUNNING -> RecentActions.Primary.CHECK
          else -> RecentActions.Primary.REPEAT
        },
        canPin = PanelHistoryPolicy.pinnable(latest.command) && key !in pinned,
        pinnedRoutineId = pinned[key],
        fields = CommandEditor.fields(latest.command, zone),
        stale = stale,
        lastAt = latest.at,
        query = latest.command.let {
          it is PhoneCommand.Platform && (com.example.phone.WorkflowRunner.isWeatherQuery(it) ||
            it.action in setOf(PlatformAction.CALENDAR_AGENDA, PlatformAction.CALENDAR_QUERY, PlatformAction.BATTERY))
        })
    }
    val days = groups.groupBy { (at, _) -> RecentActionsText.day(at, now, zone) }
      .map { (label, list) -> RecentActions.Day(label, list.map { it.second }) }
    return RecentActions(quick.map { RecentActions.Quick(it.name, it.commands.singleOrNull()?.let(ActionIcon::of) ?: ActionIcon.ROUTINE, it.commands.size, it.id) },
      days, suggestions(entries, pinned.keys, now))
  }

  /**
   * Frequent actions worth a quick action: pinnable, not pinned, run at least [SUGGEST_MIN_RUNS] times in the last
   * [SUGGEST_DAYS] days, ranked by runs weighted by recency (a run loses half its weight every [HALF_LIFE_DAYS] days).
   * Only offered: pinning takes a tap.
   */
  fun suggestions(entries: List<PanelHistory.Entry>, pinned: Set<String>, now: Long): List<RecentActions.Suggestion> {
    val since = now - SUGGEST_DAYS * 86_400_000L
    return entries.filter { it.at in since..now && PanelHistoryPolicy.pinnable(it.command) }
      .groupBy { canonical(it.command) }
      .filter { (key, runs) -> key !in pinned && runs.size >= SUGGEST_MIN_RUNS }
      .map { (_, runs) ->
        val score = runs.sumOf { Math.pow(0.5, (now - it.at) / 86_400_000.0 / HALF_LIFE_DAYS) }
        val latest = runs.maxBy { it.at }
        Triple(score, latest.at, RecentActions.Suggestion(latest.id, latest.summary, ActionIcon.of(latest.command)))
      }
      .sortedWith(compareByDescending<Triple<Double, Long, RecentActions.Suggestion>> { it.first }.thenByDescending { it.second })
      .take(SUGGEST_MAX).map { it.third }
  }
}

/**
 * Loads and changes the history and the quick actions off the main thread ([PanelHistory]); running one is the view
 * model's ([MainViewModel.repeatRecentAction], [MainViewModel.runQuickAction]), through the usual local execution.
 */
internal class RecentActionsController(
  private val app: Application,
  private val scope: CoroutineScope,
  private val io: CoroutineDispatcher,
  private val show: (RecentActions?) -> Unit,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  /**
   * Each opening of the history is one generation; closing starts another. A load, a pin or a deletion that ends
   * after its generation changed is dropped: a late result never reopens a closed history nor replaces a newer one.
   */
  private var generation = 0L
  private var open = false
  private val homeOwners = mutableSetOf<String>()
  private val homeState = MutableStateFlow<RecentActions?>(null)
  val home = homeState.asStateFlow()
  private val visible get() = open || homeOwners.isNotEmpty()
  private var loading: Job? = null
  /** The last list shown, so a message or a refresh keeps it while the next load runs. */
  private var shown: RecentActions? = null
  private data class Revision(val history: Long = PanelHistory.revision, val routines: Long = ConfiguredRoutineStore.revision)
  private data class Snapshot(val recent: RecentActions, val revision: Revision)
  private var lastValid: Snapshot? = null

  /** The open history's generation, or null while closed: a tap carries it across its suspensions. */
  fun token(): Long? = generation.takeIf { visible }

  /** Whether [token] is still the history on screen (nothing closed or reopened it meanwhile). */
  fun isCurrent(token: Long): Boolean = visible && token == generation

  fun open(message: String? = null) {
    if (!open) {
      if (!visible) generation++
      open = true
      lastValid?.takeIf { it.revision == Revision() }?.let { publish(it.recent.copy(message = message)) }
    }
    reload(message)
  }

  /** A short message on the open history, without reloading it; nothing when it is closed. */
  fun note(message: String) {
    if (!visible) return
    shown?.let { publish(it.copy(message = message)) } ?: reload(message)
  }

  fun homeVisible(owner: String, visible: Boolean) {
    if (visible) {
      if (homeOwners.add(owner) && homeOwners.size == 1) {
        generation++
        lastValid?.takeIf { it.revision == Revision() }?.let { publish(it.recent) }
      }
    } else if (homeOwners.remove(owner) && homeOwners.isEmpty()) {
      generation++
      homeState.value = null
      if (open) reload() else clearShown()
    }
  }

  fun refreshHome() {
    if (homeOwners.isNotEmpty()) reload()
  }

  fun close() {
    if (open) {
      open = false
      generation++
      if (homeOwners.isEmpty()) clearShown() else reload()
    }
    show(null)
  }

  private fun clearShown() {
    loading?.cancel()
    loading = null
    shown = null
  }

  /** Loads again for the open history; the previous load, if any, is cancelled and its result ignored. */
  private fun reload(message: String? = null) {
    val token = generation
    loading?.cancel()
    loading = scope.launch {
      try {
        val loaded = withContext(io) {
          var revision = Revision()
          var recent = load()
          if (revision != Revision()) {
            revision = Revision()
            recent = load()
          }
          Snapshot(recent, revision)
        }
        if (isCurrent(token)) {
          lastValid = loaded
          publish(loaded.recent.copy(message = message))
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (isCurrent(token)) {
          val available = shown ?: lastValid?.recent ?: RecentActions(emptyList(), emptyList())
          publish(available.copy(message = "No se pudieron actualizar las acciones recientes.", readFailed = true))
        }
      }
    }
  }

  private fun publish(recent: RecentActions) {
    shown = recent
    if (open) show(recent)
    if (homeOwners.isNotEmpty()) homeState.value = recent
  }

  private fun load(): RecentActions =
    RecentActionsModel.build(PanelHistory.recent(app, PanelHistoryPolicy.LIMIT), PanelHistory.quickActions(app), clock())

  /** The command of history entry [id], read again from the journal: never rebuilt from the text shown. */
  suspend fun command(id: String): PhoneCommand? = withContext(io) { PanelHistory.entry(app, id)?.command }

  /** The quick action [id]: its commands as stored in the routines. */
  suspend fun quick(id: String): List<PhoneCommand>? {
    val expected = lastValid?.revision?.routines ?: return null
    return withContext(io) {
      runCatching {
        if (expected != ConfiguredRoutineStore.revision) return@withContext null
        PanelHistory.quickActions(app).firstOrNull { it.id == id }?.commands
          ?.takeIf { expected == ConfiguredRoutineStore.revision }
      }.getOrNull()
    }
  }

  /**
   * A change to the history or the quick actions: written off the main thread, then the open history is reloaded
   * with [done]'s message, only if it is still the same opening. Closed meanwhile, the change is kept and nothing
   * is shown.
   */
  private fun change(done: suspend () -> String) {
    val token = token() ?: return
    scope.launch {
      val message = done()
      if (isCurrent(token)) reload(message)
    }
  }

  fun pin(id: String) = change {
    withContext(io) {
      val command = PanelHistory.entry(app, id)?.command ?: return@withContext "Esa acción ya no está en el historial."
      pinMessage(PanelHistory.pin(app, command))
    }
  }

  fun pinRoutine(id: String) = change { withContext(io) { pinMessage(PanelHistory.pinRoutine(app, id)) } }

  fun pinScene(id: String) = change {
    withContext(io) {
      val scene = com.example.phone.SceneStore(app).read().firstOrNull { it.id == id }
        ?: return@withContext "Esa escena ya no existe."
      pinMessage(PanelHistory.pin(app, PhoneCommand.Scene(scene.name)))
    }
  }

  private fun pinMessage(pin: PanelHistory.Pin): String = when (pin) {
    is PanelHistory.Pin.Pinned -> "Fijada como «${pin.name}»."
    is PanelHistory.Pin.Refused -> pin.reason
  }

  fun unpin(id: String) = change {
    if (withContext(io) { PanelHistory.unpin(app, id) }) "Acceso rápido quitado." else "No se pudo quitar el acceso rápido."
  }

  /** Deletes the runs [ids] (one entry or a whole group of repeats); the quick actions stay. */
  fun delete(ids: List<String>) = change {
    if (withContext(io) { PanelHistory.delete(app, ids) }) "Eliminado del historial." else "No se pudo eliminar."
  }

  fun clear() = change {
    if (withContext(io) { PanelHistory.clear(app) }) "Historial borrado. Los accesos rápidos siguen." else "No se pudo borrar el historial."
  }
}
