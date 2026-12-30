package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.AgentDelivery
import com.example.phone.AgentDeliveryRace
import com.example.phone.AgentTransport
import com.example.phone.DecisionClassifier
import com.example.phone.DotOutbox
import com.example.phone.HybridPhoneRouter
import com.example.phone.LocalCounters
import com.example.phone.SemanticDecision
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

/**
 * 1.69.0: a voice request for the agent goes as its transcript, not as the recording (cases A–D of the release). The
 * agent's transport is a fake that records what would go out to Slack.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VoiceToAgentFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var cancels = 0
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() { cancels++ }
  }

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

  @Before fun prepare() {
    com.example.testsupport.installGoogleClock(app, listOf("com.android.deskclock.action.START_STOPWATCH"))
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    LocalCounters.drain()
    disconnect = ConnectedAccessibility.start(app)
    savedTransport = AgentTransport.current
    AgentTransport.current = transport
  }

  @After fun clear() {
    AgentTransport.current = savedTransport
    LocalCounters.drain()
    disconnect()
  }

  private class Run(val vm: MainViewModel, val audio: File, val dispatched: () -> Boolean)

  private fun TestScope.send(transcriber: AudioTranscriber, router: HybridPhoneRouter = localActionDecisions()): Run {
    val dir = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val audio = File.createTempFile("voice_to_agent", ".m4a", dir).apply { writeText("original") }
    val capture = Capture(audio)
    val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), transcriber,
      hybridRouter = router, learnedPhrases = emptyLearnedPhrasesForTest())
    vm.network = { com.example.phone.NetworkAccess.VALIDATED }
    vm.localTranscriber = object : com.example.speech.LocalTranscriber {
      override fun isReady() = true
      override suspend fun transcribe(file: File): com.example.speech.LocalTranscription =
        throw com.example.speech.LocalTranscriptionException.noSpeech()
    }
    var dispatched = false
    vm.startFloatingListening { dispatched = true }
    capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
    runCurrent(); vm.sendFloatingAudio { dispatched = true }; advanceUntilIdle()
    return Run(vm, audio, { dispatched })
  }

  /** «Not a phone action»: the card asks before anything reaches the agent. */
  private fun notAPhoneAction() = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("general_query", .99, .99, .99, .99) })

  @Test fun caseA_theKeywordSendsTheLiveTextAndNeverTheAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { "fidelo, buscame vuelos a Madrid" })
    try {
      assertEquals(listOf("fidelo, buscame vuelos a Madrid"), transport.texts)
      assertTrue("The recording is never uploaded", transport.files.isEmpty())
      assertTrue(run.dispatched())
      assertNull(run.vm.floatingAssistant.value.instinctChoice)
      assertFalse("Delivered: the recording goes", run.audio.exists())
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun anAgentKeywordInAVoiceProhibitionDoesNotSendTextOrAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { "Fidelo, no me molestes" })
    try {
      assertTrue(transport.texts.isEmpty() && transport.files.isEmpty())
      assertFalse(run.dispatched())
      assertNull(run.vm.floatingAssistant.value.instinctChoice)
      assertEquals(com.example.phone.RequestSafetyPolicy.PROHIBITED, run.vm.floatingAssistant.value.error)
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun closingTheAgentPanelKeepsTheSavedDeliveryWithoutStoppingTheNextCapture() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val outbox = File.createTempFile("outbox_session", ".txt", app.cacheDir)
    val release = CompletableDeferred<Unit>()
    val deliveryScope = backgroundScope
    var attempts = 0
    var acknowledgements = 0
    var callbacks = 0
    AgentTransport.current = object : AgentTransport by transport {
      override suspend fun send(context: Context, text: String): AgentDelivery = withContext(NonCancellable) {
        // Even a late result from a transport that ignores cancellation must stay outside the next request.
        AgentDeliveryRace.run("Dot", deliveryScope, 8_000,
          store = { outbox.writeText(text); "saved" },
          attempt = { attempts++; release.await(); DotOutbox.Attempt.Sent },
          drop = { fail("A delivered item must not be dropped") }, sent = { acknowledgements++ })
      }
    }
    val capture = Capture(outbox)
    val vm = MainViewModel(app, capture, dispatcher, learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      vm.updateFloatingText("Primer pedido")
      vm.openFloatingInstinct { callbacks++ }
      runCurrent()
      assertEquals("Primer pedido", outbox.readText())
      assertEquals(1, attempts)
      vm.dismissFloatingAssistant()
      vm.startFloatingListening { fail("The second capture was never sent") }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1_000)
      runCurrent()
      val cancelsBeforeReply = capture.cancels
      release.complete(Unit)
      runCurrent()
      assertEquals(1, acknowledgements)
      assertEquals(1, attempts)
      assertEquals(0, callbacks)
      assertEquals(FloatingMode.RECORDING, vm.floatingAssistant.value.mode)
      assertEquals(cancelsBeforeReply, capture.cancels)
      assertEquals("Primer pedido", outbox.readText())
    } finally { release.complete(Unit); vm.dismissFloatingAssistant(); outbox.delete(); resetMainForTest() }
  }

  @Test fun theAgentButtonFinishesTheRequestWhenInicioStaysOpen() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val vm = MainViewModel(app, audioDispatcher = dispatcher, learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      vm.updateFloatingText("Texto para el agente")
      vm.openFloatingInstinct {}
      runCurrent()
      assertEquals(listOf("Texto para el agente"), transport.texts)
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertEquals("", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun caseB_theCardSendsTheTextOrTheAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val text = send(AudioTranscriber { "¿Cómo abro Spotify?" }, notAPhoneAction())
    try {
      assertEquals("¿Cómo abro Spotify?", text.vm.floatingAssistant.value.instinctChoice)
      assertTrue(transport.texts.isEmpty() && transport.files.isEmpty())
      text.vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { }
      advanceUntilIdle()
      assertEquals(listOf("¿Cómo abro Spotify?"), transport.texts)
      assertTrue(transport.files.isEmpty())
    } finally { text.vm.dismissFloatingAssistant(); text.audio.delete() }
    transport.texts.clear()
    val audio = send(AudioTranscriber { "¿Cómo abro Spotify?" }, notAPhoneAction())
    try {
      audio.vm.chooseInstinctSend(MainViewModel.InstinctChoice.AUDIO) { }
      advanceUntilIdle()
      assertTrue(transport.texts.isEmpty())
      assertEquals(listOf("audio/mp4"), transport.files)
    } finally { audio.vm.dismissFloatingAssistant(); audio.audio.delete(); resetMainForTest() }
  }

  @Test fun caseC_everyEngineFailingSendsTheAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { throw TranscriptionException("No se pudo transcribir.") })
    try {
      assertTrue(transport.texts.isEmpty())
      assertEquals(listOf("audio/mp4"), transport.files)
      assertTrue(run.dispatched())
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }

  @Test fun caseD_aDoubtfulTranscriptionSendsNothingAndKeepsTheAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = send(AudioTranscriber { throw TranscriptionException.doubtful() })
    try {
      assertTrue(transport.texts.isEmpty())
      assertTrue(transport.files.isEmpty())
      assertFalse(run.dispatched())
      assertEquals(FloatingMode.AUDIO_READY, run.vm.floatingAssistant.value.mode)
      assertEquals("original", run.audio.readText())
    } finally { run.vm.dismissFloatingAssistant(); run.audio.delete(); resetMainForTest() }
  }
}
