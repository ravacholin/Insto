package com.example.ui

import com.example.speech.DictationController
import com.example.speech.DictationController.Phase
import com.example.ui.DictationHandoff.Order
import com.example.ui.DictationHandoff.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pill's pencil → Insto Main's transcriber (1.86.0): one order, consumed once, never a second dictation. */
class DictationHandoffTest {
  @Test fun thePencilStartsOneDictationWhenMainIsResumedAndOnlyOnce() {
    val handoff = DictationHandoff()
    handoff.arrive(DictationHandoff.PENCIL)
    assertEquals(Order.START, handoff.pending.value)
    assertEquals(Step.START, handoff.consume(Phase.OFF, microphoneAllowed = true))
    assertNull(handoff.pending.value)
    // Consumed: a second resume (minimize and reopen, a recreation) starts nothing.
    assertNull(handoff.consume(Phase.OFF, microphoneAllowed = true))
  }

  @Test fun repeatedTouchesBeforeMainConsumesAddNothing() {
    val handoff = DictationHandoff()
    handoff.arrive(Order.START)
    handoff.arrive(Order.START)
    handoff.arrive(Order.OPEN)
    assertEquals(Order.START, handoff.pending.value)
    assertEquals(Step.START, handoff.consume(Phase.OFF, true))
    assertNull(handoff.consume(Phase.OFF, true))
  }

  @Test fun aDictationGoingOnOrWaitingToBeReadIsShownNeverReplaced() {
    for (phase in listOf(Phase.LISTENING, Phase.FINISHING, Phase.DONE)) {
      val handoff = DictationHandoff()
      handoff.arrive(Order.START)
      assertEquals(phase.name, Step.SHOW, handoff.consume(phase, microphoneAllowed = true))
      handoff.arrive(Order.START)
      assertEquals(phase.name, Step.SHOW, handoff.consume(phase, microphoneAllowed = false))
    }
  }

  @Test fun anOpenOrderOnlyShows() {
    val handoff = DictationHandoff()
    handoff.arrive(Order.OPEN)
    assertEquals(Step.SHOW, handoff.consume(Phase.OFF, true))
  }

  @Test fun withoutTheMicrophoneItAsksOnceAndStartsOnlyIfAllowedAndStillIdle() {
    val handoff = DictationHandoff()
    handoff.arrive(Order.START)
    assertEquals(Step.ASK_PERMISSION, handoff.consume(Phase.OFF, microphoneAllowed = false))
    assertNull(handoff.consume(Phase.OFF, microphoneAllowed = false))
    assertTrue(DictationHandoff.startAfterPermission(granted = true, Phase.OFF))
    assertFalse(DictationHandoff.startAfterPermission(granted = false, Phase.OFF))
    assertFalse(DictationHandoff.startAfterPermission(granted = true, Phase.LISTENING))
    assertFalse(DictationHandoff.startAfterPermission(granted = true, Phase.DONE))
  }

  @Test fun aFailedHandoffLeavesNothingWaiting() {
    val handoff = DictationHandoff()
    handoff.arrive(Order.START)
    handoff.drop()
    assertNull(handoff.pending.value)
    assertNull(handoff.consume(Phase.OFF, true))
  }

  @Test fun thePillHandsOverOnlyADictationThatListens() {
    assertTrue(DictationHandoff.pillHandsOver(DictationController.State(Phase.LISTENING)))
    assertTrue(DictationHandoff.pillHandsOver(DictationController.State(Phase.FINISHING)))
    assertFalse(DictationHandoff.pillHandsOver(DictationController.State(Phase.DONE, "texto")))
    assertFalse(DictationHandoff.pillHandsOver(DictationController.State()))
  }

  @Test fun anUnknownOrderFromAnIntentIsIgnored() {
    assertEquals(Order.START, Order.of("START"))
    assertNull(Order.of(null))
    assertNull(Order.of("RECORD"))
  }

  /** 2026-12 audit: Inicio's orb never opens the microphone while the dictation or the panel holds it. */
  @Test fun `the orb records only when no dictation or panel capture holds the microphone`() {
    assertTrue(PanelDictationDelivery.homeMayRecord(dictationActive = false, mode = FloatingMode.IDLE))
    assertTrue(PanelDictationDelivery.homeMayRecord(dictationActive = false, mode = FloatingMode.AUDIO_READY))
    assertFalse(PanelDictationDelivery.homeMayRecord(dictationActive = true, mode = FloatingMode.IDLE))
    assertFalse(PanelDictationDelivery.homeMayRecord(dictationActive = false, mode = FloatingMode.LISTENING))
    assertFalse(PanelDictationDelivery.homeMayRecord(dictationActive = false, mode = FloatingMode.RECORDING))
  }

  /** 2026-12 consolidation: the panel never opens the microphone while Inicio records a voice note or a dictation runs. */
  @Test fun `the panel listens only when neither the orb nor a dictation holds the microphone`() {
    assertTrue(PanelDictationDelivery.panelMayListen(dictationActive = false, homeRecording = false))
    assertFalse(PanelDictationDelivery.panelMayListen(dictationActive = false, homeRecording = true))
    assertFalse(PanelDictationDelivery.panelMayListen(dictationActive = true, homeRecording = false))
  }
}
