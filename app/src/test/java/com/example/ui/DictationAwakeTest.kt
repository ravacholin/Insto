package com.example.ui

import com.example.speech.DictationController.Phase
import com.example.speech.DictationController.State
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DictationAwakeTest {
  @Test fun theScreenStaysOnWhileDictatingAndLetsGoAtEveryEndAndAfterTwoSilentMinutes() = runTest {
    val state = MutableStateFlow(State())
    val seen = mutableListOf<Boolean>()
    backgroundScope.launch { DictationAwake.of(state).collect { seen += it } }
    fun now(next: State) { state.value = next; runCurrent() }
    runCurrent()
    now(State(phase = Phase.LISTENING))
    testScheduler.advanceTimeBy(DictationAwake.SILENCE_MS - 1); runCurrent()
    // Text arriving is not a voice: the silence goes on counting.
    now(State(phase = Phase.LISTENING, text = "hola"))
    assertEquals(listOf(false, true), seen)
    testScheduler.advanceTimeBy(2); runCurrent()
    assertEquals(listOf(false, true, false), seen)
    now(State(phase = Phase.LISTENING, hearing = true))
    testScheduler.advanceTimeBy(10 * DictationAwake.SILENCE_MS); runCurrent()
    assertEquals(listOf(false, true, false, true), seen)
    now(State(phase = Phase.FINISHING))
    assertEquals(true, seen.last())
    now(State(phase = Phase.DONE))
    assertEquals(false, seen.last())
    now(State(phase = Phase.LISTENING))
    now(State())
    assertEquals(listOf(false, true, false, true, false, true, false), seen)
  }
}
