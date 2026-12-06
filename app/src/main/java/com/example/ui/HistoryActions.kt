package com.example.ui

import android.app.Application
import com.example.phone.PanelHistoryPolicy
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneCommand
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The panel's history and quick actions as the view model runs them, extracted from [MainViewModel] without changing
 * behaviour: the list itself is [RecentActionsController]; a tap starts through [Host] (the view model's own
 * [runStructured][MainViewModel.runStructured], review and confirmation state). Launches in [viewModelScope], writes
 * the view model's own [floatingState] and reads the current request from [floatingSession].
 */
internal class HistoryActions(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val audioDispatcher: CoroutineDispatcher,
  private val floatingSession: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val recentActions: RecentActionsController,
  private val actionResults: PanelActionResults,
  private val proposals: ProposalCoordinator,
  private val host: Host,
) {
  /** What stays in [MainViewModel]: the structured run, its rule and the confirmation it waits for. */
  interface Host {
    fun structuredBlock(): String?
    var structuredStarting: Boolean
    var confirmationSource: Pair<Long, suspend () -> Boolean>?
    fun runStructured(command: PhoneCommand): Boolean
    fun reviewStructured(command: PhoneCommand, note: String): Boolean
    fun beginStructured(): Boolean
    fun previewWorkflow(commands: List<PhoneCommand>)
  }

  private val sessions get() = floatingSession.lifecycle
  private val floatingGeneration: Long get() = floatingSession.generation
  private var structuredStarting by host::structuredStarting
  private var confirmationSource by host::confirmationSource
  private fun structuredBlock() = host.structuredBlock()
  private fun runStructured(command: PhoneCommand) = host.runStructured(command)
  private fun reviewStructured(command: PhoneCommand, note: String) = host.reviewStructured(command, note)
  private fun beginStructured() = host.beginStructured()
  private fun previewWorkflow(commands: List<PhoneCommand>) = host.previewWorkflow(commands)
  private fun stopFloatingCapture(discard: Boolean) = floatingSession.stopCapture(discard)

  /** Recent actions and quick actions, from the panel's discreet button. */
  fun openRecentActions() = recentActions.open()

  /**
   * From the home screen («Acciones recientes»): the history, silently. A listening that has not heard anything yet
   * stops (it was opened by a previous launch, not asked for now); a recording, a saved audio or a draft is kept and
   * the history says why it cannot run anything meanwhile. Never starts the microphone nor any interpretation.
   */
  fun openRecentActionsFromHome() {
    if (floatingState.value.mode == FloatingMode.LISTENING) {
      sessions.cancel()
      stopFloatingCapture(discard = true)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, amplitude = 0f)
    }
    recentActions.open()
  }
  fun closeRecentActions() = recentActions.close()
  fun pinRecentAction(id: String) = recentActions.pin(id)
  fun unpinQuickAction(id: String) = recentActions.unpin(id)
  fun clearRecentActions() = recentActions.clear()

  /**
   * Repeats history entry [id] from its structured command (never from the text shown): straight to local execution,
   * without audio, transcription, Decisions, extraction or a semantic check. Dates and times are reviewed first;
   * expired ones are refused ([com.example.phone.PanelHistoryPolicy.replay]).
   */
  fun repeatRecentAction(id: String) = fromHistory({ recentActions.command(id) }, "Esa acción ya no está en el historial.") { command ->
    replay(command) { recentActions.command(id) == command }
  }

  /**
   * «Revisar» an entry whose result is unknown: reads the phone's state now (never runs the command to find out). If
   * the phone already is as it asked, says so and runs nothing; otherwise, or when its state cannot be read (an alarm,
   * an app), it is offered with «Confirmar», never repeated by itself.
   */
  fun checkRecentAction(id: String) = fromHistory({
    recentActions.command(id)?.let { command ->
      command to withContext(audioDispatcher) {
        val verifier = com.example.phone.AndroidActionOutcomeVerifier(application)
        runCatching { verifier.read(command) }.getOrNull()?.let { now ->
          com.example.phone.ActionOutcomeRules.judge(command, null, now, com.example.phone.PhoneActionResult("", outcome = PhoneActionOutcome.COMPLETED))
        }
      }
    }
  }, "Esa acción ya no está en el historial.") { (command, now) ->
    if (now?.verdict == com.example.phone.OutcomeVerdict.VERIFIED) recentActions.note("Ahora el teléfono ya está así (${now.detail}). No hace falta repetirla.")
    else if (PanelHistoryPolicy.stale(command, System.currentTimeMillis())) recentActions.note("Su fecha ya pasó. Editala para elegir otra.")
    else if (reviewStructured(command, "No pude confirmar si se hizo. Revisá el teléfono antes de repetirla")) {
      val stillCurrent: suspend () -> Boolean = { recentActions.command(id) == command }
      confirmationSource = floatingGeneration to stillCurrent
    } else recentActions.open(structuredBlock() ?: BUSY_FOR_REPEAT)
  }

  /**
   * «Editar y ejecutar»: the stored command with [values] applied locally ([com.example.phone.CommandEditor]), never
   * turned into words nor sent to a model. A new execution with its own row; the entry it came from is not changed.
   * Its date and time are checked like any repeat (a past one is refused, a fixed one is confirmed).
   */
  fun editRecentAction(id: String, values: Map<String, String>) =
    fromHistory({ recentActions.command(id) }, "Esa acción ya no está en el historial.") { command ->
      when (val edit = com.example.phone.CommandEditor.apply(command, values)) {
        is com.example.phone.CommandEditor.Edit.Invalid -> recentActions.note(edit.reason)
        is com.example.phone.CommandEditor.Edit.Ok -> replay(edit.command) { recentActions.command(id) == command }
      }
    }

  /** Deletes the runs [ids] of one entry or one group of repeats from the history. */
  fun deleteRecentActions(ids: List<String>) = recentActions.delete(ids)

  /** A quick action: one command runs like a repeat; several are the routine's plan, confirmed as always. */
  fun runQuickAction(id: String) = fromHistory({ recentActions.quick(id) }, "Ese acceso rápido ya no existe.") { commands ->
    val stillCurrent: suspend () -> Boolean = { recentActions.quick(id) == commands }
    val single = commands.singleOrNull()
    if (single != null) replay(single, stillCurrent)
    else if (beginStructured()) {
      previewWorkflow(commands)
      confirmationSource = floatingGeneration to stillCurrent
    } else recentActions.open(structuredBlock() ?: BUSY_FOR_REPEAT)
  }

  /**
   * A tap in the history: refused at once (with the reason) when the panel cannot run it, and taken once even when
   * tapped twice quickly: the read from disk suspends, so the guard is set before it and checked again after it,
   * with the same request and the history still open.
   */
  private fun <T : Any> fromHistory(load: suspend () -> T?, missing: String, run: (T) -> Unit) {
    structuredBlock()?.let { reason -> recentActions.note(reason); return }
    val token = recentActions.token() ?: return
    structuredStarting = true
    val generation = floatingGeneration
    viewModelScope.launch {
      try {
        val loaded = load()
        if (generation != floatingGeneration || !recentActions.isCurrent(token)) return@launch
        structuredStarting = false
        if (loaded == null) recentActions.note(missing) else run(loaded)
      } finally {
        structuredStarting = false
        floatingState.value.recent?.let { floatingState.value = floatingState.value.copy(recent = it.copy(blocked = structuredBlock())) }
      }
    }
  }

  private fun replay(command: PhoneCommand, stillCurrent: suspend () -> Boolean) {
    val now = System.currentTimeMillis()
    val started = when (val replay = PanelHistoryPolicy.replay(command, now)) {
      is PanelHistoryPolicy.Replay.Run -> runStructured(replay.command)
      is PanelHistoryPolicy.Replay.Review -> reviewStructured(replay.command, replay.note)
      is PanelHistoryPolicy.Replay.Stale -> { recentActions.note(replay.reason); return }
    }
    if (started) confirmationSource = floatingGeneration to stillCurrent
    else recentActions.open(structuredBlock() ?: BUSY_FOR_REPEAT)
  }

  /** A finished SMN or agenda answer goes to the history too: read-only, repeatable as it was asked. */
  fun recordAnswered(command: PhoneCommand) {
    if (command == proposals.proposalCommand) return
    actionResults.recordAnswered(command, com.example.phone.Observation(com.example.phone.OutcomeVerdict.VERIFIED, detail = "consulta respondida"))
  }

  private companion object {
    private const val BUSY_FOR_REPEAT = "Terminá o cancelá el pedido en curso antes de repetir una acción."
  }
}
