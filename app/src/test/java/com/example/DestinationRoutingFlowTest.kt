package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.data.AssistantPreferencesRepository
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.Destination
import com.example.phone.HybridPhoneRouter
import com.example.phone.RoutedRequests
import com.example.phone.RouteState
import com.example.phone.SemanticDecision
import com.example.phone.StructuredCommandExtractor
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import java.time.Duration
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
 * Universal semantic routing in the panel (1.83.0): an explicit destination never asks Gemini, an undetermined one
 * waits on the destination card, the card answers to the person's words, and every request leaves at most once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DestinationRoutingFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}
  private var disconnect: () -> Unit = {}
  private var decisions = 0

  @Before fun configureAgent() {
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    disconnect = ConnectedAccessibility.start(app)
    restoreTransport = transport.install()
  }

  @After fun clear() { disconnect(); restoreTransport() }

  private fun viewModel(choice: String) = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(),
    hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { decisions++; SemanticDecision(choice, .99, .99, .99, .99) }),
    groqFallback = StructuredCommandExtractor { error("No fallback expected") }).also { it.network = { com.example.phone.NetworkAccess.VALIDATED } }

  @Test fun anExplicitDestinationSendsItsBodyOnceWithoutAskingGemini() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = viewModel("general_query")
    try {
      var sent = 0
      vm.updateFloatingText("Mandáselo al Dot: revisá los pendientes del taller")
      vm.sendFloatingText { sent++ }
      advanceUntilIdle()
      assertEquals(listOf("revisá los pendientes del taller"), transport.texts)
      assertEquals(1, sent)
      assertEquals(0, decisions)
      assertNull(vm.floatingAssistant.value.instinctChoice)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun anUndeterminedDestinationWaitsOnTheCardAndTheAnswerSendsTheOriginalOnce() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = viewModel("ambiguous")
    try {
      var sent = 0
      vm.updateFloatingText("lo del viernes")
      vm.sendFloatingText { sent++ }
      advanceUntilIdle()
      assertEquals(1, decisions)
      assertEquals("lo del viernes", vm.floatingAssistant.value.instinctChoice)
      assertNull(vm.floatingAssistant.value.destinationSuggestion)
      assertEquals(0, transport.requests)
      // The person answers with words: the card's request goes, not the answer.
      vm.updateFloatingText("Mandáselo al Dot")
      vm.sendFloatingText { sent++ }
      advanceUntilIdle()
      assertEquals(listOf("lo del viernes"), transport.texts)
      assertEquals(1, sent)
      assertEquals(1, decisions)
      assertNull(vm.floatingAssistant.value.instinctChoice)
      // A late tap on the card that is gone sends nothing more.
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.TEXT) { sent++ }
      advanceUntilIdle()
      assertEquals(1, sent)
      assertEquals(1, transport.requests)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun cancellingTheCardSendsNothing() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = viewModel("ambiguous")
    try {
      vm.updateFloatingText("lo del viernes")
      vm.sendFloatingText { fail("Nothing is sent before a choice") }
      advanceUntilIdle()
      vm.updateFloatingText("No, dejalo")
      vm.sendFloatingText { fail("Cancelled") }
      advanceUntilIdle()
      assertNull(vm.floatingAssistant.value.instinctChoice)
      assertEquals(0, transport.requests)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun chatGptHandoffsFinishOnceForAutomaticAndManualRouting() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val component = ComponentName("com.openai.chatgpt", "com.openai.chatgpt.MainActivity")
    shadowOf(app.packageManager).apply {
      addActivityIfNotPresent(component)
      addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SEND).apply { addDataType("text/plain") })
    }
    val vm = viewModel("ambiguous")
    val log = RoutedRequests.of(app)
    try {
      var dispatched = 0
      vm.updateFloatingText("Preguntale a ChatGPT qué es RAG")
      vm.sendFloatingText { dispatched++ }
      advanceUntilIdle()
      val first = log.list().single()
      assertEquals(RouteState.HANDED_OFF, first.state)
      assertEquals(Destination.CHATGPT, first.destination)
      assertTrue(first.original.orEmpty().contains("qué es RAG", ignoreCase = true))
      assertEquals(1, dispatched)
      assertEquals(0, decisions)
      assertEquals(Intent.ACTION_SEND, shadowOf(app).nextStartedActivity.action)

      vm.updateFloatingText("lo del viernes")
      vm.sendFloatingText { fail("Wait for a destination") }
      advanceUntilIdle()
      vm.chooseInstinctSend(MainViewModel.InstinctChoice.CHATGPT) { dispatched++ }
      advanceUntilIdle()
      assertEquals(2, dispatched)
      assertEquals(Intent.ACTION_SEND, shadowOf(app).nextStartedActivity.action)

      vm.dismissFloatingAssistant()
      // No composer or response appears. Advancing past the accessibility window cannot change the activity.
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))
      advanceUntilIdle()
      val rows = log.list()
      assertEquals(2, rows.size)
      assertTrue(rows.all { it.destination == Destination.CHATGPT && it.state == RouteState.HANDED_OFF })
      assertEquals(setOf(first.original, "lo del viernes"), rows.map { it.original }.toSet())
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(0, transport.requests)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /** ChatGPT is not installed here: a confident ChatGPT query is never replaced by the Dot; it waits on the card. */
  @Test fun aMissingDestinationIsNeverReplacedByAnother() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val chatGpt = viewModel("general_query")
    try {
      chatGpt.updateFloatingText("che, qué onda con la final de anoche")
      chatGpt.sendFloatingText { fail("ChatGPT is missing") }
      advanceUntilIdle()
      assertEquals("che, qué onda con la final de anoche", chatGpt.floatingAssistant.value.instinctChoice)
      assertEquals(Destination.CHATGPT, chatGpt.floatingAssistant.value.destinationSuggestion)
      assertEquals(1, decisions)
      assertEquals(0, transport.requests)
      assertNull(shadowOf(app).nextStartedActivity)
      chatGpt.chooseInstinctSend(MainViewModel.InstinctChoice.CHATGPT) { fail("ChatGPT is missing") }
      advanceUntilIdle()
      val failed = RoutedRequests.of(app).list().single()
      assertEquals(RouteState.FAILED, failed.state)
      assertNotNull(failed.failure)
      chatGpt.dismissFloatingAssistant()
      assertEquals(failed, RoutedRequests.of(app).list().single())
    } finally { chatGpt.dismissFloatingAssistant(); resetMainForTest() }
  }
}
