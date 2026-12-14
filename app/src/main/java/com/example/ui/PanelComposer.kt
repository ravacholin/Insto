package com.example.ui

import android.app.Application
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Prefills and edits the shared pill and Inicio composer, including spoken corrections and its local examples. */
internal class PanelComposer(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val audioDispatcher: CoroutineDispatcher,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val enterFloatingTextMode: () -> Unit,
) {
  /**
   * Opened with an example from the catalog or a phrase to finish (1.44.0): the phrase goes in the field, as if typed,
   * and nothing runs until the person sends it.
   */
  fun prefill(text: String) = prefill(text, requestFocus = false)

  private var nextFocusRequest = 0L

  fun prefill(text: String, requestFocus: Boolean) {
    if (text.isBlank()) return
    val mode = floatingState.value.mode
    if (mode !in listOf(FloatingMode.LISTENING, FloatingMode.IDLE, FloatingMode.TYPING)) return
    enterFloatingTextMode()
    floatingState.value = floatingState.value.copy(text = text, amplitude = 0f, followUp = false,
      focusRequest = if (requestFocus) ++nextFocusRequest else null)
  }

  fun consumeFocus(id: Long): Boolean {
    val state = floatingState.value
    if (state.focusRequest != id) return false
    floatingState.value = state.copy(focusRequest = null)
    return true
  }

  /**
   * A card's text back in the field («Otro…», «No era esto»). For a music request (1.54.0) what played was not it: a
   * corrected name is learned as an alias, and the same name again offers the other options.
   */
  fun prefillRejected(text: String) {
    prefill(text)
    val heard = com.example.phone.MusicLearning.heardIn(text) ?: return
    val played = com.example.phone.MusicLearning.reject(heard)
    // 1.57.0: lo que sonó queda como candidato rechazado para ese nombre; los demás alias del nombre siguen valiendo.
    if (played != null) {
      val app = application
      viewModelScope.launch(Dispatchers.IO) {
        runCatching {
          if (com.example.phone.MusicRecognitionSettings.read(app).learning)
            com.example.phone.MusicAliasStore(app).reject(heard, played, System.currentTimeMillis())
        }
      }
    }
    if (floatingState.value.mode == FloatingMode.TYPING)
      floatingState.value = floatingState.value.copy(status = MUSIC_REJECT_STATUS, resultCard = null)
  }

  fun showCorrection(text: String) {
    session.discardPending()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = text, transcript = null,
      status = HEARD_EDIT_STATUS, error = null, instinctChoice = null, needsConfirmation = false, confirmHold = false, followUp = false)
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.PHRASE_TAP_CORRECTED)
    // 1.54.0: si era un pedido de música, el nombre oído espera el corregido para aprenderlo como alias.
    com.example.phone.MusicLearning.heardIn(text)?.let { com.example.phone.MusicLearning.expect(it) }
  }

  /** Ejemplos con tus datos (1.44.0): read off the main thread; [shown] are the chips already on screen. */
  fun refreshExamples(learned: List<String>, shown: List<String>, strip: NowPanel.Status) {
    val app = application
    // 1.73.0: «Ahora» already read the timers: reused, unless it has not yet or could not read them.
    val known = strip.load != NowPanel.LoadState.LOADING && strip.load != NowPanel.LoadState.UNAVAILABLE &&
      NowStrip.Source.CLOCK !in strip.failed
    val stripTimer = floatingState.value.now.any { it.kind == NowStrip.Kind.TIMER && !it.stale }.takeIf { known }
    viewModelScope.launch {
      val examples = withContext(audioDispatcher) {
        runCatching {
          val timer = stripTimer ?: NowStripSources.read(app, sources = setOf(NowStrip.Source.CLOCK)).any { it.kind == NowStrip.Kind.TIMER }
          LiveExamples.build(LiveExamplesSources.read(app, learned, timer),
            exclude = shown + floatingState.value.habits.map { it.label })
        }.getOrDefault(LiveExamples.fallback)
      }
      floatingState.value = floatingState.value.copy(examples = examples)
    }
  }

}
