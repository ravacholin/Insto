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
import com.example.phone.DecisionException
import com.example.phone.HybridPhoneRouter
import com.example.phone.StructuredCommandExtractor
import com.example.speech.AudioTranscriber
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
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
 * A new request that no interpretation could turn into a phone action no longer ends in an error alone: the panel
 * shows why and asks whether to send it to Instinct (the text; for a voice request also the original audio) or to
 * edit it first. Nothing is sent until a button is touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InstinctChoiceAfterRejectionFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private var disconnect: () -> Unit = {}

  @Before fun configureInstinct() {
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    disconnect = ConnectedAccessibility.start(app)
    restoreTransport = transport.install()
  }

  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}

  @After fun clear() { disconnect(); restoreTransport() }

  /** Gemini and the fallback both fail: the interpretation ends without a phone action. */
  private fun TestScope.viewModel(
    capture: FloatingAudioCapture? = null, transcript: String = "pedido desconocido",
  ): MainViewModel {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("Error de conexión") })
    val fallback = StructuredCommandExtractor { throw DecisionException("Groq sin conexión") }
    val vm = if (capture == null) MainViewModel(app, hybridRouter = router, groqFallback = fallback,
      learnedPhrases = emptyLearnedPhrasesForTest())
    else MainViewModel(app, capture, UnconfinedTestDispatcher(testScheduler), AudioTranscriber { transcript }, router,
      groqFallback = fallback, learnedPhrases = emptyLearnedPhrasesForTest())
    vm.network = { com.example.phone.NetworkAccess.VALIDATED }
    return vm
  }

  @Test fun typedTextAsksToSendOrEditAndSendsTheTextWhenChosen() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = viewModel()
    try {
      vm.updateFloatingText("pedido desconocido")
      vm.sendFloatingText { fail("Nothing is sent before a choice") }
      runCurrent()
      val state = vm.floatingAssistant.value
      assertNull("No red error on its own", state.error)
      assertEquals("pedido desconocido", state.instinctChoice)
      assertNotNull("The reason shows in grey", state.instinctReason)
      assertFalse("Typed text has no audio to offer", state.instinctHasAudio)
      assertNull("«Escuché» is only for voice", state.transcript)
      assertEquals(FloatingMode.TYPING, state.mode)
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(0, transport.requests)

      var dispatched = false
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { dispatched = true }
      advanceUntilIdle()
      assertEquals(listOf("pedido desconocido"), transport.texts)
      assertEquals(0, transport.files.size)
      assertTrue(dispatched)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /** 1.83.0: editing is not choosing a destination; the unchanged text comes back to the card, and one choice sends. */
  @Test fun editingPutsTheTextInTheFieldAndSendingItUnchangedAsksForTheDestinationAgain() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = viewModel()
    try {
      vm.updateFloatingText("pedido desconocido")
      vm.sendFloatingText { fail("Nothing is sent before a choice") }
      runCurrent()
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.EDIT) { fail("Editing sends nothing") }
      runCurrent()
      val editing = vm.floatingAssistant.value
      assertEquals(FloatingMode.TYPING, editing.mode)
      assertEquals("pedido desconocido", editing.text)
      assertNull(editing.instinctChoice)
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(0, transport.requests)

      var sent = 0
      vm.sendFloatingText { sent++ }
      advanceUntilIdle()
      assertEquals("pedido desconocido", vm.floatingAssistant.value.instinctChoice)
      assertEquals(0, transport.requests)
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { sent++ }
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { sent++ }
      advanceUntilIdle()
      assertEquals(1, sent)
      assertEquals(listOf("pedido desconocido"), transport.texts)
      assertEquals(0, transport.files.size)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun voiceShowsTheTranscriptAndCanSendTheOriginalAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val dir = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val audio = File.createTempFile("instinct_rejected", ".m4a", dir).apply { writeText("original") }
    val capture = object : FloatingAudioCapture {
      override val snapshot get() = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(audio, "audio/mp4")
      override fun cancel() {}
    }
    val vm = viewModel(capture)
    try {
      vm.startFloatingListening { fail("Nothing is sent before a choice") }
      runCurrent()
      vm.sendFloatingAudio { fail("Nothing is sent before a choice") }
      runCurrent()
      val state = vm.floatingAssistant.value
      assertNull(state.error)
      assertEquals("pedido desconocido", state.instinctChoice)
      assertEquals("The transcript stays visible", "pedido desconocido", state.transcript)
      assertTrue(state.instinctHasAudio)
      assertNotNull(state.instinctReason)
      assertEquals(FloatingMode.AUDIO_READY, state.mode)
      assertEquals("The audio is kept for «Enviar audio»", "original", audio.readText())
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(0, transport.requests)

      vm.chooseInstinctSend(MainViewModel.InstinctChoice.AUDIO) { }
      advanceUntilIdle()
      assertEquals(listOf("original"), transport.files.map { it.content })
      assertEquals("audio/mp4", transport.files.single().mimeType)
      assertEquals(emptyList<String>(), transport.texts)
    } finally { vm.dismissFloatingAssistant(); audio.delete(); resetMainForTest() }
  }
}
