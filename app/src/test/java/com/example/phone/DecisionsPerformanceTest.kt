package com.example.phone

import com.example.ai.AiModelCenter
import com.example.audio.VoiceLatencyStage
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** PR 3 of Gemini Decision 2: narrowed extraction, local parameter recovery and the verification stage. */
class DecisionsPerformanceTest {
  @Before fun setUp() {
    AiModelCenter.resetForTest()
    DecisionsModels.availability.reset()
  }

  @After fun tearDown() {
    AiModelCenter.resetForTest()
    DecisionsModels.availability.reset()
  }

  private fun extraction(text: String) = JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("finishReason", "STOP").put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))))
    .toString()

  private val timerPlan = """{"kind":"plan","steps":[{"id":"s1","command":{"type":"timer","seconds":600}}]}"""
  private val torchPlan = """{"kind":"plan","steps":[{"id":"s1","command":{"type":"torch","enabled":true}}]}"""

  private fun decisionsBody(choice: String): String {
    val probabilities = JSONObject()
    GeminiDecisionsClient.choices.keys.forEach { probabilities.put(it, if (it == choice) 1.0 else 0.0) }
    return JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", choice).put("probabilities", probabilities).put("confidence", 1.0))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", 1.0).put("confidence", 1.0))).toString()
  }

  // --- Esquema reducido

  @Test fun aKnownSingleChoiceNarrowsTheExtractionOtherwiseTheWholeCatalogue() {
    assertEquals("timer", ExpectedChoice.narrowedType(InterpretationRequest("poné un temporizador"), "timer"))
    assertEquals("volume", ExpectedChoice.narrowedType(InterpretationRequest("volumen al 30"), "volume_set"))
    assertNull(ExpectedChoice.narrowedType(InterpretationRequest("poné un temporizador"), null))
    assertNull(ExpectedChoice.narrowedType(InterpretationRequest("abrí Maps y poné un temporizador"), "timer"))
    assertNull(ExpectedChoice.narrowedType(InterpretationRequest("abrí Maps y poné un temporizador"), "workflow"))
  }

  @Test fun theNarrowedRequestCarriesOneTypeAndASmallerBudgetOnlyWithMinimalReasoning() {
    val now = Calendar.getInstance()
    val full = StructuredCommandClient.buildRequest("poné un temporizador de 10 minutos", now)
    val narrowed = StructuredCommandClient.buildRequest("poné un temporizador de 10 minutos", now, type = "timer")
    val config = narrowed.getJSONObject("generationConfig")
    val schema = config.getJSONObject("responseJsonSchema")
    assertEquals(listOf("plan", "draft"), schema.getJSONObject("properties").getJSONObject("kind").getJSONArray("enum").let { a ->
      (0 until a.length()).map(a::getString) })
    val variants = schema.getJSONObject("properties").getJSONObject("steps").getJSONObject("items")
      .getJSONObject("properties").getJSONObject("command").getJSONArray("anyOf")
    assertEquals(1, variants.length())
    assertEquals(StructuredCommandClient.NARROWED_OUTPUT_TOKENS, config.getInt("maxOutputTokens"))
    assertEquals(StructuredCommandClient.OUTPUT_TOKENS, full.getJSONObject("generationConfig").getInt("maxOutputTokens"))
    // More reasoning shares the output budget: it keeps the whole one, grown for the thinking (four times at high).
    assertEquals(StructuredCommandClient.OUTPUT_TOKENS * 4, StructuredCommandClient.buildRequest("x", now, "high", "timer")
      .getJSONObject("generationConfig").getInt("maxOutputTokens"))
    // A smaller request, measured on the request itself (characters, not tokens).
    assertTrue("${narrowed.toString().length} vs ${full.toString().length}", narrowed.toString().length * 2 < full.toString().length)
  }

  @Test fun theGeminiExtractionSendsTheNarrowedSchemaAndRefusesAnotherType() = runBlocking {
    val http = FakeHttp.json(200, extraction(torchPlan))
    val client = StructuredCommandClient({ "key" }, http)
    val refused = runCatching {
      withContext(ExpectedChoice("timer")) { client.interpret(InterpretationRequest("poné un temporizador de 10 minutos")) }
    }.exceptionOrNull()
    assertTrue(refused.toString(), refused is DecisionException && refused.kind == GeminiFailureKind.INVALID_RESPONSE)
    val sent = JSONObject(http.last.bodyText()).getJSONObject("generationConfig")
    assertEquals(StructuredCommandClient.NARROWED_OUTPUT_TOKENS, sent.getInt("maxOutputTokens"))
    assertFalse(sent.getJSONObject("responseJsonSchema").toString().contains("\"torch\""))
    // The same answer without a known choice is accepted as before.
    val free = client.interpret(InterpretationRequest("prendé la linterna"))
    assertTrue(free.toString(), free is InterpretationResult.Plan)
  }

  @Test fun aMatchingProposalAndClarificationsPassTheCheck() {
    val plan = InterpretationResult.Plan(listOf(PhoneCommand.Timer(600)))
    assertEquals(plan, ExpectedChoice.check(plan, "timer"))
    val clarification = InterpretationResult.Clarification("¿Cuánto?", "timer")
    assertEquals(clarification, ExpectedChoice.check(clarification, "timer"))
    assertEquals(plan, ExpectedChoice.check(plan, null))
    assertTrue(runCatching { ExpectedChoice.check(plan, "alarm") }.exceptionOrNull() is DecisionException)
  }

  // --- Recuperación local de parámetros

  @Test fun aClauseTheParserReadsByItselfIsRecovered() {
    val request = InterpretationRequest("Estoy cocinando. Poné un temporizador de 10 minutos")
    assertEquals(PhoneCommand.Timer(600), ParameterRecovery.recover(request, "timer"))
  }

  @Test fun recoveryNeverLeavesAParameterNegationOrConditionBehind() {
    fun recover(text: String, choice: String = "timer") = ParameterRecovery.recover(InterpretationRequest(text), choice)
    // A parameter in another clause.
    assertNull(recover("Poné un temporizador de 10 minutos. Mejor de 15"))
    assertNull(recover("Poné un temporizador de 10 minutos. Para las 8"))
    // Negation or condition in another clause.
    assertNull(recover("No. Poné un temporizador de 10 minutos"))
    assertNull(recover("Si hierve. Poné un temporizador de 10 minutos"))
    // A single clause is what the local parser already read: nothing to recover.
    assertNull(recover("Poné un temporizador de 10 minutos"))
    // The category must accept the command.
    assertNull(recover("Estoy cocinando. Poné un temporizador de 10 minutos", "alarm"))
    // Drafts and external context are never read this way.
    val now = Calendar.getInstance()
    assertNull(ParameterRecovery.recover(InterpretationRequest("Estoy cocinando. Poné un temporizador de 10 minutos",
      sourceContext = com.example.context.SharedTextContext("texto compartido", com.example.context.SharedTextContext.Source.SHARED)), "timer"))
    assertNull(ParameterRecovery.recover(InterpretationRequest("Estoy cocinando. Poné un temporizador de 10 minutos", now = now,
      draft = DraftPlan.fromCommands(listOf(PhoneCommand.Timer(60)), now)), "timer"))
  }

  @Test fun twoClausesThatDisagreeRecoverNothing() {
    val parse: (String) -> PhoneRoute = { clause ->
      if ("10" in clause) PhoneRoute.Local(PhoneCommand.Timer(600)) else PhoneRoute.Local(PhoneCommand.Timer(300))
    }
    assertNull(ParameterRecovery.recover(InterpretationRequest("Temporizador de 10. Temporizador de cinco"), "timer", parse))
  }

  @Test fun theCoordinatorSkipsTheGenerativeExtractionWhenTheParametersAreRecovered() = runBlocking {
    val http = FakeHttp { exchange ->
      if (exchange.path.endsWith("/decisions")) FakeHttp.Reply(200, decisionsBody("timer"))
      else fail("No generative extraction expected: ${exchange.url}").let { error("unreachable") }
    }
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, GeminiDecisionsClient({ "key" }, http)),
      StructuredCommandClient({ "key" }, http), speculation = FallbackSpeculation.NEVER)
    val result = coordinator.interpret(InterpretationRequest("Estoy cocinando. Poné un temporizador de 10 minutos"), PhoneRoute.Instinct)
    assertTrue(result.toString(), result is InterpretationResult.Plan || result is InterpretationResult.Direct)
    val commands = (result as? InterpretationResult.Plan)?.commands ?: listOf((result as InterpretationResult.Direct).command)
    assertEquals(listOf(PhoneCommand.Timer(600)), commands)
    assertTrue(http.exchanges.all { it.path.endsWith("/decisions") })
  }

  @Test fun theCoordinatorAsksTheExtractionWithTheChosenCategory() = runBlocking {
    val http = FakeHttp { exchange ->
      if (exchange.path.endsWith("/decisions")) FakeHttp.Reply(200, decisionsBody("timer")) else FakeHttp.Reply(200, extraction(timerPlan))
    }
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, GeminiDecisionsClient({ "key" }, http)),
      StructuredCommandClient({ "key" }, http), speculation = FallbackSpeculation.NEVER)
    coordinator.interpret(InterpretationRequest("necesito que me avises dentro de un rato largo"), PhoneRoute.Instinct)
    val extraction = http.exchanges.last { !it.path.endsWith("/decisions") }
    assertEquals(StructuredCommandClient.NARROWED_OUTPUT_TOKENS,
      JSONObject(extraction.bodyText()).getJSONObject("generationConfig").getInt("maxOutputTokens"))
  }

  // --- Medición

  @Test fun verificationIsItsOwnStageNeverLocalWork() = runBlocking {
    val timings = InterpretationTimings()
    withContext(timings) {
      timedStage(InterpretationStage.VERIFICATION) { Thread.sleep(20) }
    }
    assertTrue(timings.providerMillis() >= 20)
    assertEquals(VoiceLatencyStage.AI_VERIFICATION, VoiceLatencyStage.of(InterpretationStage.VERIFICATION))
    // Verification alone never names the stage that resolved a request.
    assertNull(AiStage.of(setOf(InterpretationStage.VERIFICATION)))
  }
}
