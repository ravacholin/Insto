package com.example.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PlatformAction
import com.example.speech.DictationController
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class PanelDictationDeliveryTest {
  @Test fun editingTheDictationInvalidatesThePendingPersonalMessage() = runTest {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val capture = object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot(state = VoiceSessionPolicy.State.RECORDING)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(File.createTempFile("dictation", ".m4a", app.cacheDir), "audio/mp4")
      override fun cancel() = Unit
    }
    val io = StandardTestDispatcher(testScheduler)
    val session = FloatingSessionController(capture, io)
    val dictation = DictationController(backgroundScope, capture, { "Hola desde el dictado" }, io)
    val state = MutableStateFlow(FloatingAssistantState())
    val commands = mutableListOf<PhoneCommand>()
    val presenter = PanelDictationDelivery(app, backgroundScope, session, state, dictation, PhoneCommandParser()::parse,
      { error("The dictation is not a note") }, { error("A personal message must not go to the agent") },
      { error("Nothing goes to the agent") }, { commands += it })

    assertTrue(dictation.start())
    runCurrent()
    dictation.stop()
    advanceTimeBy(1_000)
    runCurrent()
    assertEquals(DictationController.Phase.DONE, dictation.state.value.phase)

    presenter.choose(DictationController.Destination.SEND)
    assertTrue(commands.isEmpty())
    assertTrue(presenter.handle("Ana", "ana"))
    val pending = commands.single() as PhoneCommand.Platform
    assertEquals(PlatformAction.MESSAGE_SEND, pending.action)
    assertEquals("Ana", pending.argument)
    assertEquals("Hola desde el dictado", pending.content)
    assertFalse(presenter.rejectsConfirmation(true, pending))

    dictation.edit("Un texto diferente")
    assertTrue(presenter.rejectsConfirmation(true, pending))
    assertFalse(state.value.needsConfirmation)
    assertEquals(1, commands.size)

    // 1.113.0: over WhatsApp's limit it is said, with the other ways out, and the dictation stays whole.
    val long = "a".repeat(20_001)
    dictation.edit(long)
    presenter.choose(DictationController.Destination.SEND)
    assertEquals(PanelDictationDelivery.MESSAGE_TOO_LONG, state.value.error)
    assertEquals(1, commands.size)
    assertEquals(long, dictation.state.value.text)
  }
}
