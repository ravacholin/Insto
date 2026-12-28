package com.example.phone

import com.example.ai.AiFunction
import com.example.ai.AiFunctionChoice
import com.example.ai.AiFunctionStats
import com.example.ai.AiModelCatalog
import com.example.ai.AiModelCenter
import com.example.ai.AiModelConfig
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What each reader says of itself: whether it can answer a request, and which of its answers count as a success. */
class ReaderMetricsTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  private fun groq(content: String) = GroqIntentVerifier({ "clave" }, FakeHttp { FakeHttp.Reply(200, JSONObject().put("choices", JSONArray().put(JSONObject()
    .put("finish_reason", "stop").put("message", JSONObject().put("content", content)))).toString()) })
  private fun counted(function: AiFunction) = AiFunctionStats.snapshot().getValue(function).let { it.calls to it.successes }
  private val request = InterpretationRequest("necesito luz acá")

  @Test fun groqCountsAVerificationOnlyOnceItIsDecoded() = runBlocking {
    for (bad in listOf("""{"confirmed":"tal vez"}""", "no es JSON", """{"confirmed":true,"otro":1}"""))
      assertTrue(bad, groq(bad).confirm(request, "torch_on") is VerificationResult.Failed)
    assertEquals(3L to 0L, counted(AiFunction.VERIFICATION))
    assertEquals(VerificationResult.Denied, groq("""{"confirmed":false}""").confirm(request, "torch_on"))
    assertEquals(4L to 1L, counted(AiFunction.VERIFICATION))
  }

  @Test fun groqCountsAReadingOnlyOnceItIsDecoded() = runBlocking {
    suspend fun read(content: String) = runCatching { groq(content).attempts(request).single().read(RequestContract.Input(request, PhoneRoute.Instinct)) }
    assertTrue(read("""{"kind":"otro"}""").isFailure)
    assertTrue(runCatching { groq("""{"kind":"otro","steps":[]}""").interpret(request) }.isFailure)
    assertEquals(2L to 0L, counted(AiFunction.ALTERNATIVE))
    assertTrue(read("""{"kind":"general_query"}""").isSuccess)
    assertTrue(runCatching { groq("""{"kind":"general_query","steps":[]}""").interpret(request) }.isSuccess)
    assertEquals(4L to 2L, counted(AiFunction.ALTERNATIVE))
  }

  /** Personalizado, with one of the two functions left to the phone's rules: who is asked depends on the request. */
  @Test fun geminiIsReadyForExactlyTheRequestsItWouldBeAskedAbout() = runBlocking {
    val simple = InterpretationRequest("necesito luz acá")
    val complex = InterpretationRequest("necesito luz acá y después bajá un poco la música")
    val plan = """{"kind":"plan","unrepresented":[],"steps":[{"id":"s1","command":{"type":"torch","enabled":true}},
      {"id":"s2","command":{"type":"volume","operation":"DOWN"}}]}"""
    for ((off, reads) in listOf(AiFunction.EXTRACTION to complex, AiFunction.COMPLEX to simple)) {
      AiModelCenter.publish(AiModelConfig().withChoice(off, AiFunctionChoice(AiModelCatalog.PHONE_RULES.id, null, false, null)))
      val http = FakeHttp { FakeHttp.Reply(200, JSONObject().put("candidates", JSONArray().put(JSONObject().put("finishReason", "STOP")
        .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text",
          if (reads === complex) plan else """{"kind":"general_query"}""")))))).toString()) }
      val client = StructuredCommandClient({ "clave" }, http)
      val coordinator = GeminiCoordinator(HybridPhoneRouter({ false }, DecisionClassifier { error("Decisions") }), StructuredCommandExtractor { error("clásico") },
        readers = listOf(client), modelFirst = { true })
      val result = coordinator.interpret(reads, PhoneCommandParser { Calendar.getInstance() }.parse(reads.text))
      assertEquals("$off off: $result", 1, http.exchanges.size)
      for (request in listOf(simple, complex)) assertEquals(request === reads, client.attempts(request).isNotEmpty())
    }
  }
}
