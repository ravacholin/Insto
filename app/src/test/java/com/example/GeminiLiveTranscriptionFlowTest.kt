package com.example

import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.PcmTap
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.HybridPhoneRouter
import com.example.phone.LocalCounters
import com.example.speech.AudioTranscriber
import com.example.speech.GeminiLiveTranscriber
import com.example.speech.LiveSocket
import com.example.speech.LiveSocketFactory
import com.example.speech.LiveSocketListener
import com.example.speech.LocalTranscriber
import com.example.speech.LocalTranscription
import com.example.speech.TranscriptionCircuitBreaker
import com.example.speech.WordConfidence
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Gemini Transcribe Live 1 through the panel: partial texts shown while speaking and never run, one final per
 * utterance and one execution, and a lost connection that hands the same recording to Gemini Transcribe 1. Advisory
 * tier (Robolectric); the protocol, the session and the controller are GeminiLiveTranscriberTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiLiveTranscriptionFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val stopwatch = "com.android.deskclock.action.START_STOPWATCH"

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var tap: PcmTap? = null
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
    override fun setPcmTap(tap: PcmTap?) { this.tap = tap }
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

  private class Sockets : LiveSocketFactory {
    lateinit var listener: LiveSocketListener
    val sent = mutableListOf<String>()
    override fun open(url: String, listener: LiveSocketListener): LiveSocket {
      this.listener = listener
      return object : LiveSocket {
        override fun send(text: String): Boolean { sent += text; return true }
        override fun queueSize() = 0L
        override fun close(code: Int, reason: String?) {}
        override fun cancel() {}
      }
    }
    fun server(json: String) = listener.onMessage(json)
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

  private inner class Run(scope: TestScope) {
    val audio: File = File.createTempFile("live_flow", ".m4a", File(app.cacheDir, "voice_notes").apply { mkdirs() })
      .apply { writeText("original") }
    val capture = Capture(audio)
    val gemini = Fake { "iniciá el cronómetro" }
    val groq = Fake { error("Groq is not needed here") }
    val local = NoLocal()
    val sockets = Sockets()
    var dispatched = 0
    val vm = MainViewModel(app, capture, StandardTestDispatcher(scope.testScheduler), groq,
      hybridRouter = HybridPhoneRouter({ false }, DecisionClassifier { error("Decisions is not used here") }),
      learnedPhrases = emptyLearnedPhrasesForTest(), transcriptionBreaker = TranscriptionCircuitBreaker(),
      geminiTranscriber = gemini, geminiTranscriptionBreaker = TranscriptionCircuitBreaker(),
      liveTranscriber = GeminiLiveTranscriber(key = { "clave" }, breaker = TranscriptionCircuitBreaker(),
        shared = TranscriptionCircuitBreaker(), sockets = sockets, clock = { scope.testScheduler.currentTime },
        dispatcher = StandardTestDispatcher(scope.testScheduler)),
    ).also {
      it.localTranscriber = local
      it.network = { com.example.phone.NetworkAccess.VALIDATED }
      it.geminiTranscriptionConfigured = { true }
    }

    /** Listening starts, Live connects and the person says the order (Live hears it provisionally). */
    fun speak(scope: TestScope) {
      vm.startFloatingListening { dispatched++ }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      scope.runCurrent()
      sockets.listener.onOpen()
      sockets.server("""{"setupComplete":{}}""")
      val tap = checkNotNull(capture.tap) { "Live streams the capture" }
      repeat(20) { tap.onFrame(ShortArray(320) { 1 }) }
      scope.runCurrent()
      sockets.server("""{"serverContent":{"interimInputTranscription":{"text":"iniciá el cronómetro"}}}""")
      scope.runCurrent()
      tap.onEnd(complete = true)
      scope.runCurrent()
    }
    fun close() { vm.dismissFloatingAssistant(); audio.delete() }
  }

  @Test fun partialsAreShownNeverRunAndTheSingleFinalRunsTheOrderOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = Run(this)
    try {
      run.speak(this)
      // While speaking: shown as provisional, nothing runs.
      assertEquals("iniciá el cronómetro", run.vm.floatingAssistant.value.liveTranscript?.text)
      assertTrue(run.vm.floatingAssistant.value.liveTranscript!!.provisional)
      assertFalse(com.example.clock.LocalClockController.stopwatch(app).running)
      assertTrue(run.sockets.sent.any { it == """{"realtimeInput":{"activityEnd":{}}}""" })
      run.vm.sendFloatingAudio { run.dispatched++ }
      runCurrent()
      run.sockets.server("""{"serverContent":{"inputTranscription":{"text":"Iniciá el cronómetro."}}}""")
      run.sockets.server("""{"serverContent":{"turnComplete":true}}""")
      // A duplicated final and turn after the end change nothing.
      run.sockets.server("""{"serverContent":{"inputTranscription":{"text":"Iniciá el cronómetro."}}}""")
      run.sockets.server("""{"serverContent":{"turnComplete":true}}""")
      // Bounded: the panel keeps periodic work (listening, follow-ups) that never goes idle on its own.
      advanceTimeBy(10_000); runCurrent()
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertEquals("Iniciá el cronómetro.", run.vm.floatingAssistant.value.transcript)
      assertNull(run.vm.floatingAssistant.value.liveTranscript)
      assertTrue("No file transcription while Live answered", run.gemini.files.isEmpty() && run.groq.files.isEmpty())
      assertEquals(0, run.local.calls)
      assertEquals(0, run.dispatched)
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_LIVE])
      assertNotNull(JSONObject(run.sockets.sent.first()).optJSONObject("setup"))
    } finally { run.close(); resetMainForTest() }
  }

  @Test fun aLostConnectionHandsTheSameRecordingToTranscribeOneOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = Run(this)
    try {
      run.speak(this)
      run.sockets.listener.onFailure(java.io.IOException("reset"), null, null)
      runCurrent()
      assertNull(run.vm.floatingAssistant.value.liveTranscript)
      run.vm.sendFloatingAudio { run.dispatched++ }
      // Bounded: the panel keeps periodic work (listening, follow-ups) that never goes idle on its own.
      advanceTimeBy(10_000); runCurrent()
      assertEquals("The same recording, once", listOf(run.audio), run.gemini.files)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertEquals(0, run.local.calls)
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_LIVE_FALLBACK])
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_LIVE_DISCONNECT])
    } finally { run.close(); resetMainForTest() }
  }
}
