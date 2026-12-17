package com.example.phone

import com.example.ai.AiCallTrace
import com.example.ai.AiDisposition
import com.example.ai.AiFailure
import com.example.ai.AiFailureClass
import com.example.ai.AiFunction
import com.example.ai.AiFunctionChoice
import com.example.ai.AiModelCatalog
import com.example.ai.AiModelCenter
import com.example.ai.AiModelConfig
import com.example.ai.AiProbe
import com.example.ai.AiProfile
import com.example.ai.AiProvider
import com.example.ai.AiReasoning
import com.example.ai.AiRecoveryPolicy
import com.example.ai.AiRequestConfig
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * PR «Robustez y consolidación» of Gemini Decision 2: per-request configuration, the provider's safety refusals, the
 * Lab's isolation from the panel's circuits and the shared diagnosis. JVM only, no Robolectric, no real provider.
 */
class GeminiRobustnessTest {
  @Before fun setUp() {
    AiModelCenter.resetForTest()
    DecisionsModels.availability.reset()
    DecisionsModels.simulationAvailability.reset()
  }

  @After fun tearDown() {
    AiModelCenter.resetForTest()
    DecisionsModels.availability.reset()
    DecisionsModels.simulationAvailability.reset()
  }

  private fun decisionsBody(choice: String, usage: Boolean = false): String {
    val probabilities = JSONObject()
    val choices = GeminiDecisionsClient.choices.keys
    choices.forEach { probabilities.put(it, if (it == choice) 1.0 else 0.0) }
    return JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", choice).put("probabilities", probabilities).put("confidence", 1.0))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", 1.0).put("confidence", 1.0)))
      .apply { if (usage) put("usage", JSONObject().put("total_input_tokens", 812).put("total_output_tokens", 0).put("total_tokens", 812)) }
      .toString()
  }

  private fun extraction(text: String, finish: String = "STOP") = JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("finishReason", finish).put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))))
    .toString()

  private val timerPlan = """{"kind":"plan","steps":[{"id":"s1","command":{"type":"timer","seconds":600}}]}"""

  private fun custom(classification: String, extraction: String) = AiModelConfig()
    .withChoice(AiFunction.CLASSIFICATION, AiFunctionChoice(classification, null, false, null))
    .withChoice(AiFunction.EXTRACTION, AiFunctionChoice(extraction, null, false, AiReasoning.MINIMAL))

  // --- 1. Configuración por pedido

  @Test fun decisionsModelsPlansTheConfigurationItIsGivenNotTheOneInForce() {
    AiModelCenter.publish(custom(AiModelCatalog.DECISION_2.id, AiModelCatalog.FLASH_LITE_35.id))
    val requested = custom(AiModelCatalog.DECISION_1.id, AiModelCatalog.FLASH_LITE_31.id)
    assertEquals(listOf("gemini-decision-1"), AiModelCenter.decisionsModels(DecisionsModelMode.AUTO, requested))
    assertEquals(listOf("gemini-decision-2"), AiModelCenter.decisionsModels(DecisionsModelMode.AUTO))
    // Solo local plans no Decisions model, whatever was chosen by hand.
    assertEquals(emptyList<String>(), AiModelCenter.decisionsModels(DecisionsModelMode.AUTO, requested.copy(profile = AiProfile.LOCAL_ONLY)))
  }

  @Test fun aRequestKeepsItsModelsWhenAjustesChangeWhileItIsInterpreted() = runBlocking {
    val started = custom(AiModelCatalog.DECISION_1.id, AiModelCatalog.FLASH_LITE_31.id)
    AiModelCenter.publish(started)
    val http = FakeHttp { exchange ->
      if (exchange.path.endsWith("/decisions")) {
        // Ajustes change while Decisions answers: the request goes on with the models it started with.
        AiModelCenter.publish(custom(AiModelCatalog.DECISION_2.id, AiModelCatalog.FLASH_LITE_35.id))
        FakeHttp.Reply(200, decisionsBody("timer"))
      } else FakeHttp.Reply(200, extraction(timerPlan))
    }
    val decisions = GeminiDecisionsClient({ "key" }, http, models = { AiModelCenter.decisionsModels(DecisionsModelMode.AUTO, it) })
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, decisions), StructuredCommandClient({ "key" }, http),
      speculation = FallbackSpeculation.NEVER)
    val result = coordinator.interpret(InterpretationRequest("necesito que me avises dentro de un rato largo"), PhoneRoute.Instinct)
    assertTrue(result.toString(), result is InterpretationResult.Plan || result is InterpretationResult.Direct)
    assertEquals("gemini-decision-1", JSONObject(http.exchanges.first().bodyText()).getString("model"))
    assertTrue(http.exchanges.last().url, http.exchanges.last().url.contains("gemini-3.1-flash-lite"))
    // The next request uses the new configuration at once.
    assertEquals(listOf("gemini-decision-2"), AiModelCenter.decisionsModels(DecisionsModelMode.AUTO))
  }

  @Test fun soloLocalAppliesAtOnceEvenToARequestAlreadyInterpreting() = runBlocking {
    AiModelCenter.publish(AiModelConfig())
    val http = FakeHttp { exchange ->
      if (exchange.path.endsWith("/decisions")) {
        AiModelCenter.publish(AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true))
        FakeHttp.Reply(200, decisionsBody("timer"))
      } else error("Nothing may be uploaded after Solo local")
    }
    val decisions = GeminiDecisionsClient({ "key" }, http, models = { AiModelCenter.decisionsModels(DecisionsModelMode.AUTO, it) })
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, decisions), StructuredCommandClient({ "key" }, http),
      speculation = FallbackSpeculation.NEVER)
    val result = coordinator.interpret(InterpretationRequest("necesito que me avises dentro de un rato largo"), PhoneRoute.Instinct)
    assertEquals(1, http.exchanges.size)
    assertFalse(result.toString(), result is InterpretationResult.Plan || result is InterpretationResult.Direct)
  }

  @Test fun requestConfigIsTheStartedOneOutsideSoloLocal() = runBlocking {
    val started = custom(AiModelCatalog.DECISION_1.id, AiModelCatalog.FLASH_LITE_31.id)
    AiModelCenter.publish(AiModelConfig(AiProfile.FAST, explicit = true))
    withContext(AiRequestConfig(started)) {
      assertSame(started, AiModelCenter.requestConfig())
      AiModelCenter.publish(AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true))
      assertEquals(AiProfile.LOCAL_ONLY, AiModelCenter.requestConfig().profile)
    }
  }

  // --- 5. Recuperación: rechazos de seguridad del proveedor

  @Test fun aSafetyRefusalIsFinalAndNeverGoesToAnotherProvider() {
    assertFalse(AiRecoveryPolicy.allowsNext(AiFailure.SAFETY_BLOCK, AiProvider.GEMINI, AiProvider.GROQ))
    assertFalse(AiRecoveryPolicy.allowsNext(AiFailure.SAFETY_BLOCK, AiProvider.GEMINI, AiProvider.GEMINI))
    assertFalse(AiRecoveryPolicy.allowsNext(AiFailure.SAFETY_BLOCK, AiProvider.GEMINI, AiProvider.PHONE))
    assertEquals(AiDisposition.CLARIFY, AiRecoveryPolicy.disposition(AiFailure.SAFETY_BLOCK))
    assertEquals(AiFailureClass.SAFETY, AiFailure.SAFETY_BLOCK.kind)
    assertEquals(AiFailureClass.TRANSPORT, AiFailure.QUOTA.kind)
    assertEquals(AiFailureClass.INVALID_RESPONSE, AiFailure.INVALID_FORMAT.kind)
    assertEquals(AiFailureClass.SEMANTIC, AiFailure.SEMANTIC_REJECTION.kind)
    // A rejected request (a 400 that is not a safety block) may still go to Groq, as before.
    assertTrue(AiRecoveryPolicy.allowsNext(AiFailure.REQUEST_REJECTED, AiProvider.GEMINI, AiProvider.GROQ))
  }

  @Test fun decisionsSafetyBlocksAreRecognizedByTheirDocumentedCodes() {
    for (code in listOf("safety", "prohibited_content", "blocklist", "image_safety", "content_blocked"))
      assertTrue(code, ProviderSafety.isBlockedError("""{"error":{"code":"$code","message":"Request blocked due to safety violations."}}"""))
    assertFalse(ProviderSafety.isBlockedError("""{"error":{"code":400,"message":"Invalid value","status":"INVALID_ARGUMENT"}}"""))
    assertFalse(ProviderSafety.isBlockedError(null))
    assertFalse(ProviderSafety.isBlockedError("not json"))
  }

  @Test fun aDecisionsSafetyBlockIsNotAnsweredByGroqEvenWhenItsExtractionRanAhead() = runBlocking {
    val gemini = FakeHttp.json(400, """{"error":{"code":"safety","message":"Request blocked due to safety violations (harmful content)."}}""")
    val groqCalls = AtomicInteger()
    val groq = StructuredCommandExtractor { groqCalls.incrementAndGet(); listOf(PhoneCommand.Torch(true)) }
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, GeminiDecisionsClient({ "key" }, gemini)),
      StructuredCommandExtractor { error("No Gemini extraction") }, fallback = groq, speculation = FallbackSpeculation.ALWAYS)
    val result = coordinator.interpret(InterpretationRequest("algo que el proveedor bloquea"), PhoneRoute.Instinct)
    assertEquals(1, gemini.exchanges.size)
    assertTrue(result.toString(), result is InterpretationResult.Failure)
    assertEquals(HealthCode.SAFETY_BLOCK, (result as InterpretationResult.Failure).healthCode())
  }

  @Test fun anExtractionSafetyFinishIsNotRetriedWithGroq() = runBlocking {
    val gemini = FakeHttp.json(200, extraction("", finish = "SAFETY"))
    val groqCalls = AtomicInteger()
    val groq = StructuredCommandExtractor { groqCalls.incrementAndGet(); listOf(PhoneCommand.Timer(600)) }
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("timer", .99, .99, .99, .99) }),
      StructuredCommandClient({ "key" }, gemini), fallback = groq, speculation = FallbackSpeculation.NEVER)
    val result = coordinator.interpret(InterpretationRequest("necesito que me avises dentro de un rato largo"), PhoneRoute.Instinct)
    assertEquals(0, groqCalls.get())
    assertEquals(HealthCode.SAFETY_BLOCK, (result as InterpretationResult.Failure).healthCode())
  }

  @Test fun groqContentFilterIsASafetyRefusal() {
    val error = runCatching { ProviderSafety.checkGroq("content_filter") }.exceptionOrNull() as DecisionException
    assertEquals(HealthCode.SAFETY_BLOCK, error.operationalCode)
    assertEquals(AiFailure.SAFETY_BLOCK, AiFailure.of(error))
    ProviderSafety.checkGroq("stop")
  }

  // --- 4. Aislamiento del Laboratorio

  @Test fun simulationsUseTheirOwnCircuitsAndModelMemory() = runBlocking {
    assertNotSame(GeminiTransport.circuitsInUse(), Simulation.run { GeminiTransport.circuitsInUse() })
    assertSame(DecisionsModels.availability, DecisionsModels.availabilityInUse())
    assertSame(DecisionsModels.simulationAvailability, Simulation.run { DecisionsModels.availabilityInUse() })
  }

  @Test fun aLabTestThatSeesDecision2RejectedNeverSuspendsItForThePanel() = runBlocking {
    val http = FakeHttp { exchange ->
      if (JSONObject(exchange.bodyText()).getString("model") == DecisionsModels.PRIMARY) FakeHttp.Reply(404,
        """{"error":{"code":404,"message":"models/gemini-decision-2 is not found for API version v1beta.","status":"NOT_FOUND"}}""")
      else FakeHttp.Reply(200, decisionsBody("timer"))
    }
    val client = GeminiDecisionsClient({ "lab-key" }, http)
    val answer = Simulation.run { client.classifyDetailed("avisame en diez minutos") }
    assertEquals("gemini-decision-1", answer.model)
    assertEquals(listOf("gemini-decision-2", "gemini-decision-1"), answer.requested)
    // The panel still asks Decision 2 first; only the simulation remembers the rejection.
    assertNotNull(DecisionsModels.availability.circuit(DecisionsModels.PRIMARY, "lab-key").acquire())
    assertEquals(null, DecisionsModels.simulationAvailability.circuit(DecisionsModels.PRIMARY, "lab-key").acquire())
  }

  // --- 2. Diagnóstico

  @Test fun theProbeReportsConfiguredRequestedAnsweredAndWhy() = runBlocking {
    val http = FakeHttp { exchange ->
      if (JSONObject(exchange.bodyText()).getString("model") == DecisionsModels.PRIMARY) FakeHttp.Reply(404,
        """{"error":{"code":404,"message":"models/gemini-decision-2 is not found for API version v1beta.","status":"NOT_FOUND"}}""")
      else FakeHttp.Reply(200, decisionsBody("general_query", usage = true))
    }
    val client = GeminiDecisionsClient({ "probe-key" }, http)
    val (result, report) = AiProbe.run(AiFunction.CLASSIFICATION, "gemini-decision-2") { client.classifyDetailed("ayudame a estudiar") }
    assertTrue(result.isSuccess)
    assertEquals("gemini-decision-2", report.configured)
    assertEquals(listOf("gemini-decision-2", "gemini-decision-1"), report.requested)
    assertEquals("gemini-decision-1", report.answered)
    assertTrue(report.fallbackReason.orEmpty(), report.fallbackReason.orEmpty().contains(AiFailure.MODEL_MISSING.label))
    assertEquals(2, report.httpCalls)
    assertEquals(812, report.tokens)
    assertFalse(report.passed)
    val text = AiProbe.describe(report)
    assertTrue(text, text.contains("configurado Gemini Decision 2") && text.contains("respondió Gemini Decision 1"))
    assertFalse(text, text.contains("probe-key") || text.contains("ayudame"))
  }

  @Test fun theProbeSeparatesTransportFromInvalidAnswers() = runBlocking {
    val (_, quota) = AiProbe.run(AiFunction.CLASSIFICATION, "gemini-decision-2") {
      GeminiDecisionsClient({ "k" }, FakeHttp.json(429, "{}")).classifyDetailed("hola")
    }
    assertEquals(AiFailureClass.TRANSPORT, quota.failureClass)
    assertEquals(listOf("gemini-decision-2"), quota.requested)
    val (_, invalid) = AiProbe.run(AiFunction.CLASSIFICATION, "gemini-decision-2") {
      GeminiDecisionsClient({ "k" }, FakeHttp.json(200, "{}")).classifyDetailed("hola")
    }
    assertEquals(AiFailureClass.INVALID_RESPONSE, invalid.failureClass)
    assertEquals(null, invalid.answered)
  }

  @Test fun tracesAreOnlyKeptInsideATrace() = runBlocking {
    val http = FakeHttp.json(200, decisionsBody("timer"))
    GeminiDecisionsClient({ "k" }, http).classifyDetailed("hola")
    val (_, trace) = AiCallTrace.traced { GeminiDecisionsClient({ "k" }, http).classifyDetailed("hola") }
    assertEquals(1, trace.httpCalls)
    assertEquals(listOf(DecisionsModels.PRIMARY), trace.requested)
  }
}
