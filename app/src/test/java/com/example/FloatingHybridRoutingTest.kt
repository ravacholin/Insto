package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.data.emptyLearnedPhrasesForTest
import com.example.testsupport.awaitCachedPreferences

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.*
import com.example.phone.*
import com.example.speech.AudioTranscriber
import com.example.ui.*
import com.example.data.AssistantPreferencesRepository
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FloatingHybridRoutingTest {
  @Before fun attachCurrentFileProviderRoots() {
    // FileProvider caches roots by authority, while Robolectric gives each test a new cacheDir.
    org.robolectric.Robolectric.buildContentProvider(androidx.core.content.FileProvider::class.java).create()
  }

  @Test fun explicitSearchAudioLaunchesAndroidInsteadOfSendingTheOriginalToInstinct() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    com.example.testsupport.installNativeHandler(app, Intent.ACTION_VIEW, "https")
    try {
      for ((transcript, url) in listOf(
        "buscar rebord en YouTube" to "https://www.youtube.com/results?search_query=rebord",
        "buscar rebord en spotify" to "https://open.spotify.com/search/rebord")) {
        val file = File.createTempFile("search-original", ".m4a", app.cacheDir).apply { writeText("original audio") }
        var decisions = 0
        val capture = object : FloatingAudioCapture {
          override val snapshot get() = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
          override fun start() = Result.success(Unit)
          override fun finish() = RecordedAudio(file, "audio/mp4")
          override fun cancel() {}
        }
        val vm = MainViewModel(app, capture, UnconfinedTestDispatcher(testScheduler), AudioTranscriber { transcript },
          HybridPhoneRouter({ true }, DecisionClassifier {
            decisions++; SemanticDecision("general_query", .99, .99, .99, .99)
          }))
        try {
          vm.startFloatingListening { fail("Search must stay on Android") }
          runCurrent()
          vm.sendFloatingAudio { fail("Search audio must not be sent to Instinct") }
          advanceUntilIdle()
          val launched = shadowOf(app).nextStartedActivity
          assertNotNull(transcript, launched)
          assertEquals(Intent.ACTION_VIEW, launched.action)
          assertEquals(url, launched.dataString)
          assertEquals(0, decisions)
          assertNotNull(vm.consumePhoneActionCompletion())
          assertFalse(file.exists())
          assertNull(shadowOf(app).nextStartedActivity)
        } finally { vm.dismissFloatingAssistant(); file.delete() }
      }
    } finally { resetMainForTest() }
  }

  @Test fun semanticLocalActionWorksWithoutWhatsAppAndCompletesOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    var calls = 0
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      calls++; SemanticDecision("volume_down", .99, .99, .99, .99)
    }))
    try {
      vm.updateFloatingText("un poco menos de sonido")
      vm.sendFloatingText { fail("Native action") }
      runCurrent()
      assertEquals(1, calls)
      assertNotNull(vm.consumePhoneActionCompletion())
      assertNull(vm.consumePhoneActionCompletion())
      assertEquals("", vm.floatingAssistant.value.text)
      vm.sendFloatingText { fail("Already completed") }
      assertEquals(1, calls)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun recognizedParaphraseReachesReviewWithoutDecisionsOrInstinct() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    var extractions = 0
    val vm = MainViewModel(app,
      learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { error("Already recognized as a phone request") }),
      structuredExtractor = StructuredCommandExtractor { extractions++; listOf(PhoneCommand.Torch(true)) })
    try {
      vm.updateFloatingText("necesito la linterna ahora mismo")
      vm.sendFloatingText { fail("The request must stay in the phone workflow") }
      runCurrent()
      assertEquals(1, extractions)
      assertTrue(vm.floatingAssistant.value.needsConfirmation)
      assertTrue(vm.floatingAssistant.value.workflowLines.single().contains("linterna", ignoreCase = true))
      assertNull(vm.consumePhoneActionCompletion())
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun recognizedPhoneCommandExecutesWithoutWaitingForModelConfidence() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val disconnect = ConnectedAccessibility.start(app)
    val audio = app.getSystemService(android.media.AudioManager::class.java)
    audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 5, 0)
    val before = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
    var calls = 0
    val original = "¿Podés bajar el volumen, por favor?"
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { text ->
      calls++; assertEquals(original, text); SemanticDecision("volume_down", .60, .60, .99, .99)
    }))
    try {
      withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
      awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
      shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = "com.whatsapp"
        applicationInfo = ApplicationInfo().apply {packageName="com.whatsapp"}
      })
      var dispatched = 0
      vm.updateFloatingText(original); vm.sendFloatingText {dispatched++}; runCurrent()
      assertEquals(0, calls)
      assertEquals(0, dispatched)
      assertTrue(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) < before)
      assertNotNull(vm.consumePhoneActionCompletion())
      assertEquals("",vm.floatingAssistant.value.text)
      assertNull(vm.floatingAssistant.value.error)
      assertNull(shadowOf(app).nextStartedActivity)
    } finally {vm.dismissFloatingAssistant();disconnect();resetMainForTest()}
  }

  @Test fun recognizedExecutionFailureNeverFallsBackToInstinct() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    var calls=0
    val vm = MainViewModel(app,learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter=HybridPhoneRouter({true},DecisionClassifier {
      calls++; SemanticDecision("camera_photo",.99,.99,.99,.99)
    }))
    try {
      vm.updateFloatingText("abrí la cámara");vm.sendFloatingText {fail("Execution errors must stay local")}
      assertEquals(0,calls)
      assertNotNull(vm.floatingAssistant.value.error)
      assertEquals("abrí la cámara",vm.floatingAssistant.value.text)
      assertNull(vm.consumePhoneActionCompletion())
    } finally {vm.dismissFloatingAssistant();resetMainForTest()}
  }

  @Test fun editingFailedNativeRequestStillValidatesTheNewAppNameLocally() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app=ApplicationProvider.getApplicationContext<Application>()
    var calls=0
    val vm=MainViewModel(app,learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter=HybridPhoneRouter({true},DecisionClassifier {calls++;SemanticDecision("app_open",.99,.99,.99,.99)}))
    try {
      vm.updateFloatingText("abrí AplicacionInexistente");vm.sendFloatingText {fail("No dispatch")}
      assertEquals(0,calls)
      vm.updateFloatingText("abrí AplicacionInexistente!");vm.sendFloatingText {fail("No dispatch")}
      assertEquals(0,calls)
      assertNotNull(vm.floatingAssistant.value.error)
      assertEquals("abrí AplicacionInexistente!", vm.floatingAssistant.value.text)
      assertNull(shadowOf(app).nextStartedActivity)
    } finally {vm.dismissFloatingAssistant();resetMainForTest()}
  }

  @Test fun semanticQuerySharesTheOriginalAudioExactlyOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val directory = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val file = File.createTempFile("instinct_hybrid", ".m4a", directory).apply { writeText("original bytes") }
    val disconnect = ConnectedAccessibility.start(app)
    val transport = RecordingAgentTransport()
    val restoreTransport = transport.install()
    val capture = object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(file, "audio/mp4")
      override fun cancel() {}
    }
    var decisions = 0
    var dispatched = 0
    val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "ayudame a estudiar" },
      HybridPhoneRouter({ true }, DecisionClassifier { decisions++; SemanticDecision("general_query", .99, .99, .99, .99) }),
      learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
      awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
      shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = "com.whatsapp"
        applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
      })
      vm.startFloatingListening { dispatched++ }
      runCurrent()
      vm.sendFloatingAudio { dispatched++ }
      advanceUntilIdle()
      // Not a phone action: the panel asks first, then the user picks the original audio.
      assertEquals(0, dispatched)
      assertEquals("ayudame a estudiar", vm.floatingAssistant.value.instinctChoice)
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.AUDIO) { dispatched++ }
      advanceUntilIdle()
      assertEquals(1, decisions)
      assertEquals(1, dispatched)
      // The recording itself reached the agent, once: not the transcript.
      assertEquals(listOf("original bytes"), transport.files.map { it.content })
      assertEquals(emptyList<String>(), transport.texts)
      vm.sendFloatingAudio { dispatched++ }
      runCurrent()
      assertEquals(1, dispatched)
      assertEquals(1, transport.requests)
    } finally { vm.dismissFloatingAssistant(); disconnect(); restoreTransport(); file.delete(); resetMainForTest() }
  }

  @Test fun clarificationRepliesStayLocalEvenWithHybridEnabled() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    var calls = 0
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      calls++; SemanticDecision("alarm", .99, .99, .99, .99)
    }))
    try {
      vm.updateFloatingText("poné una alarma")
      vm.sendFloatingText { fail("No WhatsApp") }
      assertTrue(vm.floatingAssistant.value.status!!.contains("hora"))
      vm.updateFloatingText("a las siete de la mañana")
      vm.sendFloatingText { fail("No WhatsApp") }
      assertFalse(vm.floatingAssistant.value.status.orEmpty().contains("Gemini"))
      assertEquals(0, calls)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun textFailureRetainsDraftAndPauseCancelsWithoutDispatch() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).clearPinnedContact() }
    awaitCachedPreferences(app) { it.pinnedContact == null }
    var calls = 0
    var cancelled = false
    val hybrid = HybridPhoneRouter({ true }, DecisionClassifier {
      calls++
      if (calls == 1) throw DecisionException("Gemini alcanzó su cuota.")
      try { awaitCancellation() } finally { cancelled = true }
    })
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = hybrid)
    try {
      vm.updateFloatingText("iluminá acá")
      vm.sendFloatingText { fail("No dispatch") }
      runCurrent()
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertEquals("iluminá acá", vm.floatingAssistant.value.text)
      // Not an error on its own: the reason, and the choice to send the text to Instinct or edit it.
      assertNull(vm.floatingAssistant.value.error)
      assertEquals("Configurá tu clave de Groq. El pedido se conserva.", vm.floatingAssistant.value.instinctReason)
      assertEquals("iluminá acá", vm.floatingAssistant.value.instinctChoice)
      vm.sendFloatingText { fail("No dispatch") }
      runCurrent()
      assertEquals(FloatingMode.SENDING, vm.floatingAssistant.value.mode)
      vm.pauseFloatingAssistant()
      runCurrent()
      assertTrue(cancelled)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertEquals("iluminá acá", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun cancelledLateDecisionCannotOverwriteNewSession() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val answer = CompletableDeferred<Unit>()
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      withContext(NonCancellable) { answer.await() }
      SemanticDecision("general_query", .99, .99, .99, .99)
    }))
    try {
      vm.updateFloatingText("pedido desconocido")
      vm.sendFloatingText { fail("Stale decision") }
      runCurrent()
      assertTrue(vm.floatingAssistant.value.deciding)
      vm.updateFloatingText("nuevo borrador")
      answer.complete(Unit)
      runCurrent()
      assertEquals("nuevo borrador", vm.floatingAssistant.value.text)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertFalse(vm.floatingAssistant.value.deciding)
      assertNull(vm.consumePhoneActionCompletion())
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun audioRetryReusesOriginalRecordingAndTranscript() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val file = File.createTempFile("hybrid-original", ".m4a", app.cacheDir).apply { writeText("original audio") }
    var transcripts = 0
    var calls = 0
    var groqCalls = 0
    val capture = object : FloatingAudioCapture {
      override val snapshot get() = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(file, "audio/mp4")
      override fun cancel() {}
    }
    val vm = MainViewModel(app, capture, UnconfinedTestDispatcher(testScheduler),
      AudioTranscriber { transcripts++; "pedido desconocido" },
      HybridPhoneRouter({ true }, DecisionClassifier { calls++; throw DecisionException("Error de conexión") }),
      groqFallback = StructuredCommandExtractor { groqCalls++; throw DecisionException("Groq sin conexión") },
      learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      vm.startFloatingListening { fail("No dispatch") }
      runCurrent()
      vm.sendFloatingAudio { fail("No dispatch") }
      runCurrent()
      assertEquals(FloatingMode.AUDIO_READY, vm.floatingAssistant.value.mode)
      vm.sendFloatingAudio { fail("No dispatch") }
      runCurrent()
      assertEquals(1, transcripts)
      assertEquals(2, calls)
      assertEquals(2, groqCalls)
      assertEquals("pedido desconocido", vm.floatingAssistant.value.transcript)
      assertEquals("original audio", file.readText())
      // The transcript, the reason and the choice: transcript, original audio or edit.
      val state = vm.floatingAssistant.value
      assertNull(state.error)
      assertNotNull(state.instinctReason)
      assertEquals("pedido desconocido", state.instinctChoice)
      assertTrue(state.instinctHasAudio)
    } finally { vm.dismissFloatingAssistant(); file.delete(); resetMainForTest() }
  }
}
