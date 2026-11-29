package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.*
import com.example.context.ScreenAnswerClient
import com.example.context.ScreenContext
import com.example.context.ScreenContextBridge
import com.example.context.ScreenContextSettings
import com.example.context.ScreenEntities
import com.example.phone.FakeHttp
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** «Preguntarle a la pantalla»: Groq answers in the panel, which stays open; failures and late answers keep the request. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScreenAnswerFlowTest {
  private class Capture : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start(): Result<Unit> = Result.success(Unit)
    override fun finish(): RecordedAudio? = null
    override fun cancel() {}
  }

  private val screenText = "La nota dice que el tren sale a las 9 del andén 2."

  private fun read(id: String) = ScreenContextBridge.Delivery(id, ScreenContextBridge.Capture.Read(
    ScreenContext("Chrome", "com.android.chrome", "Nota", null, screenText, ScreenEntities.extract(screenText), false, 0)), 0)

  private fun completion(text: String) = JSONObject().put("choices", JSONArray().put(JSONObject()
    .put("finish_reason", "stop").put("message", JSONObject().put("role", "assistant").put("content", text)))).toString()

  /** The answer comes back from OkHttp's threads; the main (test) dispatcher runs its continuation. */
  private fun TestScope.await(vm: MainViewModel, condition: (FloatingAssistantState) -> Boolean) {
    repeat(500) {
      runCurrent()
      if (condition(vm.floatingAssistant.value)) return
      Thread.sleep(10)
    }
    fail("Condition not reached: ${vm.floatingAssistant.value}")
  }

  private fun TestScope.panel(app: Application, http: FakeHttp, id: String): MainViewModel {
    val vm = MainViewModel(app, Capture(), StandardTestDispatcher(testScheduler),
      screenAnswers = ScreenAnswerClient({ "gsk_test" }, http))
    vm.expectScreenContext(id)
    vm.attachScreenContext(read(id), now = 0)
    return vm
  }

  @Test fun theAnswerIsShownInThePanelWithoutClosingIt() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    ScreenContextSettings(app).setGroqConsent(true)
    val http = FakeHttp { FakeHttp.Reply(200, completion("El tren sale a las 9, andén 2.")) }
    val vm = panel(app, http, "ans-1")
    try {
      vm.updateFloatingText("Resumime esto")
      vm.sendFloatingText { fail("The panel stays open with the answer") }
      await(vm) { it.screenAnswer?.text != null }

      val state = vm.floatingAssistant.value
      assertEquals("El tren sale a las 9, andén 2.", state.screenAnswer?.text)
      assertEquals(FloatingMode.IDLE, state.mode)
      assertFalse(state.queryPreview)
      assertFalse(state.needsConfirmation)
      assertNull(state.error)
      assertNotNull(state.screenContext)
      // Nothing goes to WhatsApp or Instinct.
      assertNull(shadowOf(app).nextStartedActivity)
      assertEquals(1, http.exchanges.size)
      val exchange = http.last
      assertEquals("/openai/v1/chat/completions", exchange.path)
      assertEquals("Bearer gsk_test", exchange.header("Authorization"))
      val user = JSONObject(exchange.bodyText()).getJSONArray("messages").getJSONObject(1).getString("content")
      assertTrue(user.startsWith("Pedido del usuario: Resumime esto"))
      assertTrue(screenText in user.substringAfter("<pantalla>").substringBefore("</pantalla>"))
      assertTrue(http.closed)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun theFirstTimeNothingLeavesBeforeConsent() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val http = FakeHttp { FakeHttp.Reply(200, completion("Respuesta")) }
    val vm = panel(app, http, "ans-2")
    try {
      vm.updateFloatingText("Traducilo al inglés")
      vm.sendFloatingText { fail("The panel stays open") }
      advanceUntilIdle()
      assertTrue(vm.floatingAssistant.value.needsScreenConsent)
      assertTrue(http.exchanges.isEmpty())

      vm.respondScreenConsent(true)
      await(vm) { it.screenAnswer?.text != null }
      assertTrue(ScreenContextSettings(app).groqConsent())
      assertEquals(1, http.exchanges.size)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun aFailureKeepsTheRequestAndARetrySendsItOnce() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    ScreenContextSettings(app).setGroqConsent(true)
    val down = java.util.concurrent.atomic.AtomicBoolean(true)
    val http = FakeHttp { if (down.get()) FakeHttp.Reply(503) else FakeHttp.Reply(200, completion("Ahora sí.")) }
    val vm = panel(app, http, "ans-3")
    try {
      vm.updateFloatingText("Resumime esto")
      vm.sendFloatingText { fail("The panel stays open") }
      await(vm) { it.screenAnswer?.canRetry == true }

      val failed = vm.floatingAssistant.value
      assertEquals("Resumime esto", failed.text)
      assertEquals(FloatingMode.TYPING, failed.mode)
      assertNotNull(failed.error)
      assertNull(failed.screenAnswer?.text)
      assertEquals(1, http.exchanges.size)

      down.set(false)
      vm.retryScreenAnswer()
      await(vm) { it.screenAnswer?.text != null }
      assertEquals("Ahora sí.", vm.floatingAssistant.value.screenAnswer?.text)
      assertEquals(2, http.exchanges.size)
      // A second tap after the answer sends nothing more.
      vm.retryScreenAnswer(); runCurrent()
      assertEquals(2, http.exchanges.size)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun aLateAnswerOfAPausedRequestIsNeverShown() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    ScreenContextSettings(app).setGroqConsent(true)
    val release = CountDownLatch(1)
    val http = FakeHttp { release.await(5, TimeUnit.SECONDS); FakeHttp.Reply(200, completion("Respuesta vieja")) }
    val vm = panel(app, http, "ans-4")
    try {
      vm.updateFloatingText("Resumime esto")
      vm.sendFloatingText { fail("The panel stays open") }
      await(vm) { it.screenAnswer?.loading == true && http.exchanges.size == 1 }
      assertEquals(FloatingMode.SENDING, vm.floatingAssistant.value.mode)

      vm.pauseFloatingAssistant()
      release.countDown()
      repeat(40) { runCurrent(); Thread.sleep(10) }

      val state = vm.floatingAssistant.value
      assertNull(state.screenAnswer?.text)
      assertEquals(true, state.screenAnswer?.canRetry)
      assertEquals("Resumime esto", state.text)
      assertNotEquals(FloatingMode.SENDING, state.mode)
    } finally { release.countDown(); vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun withoutAScreenARequestAboutItIsNotSentToInstinct() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val http = FakeHttp { FakeHttp.Reply(200, completion("No debería")) }
    val vm = MainViewModel(app, Capture(), StandardTestDispatcher(testScheduler), screenAnswers = ScreenAnswerClient({ "gsk" }, http))
    try {
      vm.updateFloatingText("Resumime esto")
      vm.sendFloatingText { fail("Nothing is sent without a screen") }
      advanceUntilIdle()
      val state = vm.floatingAssistant.value
      assertEquals("No veo la pantalla. Abrime con el gesto del asistente.", state.error)
      assertTrue(state.screenHint)
      assertTrue(http.exchanges.isEmpty())
      assertNull(shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }
}
