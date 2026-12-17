package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.assist.ScreenCapture
import com.example.assist.ScreenshotFiles
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.speech.AudioTranscriber
import com.example.testsupport.installGoogleClock
import com.example.testsupport.localActionDecisions
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingScreenshotFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  @Before fun prepareDevice() {
    Robolectric.buildContentProvider(FileProvider::class.java).create()
    shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
    installGoogleClock(app, listOf("com.android.deskclock.action.START_STOPWATCH"))
  }

  @After fun clearCapture() = ScreenCapture.clear()

  @Test fun normalCommandDiscardsTheImageWithoutStagingOrSharingIt() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = MainViewModel(app, hybridRouter = localActionDecisions())
    try {
      val bitmap = attach(vm)
      vm.updateFloatingText("iniciá el cronómetro")
      vm.sendFloatingText { fail("The local clock path does not share attachments") }
      advanceUntilIdle()
      assertTrue(com.example.clock.LocalClockController.stopwatch(app).running)
      assertTrue(bitmap.isRecycled)
      assertFalse(ScreenshotFiles.directory(app).exists())
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /** 1.75.0: the screenshot's query goes to the ChatGPT app with the original image, never to Slack. */
  @Test fun voiceBecomesAnEditableQueryAndOneTapOpensChatGptOnce() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val audio = File.createTempFile("screenshot-voice", ".m4a")
    var transcriptions = 0
    var handoffs = 0
    val capture = object : FloatingAudioCapture {
      override var snapshot = FloatingVoiceCapture.Snapshot()
      override fun start() = Result.success(Unit)
      override fun finish() = RecordedAudio(audio, "audio/mp4")
      override fun cancel() = Unit
    }
    val instruction = "iniciá el cronómetro"
    val vm = MainViewModel(app, capture, dispatcher, AudioTranscriber { transcriptions++; instruction },
      hybridRouter = localActionDecisions())
    try {
      installChatGpt()
      val bitmap = attach(vm)
      vm.toggleScreenshot()
      vm.startFloatingListening { fail("Dictation waits for explicit send") }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1000)
      runCurrent()
      vm.sendFloatingAudio { fail("Dictation must only transcribe") }
      advanceUntilIdle()

      assertEquals(1, transcriptions)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertEquals(instruction, vm.floatingAssistant.value.text)
      assertNull(shadowOf(app).nextStartedActivity)
      assertFalse(ScreenshotFiles.directory(app).exists())

      vm.sendFloatingAttachment { handoffs++ }
      vm.sendFloatingAttachment { handoffs++ }
      advanceUntilIdle()
      assertEquals(1, handoffs)
      val send = shadowOf(app).nextStartedActivity
      assertEquals(Intent.ACTION_SEND, send.action)
      assertEquals("com.openai.chatgpt", send.`package`)
      assertEquals("image/jpeg", send.type)
      assertEquals(instruction, send.getStringExtra(Intent.EXTRA_TEXT))
      val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
      assertEquals("content", uri.scheme)
      assertEquals(uri, send.clipData!!.getItemAt(0).uri)
      assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
      // The file outlives the closed pill, so ChatGPT can still read it.
      app.contentResolver.openInputStream(uri)!!.use { jpeg ->
        assertEquals(0xff, jpeg.read())
        assertEquals(0xd8, jpeg.read())
      }
      // The query is never copied to the clipboard.
      assertNull(app.getSystemService(android.content.ClipboardManager::class.java).primaryClip)
      assertTrue(bitmap.isRecycled)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))
      advanceUntilIdle()
      assertEquals(1, handoffs)
      assertNull(shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); audio.delete(); resetMainForTest() }
  }

  @Test fun withoutChatGptTheQueryAndCaptureStayForOneExplicitRetry() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val vm = MainViewModel(app, audioDispatcher = dispatcher, hybridRouter = localActionDecisions())
    try {
      val bitmap = attach(vm)
      vm.toggleScreenshot()
      vm.updateFloatingText("Describí la imagen.")
      vm.sendFloatingAttachment { fail("ChatGPT is not installed") }
      advanceUntilIdle()
      assertTrue(vm.floatingAssistant.value.screenshotSelected)
      assertEquals("Describí la imagen.", vm.floatingAssistant.value.text)
      assertEquals(MainViewModel.CHATGPT_MISSING, vm.floatingAssistant.value.error)
      assertFalse(bitmap.isRecycled)
      // Never routed silently to Slack or anywhere else.
      assertNull(shadowOf(app).nextStartedActivity)
      installChatGpt()
      var handoffs = 0
      vm.sendFloatingAttachment { handoffs++ }
      advanceUntilIdle()
      assertEquals(1, handoffs)
      val send = shadowOf(app).nextStartedActivity
      assertEquals(Intent.ACTION_SEND, send?.action)
      assertEquals("com.openai.chatgpt", send?.`package`)

      val next = attach(vm)
      vm.toggleScreenshot()
      vm.updateFloatingText("Otra instrucción")
      vm.toggleScreenshot()
      assertTrue(next.isRecycled)
      assertFalse(vm.floatingAssistant.value.screenshotSelected)
      assertEquals("", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  private fun attach(vm: MainViewModel): Bitmap {
    val bitmap = Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888)
    val id = ScreenCapture.begin()
    assertTrue(ScreenCapture.complete(id, bitmap))
    vm.attachScreenshot(id)
    assertTrue(vm.floatingAssistant.value.screenshotAvailable)
    return bitmap
  }

  private fun installChatGpt() {
    val pm = shadowOf(app.packageManager)
    val component = android.content.ComponentName("com.openai.chatgpt", "com.openai.chatgpt.MainActivity")
    pm.installPackage(PackageInfo().apply {
      packageName = component.packageName
      applicationInfo = ApplicationInfo().apply { packageName = component.packageName }
    })
    pm.addActivityIfNotPresent(component)
    pm.addIntentFilterForActivity(component, android.content.IntentFilter(Intent.ACTION_SEND).apply { addDataType("image/*") })
  }
}
