package com.example.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.phone.PhoneCommandParser
import com.example.speech.DictationController
import com.example.speech.DictationController.Phase
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.86.0: the pill's pencil opens Insto Main's transcriber on the one [DictationController]: one microphone opening per
 * order, a text waiting to be read is never replaced, the permission is asked once, and a failed handoff never leaves
 * the microphone open where nothing shows it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class DictationHandoffFlowTest {
  private class Capture(private val app: Application) : FloatingAudioCapture {
    var starts = 0
    override val snapshot = FloatingVoiceCapture.Snapshot(state = VoiceSessionPolicy.State.RECORDING)
    override fun start(): Result<Unit> { starts++; return Result.success(Unit) }
    override fun finish() = RecordedAudio(File.createTempFile("dictation", ".m4a", app.cacheDir), "audio/mp4")
    override fun cancel() = Unit
  }

  private class Rig(scope: TestScope) {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val capture = Capture(app)
    val io = StandardTestDispatcher(scope.testScheduler)
    val dictation = DictationController(scope.backgroundScope, capture, { "Texto largo del desgrabador" }, io)
    val state = MutableStateFlow(FloatingAssistantState())
    val delivery = PanelDictationDelivery(app, scope.backgroundScope, FloatingSessionController(capture, io), state,
      dictation, PhoneCommandParser()::parse, { error("Nothing is saved") }, { error("Nothing is sent") }, { error("Nothing is sent") }, { error("Nothing runs") })
    var discarded = 0
    fun consume(allowed: Boolean = true) = delivery.consumeHandoff(allowed, { discarded++ }, {})
  }

  @Test fun onePencilOneDictationAndAFinishedTextIsNeverReplaced() = runTest {
    val rig = Rig(this)
    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    assertEquals(DictationHandoff.Step.START, rig.consume())
    runCurrent()
    assertEquals(Phase.LISTENING, rig.dictation.state.value.phase)
    assertEquals(1, rig.capture.starts)
    // Main resumed again (minimized and reopened): nothing new.
    assertNull(rig.consume())
    // The pencil again while it listens: Main shows that dictation, no second opening of the microphone.
    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    assertEquals(DictationHandoff.Step.SHOW, rig.consume())
    assertEquals(Phase.LISTENING, rig.dictation.state.value.phase)
    assertEquals(1, rig.capture.starts)

    rig.dictation.stop()
    advanceTimeBy(1_000)
    runCurrent()
    assertEquals(Phase.DONE, rig.dictation.state.value.phase)
    val text = rig.dictation.state.value.text
    assertTrue(text.isNotBlank())
    // A finished text waiting to be read: the pencil opens it, never a new dictation over it.
    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    assertEquals(DictationHandoff.Step.SHOW, rig.consume())
    assertEquals(Phase.DONE, rig.dictation.state.value.phase)
    assertEquals(text, rig.dictation.state.value.text)
    rig.dictation.close()
  }

  @Test fun withoutTheMicrophoneNothingRecordsUntilItIsAllowed() = runTest {
    val rig = Rig(this)
    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    assertEquals(DictationHandoff.Step.ASK_PERMISSION, rig.consume(allowed = false))
    assertEquals(0, rig.capture.starts)
    rig.delivery.afterPermission(false, {}, {})
    assertEquals(Phase.OFF, rig.dictation.state.value.phase)
    assertEquals(PanelDictationDelivery.NO_MICROPHONE, rig.state.value.error)
    assertEquals(0, rig.capture.starts)

    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    assertEquals(DictationHandoff.Step.ASK_PERMISSION, rig.consume(allowed = false))
    rig.delivery.afterPermission(true, {}, {})
    runCurrent()
    assertEquals(Phase.LISTENING, rig.dictation.state.value.phase)
    assertEquals(1, rig.capture.starts)
    rig.dictation.close()
  }

  @Test fun aFailedHandoffStopsListeningAndKeepsTheText() = runTest {
    val rig = Rig(this)
    // «Respondele a Juan» started a dictation in the pill; Insto Main could not open.
    assertTrue(rig.dictation.start(replyTo = "Juan"))
    runCurrent()
    rig.delivery.handoffFailed()
    advanceTimeBy(1_000)
    runCurrent()
    assertEquals(Phase.DONE, rig.dictation.state.value.phase)
    assertTrue(rig.dictation.state.value.text.isNotBlank())
    assertEquals(PanelDictationDelivery.HANDOFF_FAILED_KEPT, rig.state.value.error)
    assertNull(rig.delivery.handoff.pending.value)

    rig.dictation.close()
    rig.delivery.handoff.arrive(DictationHandoff.PENCIL)
    rig.delivery.handoffFailed()
    assertNull(rig.delivery.handoff.pending.value)
    assertEquals(PanelDictationDelivery.HANDOFF_FAILED, rig.state.value.error)
    assertEquals(Phase.OFF, rig.dictation.state.value.phase)
  }
}
