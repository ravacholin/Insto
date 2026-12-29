package com.example.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.InfoAnswer
import com.example.phone.PhoneCommand
import com.example.phone.WeatherIntentParser
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherQueries
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.AssistantSession.Surface.HOME
import com.example.ui.AssistantSession.Surface.PILL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AssistantSessionFlowTest {
  @Test fun expandDiscardsCaptureWhileInFlightRequestSurvivesHandoffAndRecreationWithoutReplay() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    val app = ApplicationProvider.getApplicationContext<Application>()
    val capture = Capture()
    val answer = CompletableDeferred<SmnWeatherReply>()
    var lookups = 0
    val weather = object : WeatherQueries {
      override fun supportsOffline() = true
      override suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply {
        lookups++
        return answer.await()
      }
    }
    val vm = MainViewModel(app, capture, dispatcher, weather = weather, learnedPhrases = emptyLearnedPhrasesForTest())
    val session = AssistantSession(object : ViewModelProvider.Factory {
      override fun <T : ViewModel> create(modelClass: Class<T>): T = requireNotNull(modelClass.cast(vm))
    })
    try {
      session.acquire("pill", PILL)
      session.viewModel().startFloatingListening {}
      runCurrent()
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1_000)
      advanceTimeBy(75)
      runCurrent()
      assertEquals(FloatingMode.RECORDING, vm.floatingAssistant.value.mode)

      // «Ampliar»: what the pill was recording is discarded before Inicio takes the session; nothing is transcribed.
      vm.discardCaptureForExpand()
      session.beginHandoff(HOME)
      assertFalse(session.release("pill"))
      session.acquire("home", HOME)
      assertTrue(session.completeHandoff(HOME))
      assertSame(vm, session.viewModel())
      assertEquals(FloatingMode.IDLE, session.viewModel().floatingAssistant.value.mode)
      assertTrue(capture.cancelled)
      advanceTimeBy(5_000)
      runCurrent()
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertEquals(1, capture.starts)

      assertTrue(vm.toggleDictation())
      vm.dismissHomeRequest()
      // 1.113.0: closing stops it and would keep what was said; nothing was, so nothing is left.
      runCurrent()
      assertEquals(com.example.speech.DictationController.Phase.OFF, vm.dictation.value.phase)
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      val command = WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY)
      assertTrue(vm.runStructured(command))
      runCurrent()
      session.recreating("home")
      assertTrue(session.acquire("home", HOME))
      session.beginHandoff(PILL)
      assertFalse(session.release("home"))
      session.acquire("returned pill", PILL)
      assertTrue(session.completeHandoff(PILL))
      assertSame(vm, session.viewModel())
      assertFalse(session.viewModel().runStructured(command))
      val card = InfoAnswer.text("Clima", "Máxima de 24°")
      answer.complete(SmnWeatherReply(card.spoken, true, display = card))
      runCurrent()
      val shown = vm.floatingAssistant.value.answer
      assertEquals(card.spoken, shown?.spoken)
      assertSame(shown, vm.lastInfoAnswer.value?.answer)
      assertEquals(1, lookups)
    } finally {
      vm.dismissFloatingAssistant()
      session.release("pill")
      session.release("home")
      session.release("returned pill")
      resetMainForTest()
    }
  }

  private class Capture : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var starts = 0
    var cancelled = false
    override fun start(): Result<Unit> { starts++; cancelled = false; return Result.success(Unit) }
    override fun finish(): RecordedAudio? = null
    override fun cancel() { cancelled = true }
  }
}
