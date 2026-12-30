package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import android.content.Context
import com.example.phone.AgentDelivery
import com.example.phone.AgentTransport
import com.example.phone.HealthCode
import com.example.phone.LocalCounters
import com.example.speech.AudioTranscriber
import com.example.speech.TranscriptionException
import com.example.testsupport.ConnectedAccessibility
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

/** Part B: a low-confidence transcription keeps the audio and never becomes a message to Instinct. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DoubtfulTranscriptionFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
  }

  @Before fun configureInstinct() {
    com.example.testsupport.installGoogleClock(app, listOf("com.android.deskclock.action.START_STOPWATCH"))
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    LocalCounters.drain()
  }

  /** Since 1.67.0 the agent is reached through [AgentTransport] (Slack), not a WhatsApp share: a fake one counts it. */
  private class FakeTransport : AgentTransport {
    val texts = mutableListOf<String>()
    val files = mutableListOf<String>()
    override fun configured(context: Context) = true
    override suspend fun send(context: Context, text: String): AgentDelivery { texts += text; return AgentDelivery.Sent("Dot") }
    override suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?): AgentDelivery {
      files += mimeType; return AgentDelivery.Sent("Dot")
    }
    override fun openChat(context: Context, prepared: String?) = false
  }

  private val transport = FakeTransport()
  private var savedTransport: AgentTransport = AgentTransport.current
  private var disconnect: () -> Unit = {}
  @Before fun connectAccessibility() {
    disconnect = ConnectedAccessibility.start(app)
    savedTransport = AgentTransport.current
    AgentTransport.current = transport
  }
  @After fun clear() { AgentTransport.current = savedTransport; LocalCounters.drain(); disconnect() }

  private class Run(val vm: MainViewModel, val audio: File, val dispatched: Boolean, val fallbacks: Int, val health: List<HealthCode>)

  private fun TestScope.send(transcriber: AudioTranscriber, local: String? = null): Run {
    // In voice_notes, the FileProvider's folder, so an ordinary failure can really hand the audio to WhatsApp.
    val dir = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val audio = File.createTempFile("instinct_doubtful", ".m4a", dir).apply { writeText("original") }
    val capture = Capture(audio)
    val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), transcriber,
      hybridRouter = localActionDecisions(), learnedPhrases = emptyLearnedPhrasesForTest())
    var fallbacks = 0
    val health = mutableListOf<HealthCode>()
    vm.network = { com.example.phone.NetworkAccess.VALIDATED }
    vm.localTranscriber = object : com.example.speech.LocalTranscriber {
      override fun isReady() = true
      override suspend fun transcribe(file: File): com.example.speech.LocalTranscription {
        fallbacks++
        return com.example.speech.LocalTranscription(local ?: throw com.example.speech.LocalTranscriptionException.noSpeech(),
          com.example.speech.WordConfidence.of(listOf(0.95)))
      }
    }
    vm.transcriptionHealthObserver = { health += it }
    var dispatched = false
    vm.startFloatingListening { dispatched = true }
    capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
    runCurrent(); vm.sendFloatingAudio { dispatched = true }; advanceUntilIdle()
    return Run(vm, audio, dispatched, fallbacks, health)
  }

  @Test fun aDoubtfulTranscriptionKeepsTheAudioAndSendsNothing() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { throw TranscriptionException.doubtful() }, local = "algo que Vosk creyó oír")
    try {
      assertFalse("Noise never becomes a turn of the agent", run.dispatched)
      assertNull(shadowOf(app).nextStartedActivity)
      assertTrue("Nothing reaches the agent", transport.files.isEmpty() && transport.texts.isEmpty())
      assertEquals("The local fallback is not tried", 0, run.fallbacks)
      assertEquals("Groq answered well: success for the Centro de salud", listOf(HealthCode.VERIFIED), run.health)
      val state = run.vm.floatingAssistant.value
      assertEquals(FloatingMode.AUDIO_READY, state.mode)
      assertTrue(state.error.orEmpty(), state.error.orEmpty().startsWith("No te entendí bien. Probá de nuevo o "))
      assertFalse(state.needsGroqKey)
      assertEquals("original", run.audio.readText())
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_DOUBTFUL])
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  /**
   * With Internet, Groq failing and the local recognizer finding nothing, the original audio goes to the agent as
   * before: since 1.67.0 through [AgentTransport.sendFile] (Slack), once, never as text.
   */
  @Test fun anOrdinaryFailureStillTriesTheFallbackAndSendsTheAudioAsBefore() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { throw TranscriptionException("No se pudo transcribir.") })
    try {
      assertEquals(1, run.fallbacks)
      assertEquals(listOf(HealthCode.INTERPRETATION), run.health)
      assertTrue("Unchanged: the original audio goes to the agent", run.dispatched)
      assertEquals(listOf("audio/mp4"), transport.files)
      assertTrue(transport.texts.isEmpty())
      assertNull(LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_DOUBTFUL])
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun aSoundTranscriptionTakesTheSamePathAsBefore() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { "iniciá el cronómetro" })
    try {
      assertEquals(0, run.fallbacks)
      assertEquals(listOf(HealthCode.VERIFIED), run.health)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertNull(run.vm.floatingAssistant.value.error)
      assertNull(LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_DOUBTFUL])
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }
}
