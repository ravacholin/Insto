package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.SpeculationListener
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.HealthCode
import com.example.phone.LocalCounters
import com.example.speech.AudioTranscriber
import com.example.speech.TranscriptionException
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.localActionDecisions
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Part C, «Transcripción anticipada»: a transcription of a pause replaces the final upload only when it matches. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EarlyTranscriptionFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val stopwatch = "com.android.deskclock.action.START_STOPWATCH"

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var listener: SpeculationListener? = null
    var listenerSet = false
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
    override fun setSpeculationListener(listener: SpeculationListener?) { this.listener = listener; listenerSet = true }
  }

  @Before fun prepare() {
    com.example.testsupport.installGoogleClock(app, listOf("com.android.deskclock.action.START_STOPWATCH"))
    awaitCachedPreferences(app) { it.earlyTranscriptionEnabled }
    LocalCounters.drain()
  }

  @After fun clear() {
    runBlocking { AssistantPreferencesRepository(app).setEarlyTranscriptionEnabled(true) }
    LocalCounters.drain()
  }

  private inner class Setup(scope: TestScope, transcriber: AudioTranscriber) {
    val final = File.createTempFile("instinct_", ".m4a", app.cacheDir).apply { writeText("final") }
    val copy = File.createTempFile("instinct_spec_", ".m4a", app.cacheDir).apply { writeText("copy") }
    val capture = Capture(final)
    val health = mutableListOf<HealthCode>()
    val vm = MainViewModel(app, capture, StandardTestDispatcher(scope.testScheduler), transcriber,
      hybridRouter = localActionDecisions(), monotonicClock = { scope.testScheduler.currentTime },
      learnedPhrases = emptyLearnedPhrasesForTest()).also {
      it.transcriptionHealthObserver = { code -> health += code }
    }
    fun recording(lastSpeechMs: Long) {
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, lastSpeechMs + 450, lastSpeechMs = lastSpeechMs)
    }
    fun cut(lastSpeechMs: Long) {
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, lastSpeechMs + 1100, lastSpeechMs = lastSpeechMs)
    }
    fun close() { vm.dismissFloatingAssistant(); final.delete(); copy.delete() }
  }

  private fun counts() = LocalCounters.peek()

  @Test fun aMatchingSpeculationReplacesTheFinalUploadAndOnlyTheRemainingWaitIsMeasured() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val uploads = mutableListOf<String>()
    val setup = Setup(this, AudioTranscriber { file -> uploads += file.readText(); delay(800); "iniciá el cronómetro" })
    try {
      setup.vm.startFloatingListening { fail("Native request") }
      assertNotNull("On by default", setup.capture.listener)
      setup.recording(1000); runCurrent()
      setup.capture.listener!!.onSpeculation(setup.copy, 1000); runCurrent()
      advanceTimeBy(650) // The trailing silence goes on while the copy uploads.
      setup.cut(1000)
      setup.vm.sendFloatingAudio { fail("Native request") }; advanceUntilIdle()
      assertEquals("Only the copy went to Groq", listOf("copy"), uploads)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertFalse("The request deletes its copy", setup.copy.exists())
      val latency = setup.vm.floatingAssistant.value.voiceLatency!!
      assertTrue("Waited after the cut: ${latency.transcriptionMs}", latency.transcriptionMs!! in 1..200)
      assertEquals(listOf(HealthCode.VERIFIED), setup.health)
      assertEquals(1L, counts()[LocalCounters.Key.SPECULATION_USED])
      assertNull(counts()[LocalCounters.Key.SPECULATION_DISCARDED])
    } finally { setup.close(); resetMainForTest() }
  }

  @Test fun speechAfterTheCopyCancelsItAndTheFinalAudioIsUploaded() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val uploads = mutableListOf<String>()
    var cancelled = false
    val setup = Setup(this, AudioTranscriber { file ->
      uploads += file.readText()
      if (file.readText() == "copy") try { awaitCancellation() } finally { cancelled = true }
      "iniciá el cronómetro"
    })
    try {
      setup.vm.startFloatingListening {}
      setup.recording(1000); runCurrent()
      setup.capture.listener!!.onSpeculation(setup.copy, 1000); runCurrent()
      setup.capture.listener!!.onSpeculationInvalidated(1000); runCurrent()
      assertTrue(cancelled)
      setup.cut(2400)
      setup.vm.sendFloatingAudio {}; advanceUntilIdle()
      assertEquals(listOf("copy", "final"), uploads)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertEquals(1L, counts()[LocalCounters.Key.SPECULATION_DISCARDED])
      assertNull(counts()[LocalCounters.Key.SPECULATION_USED])
    } finally { setup.close(); resetMainForTest() }
  }

  @Test fun aCopyOfAnotherUtteranceIsNotUsed() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val uploads = mutableListOf<String>()
    val setup = Setup(this, AudioTranscriber { file -> uploads += file.readText(); "iniciá el cronómetro" })
    try {
      setup.vm.startFloatingListening {}
      setup.recording(1000); runCurrent()
      setup.capture.listener!!.onSpeculation(setup.copy, 1000); runCurrent()
      setup.cut(1700) // Speech came after the copy (the invalidation may still be on its way).
      setup.vm.sendFloatingAudio {}; advanceUntilIdle()
      assertEquals("final", uploads.last())
      assertEquals(1L, counts()[LocalCounters.Key.SPECULATION_DISCARDED])
    } finally { setup.close(); resetMainForTest() }
  }

  @Test fun aFailedOrDoubtfulSpeculationFallsBackSilently() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    for (failure in listOf(TranscriptionException.doubtful(), TranscriptionException("No se pudo transcribir.", false, HealthCode.NETWORK))) {
      LocalCounters.drain()
      val uploads = mutableListOf<String>()
      val setup = Setup(this, AudioTranscriber { file ->
        uploads += file.readText()
        if (file.readText() == "copy") throw failure
        "iniciá el cronómetro"
      })
      try {
        setup.vm.startFloatingListening {}
        setup.recording(1000); runCurrent()
        setup.capture.listener!!.onSpeculation(setup.copy, 1000); runCurrent()
        setup.cut(1000)
        setup.vm.sendFloatingAudio {}; advanceUntilIdle()
        assertEquals(listOf("copy", "final"), uploads)
        assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
        assertNull("Never shown", setup.vm.floatingAssistant.value.error)
        assertEquals("Only the real transcription reaches the Centro de salud", listOf(HealthCode.VERIFIED), setup.health)
        assertEquals(1L, counts()[LocalCounters.Key.SPECULATION_FAILED])
        assertNull("A doubtful speculation is not a rejection", counts()[LocalCounters.Key.TRANSCRIPTION_DOUBTFUL])
      } finally { setup.close() }
    }
    resetMainForTest()
  }

  @Test fun pausingCancelsTheSpeculation() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    var cancelled = false
    val setup = Setup(this, AudioTranscriber { try { awaitCancellation() } finally { cancelled = true } })
    try {
      setup.vm.startFloatingListening {}
      setup.recording(1000); runCurrent()
      setup.capture.listener!!.onSpeculation(setup.copy, 1000); runCurrent()
      setup.vm.pauseFloatingAssistant(); advanceUntilIdle()
      assertTrue(cancelled)
      assertFalse(setup.copy.exists())
      assertEquals(1L, counts()[LocalCounters.Key.SPECULATION_DISCARDED])
      // A copy that arrives after the pause is deleted, not uploaded.
      val late = File.createTempFile("instinct_spec_", ".m4a", app.cacheDir).apply { writeText("late") }
      setup.capture.listener!!.onSpeculation(late, 1000); runCurrent()
      assertFalse(late.exists())
    } finally { setup.close(); resetMainForTest() }
  }

  @Test fun turnedOffNoCopyIsRequested() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).setEarlyTranscriptionEnabled(false) }
    awaitCachedPreferences(app) { !it.earlyTranscriptionEnabled }
    val setup = Setup(this, AudioTranscriber { "iniciá el cronómetro" })
    try {
      setup.vm.startFloatingListening {}
      assertTrue(setup.capture.listenerSet)
      assertNull(setup.capture.listener)
    } finally { setup.close(); resetMainForTest() }
  }
}
