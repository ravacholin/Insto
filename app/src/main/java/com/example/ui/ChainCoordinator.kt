package com.example.ui

import android.app.Application
import com.example.phone.ActionRepeatPolicy
import com.example.phone.CompoundChainPolicy
import com.example.phone.CompoundRequestParser
import com.example.phone.LocalCounters
import com.example.phone.PanelHistory
import com.example.phone.PanelHistoryPolicy
import com.example.phone.PhoneActionExecutor
import com.example.phone.PhoneCommand
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import com.example.session.SessionState
import java.util.Calendar
import kotlinx.coroutines.CoroutineScope

/**
 * The panel's side of a chained request (1.39.0): it detects the chain ([CompoundRequestParser]), asks once when a
 * step would ask on its own, runs it ([ChainExecution]), offers «otra vez» for the whole chain and handles the
 * card's «Deshacer». Kept out of [MainViewModel], which only wires it ([Host]).
 */
internal class ChainCoordinator(
  app: Application,
  private val scope: CoroutineScope,
  executor: PhoneActionExecutor,
  private val host: Host,
) {
  interface Host {
    val generation: Long
    var state: FloatingAssistantState
    fun transition(to: SessionState): Boolean
    fun canExecute(): Boolean
    /** A part read on its own: the learned phrase if any (true), else the local parser (false). Never a model. */
    suspend fun parsePart(text: String): Pair<PhoneRoute, Boolean>
    fun refuse(message: String)
    /** «Avisale a X que llego y …» (1.46.0): the message's card, with the other steps to run once it is sent. */
    fun arrival(command: PhoneCommand.Arrival)
    /** «Modo cine y pausá la música» (1.48.0): the steps of a routine saved with «guardá eso como…»; null for any other. */
    suspend fun demonstrated(name: String): List<PhoneCommand>?
    /** «Mantener para confirmar» (1.49.0) is on in Ajustes. */
    fun confirmHoldEnabled(): Boolean = true
    /** 1.71.0: the current request's trace, for every step's history row. */
    fun trace(): com.example.phone.ActionTrace.Trace? = null
  }

  private class Pending(val commands: List<PhoneCommand>, val repeatOf: String?, val generation: Long)

  private val execution = ChainExecution(app, scope, executor, generation = { host.generation },
    card = { host.state.resultCard }, show = { host.state = host.state.copy(resultCard = it) }, trace = { host.trace() })
  private var pending: Pending? = null

  val waiting: Boolean get() = pending != null

  /** Runs [text] as a chain when it is one; false leaves the request on today's path, unchanged. */
  suspend fun tryChain(text: String): Boolean {
    val parsed = CompoundRequestParser.parse(text, Calendar.getInstance(), host::parsePart) ?: return false
    // A saved routine takes its place with its own steps, in order (1.48.0). Any other routine is not chained.
    val expanded = ArrayList<PhoneCommand>()
    for (command in parsed.commands) {
      if (command is PhoneCommand.Platform && command.action == PlatformAction.ROUTINE_RUN) {
        val steps = host.demonstrated(command.argument.orEmpty())
        if (steps == null) { host.refuse("Solo puedo encadenar las rutinas que guardaste con «guardá eso como…». No hice nada."); return true }
        expanded += steps
      } else expanded += command
    }
    if (expanded.size > MAX_STEPS) { host.refuse("Son demasiados pasos para un solo pedido. Pedilos por partes."); return true }
    val chain = parsed.copy(commands = expanded)
    val arrivals = chain.commands.filterIsInstance<PhoneCommand.Arrival>()
    if (arrivals.size > 1) { host.refuse("Puedo avisar una llegada por vez. Pedímelas de a una."); return true }
    arrivals.singleOrNull()?.let { arrival ->
      // Nothing runs before the message is reviewed and sent; «llevame a …» also says where the person goes.
      val rest = chain.commands.filter { it !== arrival }
      val navigate = rest.filterIsInstance<PhoneCommand.Navigate>().firstOrNull()
      host.arrival(arrival.copy(destination = arrival.destination ?: navigate?.destination,
        mode = arrival.mode ?: navigate?.mode?.takeIf { it != com.example.phone.TravelMode.DRIVING }, then = rest))
      return true
    }
    runSteps(chain.commands)
    return true
  }

  /** Steps already read: asked once when one of them would ask, otherwise run. */
  fun runSteps(commands: List<PhoneCommand>) {
    val now = Calendar.getInstance()
    if (commands.any { CompoundChainPolicy.needsConfirmation(it, now) }) offer(commands, repeatOf = null, repeat = false)
    else start(commands, confirmed = false, repeatOf = null)
  }

  /** «Otra vez» on a chain: every step read again, never run without «Confirmar». */
  fun offerRepeat(entries: List<PanelHistory.Entry>) {
    val now = System.currentTimeMillis()
    entries.forEach { entry ->
      (PanelHistoryPolicy.replay(entry.command, now) as? PanelHistoryPolicy.Replay.Stale)?.let { host.refuse(it.reason); return }
    }
    offer(entries.map { it.command }, repeatOf = entries.first().id, repeat = true)
  }

  private fun offer(commands: List<PhoneCommand>, repeatOf: String?, repeat: Boolean) {
    pending = Pending(commands, repeatOf, host.generation)
    host.transition(SessionState.AWAITING_CONFIRMATION)
    val steps = CompoundChainPolicy.preview(commands)
    host.state = host.state.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null, needsConfirmation = true,
      // 1.49.0: held when any step leaves the phone or cannot be undone.
      confirmHold = host.confirmHoldEnabled() && com.example.phone.ConfirmHoldPolicy.requiresHold(commands),
      repeatOptions = emptyList(), status = if (repeat) ActionRepeatPolicy.prompt(steps) else "¿Hago esto? $steps")
  }

  /** «Sí» / «No» said or typed while a chain waits. True when it was an answer; anything else drops the chain. */
  fun answer(normalized: String): Boolean {
    if (pending == null) return false
    if (normalized in YES) return resolve(true)
    if (normalized in NO) return resolve(false)
    drop()
    return false
  }

  /** «Confirmar» / «Cancelar» on the panel. False when no chain waits. */
  fun resolve(accept: Boolean): Boolean {
    val waiting = pending ?: return false
    drop()
    if (!accept || waiting.generation != host.generation) {
      host.transition(SessionState.CANCELLED)
      host.state = host.state.copy(mode = FloatingMode.IDLE, status = "No hice nada.", error = null)
      return true
    }
    start(waiting.commands, confirmed = true, repeatOf = waiting.repeatOf)
    return true
  }

  fun drop() {
    if (pending == null) return
    pending = null
    host.state = host.state.copy(needsConfirmation = false, confirmHold = false)
  }

  private fun start(commands: List<PhoneCommand>, confirmed: Boolean, repeatOf: String?) {
    val session = host.generation
    if (!host.canExecute() || !host.transition(SessionState.EXECUTING)) return
    host.state = host.state.copy(mode = FloatingMode.SENDING, text = "", transcript = null, error = null, status = null,
      needsConfirmation = false, confirmHold = false)
    LocalCounters.add(LocalCounters.Key.CHAIN_LOCAL)
    execution.run(commands, confirmed, session, repeatOf) { outcome ->
      host.transition(if (outcome.failed != null) SessionState.FAILED else SessionState.COMPLETED)
      host.state = host.state.copy(mode = FloatingMode.IDLE)
    }
  }

  /** «Deshacer» on a chain's card. False when the card is not a chain's. */
  fun undo(): Boolean = execution.undo()

  fun owns(card: com.example.phone.ActionResultCard?): Boolean = execution.owns(card)

  /** A new request: the chain's «Deshacer» goes. */
  fun forget() = execution.forget()

  companion object {
    private val YES = listOf("si", "dale", "ejecutar", "confirmar", "confirmo", "ok", "hacelo")
    private val NO = listOf("no", "cancelar", "cancela", "dejalo")
    /** A saved routine (8 steps at most) and two more orders. */
    private const val MAX_STEPS = 10
  }
}
