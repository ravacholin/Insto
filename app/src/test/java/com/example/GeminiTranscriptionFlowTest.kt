package com.example

import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.HealthCode
import com.example.phone.HybridPhoneRouter
import com.example.phone.LocalCounters
import com.example.phone.ProviderHttp
import com.example.speech.AudioTranscriber
import com.example.speech.LocalTranscriber
import com.example.speech.LocalTranscription
import com.example.speech.TranscriptionCircuitBreaker
import com.example.speech.TranscriptionException
import com.example.speech.WordConfidence
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Gemini Transcribe 1 → Groq Whisper through the panel: the same recording, one transcription, one execution, and a
 * doubtful answer that runs nothing. Advisory tier (Robolectric); the chain itself is TranscriptionChainTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiTranscriptionFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val stopwatch = "com.android.deskclock.action.START_STOPWATCH"

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
  }

  private class Fake(var answer: (File) -> String) : AudioTranscriber {
    val files = mutableListOf<File>()
    override suspend fun transcribe(file: File): String { files += file; return answer(file) }
  }

  private class NoLocal : LocalTranscriber {
    var calls = 0
    override fun isReady() = true
    override suspend fun transcribe(file: File): LocalTranscription { calls++; return LocalTranscription("x", WordConfidence.NONE) }
  }

  @Before fun prepare() {
    com.example.assist.AutoSendCoordinator.disarm()
    com.example.testsupport.installGoogleClock(app, listOf(stopwatch))
    val provider = checkNotNull(app.packageManager.resolveContentProvider("${app.packageName}.fileprovider", PackageManager.GET_META_DATA))
    FileProvider().attachInfo(app, provider)
    runBlocking { AssistantPreferencesRepository(app).setLocalTranscriptionFallbackEnabled(true) }
    awaitCachedPreferences(app) { it.localTranscriptionFallbackEnabled }
    LocalCounters.drain()
  }

  @After fun clear() {
    com.example.assist.AutoSendCoordinator.disarm()
    LocalCounters.drain()
    com.example.speech.TranscriptionDiagnostics.reset()
  }

  private inner class Run(scope: TestScope, val gemini: Fake, val groq: Fake) {
    val audio: File = File.createTempFile("gemini_flow", ".m4a", File(app.cacheDir, "voice_notes").apply { mkdirs() })
      .apply { writeText("original") }
    val capture = Capture(audio)
    val local = NoLocal()
    val health = mutableListOf<HealthCode>()
    var dispatched = 0
    val vm = MainViewModel(app, capture, StandardTestDispatcher(scope.testScheduler), groq,
      hybridRouter = HybridPhoneRouter({ false }, DecisionClassifier { error("Decisions is not used here") }),
      learnedPhrases = emptyLearnedPhrasesForTest(), transcriptionBreaker = TranscriptionCircuitBreaker(),
      geminiTranscriber = gemini, geminiTranscriptionBreaker = TranscriptionCircuitBreaker()).also {
      it.localTranscriber = local
      it.network = { com.example.phone.NetworkAccess.VALIDATED }
      it.geminiTranscriptionConfigured = { true }
      it.transcriptionHealthObserver = { code -> health += code }
    }
    fun send(scope: TestScope) {
      vm.startFloatingListening { dispatched++ }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      scope.runCurrent(); vm.sendFloatingAudio { dispatched++ }; scope.advanceUntilIdle()
    }
    fun close() { vm.dismissFloatingAssistant(); audio.delete() }
  }

  @Test fun geminiFailingLetsGroqTranscribeTheSameRecordingAndTheOrderRunsOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val gemini = Fake { throw TranscriptionException("Gemini caído", false, HealthCode.PROVIDER_DOWN, ProviderHttp.FailureKind.SERVER) }
    val groq = Fake { "iniciá el cronómetro" }
    val run = Run(this, gemini, groq)
    try {
      run.send(this)
      assertEquals(listOf(run.audio), gemini.files)
      assertEquals("The same recording, once", listOf(run.audio), groq.files)
      assertEquals(0, run.local.calls)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertEquals("Gemini's failure, then the transcription that worked", listOf(HealthCode.PROVIDER_DOWN, HealthCode.VERIFIED), run.health)
      assertEquals(0, run.dispatched)
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_GROQ_AFTER_GEMINI])
      assertNotEquals(FloatingMode.AUDIO_READY, run.vm.floatingAssistant.value.mode)
    } finally { run.close(); resetMainForTest() }
  }

  @Test fun aDoubtfulGeminiAnswerKeepsTheAudioAndRunsNothing() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = Run(this, Fake { throw TranscriptionException.doubtful() }, Fake { error("Groq is never asked after silence") })
    try {
      run.send(this)
      assertTrue(run.groq.files.isEmpty())
      assertEquals(0, run.local.calls)
      assertEquals(0, run.dispatched)
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(FloatingMode.AUDIO_READY, run.vm.floatingAssistant.value.mode)
      assertEquals("original", run.audio.readText())
    } finally { run.close(); resetMainForTest() }
  }
}
