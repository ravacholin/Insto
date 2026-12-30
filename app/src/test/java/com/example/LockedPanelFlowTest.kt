package com.example

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.HybridPhoneRouter
import com.example.phone.RouteState
import com.example.phone.RoutedRequests
import com.example.phone.SemanticDecision
import com.example.phone.StructuredCommandExtractor
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import com.example.ui.MainViewModel.InstinctChoice
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 1.102.0: the panel on a locked phone, by its real exits: the router's, the destination card's, the agent's buttons and
 * the web search. Nothing leaves nor is recorded as sent before the unlock, and each leaves once after it. The rules of
 * the wait itself are in [com.example.ui.OutboundGateTest] (JVM).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LockedPanelFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}
  private val log get() = RoutedRequests.of(app)

  @Before fun configure() {
    restoreTransport = transport.install()
    val component = ComponentName("com.openai.chatgpt", "com.openai.chatgpt.MainActivity")
    shadowOf(app.packageManager).apply {
      addActivityIfNotPresent(component)
      addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SEND).apply { addDataType("text/plain") })
    }
  }

  @After fun clear() { restoreTransport(); lock(false) }

  private fun lock(locked: Boolean) = shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(locked)

  private fun TestScope.say(vm: MainViewModel, text: String) {
    vm.updateFloatingText(text)
    vm.sendFloatingText {}
    // Not until idle: the wait for the unlock is virtual time too, and it would lapse.
    runCurrent()
  }

  private fun TestScope.unlock(vm: MainViewModel) {
    val operation = checkNotNull(vm.floatingAssistant.value.unlockRequest) { vm.floatingAssistant.value.toString() }
    assertTrue(vm.claimUnlockRequest(operation))
    lock(false)
    vm.onUnlockResult(operation, true)
    vm.onUnlockResult(operation, true)
    runCurrent()
  }

  @Test fun nothingLeavesALockedPhoneAndEachRequestLeavesOnceAfterTheUnlock() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    var decisions = 0
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(),
      hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { decisions++; SemanticDecision("ambiguous", .99, .99, .99, .99) }),
      groqFallback = StructuredCommandExtractor { error("No fallback expected") }).also { it.network = { com.example.phone.NetworkAccess.VALIDATED } }
    try {
      advanceUntilIdle()
      // The router's own delivery: held before the activity records it.
      lock(true)
      say(vm, "Mandáselo al Dot: revisá los pendientes del taller")
      assertEquals(0, transport.requests)
      assertTrue(log.list().isEmpty())
      // The agent's name is read again in the background when the app starts: its exact words are in OutboundGateTest.
      val held = vm.floatingAssistant.value.status.orEmpty()
      assertTrue(held, held.startsWith("Desbloqueá el teléfono para mandárselo a ") && !held.contains("ChatGPT"))
      unlock(vm)
      assertEquals(listOf("revisá los pendientes del taller"), transport.texts)
      assertEquals(1, log.list().size)

      // About that request, its state is answered on a locked phone; its text is not.
      lock(true)
      say(vm, "¿ya respondió?")
      assertNull(vm.floatingAssistant.value.unlockRequest)
      assertNotNull(vm.floatingAssistant.value.answer)
      assertFalse(vm.floatingAssistant.value.toString().contains("pendientes del taller"))
      say(vm, "¿por qué fue ahí?")
      assertNotNull(vm.floatingAssistant.value.unlockRequest)
      assertFalse(vm.floatingAssistant.value.toString().contains("pendientes del taller"))
      unlock(vm)
      assertTrue(vm.floatingAssistant.value.toString().contains("pendientes del taller"))

      // The card: cancelling the unlock keeps it with its request; the next choice leaves once, by the same record.
      lock(true)
      say(vm, "lo del viernes")
      assertEquals("lo del viernes", vm.floatingAssistant.value.instinctChoice)
      vm.chooseInstinctSend(InstinctChoice.CHATGPT) {}
      runCurrent()
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(RouteState.ASKING, log.latest()?.state)
      vm.cancelUnlock()
      runCurrent()
      assertEquals("lo del viernes", vm.floatingAssistant.value.instinctChoice)
      assertEquals("Desbloqueá el teléfono para mandárselo a ChatGPT.", vm.floatingAssistant.value.error)
      vm.chooseInstinctSend(InstinctChoice.CHATGPT) {}
      vm.chooseInstinctSend(InstinctChoice.CHATGPT) {}
      runCurrent()
      unlock(vm)
      assertEquals(Intent.ACTION_SEND, shadowOf(app).nextStartedActivity?.action)
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(RouteState.HANDED_OFF, log.latest()?.state)
      assertEquals(2, log.list().size)
      assertEquals("no model is asked again", 1, decisions)

      // The agent's buttons, and a text edited while it waited.
      lock(true)
      vm.updateFloatingText("un texto a mano")
      vm.openFloatingInstinct {}
      vm.openFloatingInstinctManually {}
      runCurrent()
      vm.updateFloatingText("un texto a mano, cambiado")
      assertNull(vm.floatingAssistant.value.unlockRequest)
      lock(false)
      runCurrent()
      assertEquals(1, transport.requests)
      assertEquals(0, transport.opened)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }
}
