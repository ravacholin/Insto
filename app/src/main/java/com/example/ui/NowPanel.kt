package com.example.ui

import android.app.Application
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * La franja «Ahora» in the panel (1.44.0): reads [NowStripSources] when the panel opens and after each change it makes
 * itself, never on a timer. Its buttons go through the panel's usual paths: «Cancelar» and «Terminar ahora» run the
 * same command a spoken order would ([Host.runStructured]: verifier, history, result card and «Deshacer»); the pending
 * requests use 1.43.0's «Hacer ahora» and «Descartar». Nothing goes to Instinct, the log or the mailbox.
 *
 * 1.73.0: each source on its own ([NowStrip.Reading]). A source that fails keeps its last valid rows, marked stale
 * ([NowStrip.merge]), and [status] says which ones failed; the others are shown as read. Refreshes asked while a read
 * is running are grouped into one more read after it, never a read each, and a read in progress is not cancelled.
 */
internal class NowPanel(private val app: Application, private val scope: CoroutineScope, private val host: Host) {
  interface Host {
    var state: FloatingAssistantState
    fun runStructured(command: PhoneCommand): Boolean
    fun structuredBlock(): String?
    fun runPending(id: String)
    fun discardPending(id: String)
    fun answered(text: String)
  }

  /** LOADING: nothing read yet. PARTIAL: some sources failed ([Status.failed]). UNAVAILABLE: none could be read. */
  enum class LoadState { LOADING, READY, PARTIAL, UNAVAILABLE }

  data class Status(val load: LoadState = LoadState.LOADING, val failed: Set<NowStrip.Source> = emptySet()) {
    /** The discreet line for what could not be read, or null. */
    val notice: String? get() = if (load == LoadState.UNAVAILABLE) "No se pudo actualizar la actividad."
      else NowStrip.unavailableLine(failed)
  }

  private val status = MutableStateFlow(Status())
  val loadState = status.asStateFlow()
  private val refreshes = CoalescedRefresh(scope) { apply(load(slackTracking = false)) }
  private var used = false
  /**
   * Every row of the last pass, requests followed in Slack included: the previous rows of [NowStrip.merge] and
   * what «¿qué tengo puesto?» says. The panel's state holds only what is drawn ([NowStrip.visible]).
   */
  private var read: List<NowStrip.Item> = emptyList()

  fun refresh() = refreshes.request()

  /** [slackTracking]: only «¿qué tengo puesto?» says the requests followed in Slack; a refresh only draws ([NowStrip.visible]). */
  private suspend fun load(slackTracking: Boolean): NowStrip.Reading = withContext(Dispatchers.IO) {
    runCatching { NowStripSources.reading(app, slackTracking = slackTracking) }.getOrElse { NowStrip.Reading(emptyList(), NowStrip.Source.entries.toSet()) }
  }

  /** The rows after [reading], with each failed source's last valid ones; returns them all (the state draws [NowStrip.visible]). */
  private fun apply(reading: NowStrip.Reading): List<NowStrip.Item> {
    val items = NowStrip.merge(read, reading, System.currentTimeMillis())
    read = items
    val shown = NowStrip.visible(items)
    val next = Status(when {
      reading.unavailable -> LoadState.UNAVAILABLE
      reading.failed.isNotEmpty() -> LoadState.PARTIAL
      else -> LoadState.READY
    }, reading.failed)
    host.state = host.state.copy(now = shown, nowExpanded = host.state.nowExpanded && shown.isNotEmpty(), nowNotice = next.notice)
    status.value = next
    return items
  }

  fun toggle() {
    val expanded = !host.state.nowExpanded
    if (expanded) markUsed()
    host.state = host.state.copy(nowExpanded = expanded)
  }

  /** «¿Qué tengo puesto?»: the rows open and up to three things are said. */
  fun answer() {
    markUsed()
    refreshes.replace {
      val reading = load(slackTracking = true)
      val items = apply(reading)
      // What could not be read is said as such, never as «nothing»; a stale row is said as not updated.
      val spoken = NowStrip.spoken(items, System.currentTimeMillis(), failed = reading.failed)
      val shown = NowStrip.visible(items)
      host.state = host.state.copy(now = shown, nowExpanded = shown.isNotEmpty(), mode = FloatingMode.IDLE, text = "",
        transcript = null, error = null, status = spoken)
      host.answered(spoken)
    }
  }

  /** The row's main button: «Cancelar», «Terminar ahora», «Enviar ahora» or «Pausar». */
  fun act(item: NowStrip.Item) {
    LocalCounters.add(LocalCounters.Key.NOW_STRIP_ACTION)
    when (item.kind) {
      NowStrip.Kind.TIMER -> run(PhoneCommand.TimerControl(com.example.phone.TimerOp.CANCEL, id = item.detail.orEmpty()))
      NowStrip.Kind.STOPWATCH -> run(PhoneCommand.Stopwatch(if (item.since != null) com.example.phone.StopwatchOp.PAUSE else com.example.phone.StopwatchOp.RESUME))
      NowStrip.Kind.MODE -> run(PhoneCommand.EndMode)
      NowStrip.Kind.SCENE -> item.detail?.let { run(PhoneCommand.Scene(it, end = true)) }
      NowStrip.Kind.PENDING -> item.detail?.let { host.runPending(it) }
      NowStrip.Kind.OUTBOX -> item.detail?.let { id ->
        scope.launch {
          withContext(Dispatchers.IO) { com.example.phone.DotOutbox.retryNow(app, id) }
          refresh()
        }
      }
      // 1.80.0: «Actualizar» asks the Slack reader for a read now; it never sends the request again.
      NowStrip.Kind.DOT_REQUEST -> scope.launch {
        withContext(Dispatchers.IO) { com.example.phone.DotSlackInbox.readSoon(app) }
        refresh()
      }
      NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> item.detail?.let { id ->
        scope.launch {
          val line = withContext(Dispatchers.IO) { NowStripSources.pauseReminder(app, id) }
          host.state = host.state.copy(status = line, error = null)
          refresh()
        }
      }
    }
  }

  /** «Descartar» on a pending request, after the panel asked to confirm. */
  fun discard(item: NowStrip.Item) {
    LocalCounters.add(LocalCounters.Key.NOW_STRIP_ACTION)
    if (item.kind == NowStrip.Kind.OUTBOX) item.detail?.let { id -> scope.launch(Dispatchers.IO) { com.example.phone.DotOutbox.cancel(app, id) } }
    else if (item.kind == NowStrip.Kind.DOT_REQUEST) item.detail?.let { id ->
      scope.launch(Dispatchers.IO) {
        runCatching { com.example.phone.DotRequestTracker.of(app).archive(id) }
          .onFailure { com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.GUARDADO, it) }
      } }
    else item.detail?.let(host::discardPending)
    read = read - item
    host.state = host.state.copy(now = host.state.now - item)
  }

  private fun run(command: PhoneCommand) {
    if (!host.runStructured(command)) host.state = host.state.copy(error = host.structuredBlock() ?: "Hay un pedido en curso. Esperá a que termine.")
    else host.state = host.state.copy(nowExpanded = false)
  }

  private fun markUsed() {
    if (used) return
    used = true
    LocalCounters.add(LocalCounters.Key.NOW_STRIP_USED)
  }

  /** The panel closed: the next opening counts again. */
  fun forget() {
    used = false
    refreshes.cancel()
  }
}

/**
 * 1.73.0: at most one [pass] at a time on [scope] (the main thread for the panel). A [request] during a pass is not a
 * pass of its own: all of them become one more pass right after it, so a burst of changes reads once or twice, and a
 * pass in progress is never cancelled by a new request. [replace] cancels and runs its own block (a spoken answer).
 */
internal class CoalescedRefresh(private val scope: CoroutineScope, private val pass: suspend () -> Unit) {
  private var job: Job? = null
  private var again = false

  fun request() {
    if (job?.isActive == true) { again = true; return }
    job = scope.launch {
      do {
        again = false
        pass()
      } while (again)
    }
  }

  fun replace(block: suspend () -> Unit) {
    cancel()
    job = scope.launch {
      block()
      // A request that came during the block is still read once after it.
      while (again) {
        again = false
        pass()
      }
    }
  }

  fun cancel() {
    again = false
    job?.cancel()
  }
}
