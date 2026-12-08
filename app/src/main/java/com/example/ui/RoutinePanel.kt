package com.example.ui

import android.app.Application
import com.example.phone.ConfiguredRoutine
import com.example.phone.InstinctCatalogPublisher
import com.example.phone.LocalCounters
import com.example.phone.PanelHistory
import com.example.phone.PhoneRoute
import com.example.phone.RoutineDemonstration
import com.example.phone.RoutineVoiceRequest
import com.example.phone.SceneParser
import com.example.phone.SceneStore
import com.example.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The confirmation card of «guardá eso como…» (1.48.0): the name (editable), every step with its box (the excluded
 * ones crossed out with why), «Guardar» and «Cancelar». Nothing is saved without «Guardar».
 */
data class RoutineDraft(
  val id: Long,
  val name: String,
  val steps: List<RoutineDemonstration.Step>,
  /** The indexes of [steps] marked to save. */
  val checked: Set<Int>,
  /** The name is taken: «Guardar» now replaces it. */
  val replaces: Boolean = false,
  /** Why the name cannot be used, under the field. */
  val problem: String? = null,
  val saving: Boolean = false,
) {
  val canSave: Boolean get() = checked.isNotEmpty() && name.isNotBlank() && !saving
}

/**
 * «Guardá eso como…» and «borrá la rutina…» on the panel (1.48.0), kept out of [MainViewModel]: it reads «eso» from the
 * history off the main thread ([RoutineDemonstration.select]), shows the card, checks the name with the same rule as
 * taught phrases, and saves only on «Guardar». Never a model, Instinct or the network.
 */
internal class RoutinePanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val host: Host,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  interface Host {
    val generation: Long
    var state: FloatingAssistantState
    fun transition(to: SessionState): Boolean
    /** The usual grammar's reading of a name ([PhoneCommandParser.parse]). */
    fun meaning(text: String): PhoneRoute
    /** Whether [text] is a learned phrase. */
    suspend fun learned(text: String): Boolean
  }

  private var nextId = 0L
  private var pendingDelete: Pair<ConfiguredRoutine, Long>? = null

  val waiting: Boolean get() = host.state.routineDraft != null || pendingDelete != null

  /** True when [text] was «guardá eso como…» or «borrá la rutina…». */
  fun handle(text: String): Boolean {
    when (val request = com.example.phone.RoutineVoice.request(text) ?: return false) {
      is RoutineVoiceRequest.Save -> offer(request.name)
      is RoutineVoiceRequest.Delete -> askDelete(request.name)
    }
    return true
  }

  private fun offer(name: String) {
    val generation = host.generation
    host.state = host.state.copy(mode = FloatingMode.SENDING, text = "", transcript = null, error = null, status = null)
    scope.launch {
      val steps = withContext(Dispatchers.IO) {
        runCatching { RoutineDemonstration.select(PanelHistory.recent(app), clock()) }.getOrDefault(emptyList())
      }
      if (generation != host.generation) return@launch
      if (steps.isEmpty()) { finish(RoutineDemonstration.NOTHING); return@launch }
      host.transition(SessionState.AWAITING_CONFIRMATION)
      val draft = RoutineDraft(++nextId, name.take(RoutineDemonstration.MAX_NAME), steps,
        steps.indices.filter { steps[it].included }.toSet())
      host.state = host.state.copy(mode = FloatingMode.IDLE, routineDraft = draft, error = null,
        status = "¿Guardo esto como «${draft.name}»?")
    }
  }

  fun rename(name: String) = edit { it.copy(name = name.take(RoutineDemonstration.MAX_NAME), problem = null, replaces = false) }

  fun toggle(index: Int) = edit { draft ->
    if (draft.steps.getOrNull(index)?.included != true) draft
    else draft.copy(checked = if (index in draft.checked) draft.checked - index else draft.checked + index)
  }

  private fun edit(change: (RoutineDraft) -> RoutineDraft) {
    val draft = host.state.routineDraft ?: return
    host.state = host.state.copy(routineDraft = change(draft))
  }

  fun cancel() {
    if (host.state.routineDraft == null) return
    host.transition(SessionState.CANCELLED)
    host.state = host.state.copy(routineDraft = null, mode = FloatingMode.IDLE, status = "No guardé nada.", error = null)
  }

  /** «Guardar»: the name is checked, then «¿Reemplazarla?» once if it exists, then saved. */
  fun save() {
    val draft = host.state.routineDraft?.takeIf { it.canSave } ?: return
    val generation = host.generation
    host.state = host.state.copy(routineDraft = draft.copy(saving = true))
    scope.launch {
      val name = RoutineDemonstration.clean(draft.name)
      val outcome = withContext(Dispatchers.IO) {
        val scenes = runCatching { SceneStore(app).read() }.getOrDefault(emptyList()).flatMap { SceneParser.entry(it).keys }.toSet()
        val replacing = RoutineDemonstration.key(name).takeIf { draft.replaces }
        val learned = runCatching { host.learned(name) }.getOrDefault(false)
        RoutineDemonstration.nameProblem(name, scenes, host::meaning, { learned }, replacing)?.let { return@withContext Outcome.Problem(it) }
        val commands = draft.steps.filterIndexed { i, step -> i in draft.checked && step.included }.map { it.command }
        when (val saved = RoutineDemonstration.save(PanelHistory.routines(app), name, commands, draft.replaces)) {
          is RoutineDemonstration.Saved.Done -> {
            runCatching { InstinctCatalogPublisher.changed(app) }
            Outcome.Saved(saved.routine)
          }
          is RoutineDemonstration.Saved.Exists -> Outcome.Exists(saved.name)
          is RoutineDemonstration.Saved.Refused -> Outcome.Problem(saved.message)
        }
      }
      if (generation != host.generation) return@launch
      val current = host.state.routineDraft?.takeIf { it.id == draft.id } ?: return@launch
      when (outcome) {
        is Outcome.Problem -> host.state = host.state.copy(routineDraft = current.copy(saving = false, problem = outcome.message))
        is Outcome.Exists -> host.state = host.state.copy(routineDraft = current.copy(saving = false, replaces = true, problem = null),
          status = "Ya tenés “${outcome.name}”. ¿Reemplazarla?")
        is Outcome.Saved -> {
          LocalCounters.add(LocalCounters.Key.ROUTINE_DEMONSTRATED)
          host.transition(SessionState.COMPLETED)
          host.state = host.state.copy(routineDraft = null, mode = FloatingMode.IDLE, error = null,
            status = "Guardé «${outcome.routine.name}» (${steps(outcome.routine.commands.size)}). Decí «${outcome.routine.name}» para hacerlo de nuevo.")
        }
      }
    }
  }

  private sealed interface Outcome {
    data class Problem(val message: String) : Outcome
    data class Exists(val name: String) : Outcome
    data class Saved(val routine: ConfiguredRoutine) : Outcome
  }

  private fun askDelete(name: String) {
    val generation = host.generation
    host.state = host.state.copy(mode = FloatingMode.SENDING, text = "", transcript = null, error = null, status = null)
    scope.launch {
      val key = RoutineDemonstration.key(name)
      val found = withContext(Dispatchers.IO) {
        RoutineDemonstration.demonstrated(PanelHistory.routines(app)).firstOrNull { RoutineDemonstration.key(it.name) == key }
      }
      if (generation != host.generation) return@launch
      if (found == null) { finish("No tengo una rutina «$name» que hayas guardado. No borré nada."); return@launch }
      pendingDelete = found to generation
      host.transition(SessionState.AWAITING_CONFIRMATION)
      // Deleting a saved routine keeps the tap (1.49.0): nothing leaves the phone.
      host.state = host.state.copy(mode = FloatingMode.IDLE, needsConfirmation = true, confirmHold = false, error = null,
        status = "¿Borro la rutina «${found.name}» (${steps(found.commands.size)})?")
    }
  }

  /** «Confirmar» / «Cancelar» on «¿Borro la rutina…?». False when nothing waits. */
  fun resolveDelete(accept: Boolean): Boolean {
    val (routine, generation) = pendingDelete ?: return false
    pendingDelete = null
    host.state = host.state.copy(needsConfirmation = false, confirmHold = false)
    if (!accept || generation != host.generation) {
      host.transition(SessionState.CANCELLED)
      host.state = host.state.copy(mode = FloatingMode.IDLE, status = "No borré nada.", error = null)
      return true
    }
    scope.launch {
      val done = withContext(Dispatchers.IO) {
        RoutineDemonstration.update(PanelHistory.routines(app), routine.id) { null }.also { if (it) runCatching { InstinctCatalogPublisher.changed(app) } }
      }
      if (generation != host.generation) return@launch
      finish(if (done) "Borré la rutina «${routine.name}»." else "No pude borrar la rutina. Probá desde Ajustes › Rutinas.")
    }
    return true
  }

  /** A new request: a card or a question left on screen goes. */
  fun drop() {
    pendingDelete = null
    if (host.state.routineDraft != null) host.state = host.state.copy(routineDraft = null)
  }

  private fun finish(message: String) {
    host.transition(SessionState.COMPLETED)
    host.state = host.state.copy(mode = FloatingMode.IDLE, status = message, error = null, routineDraft = null)
  }

  private fun steps(n: Int) = if (n == 1) "1 paso" else "$n pasos"
}
