package com.example

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.assist.shouldAutoFocusAssistText
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.clock.LocalClockController
import com.example.clock.LocalTimerState
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.PhoneCommand
import com.example.phone.StopwatchOp
import com.example.phone.TimerOp
import com.example.testsupport.localActionDecisions
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.AssistantSession
import com.example.ui.AssistantSession.Surface.HOME
import com.example.ui.AssistantSession.Surface.PILL
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The pill's critical flows end to end on the real [MainViewModel] and [AssistantSession] (stage 1 of the 2026-12
 * audit): opening with the keyboard, the microphone, a timer and the stopwatch, cancelling, and the hand-off between
 * the pill and Inicio. Each one checks the state that remains, not a text on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PillCriticalFlowsTest {
  private val app get() = ApplicationProvider.getApplicationContext<Application>()

  @Before fun clean() {
    LocalClockController.control(app, PhoneCommand.TimerControl(TimerOp.CANCEL))
    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)
  }

  @After fun restore() {
    LocalClockController.control(app, PhoneCommand.TimerControl(TimerOp.CANCEL))
    LocalClockController.stopwatch(app, StopwatchOp.RESET, confirmed = true)
    resetMainForTest()
  }

  private class Capture : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var starts = 0
    var cancels = 0
    override fun start(): Result<Unit> { starts++; return Result.success(Unit) }
    override fun finish(): RecordedAudio? = null
    // Like the real capture: cancelling leaves it idle.
    override fun cancel() { cancels++; snapshot = FloatingVoiceCapture.Snapshot() }
  }

  private fun TestScope.viewModel(capture: Capture = Capture()): MainViewModel {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    return MainViewModel(app, capture, dispatcher, learnedPhrases = emptyLearnedPhrasesForTest(),
      hybridRouter = localActionDecisions())
  }

  private fun sessionOf(vm: MainViewModel) = AssistantSession(object : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T = requireNotNull(modelClass.cast(vm))
  })

  private fun MainViewModel.type(text: String) {
    enterFloatingTextMode()
    updateFloatingText(text)
    sendFloatingText { fail("a local request never goes to the agent: $text") }
  }

  @Test fun anOrdinaryOpeningFocusesTheKeyboardAndARecreationDoesNot() {
    // The pill's own rule (AssistActivity): the first standard opening writes, a recreation keeps what was there.
    assertTrue(shouldAutoFocusAssistText(true, true, true, true, false, false, false, false))
    assertFalse(shouldAutoFocusAssistText(true, false, true, true, false, false, false, false))
  }

  @Test fun aTimerStartedInThePillKeepsRunningInInicioAndIsCancelledOnce() = runTest(timeout = 30.seconds) {
    val vm = viewModel()
    val session = sessionOf(vm)
    try {
      session.acquire("pill", PILL)
      vm.type("poné un temporizador de 5 minutos")
      runCurrent()
      assertNull("Insto's timer opens no other app", shadowOf(app).nextStartedActivity)
      val started = LocalClockController.timers(app).single()
      assertEquals(LocalTimerState.RUNNING, started.state)

      session.beginHandoff(HOME)
      assertFalse(session.release("pill"))
      session.acquire("home", HOME)
      assertTrue(session.completeHandoff(HOME))
      assertSame(vm, session.viewModel())
      assertEquals(started.id, LocalClockController.timers(app).single().id)

      vm.type("cancelá el temporizador")
      runCurrent()
      assertTrue(LocalClockController.timers(app).isEmpty())
      vm.type("cancelá el temporizador")
      runCurrent()
      assertTrue("a second cancel changes nothing", LocalClockController.timers(app).isEmpty())
    } finally {
      vm.dismissFloatingAssistant(); session.release("pill"); session.release("home"); resetMainForTest()
    }
  }

  @Test fun theStopwatchRunsPausesAndResetsOnlyAfterConfirmation() = runTest(timeout = 30.seconds) {
    val vm = viewModel()
    try {
      vm.type("iniciá el cronómetro")
      runCurrent()
      assertTrue(LocalClockController.stopwatch(app).running)
      vm.type("pausá el cronómetro")
      runCurrent()
      assertFalse(LocalClockController.stopwatch(app).running)
      vm.type("reiniciá el cronómetro")
      runCurrent()
      assertTrue(vm.floatingAssistant.value.needsConfirmation)
      vm.confirmFloatingAction(false)
      assertFalse("refused, the stopwatch keeps its time", LocalClockController.stopwatch(app).idle)
      vm.type("reiniciá el cronómetro")
      runCurrent()
      vm.confirmFloatingAction(true)
      assertTrue(LocalClockController.stopwatch(app).idle)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun theMicrophoneGoesOnInInicioAndClosingItThereStopsItWithoutSending() = runTest(timeout = 30.seconds) {
    val capture = Capture()
    val vm = viewModel(capture)
    val session = sessionOf(vm)
    var dispatched = 0
    try {
      session.acquire("pill", PILL)
      vm.startFloatingListening { dispatched++ }
      runCurrent()
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1_000)
      advanceTimeBy(75)
      runCurrent()
      assertEquals(FloatingMode.RECORDING, vm.floatingAssistant.value.mode)
      val cancelsWhileRecording = capture.cancels // starting may clear an earlier capture first

      session.beginHandoff(HOME)
      session.release("pill")
      session.acquire("home", HOME)
      session.completeHandoff(HOME)
      assertEquals("the hand-off neither restarts nor stops the microphone", 1, capture.starts)
      assertEquals(cancelsWhileRecording, capture.cancels)
      assertEquals(FloatingMode.RECORDING, vm.floatingAssistant.value.mode)

      // Inicio's close (InicioScreen → dismissHomeRequest): the pill's own close finishes its window instead.
      vm.dismissHomeRequest()
      runCurrent()
      assertTrue("closing stops the microphone", capture.cancels > cancelsWhileRecording)
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      advanceTimeBy(10_000)
      runCurrent()
      assertEquals("a cancelled recording sends nothing later", 0, dispatched)
    } finally { session.release("pill"); session.release("home"); resetMainForTest() }
  }

  @Test fun aHandoffThatInicioNeverTakesLeavesThePillAsItWas() = runTest(timeout = 30.seconds) {
    val vm = viewModel()
    val session = sessionOf(vm)
    try {
      session.acquire("pill", PILL)
      vm.enterFloatingTextMode()
      vm.updateFloatingText("texto a medio escribir")
      session.beginHandoff(HOME)
      // Inicio could not open (AssistActivity.handOffToHome): the pill completes the hand-off to itself.
      session.completeHandoff(HOME)
      assertSame(vm, session.viewModel())
      assertEquals("texto a medio escribir", vm.floatingAssistant.value.text)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
    } finally { vm.dismissFloatingAssistant(); session.release("pill"); resetMainForTest() }
  }
}
