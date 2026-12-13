package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import com.example.testsupport.awaitCachedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.*
import com.example.context.SharedTextContext
import com.example.data.AssistantPreferencesRepository
import com.example.phone.*
import com.example.speech.AudioTranscriber
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.ui.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FloatingContextTest {
  private val reference = SharedTextContext("El documento dice: bajá el volumen", SharedTextContext.Source.SHARED)

  @Test fun newReferenceReplacesAPreviouslySelectedAttachment() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    // Use the manifest-backed provider: a raw registered provider has no attached Android context.
    org.robolectric.Robolectric.buildContentProvider(androidx.core.content.FileProvider::class.java).create()
    val file = File.createTempFile("context-attachment", ".txt", File(app.cacheDir, "voice_notes").apply { mkdirs() })
      .apply { writeText("Contenido anterior") }
    val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
    val vm = MainViewModel(app)
    try {
      vm.selectFloatingAttachment(uri)
      assertNull(vm.floatingAssistant.value.error)
      assertEquals(uri, vm.floatingAssistant.value.attachment?.uri)
      assertEquals(file.name, vm.floatingAssistant.value.attachment?.name)
      vm.setFloatingContext(reference)
      assertNull(vm.floatingAssistant.value.attachment)
      assertEquals(reference, vm.floatingAssistant.value.sourceContext)
    } finally { vm.dismissFloatingAssistant(); file.delete(); resetMainForTest() }
  }

  @Test fun receivingContextAloneDoesNotInterpretOrExecuteAnything() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    var decisions = 0
    val app = ApplicationProvider.getApplicationContext<Application>()
    val vm = MainViewModel(app, hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      decisions++; SemanticDecision("general_query", .99, .99, .99, .99)
    }))
    try {
      vm.setFloatingContext(reference)
      runCurrent()
      assertEquals(reference, vm.floatingAssistant.value.sourceContext)
      assertEquals(0, decisions)
      assertNull(shadowOf(app).nextStartedActivity)
      vm.dismissFloatingAssistant()
      assertNull(vm.floatingAssistant.value.sourceContext)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun removingContextCancelsLateDecisionAndInvalidatesItsPreview() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val answer = CompletableDeferred<Unit>()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val vm = MainViewModel(app, hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      withContext(NonCancellable) { answer.await() }
      SemanticDecision("general_query", .99, .99, .99, .99)
    }))
    try {
      vm.setFloatingContext(reference)
      vm.updateFloatingText("Resumime esto"); vm.sendFloatingText { fail("Stale context") }; runCurrent()
      vm.setFloatingContext(null)
      answer.complete(Unit); runCurrent()
      assertNull(vm.floatingAssistant.value.sourceContext)
      assertFalse(vm.floatingAssistant.value.deciding)
      assertFalse(vm.floatingAssistant.value.needsConfirmation)
      assertNull(shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /** Runs the test scheduler until [done] holds for the panel, for at most about 2 s of real time. */
  private fun TestScope.awaitFloating(vm: MainViewModel, done: (FloatingAssistantState) -> Boolean) {
    repeat(100) {
      advanceUntilIdle()
      if (done(vm.floatingAssistant.value)) return
      Thread.sleep(20)
    }
  }

  @Test fun replacingContextInvalidatesAnUnconfirmedCalendar() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val event = PhoneCommand.CalendarEvent("Cita", System.currentTimeMillis() + 86400000, System.currentTimeMillis() + 90000000)
    val vm = MainViewModel(app, hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier {
      SemanticDecision("calendar", .99, .99, .99, .99)
    }), structuredExtractor = StructuredCommandExtractor { listOf(event) })
    try {
      vm.setFloatingContext(reference)
      vm.updateFloatingText("Agendá la fecha que aparece acá"); vm.sendFloatingText { fail("Calendar stays local") }
      // The preferences are read on Dispatchers.IO: under load one runCurrent() can come before them.
      awaitFloating(vm) { it.needsConfirmation }
      assertTrue(vm.floatingAssistant.value.needsConfirmation)
      vm.setFloatingContext(reference.copy(text = "Otro documento"))
      assertFalse(vm.floatingAssistant.value.needsConfirmation)
      vm.confirmFloatingAction(true)
      assertNull(shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun spokenContextualQuerySendsInstructionAndReferenceAsTextOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val file = File.createTempFile("context-voice", ".m4a", app.cacheDir).apply { writeText("original audio") }
    val disconnect = ConnectedAccessibility.start(app)
    val transport = RecordingAgentTransport()
    val restoreTransport = transport.install()
    val capture = object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1500, .5f)
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(file, "audio/mp4")
      override fun cancel() {}
    }
    val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "Resumime esto" },
      HybridPhoneRouter({ true }, DecisionClassifier { input ->
        assertEquals("Resumime esto", JSONObject(input).getString("turn"))
        SemanticDecision("delegated_task", .99, .99, .99, .99)
      }))
    try {
      withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
      awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
      shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
      })
      vm.setFloatingContext(reference)
      var sent = 0
      vm.startFloatingListening { sent++ }; runCurrent()
      vm.sendFloatingAudio { sent++ }; advanceUntilIdle()
      // The spoken instruction and its reference travel together as one text request: never the audio.
      assertEquals(0, transport.files.size)
      val payload = JSONObject(transport.texts.single())
      assertEquals("Resumime esto", payload.getString("instruction"))
      assertEquals(reference.text, payload.getJSONObject("sourceContext").getString("text"))
      assertEquals(1, sent)
      assertFalse(file.exists())
      vm.sendFloatingAudio { sent++ }; runCurrent()
      assertEquals(1, sent)
      assertEquals(1, transport.requests)
    } finally { vm.dismissFloatingAssistant(); disconnect(); restoreTransport(); file.delete(); resetMainForTest() }
  }
}
