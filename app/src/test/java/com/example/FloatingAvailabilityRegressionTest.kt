package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.data.emptyLearnedPhrasesForTest
import com.example.testsupport.awaitCachedPreferences

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.audio.*
import com.example.data.AssistantPreferencesRepository
import com.example.phone.*
import com.example.speech.AudioTranscriber
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.ui.MainViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FloatingAvailabilityRegressionTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}

  @Before fun attachProvider() {
    Robolectric.buildContentProvider(FileProvider::class.java).create()
    restoreTransport = transport.install()
  }

  @After fun restore() { restoreTransport() }

  @Test fun abrirSpotifyLaunchesTheInstalledAppWithoutWaitingForGemini() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val info = ActivityInfo().apply {
      packageName = "com.spotify.music"; name = "com.spotify.music.Main"; exported = true; enabled = true
      nonLocalizedLabel = "Spotify"
      applicationInfo = ApplicationInfo().apply { packageName = "com.spotify.music"; enabled = true; nonLocalizedLabel = "Spotify" }
    }
    val pm = shadowOf(app.packageManager)
    pm.installPackage(PackageInfo().apply { packageName = info.packageName; applicationInfo = info.applicationInfo })
    pm.addOrUpdateActivity(info)
    pm.addIntentFilterForActivity(ComponentName(info.packageName, info.name), IntentFilter(Intent.ACTION_MAIN).apply {
      addCategory(Intent.CATEGORY_LAUNCHER)
    })
    com.example.testsupport.appsChanged(app)
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { awaitCancellation() }))
    try {
      vm.updateFloatingText("abrir spotify"); vm.sendFloatingText { fail("A native app request must not be sent") }; runCurrent()
      assertEquals("com.spotify.music", shadowOf(app).nextStartedActivity.component!!.packageName)
      assertNotNull(vm.consumePhoneActionCompletion())
      assertNull(vm.floatingAssistant.value.error)
      assertEquals(0, currentTime)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /**
   * Fase 3: a rectification («No, mejor buscá…») routes the turn again with the destination chosen with the
   * selector. Chosen for Insto, the search left in the words never opens ChatGPT; it was routed as Auto before.
   */
  @Test fun aRectifiedSearchChosenForInstoStaysOnThePhone() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { awaitCancellation() }))
    try {
      vm.chooseDestination(ChosenDestination.INSTO)
      vm.updateFloatingText("No, mejor buscá Córdoba"); vm.sendFloatingText { fail("Chosen for Insto: nothing leaves") }; runCurrent()
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(ChosenDestination.INSTO_ONLY, vm.floatingAssistant.value.error)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun prenderLinternaReachesAndroidPermissionInsteadOfConfidenceRejection() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      SemanticDecision("torch_on", .62, .62, .87, .87)
    }))
    try {
      vm.updateFloatingText("prender linterna"); vm.sendFloatingText { fail("Native request") }; runCurrent()
      assertTrue(vm.floatingAssistant.value.needsCamera)
      assertFalse(vm.floatingAssistant.value.status.orEmpty().contains("Gemini"))
      assertEquals("prender linterna", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun aDottedClockTimeReachesTheSilenceConfirmationFromTextAndVoice() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationPolicyAccessGranted(true)
    // A temporary mode shows its restore button in a notification: without the permission the flow asks for it first.
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val deadline = Date(System.currentTimeMillis() + 1_200_000)
    val clock = SimpleDateFormat("h.mm a", Locale.US).format(deadline)
    val request = "silenciar teléfono hasta $clock"
    val expectedDeadline = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(deadline)
    val file = File.createTempFile("instinct_", ".m4a", File(app.cacheDir, "voice_notes").apply { mkdirs() })
      .apply { writeText("recorded request") }
    val capture = object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(file, "audio/mp4")
      override fun cancel() {}
    }
    try {
      for (voice in listOf(false, true)) {
        val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), AudioTranscriber { request },
          HybridPhoneRouter({ true }, DecisionClassifier { error("The clock request is local") }),
          learnedPhrases = emptyLearnedPhrasesForTest())
        try {
          val onDispatched = { fail("Native request was sent to Instinct") }
          if (voice) {
            vm.startFloatingListening(onDispatched)
            runCurrent()
            vm.sendFloatingAudio(onDispatched)
          } else {
            vm.updateFloatingText(request)
            vm.sendFloatingText(onDispatched)
          }
          advanceUntilIdle()
          val state = vm.floatingAssistant.value
          assertNull(state.error)
          assertTrue(state.needsConfirmation)
          assertTrue(state.status.orEmpty().contains("hasta $expectedDeadline"))
          assertNull(TemporaryModeManager(app).read())
        } finally { vm.dismissFloatingAssistant() }
      }
    } finally { file.delete(); resetMainForTest() }
  }

  private suspend fun configureInstinct() {
    withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
  }

  /** 1.83.0: a technical failure never delivers by itself; the request waits on the card and one choice sends it once. */
  @Test fun googleQuotaFailureKeepsTheOriginalTextForTheDestinationChoiceAndSendsItOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    configureInstinct()
    val disconnect = ConnectedAccessibility.start(app)
    var sent = 0
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("quota", GeminiFailureKind.QUOTA)
    }))
    try {
      vm.updateFloatingText("ayudame a estudiar"); vm.sendFloatingText { sent++ }; advanceUntilIdle()
      assertEquals(0, sent)
      assertEquals(emptyList<String>(), transport.texts)
      assertEquals("ayudame a estudiar", vm.floatingAssistant.value.instinctChoice)
      assertNull(vm.floatingAssistant.value.destinationSuggestion)
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { sent++ }; advanceUntilIdle()
      assertEquals(1, sent)
      assertEquals(listOf("ayudame a estudiar"), transport.texts)
      assertEquals(com.example.ui.FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertEquals("", vm.floatingAssistant.value.text)
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { sent++ }
      vm.sendFloatingText { sent++ }; runCurrent()
      assertEquals(1, sent)
      assertEquals(1, transport.requests)
    } finally { vm.dismissFloatingAssistant(); disconnect(); resetMainForTest() }
  }

  @Test fun confirmingAnInstinctQueryOpensTheOriginalDraftOnceWithoutAccessibility() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    configureInstinct()
    val request = "Necesito propuestas para un taller de escritura"
    var interpretations = 0
    var dispatched = 0
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(),
      hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
        throw DecisionException("Unavailable", GeminiFailureKind.UNAVAILABLE)
      }),
      groqFallback = object : StructuredCommandExtractor {
        override suspend fun extract(text: String): List<PhoneCommand> = error("Typed boundary")
        override suspend fun interpret(request: InterpretationRequest): InterpretationResult {
          interpretations++
          return InterpretationResult.External(com.example.phone.Destination.DOT)
        }
      })
    try {
      vm.updateFloatingText(request)
      vm.sendFloatingText { fail("The query needs approval") }
      advanceUntilIdle()
      // 1.83.0: the fallback's destination is only a suggestion, on the destination card; one choice sends once.
      assertEquals(request, vm.floatingAssistant.value.instinctChoice)
      assertEquals(com.example.phone.Destination.DOT, vm.floatingAssistant.value.destinationSuggestion)
      assertEquals(emptyList<String>(), transport.texts)
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { dispatched++ }
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { dispatched++ }
      advanceUntilIdle()
      assertEquals(listOf(request), transport.texts)
      assertEquals(0, transport.files.size)
      assertEquals(1, interpretations)
      assertEquals(1, dispatched)
      assertFalse(vm.floatingAssistant.value.needsConfirmation)
      assertEquals(com.example.ui.FloatingMode.IDLE, vm.floatingAssistant.value.mode)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun googleTimeoutStillSharesTheOriginalAudioToInstinctExactlyOnce() = assertAudioQueryDispatchesOnce(
    "ayudame a estudiar", DecisionClassifier { awaitCancellation() })

  @Test fun bocaQuestionSharesOriginalAudioWithoutAskingToRetryOrConfirm() = assertAudioQueryDispatchesOnce(
    "¿Cuándo es la final de Boca por la Copa Sudamericana?", DecisionClassifier { SemanticDecision("unsupported", .99, .99, .99, .99) })

  @Test fun unavailableDecisionsStillSharesAnUnmatchedAudioWithoutConfirmation() = assertAudioQueryDispatchesOnce(
    "ayudame a estudiar", DecisionClassifier { throw DecisionException("unavailable", GeminiFailureKind.UNAVAILABLE) },
    object : StructuredCommandExtractor {
      override suspend fun extract(text: String): List<PhoneCommand> = error("Typed boundary")
      override suspend fun interpret(request: InterpretationRequest) = InterpretationResult.External(com.example.phone.Destination.CHATGPT)
    })

  @Test fun unavailableTranscriptionStillSharesTheOriginalAudioToInstinctExactlyOnce() = assertAudioQueryDispatchesOnce(
    "", DecisionClassifier { error("No transcript to classify") },
    transcriber = AudioTranscriber { error("Transcription unavailable") })

  private fun assertAudioQueryDispatchesOnce(transcript: String, classifier: DecisionClassifier,
    fallback: StructuredCommandExtractor? = null,
    transcriber: AudioTranscriber = AudioTranscriber { transcript }) = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    configureInstinct()
    val disconnect = ConnectedAccessibility.start(app)
    val file = File.createTempFile("instinct_", ".m4a", File(app.cacheDir, "voice_notes").apply { mkdirs() })
      .apply { writeText("original audio bytes") }
    val capture = object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(file, "audio/mp4")
      override fun cancel() {}
    }
    var sent = 0
    val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), transcriber,
      HybridPhoneRouter({ true }, classifier), groqFallback = fallback, learnedPhrases = emptyLearnedPhrasesForTest())
    try {
      vm.startFloatingListening { sent++ }; runCurrent(); vm.sendFloatingAudio { sent++ }; advanceUntilIdle()
      if (transcript.isNotBlank()) {
        // A request that is not a phone action first asks: send the transcript or the original audio. Nothing is sent yet.
        assertEquals(0, sent)
        assertEquals(transcript, vm.floatingAssistant.value.instinctChoice)
        vm.chooseInstinctSend(MainViewModel.InstinctChoice.AUDIO) { sent++ }; advanceUntilIdle()
      }
      assertEquals(1, sent)
      assertFalse(vm.floatingAssistant.value.needsConfirmation)
      assertNull(vm.floatingAssistant.value.instinctChoice)
      assertNull(vm.floatingAssistant.value.error)
      // The original audio reached the agent once, as the recording itself: no transcript text instead of it.
      assertEquals(listOf("original audio bytes"), transport.files.map { it.content })
      assertEquals("audio/mp4", transport.files.single().mimeType)
      assertEquals(emptyList<String>(), transport.texts)
      vm.sendFloatingAudio { sent++ }; runCurrent()
      assertEquals(1, sent)
      assertEquals(1, transport.requests)
    } finally { vm.dismissFloatingAssistant(); disconnect(); file.delete(); resetMainForTest() }
  }
}
