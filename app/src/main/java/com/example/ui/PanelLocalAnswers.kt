package com.example.ui

import com.example.phone.ActionRepeatMemory
import com.example.phone.CapabilityHealthCommand
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.InfoAnswer
import com.example.phone.LocalCounters
import com.example.phone.MathQuery
import com.example.phone.PhoneCommandParser
import com.example.session.SessionState
import com.example.speech.AnswerSpeech
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Local answers and internal navigation that finish a request without an execution or agent handoff. */
internal class PanelLocalAnswers(
  private val session: FloatingSessionController,
  private val state: MutableStateFlow<FloatingAssistantState>,
  private val parser: PhoneCommandParser,
  private val speech: AnswerSpeech,
  /** Whether an installed app is called like that. Asked off the main thread. */
  private val installed: (String) -> Boolean,
  private val excludeFollowUp: () -> Unit,
) {
  suspend fun settings(text: String): Boolean {
    val generation = session.generation
    val target = SettingsIndex.voiceTarget(text, parser.parse(text)) { name -> withContext(Dispatchers.IO) { installed(name) } } ?: return false
    // The panel closed or moved on while the installed apps were read: nothing opens over it.
    if (generation != session.generation) return true
    LocalCounters.add(LocalCounters.Key.SETTINGS_BY_VOICE)
    ActionRepeatMemory.markOther()
    excludeFollowUp()
    val title = target.sectionKey?.let { SettingsIndex.section(it)?.title }
    complete(state.value.copy(openSettings = target.sectionKey ?: "?${target.query}"),
      title?.let { "Abriendo Ajustes: $it." } ?: "Abriendo Ajustes.")
    return true
  }

  fun catalog(text: String): Boolean {
    val ask = UserCapabilityCatalog.parseVoice(text) ?: return false
    ActionRepeatMemory.markOther()
    excludeFollowUp()
    val spoken = UserCapabilityCatalog.spoken(ask)
    complete(state.value.copy(openCatalog = ask.categoryKey.orEmpty()), spoken)
    speech.answer(spoken)
    return true
  }

  fun math(text: String): Boolean {
    val answer = when (val result = MathQuery.parse(text) ?: return false) {
      is MathQuery.Result.Value -> InfoAnswer(InfoAnswer.Kind.TEXT, "Cuenta", headline = result.value,
        caption = result.expression, source = "Calculado en el teléfono", spoken = result.spoken + ".")
      is MathQuery.Result.Undefined -> InfoAnswer.text("Cuenta", result.reason)
    }
    ActionRepeatMemory.markOther()
    complete(state.value.copy(answer = answer), answer.spoken)
    speech.answer(answer.spoken)
    return true
  }

  suspend fun diagnostic(command: CapabilityHealthCommand) {
    val generation = session.generation
    if (!session.lifecycle.transition(generation, SessionState.EXECUTING)) return
    session.deciding = true
    state.value = state.value.copy(mode = FloatingMode.SENDING, status = "Consultando la salud de Insto…")
    val health = CapabilityHealthRuntime.current()
    val reply = try {
      withContext(Dispatchers.IO) { health?.answer(command) }
    } finally {
      if (generation == session.generation) session.deciding = false
    } ?: "El Centro de salud todavía se está preparando."
    if (generation != session.generation || session.paused) return
    complete(state.value.copy(answer = InfoAnswer.text("Centro de salud", reply)), reply)
    speech.diagnostic(reply)
  }

  fun consumeSettings(expected: String): Boolean {
    if (state.value.openSettings != expected) return false
    state.value = state.value.copy(openSettings = null)
    return true
  }

  fun consumeCatalog(expected: String): Boolean {
    if (state.value.openCatalog != expected) return false
    state.value = state.value.copy(openCatalog = null)
    return true
  }

  /** An answer about a routed request (1.84.0): read from the phone's own record, never sent anywhere. */
  fun routed(text: String, display: InfoAnswer? = null) {
    ActionRepeatMemory.markOther()
    excludeFollowUp()
    val answer = display ?: InfoAnswer.text("Pedido", text, source = "Registro del teléfono")
    complete(state.value.copy(answer = answer), text)
    speech.answer(text)
  }

  private fun complete(rendered: FloatingAssistantState, status: String) {
    session.lifecycle.transition(session.generation, SessionState.COMPLETED)
    state.value = rendered.copy(mode = FloatingMode.IDLE, text = "", transcript = null, status = status, error = null)
  }
}
