package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.media.AudioManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.GeminiCoordinator
import com.example.phone.HealthCode
import com.example.phone.HybridPhoneRouter
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.LocalIntentRegistry
import com.example.phone.ProviderHttp
import com.example.phone.SemanticDecision
import com.example.speech.AudioTranscriber
import com.example.speech.LocalTranscriber
import com.example.speech.LocalTranscription
import com.example.speech.TranscriptionCircuitBreaker
import com.example.speech.TranscriptionException
import com.example.speech.WordConfidence
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.awaitCachedPreferences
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

/** «Transcripción de respaldo» through the panel: the same pipeline, nothing remote without Internet, confirmations. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LocalTranscriptionFallbackFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val stopwatch = "com.android.deskclock.action.START_STOPWATCH"

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
  }

  private class Local(val text: String, val confidence: WordConfidence) : LocalTranscriber {
    var calls = 0
    override fun isReady() = true
    override suspend fun transcribe(file: File): LocalTranscription { calls++; return LocalTranscription(text, confidence) }
  }

  private var disconnect: () -> Unit = {}

  @Before fun prepare() {
    com.example.assist.AutoSendCoordinator.disarm()
    com.example.testsupport.installGoogleClock(app, listOf(stopwatch))
    val authority = "${app.packageName}.fileprovider"
    val provider = checkNotNull(app.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA))
    // The sandbox keeps AndroidX statics across methods, while Robolectric changes the app's cache directory.
    // Attaching the provider for this Application clears just this authority's stale path strategy.
    FileProvider().attachInfo(app, provider)
    runBlocking {
      val preferences = AssistantPreferencesRepository(app)
      preferences.savePinnedContact("Instinct", "+447700900123")
      preferences.setLocalTranscriptionFallbackEnabled(true)
    }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" && it.localTranscriptionFallbackEnabled }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    disconnect = ConnectedAccessibility.start(app)
    LocalCounters.drain()
  }

  @After fun clear() {
    // A send of one test is still armed when the next one starts; other flow tests disarm it the same way.
    com.example.assist.AutoSendCoordinator.disarm()
    runBlocking { AssistantPreferencesRepository(app).setLocalTranscriptionFallbackEnabled(true) }
    LocalCounters.drain()
    disconnect()
  }

  private inner class Run(scope: TestScope, val remote: AudioTranscriber, val local: Local, online: Boolean,
    router: HybridPhoneRouter = HybridPhoneRouter({ false }, DecisionClassifier { error("Decisions is not used here") })) {
    val dir = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val audio: File = File.createTempFile("instinct_fallback", ".m4a", dir).apply { writeText("original") }
    val capture = Capture(audio)
    val health = mutableListOf<HealthCode>()
    var dispatched = false
    val vm = MainViewModel(app, capture, StandardTestDispatcher(scope.testScheduler), remote, hybridRouter = router,
      learnedPhrases = emptyLearnedPhrasesForTest(), transcriptionBreaker = TranscriptionCircuitBreaker()).also {
      it.localTranscriber = local
      it.network = { if (online) com.example.phone.NetworkAccess.VALIDATED else com.example.phone.NetworkAccess.NONE }
      it.transcriptionHealthObserver = { code -> health += code }
    }
    fun send(scope: TestScope) {
      vm.startFloatingListening { dispatched = true }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      scope.runCurrent(); vm.sendFloatingAudio { dispatched = true }; scope.advanceUntilIdle()
    }
    fun close() { vm.dismissFloatingAssistant(); audio.delete() }
  }

  private val sure = WordConfidence.of(listOf(0.97, 0.95, 0.96))
  private var groqCalls = 0
  private val groqUnreachable = AudioTranscriber { groqCalls++; throw TranscriptionException("No se pudo transcribir.", false,
    HealthCode.NETWORK, ProviderHttp.FailureKind.NETWORK) }

  @Test fun withoutInternetALocalCommandRunsWithoutGroqOrWhatsApp() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = Run(this, groqUnreachable, Local("iniciá el cronómetro", sure), online = false)
    try {
      run.send(this)
      assertEquals("Groq is not even called", 0, groqCalls)
      assertEquals(1, run.local.calls)
      // 1.51.0: the stopwatch is Insto's own, so nothing opens and it is already running.
      assertNull(shadowOf(app).nextStartedActivity)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertFalse(run.dispatched)
      assertTrue("No provider failure to report", run.health.isEmpty())
      val counts = LocalCounters.peek()
      assertEquals(1L, counts[LocalCounters.Key.TRANSCRIPTION_LOCAL])
      assertEquals(1L, counts[LocalCounters.Key.FALLBACK_OFFLINE])
      assertEquals(1L, counts[LocalCounters.Key.LOCAL_RESOLVED])
    } finally { run.close(); resetMainForTest() }
  }

  @Test fun withoutInternetARequestThePhoneCannotResolveKeepsTheAudioAndSendsNothing() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val run = Run(this, groqUnreachable, Local("contame un chiste sobre gatos", sure), online = false)
    try {
      run.send(this)
      assertFalse("WhatsApp would only queue it", run.dispatched)
      assertNull(shadowOf(app).nextStartedActivity)
      val state = run.vm.floatingAssistant.value
      assertEquals(FloatingMode.AUDIO_READY, state.mode)
      assertEquals(GeminiCoordinator.OFFLINE_MESSAGE, state.error)
      assertEquals("original", run.audio.readText())
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.LOCAL_NEEDS_INTERNET])
    } finally { run.close(); resetMainForTest() }
  }

  @Test fun withInternetAndGroqWhisperDownTheRemoteInterpretationStillWorks() = runTest {
    // Without a contact the hand-off to Instinct stops with its usual message: proof that it was reached, without a
    // second real WhatsApp share in this class (FileProvider caches the first test's storage root).
    runBlocking { AssistantPreferencesRepository(app).clearPinnedContact() }
    awaitCachedPreferences(app) { it.pinnedContact == null }
    setMainForTest(StandardTestDispatcher(testScheduler))
    var classified = 0
    val router = HybridPhoneRouter({ true }, DecisionClassifier { text ->
      classified++
      val candidate = (PhoneCommandParser().parse(text) as? PhoneRoute.Local)?.command
      SemanticDecision(if (candidate == null) "general_query" else LocalIntentRegistry.default.definitions.first { it.accepts(candidate) }.id,
        .99, .99, .99, .99)
    })
    val run = Run(this, groqUnreachable, Local("ponete en modo concentración", sure), online = true, router = router)
    try {
      run.send(this)
      assertEquals(1, groqCalls)
      assertEquals("Decisions is still asked", 1, classified)
      assertEquals("Groq's failure still counts", listOf(HealthCode.NETWORK), run.health)
      // With Internet the request goes on to the agent as today, never as offline: the panel asks first, and sending the
      // audio stops here because Slack is not configured (1.67.0).
      assertEquals("ponete en modo concentración", run.vm.floatingAssistant.value.instinctChoice)
      run.vm.chooseInstinctSend(MainViewModel.InstinctChoice.AUDIO) { run.dispatched = true }; advanceUntilIdle()
      assertEquals(com.example.phone.AgentDelivery.NOT_CONFIGURED, run.vm.floatingAssistant.value.error)
      assertNull(LocalCounters.peek()[LocalCounters.Key.LOCAL_NEEDS_INTERNET])
    } finally { run.close(); resetMainForTest() }
  }

  @Test fun anUncertainParameterShowsTheTextAsksAndRunsOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val audioManager = app.getSystemService(AudioManager::class.java)
    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0)
    val run = Run(this, groqUnreachable, Local("poné el volumen al 80", WordConfidence.of(listOf(0.95, 0.9, 0.93, 0.3))), online = false)
    try {
      run.send(this)
      val asked = run.vm.floatingAssistant.value
      assertTrue(asked.needsConfirmation)
      assertTrue(asked.status.orEmpty(), asked.status.orEmpty().contains("«poné el volumen al 80»"))
      assertEquals("Nothing ran yet", 1, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
      assertEquals("Kept to retry", "original", run.audio.readText())
      run.vm.confirmFloatingAction(true); advanceUntilIdle()
      val changed = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
      assertNotEquals(1, changed)
      run.vm.confirmFloatingAction(true); advanceUntilIdle()
      assertEquals(changed, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.LOCAL_CONFIRMATION])
      assertEquals("Executed exactly once", 1L, LocalCounters.peek()[LocalCounters.Key.LOCAL_EXECUTED])
    } finally { run.close(); resetMainForTest() }
  }

  @Test fun withTheSwitchOffEverythingIsAsBefore() = runTest {
    runBlocking { AssistantPreferencesRepository(app).setLocalTranscriptionFallbackEnabled(false) }
    awaitCachedPreferences(app) { !it.localTranscriptionFallbackEnabled }
    setMainForTest(StandardTestDispatcher(testScheduler))
    // 1.67.0: the agent is reached through AgentTransport (Slack); a fake one records what would go out.
    val files = mutableListOf<String>()
    val saved = com.example.phone.AgentTransport.current
    com.example.phone.AgentTransport.current = object : com.example.phone.AgentTransport {
      override fun configured(context: android.content.Context) = true
      override suspend fun send(context: android.content.Context, text: String) = com.example.phone.AgentDelivery.Sent("Dot")
      override suspend fun sendFile(context: android.content.Context, file: java.io.File, name: String, mimeType: String, comment: String?):
        com.example.phone.AgentDelivery { files += mimeType; return com.example.phone.AgentDelivery.Sent("Dot") }
      override fun openChat(context: android.content.Context, prepared: String?) = false
    }
    val run = Run(this, groqUnreachable, Local("iniciá el cronómetro", sure), online = false)
    try {
      run.send(this)
      assertEquals(1, groqCalls)
      assertEquals(0, run.local.calls)
      assertEquals(listOf(HealthCode.NETWORK), run.health)
      assertTrue("As before, the audio goes to the agent: ${run.vm.floatingAssistant.value.error}", run.dispatched)
      assertEquals(1, files.count { it.startsWith("audio/") })
    } finally { com.example.phone.AgentTransport.current = saved; run.close(); resetMainForTest() }
  }
}
