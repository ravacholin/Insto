package com.example

import android.Manifest
import android.app.Application
import android.content.Intent
import android.media.AudioManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.assist.AssistActivity
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.ExecutionState
import com.example.phone.ExecutionTransport
import com.example.phone.HybridPhoneRouter
import com.example.phone.InstinctExecutionJournal
import com.example.phone.InstinctExecutions
import com.example.phone.MediaOp
import com.example.phone.Observation
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.StructuredCommandExtractor
import com.example.phone.VolumeOp
import com.example.speech.AudioTranscriber
import com.example.testsupport.resetApplicationViewModelFactory
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import com.example.ui.PanelActionResults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * «Acciones recientes» as the person uses it: opened from the home screen without the microphone, a stored command run
 * with one tap and no AI provider, a double tap taken once, closing while loading, editing, grouping, and an
 * execution kept in the history although its panel went away during the check.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecentActionsFlowTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val audio get() = app.getSystemService(AudioManager::class.java)

  @Before @After fun clean() {
    resetApplicationViewModelFactory()
    InstinctExecutionJournal.resetAll()
    InstinctExecutions.reset()
    PanelHistory.clear(app)
  }

  /** A capture that fails the test if the microphone is opened. */
  private class NoMicrophone : FloatingAudioCapture {
    var started = 0
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start(): Result<Unit> { started++; return Result.success(Unit) }
    override fun finish(): RecordedAudio? = null
    override fun cancel() {}
  }

  private var aiCalls = 0

  /** A panel whose transcription, Decisions and extraction count any call: a repeat must make none. */
  private fun TestScope.panel(capture: FloatingAudioCapture = NoMicrophone()): MainViewModel {
    setMainForTest(StandardTestDispatcher(testScheduler))
    return MainViewModel(app, capture, StandardTestDispatcher(testScheduler),
      AudioTranscriber { aiCalls++; error("no transcription in a repeat") },
      hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { aiCalls++; error("no Decisions in a repeat") }),
      structuredExtractor = StructuredCommandExtractor { aiCalls++; error("no extraction in a repeat") },
      learnedPhrases = emptyLearnedPhrasesForTest())
  }

  private fun MainViewModel.groups() = floatingAssistant.value.recent!!.days.flatMap { it.groups }

  @Test fun fromTheHomeScreenThePanelOpensSilently() {
    shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    val controller = Robolectric.buildActivity(AssistActivity::class.java,
      Intent(app, AssistActivity::class.java).putExtra(AssistActivity.EXTRA_RECENT_ACTIONS, true)).setup()
    fun vm() = (com.example.ui.AssistantSession.of(controller.get())?.viewModel() ?: ViewModelProvider(controller.get())[MainViewModel::class.java])
    fun settle() = repeat(30) { ShadowLooper.idleMainLooper(); if (vm().floatingAssistant.value.recent != null) return; Thread.sleep(50) }
    try {
      settle()
      val state = vm().floatingAssistant.value
      assertNotNull("the history is shown", state.recent)
      assertEquals("no listening was started (with the permission granted and Gemini not configured)", FloatingMode.IDLE, state.mode)
      assertNull("and no microphone error either: it was never opened", state.error)
      controller.recreate()
      ShadowLooper.idleMainLooper()
      assertEquals("a rotation does not start it", FloatingMode.IDLE, vm().floatingAssistant.value.mode)
      vm().closeRecentActions()
      controller.newIntent(Intent(app, AssistActivity::class.java).putExtra(AssistActivity.EXTRA_RECENT_ACTIONS, true))
      settle()
      assertNotNull("a second launch from the home screen shows it again", vm().floatingAssistant.value.recent)
      assertEquals(FloatingMode.IDLE, vm().floatingAssistant.value.mode)
    } finally { vm().dismissFloatingAssistant(); controller.pause().stop().destroy() }
  }

  @Test fun withoutTheAudioPermissionTheHistoryStillOpensAndNothingIsAsked() {
    shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
    val controller = Robolectric.buildActivity(AssistActivity::class.java,
      Intent(app, AssistActivity::class.java).putExtra(AssistActivity.EXTRA_RECENT_ACTIONS, true)).setup()
    val vm = (com.example.ui.AssistantSession.of(controller.get())?.viewModel() ?: ViewModelProvider(controller.get())[MainViewModel::class.java])
    try {
      repeat(30) { ShadowLooper.idleMainLooper(); if (vm.floatingAssistant.value.recent != null) return@repeat; Thread.sleep(50) }
      assertNotNull(vm.floatingAssistant.value.recent)
      assertNull("no permission request was launched", shadowOf(controller.get()).lastRequestedPermission)
    } finally { vm.dismissFloatingAssistant(); controller.pause().stop().destroy() }
  }

  @Test fun aStoredCommandRunsWithOneTapNoAiAndADoubleTapRunsOnce() = runTest {
    val capture = NoMicrophone()
    val vm = panel(capture)
    try {
      val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
      audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
      PanelHistory.record(app, PhoneCommand.Volume(VolumeOp.SET, 40), Observation(OutcomeVerdict.VERIFIED))
      vm.openRecentActions()
      advanceUntilIdle()
      val group = vm.groups().single()
      assertNull("enabled: nothing blocks it", vm.floatingAssistant.value.recent!!.blocked)
      vm.repeatRecentAction(group.id)
      vm.repeatRecentAction(group.id)
      advanceUntilIdle()
      assertEquals(max * 40 / 100, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
      assertEquals("one tap, one new run (the second tap was refused)", 2, PanelHistory.recent(app).size)
      assertEquals("no transcription, Decisions or extraction", 0, aiCalls)
      assertEquals("no microphone", 0, capture.started)
      vm.openRecentActions()
      advanceUntilIdle()
      val grouped = vm.groups().single()
      assertEquals("identical commands are one line", 2, grouped.count)
      assertEquals(PanelHistory.recent(app).map { it.id }.toSet(), grouped.ids.toSet())
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun editingRunsANewExecutionAndLeavesTheOldOne() = runTest {
    val vm = panel()
    try {
      val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
      PanelHistory.record(app, PhoneCommand.Volume(VolumeOp.SET, 40), Observation(OutcomeVerdict.VERIFIED))
      vm.openRecentActions()
      advanceUntilIdle()
      vm.editRecentAction(vm.groups().single().id, mapOf("percent" to "20"))
      advanceUntilIdle()
      assertEquals(max * 20 / 100, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
      val commands = PanelHistory.recent(app).map { it.command }
      assertEquals(listOf(PhoneCommand.Volume(VolumeOp.SET, 20), PhoneCommand.Volume(VolumeOp.SET, 40)), commands)
      assertEquals(0, aiCalls)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun deletingAnAlarmWhileItsRepeatAwaitsConfirmationPreventsDispatch() = runTest {
    val vm = panel()
    try {
      PanelHistory.record(app, PhoneCommand.Alarm(7, 30), Observation(OutcomeVerdict.NOT_OBSERVABLE))
      vm.openRecentActions()
      advanceUntilIdle()
      val id = vm.groups().single().id
      vm.repeatRecentAction(id)
      advanceUntilIdle()
      assertTrue(vm.floatingAssistant.value.needsConfirmation)
      assertTrue(PanelHistory.delete(app, listOf(id)))
      vm.confirmFloatingAction(true)
      advanceUntilIdle()
      assertNull(shadowOf(app).nextStartedActivity)
      assertFalse(vm.floatingAssistant.value.needsConfirmation)
      assertEquals("La acción original ya no está disponible. Volvé a elegirla.", vm.floatingAssistant.value.error)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun closingWhileLoadingNeverReopensIt() = runTest {
    val vm = panel()
    try {
      PanelHistory.record(app, PhoneCommand.Torch(true), Observation(OutcomeVerdict.VERIFIED))
      repeat(3) { vm.openRecentActions(); vm.closeRecentActions() }
      advanceUntilIdle()
      assertNull("a late load does not open a closed history", vm.floatingAssistant.value.recent)
      vm.openRecentActions(); vm.closeRecentActions(); vm.openRecentActions()
      advanceUntilIdle()
      assertEquals(1, vm.groups().size)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun anExecutionIsKeptWhenThePanelGoesAwayDuringItsCheck() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    var shown: com.example.phone.ActionResultCard? = null
    var generation = 1L
    val results = PanelActionResults(app, this, generation = { generation }, card = { shown }, show = { shown = it },
      io = dispatcher, history = CoroutineScope(SupervisorJob() + dispatcher))
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    shown = results.present(pause, PhoneActionResult("Pausado.", outcome = PhoneActionOutcome.HANDOFF)).card
    assertTrue("still checking", shown!!.verifying)
    runCurrent()
    val journal = InstinctExecutions.journal(app)
    val row = journal.recentOf(ExecutionTransport.PANEL, 5).single()
    // Recorded at once, as still being checked (not a verdict): a process death leaves it «incierta» through the
    // recovery (PanelHistoryFlowTest.aCheckInterruptedByAProcessDeathEndsUncertainNotRunning).
    assertEquals("recorded at once, still being checked", ExecutionState.VERIFYING, row.state)
    // A new request stops observing the check while the process settles the same row.
    generation = 2
    results.forget()
    advanceUntilIdle()
    val settled = journal.recentOf(ExecutionTransport.PANEL, 5)
    assertEquals("one row per execution", listOf(row.executionId), settled.map { it.executionId })
    assertEquals(ExecutionState.HANDED_OFF, settled.single().state)
    assertTrue("the old card was not replaced", shown!!.verifying)
  }

  @Test fun clearingTheHistoryDropsWritesStillPending() {
    val ticket = PanelHistory.ticket(PhoneCommand.Torch(true))!!
    assertTrue(PanelHistory.clear(app))
    assertFalse("an execution from before the clearing is not brought back", PanelHistory.record(app, ticket, Observation(OutcomeVerdict.VERIFIED)))
    assertFalse(PanelHistory.settle(app, ticket, Observation(OutcomeVerdict.VERIFIED)))
    assertTrue(PanelHistory.recent(app).isEmpty())
    val after = PanelHistory.ticket(PhoneCommand.Torch(true))!!
    assertTrue(PanelHistory.record(app, after, Observation(OutcomeVerdict.VERIFIED)))
    assertFalse("recorded once", PanelHistory.record(app, after, Observation(OutcomeVerdict.VERIFIED)))
    assertEquals(1, PanelHistory.recent(app).size)
  }

}
