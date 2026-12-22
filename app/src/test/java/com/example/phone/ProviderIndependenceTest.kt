package com.example.phone

import com.example.ai.AiFunction
import com.example.ai.AiFunctionChoice
import com.example.ai.AiModelCatalog
import com.example.ai.AiModelCenter
import com.example.ai.AiModelConfig
import com.example.ai.AiProfile
import com.example.ai.AiReasoning
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * PR 2 of the AI consolidation (docs/MODELOS-IA.md): one configuration per request, GPT-OSS 20B without Gemini, and
 * the alternative interpretation's prompts fitted to each function. Fakes only; virtual time where time matters.
 */
class ProviderIndependenceTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  private class Groq(private val answer: InterpretationResult) : StructuredCommandExtractor {
    var calls = 0
    var expected: String? = null
    override suspend fun extract(text: String): List<PhoneCommand> = error("interpret only")
    override suspend fun interpret(request: InterpretationRequest): InterpretationResult {
      calls++
      expected = currentCoroutineContext()[ExpectedChoice]?.choice
      return answer
    }
  }

  // ---- One configuration per request ----

  @Test fun aRequestKeepsTheConfigurationItStartedWith() = runBlocking {
    AiModelCenter.publish(AiModelConfig())
    withContext(AiModelCenter.snapshot()) {
      // Ajustes changes the extraction model while the request runs: this request keeps the one it started with.
      AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION,
        AiFunctionChoice(AiModelCatalog.HELIUM.id, null, false, AiReasoning.LOW)))
      assertEquals(AiModelCatalog.FLASH_LITE_35, AiModelCenter.requestPlan(AiFunction.EXTRACTION).primary)
    }
    // The next request uses the new one.
    assertEquals(AiModelCatalog.HELIUM, AiModelCenter.requestPlan(AiFunction.EXTRACTION).primary)
  }

  @Test fun soloLocalAppliesAtOnceEvenMidRequest() = runBlocking {
    AiModelCenter.publish(AiModelConfig())
    withContext(AiModelCenter.snapshot()) {
      AiModelCenter.publish(AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true))
      assertFalse(AiModelCenter.requestPlan(AiFunction.EXTRACTION).remote)
      assertTrue(AiModelCenter.requestPlan(AiFunction.ALTERNATIVE).steps.isEmpty())
    }
  }

  @Test fun theCoordinatorPlansEveryStageWithOneSnapshot() = runTest {
    AiModelCenter.publish(AiModelConfig())
    val groq = Groq(InterpretationResult.Plan(listOf(PhoneCommand.Timer(600)), fallback = true))
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      // Rápido is saved while Decisions answers: the alternative interpretation stays on for this request.
      AiModelCenter.publish(AiModelConfig(AiProfile.FAST, explicit = true))
      throw DecisionException("5xx", GeminiFailureKind.SERVER)
    }), StructuredCommandExtractor { error("No primary extraction") }, fallback = groq)
    val result = coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertEquals(1, groq.calls)
    assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
  }

  // ---- GPT-OSS 20B without Gemini ----

  @Test fun withoutGeminiGroqInterpretsDirectlyInOneCall() = runTest {
    var decisions = 0
    val groq = Groq(InterpretationResult.Plan(listOf(PhoneCommand.Timer(600)), fallback = true))
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ false }, DecisionClassifier { decisions++; error("off") }),
      StructuredCommandExtractor { error("No Gemini extraction") }, fallback = groq, directAlternative = { true })
    val result = coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertEquals(0, decisions)
    assertEquals(1, groq.calls)
    // A model proposal still goes through the usual confirmation (a plan, never a direct execution).
    assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
  }

  @Test fun aDestinationFromGroqAloneIsOnlyASuggestion() = runTest {
    val groq = Groq(InterpretationResult.External(Destination.CHATGPT, DeliveryMode.AUTO, DestinationBasis.DECISIONS))
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ false }, DecisionClassifier { error("off") }),
      StructuredCommandExtractor { error("No Gemini extraction") }, fallback = groq, directAlternative = { true })
    val result = coordinator.interpret(InterpretationRequest("lo de Boedo"), PhoneRoute.Instinct)
    val external = result as InterpretationResult.External
    assertEquals(DeliveryMode.CONFIRM, external.mode)
    assertEquals(DestinationBasis.FALLBACK, external.basis)
  }

  @Test fun withoutGroqOrWithRapidoNothingChanges() = runTest {
    val groq = Groq(InterpretationResult.Plan(listOf(PhoneCommand.Timer(600)), fallback = true))
    val off = GeminiCoordinator(HybridPhoneRouter({ false }, DecisionClassifier { error("off") }),
      StructuredCommandExtractor { error("No Gemini extraction") }, fallback = groq, directAlternative = { false })
    assertTrue(off.interpret(InterpretationRequest("contame algo"), PhoneRoute.Instinct) is InterpretationResult.External)
    AiModelCenter.publish(AiModelConfig(AiProfile.FAST, explicit = true))
    val fast = GeminiCoordinator(HybridPhoneRouter({ false }, DecisionClassifier { error("off") }),
      StructuredCommandExtractor { error("No Gemini extraction") }, fallback = groq, directAlternative = { true })
    fast.interpret(InterpretationRequest("contame algo"), PhoneRoute.Instinct)
    assertEquals(0, groq.calls)
  }

  @Test fun localOrdersNeverReachGroqEvenWithoutGemini() = runTest {
    val groq = Groq(InterpretationResult.Plan(listOf(PhoneCommand.Torch(false)), fallback = true))
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ false }, DecisionClassifier { error("off") }),
      StructuredCommandExtractor { error("No Gemini extraction") }, fallback = groq, directAlternative = { true })
    val result = coordinator.interpret(InterpretationRequest("prendé la linterna"), PhoneRoute.Local(PhoneCommand.Torch(true)))
    assertEquals(PhoneCommand.Torch(true), (result as InterpretationResult.Direct).command)
    assertEquals(0, groq.calls)
  }

  @Test fun theFallbackAfterAKnownChoiceNarrowsItsSchema() = runTest {
    val groq = Groq(InterpretationResult.Plan(listOf(PhoneCommand.Timer(600)), fallback = true))
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("timer", .99, .99, .99, .99) }),
      StructuredCommandExtractor { throw DecisionException("5xx", GeminiFailureKind.SERVER) }, fallback = groq)
    coordinator.interpret(InterpretationRequest("tirame un timer de diez minutos"), PhoneRoute.Instinct)
    assertEquals("timer", groq.expected)
  }

  // ---- GPT-OSS 20B prompts and validation ----

  @Test fun aKnownChoiceSendsOnlyItsSchema() {
    val verifier = GroqIntentVerifier({ "key" })
    val now = java.util.Calendar.getInstance()
    val request = InterpretationRequest("tirame un timer de diez minutos", now = now)
    val full = verifier.extractionPrompt(request, null)
    val narrowed = verifier.extractionPrompt(request, "timer")
    println("GPTOSS_PROMPT full_chars=${full.length} timer_chars=${narrowed.length} " +
      "alarm_chars=${verifier.extractionPrompt(InterpretationRequest("poneme una alarma a las 7"), "alarm").length} " +
      "calendar_chars=${verifier.extractionPrompt(InterpretationRequest("agendá dentista mañana a las 10"), "calendar").length}")
    assertTrue(narrowed.length * 2 < full.length)
    assertTrue("\"timer\"" in narrowed)
    assertFalse("\"alarm\"" in narrowed)
    assertFalse("general_query" in narrowed.substringAfter("esquema:"))
    // Several steps, a draft or a workflow keep the whole catalogue.
    assertEquals(full, verifier.extractionPrompt(InterpretationRequest("prendé la linterna y poné un timer de diez minutos", now = now), "timer"))
    assertEquals(full, verifier.extractionPrompt(request, "workflow"))
  }

  @Test fun outputBudgetFollowsTheNumberOfSteps() {
    assertEquals(2_560, GroqIntentVerifier.completionTokens(InterpretationRequest("poné un timer de diez minutos")))
    fun draft(n: Int) = InterpretationRequest("seguí", DraftPlan((1..n).map { CommandDraft("s$it", JSONObject().put("type", "timer").put("seconds", 60)) }))
    assertEquals(2_560, GroqIntentVerifier.completionTokens(draft(2)))
    assertTrue(GroqIntentVerifier.completionTokens(draft(6)) > 2_560)
    assertEquals(4_096, GroqIntentVerifier.completionTokens(draft(10)))
  }

  @Test fun anAnswerWithTextAfterTheObjectIsInvalid() {
    assertEquals(true, GroqIntentVerifier.strictObject(" {\"confirmed\":true}\n").get("confirmed"))
    for (bad in listOf("{\"confirmed\":true} sí", "{\"confirmed\":true}{}", "[true]", "sí"))
      assertTrue(bad, runCatching { GroqIntentVerifier.strictObject(bad) }.isFailure)
  }

  @Test fun aVerificationWithExtraTextIsAFailureNeverAConfirmation() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(200, groq("{\"confirmed\":true} ok")) }
    val result = GroqIntentVerifier({ "key" }, http).confirm(InterpretationRequest("prendé la linterna"), "torch_on")
    assertTrue(result is VerificationResult.Failed)
  }

  @Test fun aNarrowedProposalCannotSwitchToARegistryIntent() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(200, groq("{\"kind\":\"intent\",\"choice\":\"weather\"}")) }
    val error = runCatching {
      withContext(ExpectedChoice("timer")) { GroqIntentVerifier({ "key" }, http).interpret(InterpretationRequest("tirame un timer")) }
    }.exceptionOrNull()
    assertEquals(GeminiFailureKind.INVALID_RESPONSE, (error as DecisionException).kind)
  }

  private fun groq(content: String) = JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
    .put("message", JSONObject().put("content", content)))).toString()
}
