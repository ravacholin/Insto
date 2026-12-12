package com.example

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
import com.example.phone.DecisionClassifier
import com.example.phone.HybridPhoneRouter
import com.example.phone.LocalCounters
import com.example.phone.SemanticDecision
import com.example.speech.AudioTranscriber
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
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

/**
 * The Instinct choice appears without waiting for Gemini (Decisions takes 3 s here, within its 4 s limit): a touch cancels Gemini and
 * sends as before; a query leaves the card; a phone action is offered beside the buttons, never runs by itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EarlyInstinctChoiceFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
  }

  @Before fun configureInstinct() {
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    LocalCounters.drain()
  }

  private var disconnect: () -> Unit = {}
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}
  @Before fun connectAccessibility() { disconnect = ConnectedAccessibility.start(app); restoreTransport = transport.install() }
  @After fun clear() { LocalCounters.drain(); disconnect(); restoreTransport() }

  private class Run(val vm: MainViewModel, val audio: File, val dispatched: () -> Boolean, val decisionsCancelled: () -> Boolean)

  /** Records «¿Cómo abro Spotify?» (a question, not a local order) with Decisions answering [choice] after 3 s. */
  private fun TestScope.record(choice: String): Run {
    val dir = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val audio = File.createTempFile("early-instinct", ".m4a", dir).apply { writeText("original") }
    val capture = Capture(audio)
    var cancelled = false
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      try { delay(3_000) } catch (e: CancellationException) { cancelled = true; throw e }
      SemanticDecision(choice, .99, .99, .99, .99)
    })
    val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "¿Cómo abro Spotify?" },
      hybridRouter = router, learnedPhrases = emptyLearnedPhrasesForTest(),
      structuredExtractor = com.example.phone.StructuredCommandExtractor { listOf(com.example.phone.PhoneCommand.OpenApp("Spotify", null)) })
    vm.networkAvailable = { true }
    var dispatched = false
    vm.startFloatingListening { dispatched = true }
    capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
    runCurrent(); vm.sendFloatingAudio { dispatched = true }
    // The transcript is ready long before Decisions answers.
    advanceTimeBy(1_000); runCurrent()
    return Run(vm, audio, { dispatched }, { cancelled })
  }

  @Test fun theChoiceShowsBeforeGeminiAndATouchCancelsItAndSends() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = record("app_open")
    try {
      val shown = run.vm.floatingAssistant.value
      assertEquals("¿Cómo abro Spotify?", shown.instinctChoice)
      assertTrue("The card says Gemini is still checking", shown.instinctChecking)
      assertEquals(FloatingMode.AUDIO_READY, shown.mode)
      run.vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { }
      advanceUntilIdle()
      assertTrue(run.decisionsCancelled())
      // The transcript goes to the agent as a text request, once, and the audio stays on the phone.
      assertEquals(listOf("¿Cómo abro Spotify?"), transport.texts)
      assertEquals(0, transport.files.size)
      val state = run.vm.floatingAssistant.value
      assertFalse(state.instinctChecking)
      assertFalse("Gemini's late plan never turns into a confirmation", state.needsConfirmation)
      assertTrue(state.workflowLines.isEmpty())
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.EARLY_INSTINCT_SHOWN])
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.EARLY_INSTINCT_SENT])
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun aQueryFromGeminiLeavesTheCardAsItIs() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = record("instinct")
    try {
      advanceUntilIdle()
      val state = run.vm.floatingAssistant.value
      assertEquals("¿Cómo abro Spotify?", state.instinctChoice)
      assertFalse(state.instinctChecking)
      // The status does not change under the buttons: the reserved slot says it is not a phone action.
      assertEquals("¿Envío a Instinct este texto o el audio original?", state.status)
      assertTrue(state.instinctEarly)
      assertNull(state.instinctLocalAction)
      assertFalse(run.dispatched())
      assertEquals("The audio stays for «Enviar audio»", "original", run.audio.readText())
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun aPhoneActionFromGeminiIsOfferedBesideTheButtonsAndRunsNothing() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = record("app_open")
    try {
      advanceUntilIdle()
      val state = run.vm.floatingAssistant.value
      assertEquals("The Instinct buttons stay", "¿Cómo abro Spotify?", state.instinctChoice)
      assertFalse(state.instinctChecking)
      assertTrue("Offered in the reserved slot", state.instinctLocalAction != null && state.instinctEarly)
      assertFalse("No new confirmation replaces the card", state.needsConfirmation)
      assertTrue(state.workflowLines.isEmpty())
      assertFalse(run.dispatched())
      assertNull("Nothing was sent or started", shadowOf(app).nextStartedActivity)
      assertEquals("Nothing reached the agent", 0, transport.requests)
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun closingThePanelCancelsGemini() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = record("app_open")
    try {
      run.vm.dismissFloatingAssistant()
      advanceUntilIdle()
      assertTrue(run.decisionsCancelled())
      assertNull(LocalCounters.peek()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
    } finally { run.audio.delete(); resetMainForTest() }
  }
}
