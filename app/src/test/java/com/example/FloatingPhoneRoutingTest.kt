package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.testsupport.localActionDecisions
import com.example.testsupport.awaitCachedPreferences

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.installGoogleClock
import com.example.data.AssistantPreferencesRepository
import org.robolectric.Shadows.shadowOf
import org.junit.Before
import androidx.test.core.app.ApplicationProvider
import androidx.core.content.FileProvider
import com.example.audio.*
import com.example.speech.AudioTranscriber
import com.example.speech.TranscriptionException
import com.example.ui.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FloatingPhoneRoutingTest {
  @Before fun installClock() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    installGoogleClock(app, listOf("com.android.deskclock.action.START_STOPWATCH"))
    // Each test has a fresh cacheDir; attach the provider to refresh its cached roots.
    Robolectric.buildContentProvider(FileProvider::class.java).create()
  }
  @Test fun localStopwatchCompletesInInstoAndCompletionIsConsumedOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    try {
      val vm = MainViewModel(app, hybridRouter = localActionDecisions())
      vm.updateFloatingText("iniciá el cronómetro")
      vm.sendFloatingText { fail("Phone request must not send WhatsApp") }
      // 1.51.0: the stopwatch is Insto's own; nothing is handed to the Reloj.
      assertNull(shadowOf(app).nextStartedActivity)
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertEquals("", vm.floatingAssistant.value.text)
      val completion = vm.floatingAssistant.value.phoneActionCompletion
      assertNotNull(completion)
      assertEquals(completion, vm.consumePhoneActionCompletion())
      assertNull(vm.consumePhoneActionCompletion())
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }

  @Test fun pausingAStoppedStopwatchPreservesTheDraftAndSaysWhy() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    try {
      val vm = MainViewModel(app, hybridRouter = localActionDecisions())
      vm.updateFloatingText("pausá el cronómetro")
      vm.sendFloatingText { fail("Phone request must not send WhatsApp") }
      assertEquals("pausá el cronómetro", vm.floatingAssistant.value.text)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertEquals("El cronómetro no está corriendo.", vm.floatingAssistant.value.error)
      assertNull(vm.consumePhoneActionCompletion())
      assertNull(shadowOf(app).nextStartedActivity)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }

  @Test fun stopwatchResetStaysOpenUntilConfirmed() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    com.example.clock.LocalClockController.stopwatch(app, com.example.phone.StopwatchOp.START, confirmed = false)
    try {
      val vm = MainViewModel(app, hybridRouter = localActionDecisions())
      vm.updateFloatingText("reiniciá el cronómetro")
      vm.sendFloatingText { fail("Phone request must not send WhatsApp") }
      assertTrue(vm.floatingAssistant.value.needsConfirmation)
      assertNull(vm.consumePhoneActionCompletion())
      vm.confirmFloatingAction(false)
      assertFalse(vm.floatingAssistant.value.needsConfirmation)
      assertNull(vm.consumePhoneActionCompletion())
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      vm.updateFloatingText("reiniciá el cronómetro")
      vm.sendFloatingText { fail("Phone request must not send WhatsApp") }
      vm.confirmFloatingAction(true)
      assertNotNull(vm.consumePhoneActionCompletion())
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).idle)
      assertNull(shadowOf(app).nextStartedActivity)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }

  @Test fun volumeChangesTheNativeMusicStreamAndCompletesWithoutAnotherScreen() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    try {
      val audio = app.getSystemService(android.media.AudioManager::class.java)
      val vm = MainViewModel(app, hybridRouter = localActionDecisions())
      vm.updateFloatingText("poné el volumen al cincuenta por ciento")
      vm.sendFloatingText { fail("Phone request must not send WhatsApp") }
      assertEquals(audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) / 2,
        audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
      assertNotNull(vm.consumePhoneActionCompletion())
      assertNull(shadowOf(app).nextStartedActivity)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }

  @Test fun generalVoiceSendsOriginalAudioRatherThanTranscript() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val dir = File(app.cacheDir, "voice_notes").apply { mkdirs() }
    val audio = File.createTempFile("instinct_route", ".m4a", dir).apply { writeText("original-audio-bytes") }
    val disconnect = ConnectedAccessibility.start(app)
    val transport = RecordingAgentTransport()
    val restoreTransport = transport.install()
    try {
      withContext(Dispatchers.IO) { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
      awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
      shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = "com.whatsapp"
        applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
      })
      var dispatched = 0
      val capture = Capture(audio)
      val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "ayudame a estudiar" }, hybridRouter = localActionDecisions())
      vm.startFloatingListening { dispatched++ }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent(); vm.sendFloatingAudio { dispatched++ }; advanceUntilIdle()
      // Not a phone action: the panel asks first, then the user picks the original audio.
      assertEquals(0, dispatched)
      assertEquals("ayudame a estudiar", vm.floatingAssistant.value.instinctChoice)
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.AUDIO) { dispatched++ }; advanceUntilIdle()
      assertEquals(1, dispatched)
      // The recording itself reached the agent as audio, once: not the transcript.
      assertEquals(listOf("original-audio-bytes"), transport.files.map { it.content })
      assertEquals("audio/mp4", transport.files.single().mimeType)
      assertEquals(emptyList<String>(), transport.texts)
      vm.sendFloatingAudio { dispatched++ }
      runCurrent()
      assertEquals(1, dispatched)
      assertEquals(1, transport.requests)
      vm.dismissFloatingAssistant()
    } finally { disconnect(); restoreTransport(); audio.delete(); resetMainForTest() }
  }

  private class Capture(val file: File) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = RecordedAudio(file, "audio/mp4")
    override fun cancel() {}
  }
  @Test fun voiceLocalRequestWorksWithoutPinnedContact() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val audio = File.createTempFile("route-audio", ".m4a").apply { writeText("original") }
    try {
      val capture = Capture(audio)
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "iniciá el cronómetro" }, hybridRouter = localActionDecisions())
      vm.startFloatingListening { fail("Must not dispatch") }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent()
      vm.sendFloatingAudio { fail("Must not dispatch") }
      advanceUntilIdle()
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertTrue(com.example.clock.LocalClockController.stopwatch(ApplicationProvider.getApplicationContext<Application>()).running)
      vm.dismissFloatingAssistant()
    } finally { audio.delete(); resetMainForTest() }
  }
  @Test fun reportedVoicePhraseReachesTorchPermissionInsteadOfOnlyShowingTranscript() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).denyPermissions(android.Manifest.permission.CAMERA)
    val audio = File.createTempFile("route-audio", ".m4a").apply { writeText("original") }
    try {
      val capture = Capture(audio)
      val vm = MainViewModel(app, capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "quiero que enciendas la linterna" }, hybridRouter = localActionDecisions())
      vm.startFloatingListening { fail("Phone action must not reach WhatsApp") }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent(); vm.sendFloatingAudio { fail("Phone action must not reach WhatsApp") }; advanceUntilIdle()
      assertEquals("quiero que enciendas la linterna", vm.floatingAssistant.value.transcript)
      assertTrue(vm.floatingAssistant.value.needsCamera)
      assertNull(vm.consumePhoneActionCompletion())
      assertTrue(vm.floatingAssistant.value.status.orEmpty().contains("cámara"))
      vm.onFloatingCameraPermission(false)
      assertFalse(vm.floatingAssistant.value.needsCamera)
      assertNotNull(vm.floatingAssistant.value.error)
      assertEquals("original", audio.readText())
      vm.dismissFloatingAssistant()
    } finally { audio.delete(); resetMainForTest() }
  }
  @Test fun rejectedLocalTextKeepsDraft() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    try {
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(),
        audioDispatcher = StandardTestDispatcher(testScheduler), hybridRouter = localActionDecisions())
      // 1.51.0: timers are Insto's own; the alarms still need a Reloj, and none answers this one.
      vm.updateFloatingText("mostrá las alarmas")
      vm.sendFloatingText { fail("No clock installed") }
      assertEquals("mostrá las alarmas", vm.floatingAssistant.value.text)
      advanceUntilIdle()
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertNotNull(vm.floatingAssistant.value.error)
      vm.dismissFloatingAssistant()
    } finally { resetMainForTest() }
  }
  @Test fun rejectedLocalAudioKeepsOriginalForRetry() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val audio = File.createTempFile("route-audio", ".m4a").apply { writeText("original") }
    try {
      val capture = Capture(audio)
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler), AudioTranscriber { "mostrá las alarmas" }, hybridRouter = localActionDecisions())
      vm.startFloatingListening {}
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent(); vm.sendFloatingAudio { fail("Must not dispatch") }; advanceUntilIdle()
      assertEquals(FloatingMode.AUDIO_READY, vm.floatingAssistant.value.mode)
      assertEquals("original", audio.readText())
      vm.sendFloatingAudio { fail("Rejected local request must not dispatch") }; advanceUntilIdle()
      assertEquals(FloatingMode.AUDIO_READY, vm.floatingAssistant.value.mode)
      assertEquals("original", audio.readText())
      vm.dismissFloatingAssistant()
    } finally { audio.delete(); resetMainForTest() }
  }
  @Test fun pauseRejectsLateUncooperativeTranscriptionAndRetryReusesAudio() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val audio = File.createTempFile("route-audio", ".m4a").apply { writeText("original") }
    try {
      val capture = Capture(audio)
      val release = CompletableDeferred<Unit>()
      var calls = 0
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler), AudioTranscriber {
        calls++
        if (calls == 1) withContext(NonCancellable) { release.await() }
        "iniciá el cronómetro"
      }, hybridRouter = localActionDecisions())
      vm.startFloatingListening {}
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent(); vm.sendFloatingAudio {}; runCurrent()
      vm.pauseFloatingAssistant(); release.complete(Unit); advanceUntilIdle()
      assertNull(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity)
      assertTrue(com.example.clock.LocalClockController.stopwatch(ApplicationProvider.getApplicationContext<Application>()).idle)
      assertEquals(FloatingMode.AUDIO_READY, vm.floatingAssistant.value.mode)
      assertTrue(audio.exists())
      vm.resumeFloatingAssistant(); vm.sendFloatingAudio {}; advanceUntilIdle()
      assertEquals(2, calls)
      assertTrue(com.example.clock.LocalClockController.stopwatch(ApplicationProvider.getApplicationContext<Application>()).running)
      vm.dismissFloatingAssistant()
    } finally { audio.delete(); resetMainForTest() }
  }
  @Test fun missingKeyRetainsAudioForRetry() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val audio = File.createTempFile("route-audio", ".m4a").apply { writeText("original") }
    try {
      val capture = Capture(audio)
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler), AudioTranscriber { throw TranscriptionException("Configure", true) }, hybridRouter = localActionDecisions())
      vm.startFloatingListening {}
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent(); vm.sendFloatingAudio { fail("Must not dispatch") }; advanceUntilIdle()
      assertEquals(FloatingMode.AUDIO_READY, vm.floatingAssistant.value.mode)
      assertTrue(vm.floatingAssistant.value.needsGroqKey)
      assertEquals("original", audio.readText())
      vm.dismissFloatingAssistant()
    } finally { audio.delete(); resetMainForTest() }
  }
  @Test fun closingDuringTranscriptionCannotExecuteLateResult() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val audio = File.createTempFile("route-audio", ".m4a").apply { writeText("original") }
    try {
      val capture = Capture(audio)
      val answer = CompletableDeferred<String>()
      val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler), AudioTranscriber { answer.await() }, hybridRouter = localActionDecisions())
      vm.startFloatingListening {}
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent(); vm.sendFloatingAudio {}; runCurrent(); vm.dismissFloatingAssistant()
      answer.complete("iniciá el cronómetro"); advanceUntilIdle()
      assertNull(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity)
      assertTrue(com.example.clock.LocalClockController.stopwatch(ApplicationProvider.getApplicationContext<Application>()).idle)
    } finally { audio.delete(); resetMainForTest() }
  }
}
