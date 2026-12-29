package com.example.ui

import com.example.speech.DictationController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/**
 * When Insto Main keeps the screen on (1.113.0): while a dictation listens or finishes, so the screen's timeout never
 * cuts it. After [SILENCE_MS] without a voice it lets go, so a forgotten dictation does not leave the screen on; the
 * voice takes it back. Collected only while Main is visible ([com.example.MainActivity]).
 */
internal object DictationAwake {
  const val SILENCE_MS = 2 * 60_000L

  @OptIn(ExperimentalCoroutinesApi::class)
  fun of(state: Flow<DictationController.State>): Flow<Boolean> =
    state.map { it.active to (it.active && it.hearing) }.distinctUntilChanged().transformLatest { (active, hearing) ->
      emit(active)
      if (active && !hearing) { delay(SILENCE_MS); emit(false) }
    }.distinctUntilChanged()
}
