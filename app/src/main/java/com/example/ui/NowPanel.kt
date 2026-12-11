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

  enum class LoadState { LOADING, READY, UNAVAILABLE }

  private val status = MutableStateFlow(LoadState.LOADING)
  val loadState = status.asStateFlow()
  private var job: Job? = null
  private var used = false

  fun refresh() {
    job?.cancel()
    job = scope.launch {
      val result = withContext(Dispatchers.IO) { runCatching { NowStripSources.read(app) } }
      result.onSuccess { items ->
        host.state = host.state.copy(now = items, nowExpanded = host.state.nowExpanded && items.isNotEmpty())
      }
      status.value = if (result.isSuccess) LoadState.READY else LoadState.UNAVAILABLE
    }
  }

  fun toggle() {
    val expanded = !host.state.nowExpanded
    if (expanded) markUsed()
    host.state = host.state.copy(nowExpanded = expanded)
  }

  /** «¿Qué tengo puesto?»: the rows open and up to three things are said. */
  fun answer() {
    markUsed()
    job?.cancel()
    job = scope.launch {
      val items = withContext(Dispatchers.IO) { runCatching { NowStripSources.read(app) }.getOrDefault(emptyList()) }
      val spoken = NowStrip.spoken(items, System.currentTimeMillis())
      host.state = host.state.copy(now = items, nowExpanded = items.isNotEmpty(), mode = FloatingMode.IDLE, text = "",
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
      // 1.68.0: the conversation, in Inicio's agent tab (the pill hands off to Inicio first).
      NowStrip.Kind.REPLY -> item.detail?.let { id -> com.example.phone.DotReplies.openRequest.value = id }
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
    else item.detail?.let(host::discardPending)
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
    job?.cancel()
  }
}
