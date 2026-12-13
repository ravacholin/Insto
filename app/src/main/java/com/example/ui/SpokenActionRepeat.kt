package com.example.ui

import android.app.Application
import com.example.phone.ActionRepeatMemory
import com.example.phone.ActionRepeatPolicy
import com.example.phone.PanelHistory
import com.example.phone.RepeatRequest
import com.example.session.SessionState
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resolves spoken references to past actions. Results are offered for review before the caller may repeat them. */
internal class SpokenActionRepeat(
  private val app: Application,
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val state: MutableStateFlow<FloatingAssistantState>,
) {
  fun offer(request: RepeatRequest, review: (PanelHistory.Entry) -> Unit, chain: (List<PanelHistory.Entry>) -> Unit) {
    val generation = session.generation
    state.value = state.value.copy(mode = FloatingMode.SENDING, error = null)
    scope.launch {
      val now = System.currentTimeMillis()
      val selection = withContext(Dispatchers.IO) {
        runCatching {
          ActionRepeatPolicy.select(request, PanelHistory.recent(app), now, TimeZone.getDefault(), ActionRepeatMemory.otherAt)
        }.getOrNull()
      }
      if (generation != session.generation || session.paused) return@launch
      when (selection) {
        null -> end("No pude leer el historial.")
        ActionRepeatPolicy.Selection.Nothing -> end(ActionRepeatPolicy.NOTHING)
        ActionRepeatPolicy.Selection.Refused -> end(ActionRepeatPolicy.REFUSED)
        is ActionRepeatPolicy.Selection.One -> review(selection.entry)
        is ActionRepeatPolicy.Selection.Chain -> chain(selection.entries)
        is ActionRepeatPolicy.Selection.Choices -> {
          val zone = TimeZone.getDefault()
          session.lifecycle.transition(generation, SessionState.AWAITING_CLARIFICATION)
          state.value = state.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
            status = "¿Cuál repito?", repeatOptions = selection.entries.map {
              RepeatOption(it.id, "${it.summary} · ${RecentActionsText.clock(it.at, zone)}")
            })
        }
      }
    }
  }

  fun load(option: RepeatOption, review: (PanelHistory.Entry) -> Unit) {
    val generation = session.generation
    state.value = state.value.copy(repeatOptions = emptyList(), mode = FloatingMode.SENDING)
    scope.launch {
      val entry = withContext(Dispatchers.IO) { runCatching { PanelHistory.entry(app, option.id) }.getOrNull() }
      if (generation != session.generation || session.paused) return@launch
      if (entry == null || !ActionRepeatPolicy.finished(entry) || !ActionRepeatPolicy.repeatable(entry.command))
        end("Esa acción ya no está en el historial.")
      else review(entry)
    }
  }

  fun end(message: String) {
    session.lifecycle.transition(session.generation, SessionState.COMPLETED)
    state.value = state.value.copy(mode = FloatingMode.IDLE, text = "", status = null,
      error = message, repeatOptions = emptyList())
  }
}
