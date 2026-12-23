package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiProvider
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationRequest
import com.example.phone.NotesStore
import com.example.phone.ReadAttempt
import com.example.phone.RequestContract
import com.example.phone.RequestReader
import com.example.phone.StructuredCommandExtractor
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «IA primero» through the panel: a request its grammars read in part reaches the model, and nothing runs before «Confirmar». */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModelFirstFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}

  @Before fun install() { restoreTransport = transport.install() }
  @After fun restore() { restoreTransport() }

  private class Model(private val answer: String?) : StructuredCommandExtractor by StructuredCommandExtractor({ error("sin extractor clásico") }), RequestReader {
    var calls = 0
    override fun ready() = true
    override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(AiProvider.GEMINI, "simulado") {
      calls++
      RequestContract.parse(JSONObject(answer ?: throw DecisionException("Sin respuesta.", GeminiFailureKind.TIMEOUT)))
    })
  }

  private fun TestScope.say(model: Model, text: String, check: (MainViewModel) -> Unit) {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(), structuredExtractor = model,
      hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions no es un paso previo") }))
    try {
      vm.updateFloatingText(text); vm.sendFloatingText { fail("no se envía") }; runCurrent()
      val deadline = System.nanoTime() + 5_000_000_000L
      while (!vm.floatingAssistant.value.needsConfirmation && System.nanoTime() < deadline) { Thread.sleep(10); runCurrent() }
      check(vm)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun aListThatSwallowedAnotherOrderIsReadByTheModelAndConfirmed() = runTest {
    val model = Model("""{"kind":"plan","unrepresented":[],"steps":[{"id":"s1","command":{"type":"list_add","list":"súper","items":["fideos"]}},
      {"id":"s2","command":{"type":"torch","enabled":true}}]}""")
    say(model, "Agregá fideos a la lista del súper y necesito luz") { vm ->
      assertEquals(1, model.calls)
      assertTrue("${vm.floatingAssistant.value}", vm.floatingAssistant.value.needsConfirmation)
      assertTrue(NotesStore.of(app).read().lists.all { it.items.isEmpty() })
    }
  }

  @Test fun whenNoModelAnswersTheGrammarReadsItAndSaysAPartMayBeMissing() = runTest {
    val model = Model(null)
    say(model, "Agregá fideos a la lista del súper y mandale a mamá que llego tarde") { vm ->
      assertEquals(1, model.calls)
      assertTrue("${vm.floatingAssistant.value}", vm.floatingAssistant.value.needsConfirmation && "puede faltar una parte" in vm.floatingAssistant.value.status.orEmpty())
      assertTrue(NotesStore.of(app).read().lists.all { it.items.isEmpty() })
    }
  }
}
