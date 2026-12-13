package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.*
import com.example.data.emptyLearnedPhrasesForTest
import com.example.speech.AudioTranscriber
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FloatingSessionTest {
  private class Capture(private val audio: RecordedAudio? = null) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var cancelled = false
    override fun start(): Result<Unit> { cancelled = false; return Result.success(Unit) }
    override fun finish(): RecordedAudio? = audio
    override fun cancel() { cancelled = true }
  }

  @Test fun `typing cancels active microphone and pending silence job`() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    try {
      val capture = Capture()
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler))
      var dispatched = false
      vm.startFloatingListening { dispatched = true }
      runCurrent()
      vm.enterFloatingTextMode()
      vm.updateFloatingText("Hola Instinct")
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.SEND, 8000)
      advanceTimeBy(8000)
      runCurrent()
      assertTrue(capture.cancelled)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertEquals("Hola Instinct", vm.floatingAssistant.value.text)
      assertFalse(dispatched)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }

  @Test fun `initial silence stops mic and leaves panel idle without dispatch`() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    try {
      val capture = Capture()
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler))
      var dispatched = false
      vm.startFloatingListening { dispatched = true }
      runCurrent()
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.IDLE, 4000)
      advanceTimeBy(40)
      runCurrent()
      assertTrue(capture.cancelled)
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertFalse(dispatched)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }
  @Test fun `encoder failure on finish returns to idle instead of leaving dead recording controls`() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    try {
      val capture = Capture()
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler))
      vm.startFloatingListening {}
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent()
      vm.sendFloatingAudio { fail("Failed encoding must never launch WhatsApp") }
      advanceUntilIdle()
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertNotNull(vm.floatingAssistant.value.error)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }

  @Test fun `closing the pill clears both listening and recording before the next opening`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val capture = Capture()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val vm = MainViewModel(app, capture, dispatcher, learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      for ((voiceMode, panelMode) in listOf(VoiceSessionPolicy.State.LISTENING to FloatingMode.LISTENING,
        VoiceSessionPolicy.State.RECORDING to FloatingMode.RECORDING)) {
        vm.startFloatingListening { fail("Closing a capture must not dispatch it") }
        capture.snapshot = FloatingVoiceCapture.Snapshot(voiceMode, elapsedMs = 1234, amplitude = .5f)
        runCurrent()
        assertEquals(panelMode, vm.floatingAssistant.value.mode)
        vm.dismissFloatingAssistant()
        val closed = vm.floatingAssistant.value
        assertEquals(FloatingMode.IDLE, closed.mode)
        assertEquals(0L, closed.elapsedMs)
        assertNull(closed.transcript)
        assertEquals(0f, vm.floatingAmplitude.value, 0f)
        assertTrue(capture.cancelled)
      }
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun `returning during audio finalization keeps the recording for a manual retry or discard`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val app = ApplicationProvider.getApplicationContext<Application>()
    val audio = File.createTempFile("paused_voice", ".m4a", app.cacheDir)
    val capture = Capture(RecordedAudio(audio, "audio/mp4"))
    var transcriptions = 0
    val vm = MainViewModel(app, capture, dispatcher, AudioTranscriber { transcriptions++; "Fidelo, hola" },
      learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      vm.startFloatingListening { fail("Pausing must not dispatch the recording") }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent()
      vm.sendFloatingAudio { fail("Returning is not permission to send") }
      vm.pauseFloatingAssistant()
      vm.resumeFloatingAssistant()
      runCurrent()
      assertEquals(FloatingMode.AUDIO_READY, vm.floatingAssistant.value.mode)
      assertEquals(0, transcriptions)
      assertTrue(audio.exists())
      vm.discardFloatingAudio()
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertNull(vm.floatingAssistant.value.instinctChoice)
      assertFalse(audio.exists())
    } finally { vm.dismissFloatingAssistant(); audio.delete(); resetMainForTest() }
  }

}
