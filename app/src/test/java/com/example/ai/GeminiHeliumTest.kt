package com.example.ai

import com.example.context.ContextExtractionClient
import com.example.phone.FakeHttp
import com.example.phone.InterpretationRequest
import com.example.phone.StructuredCommandClient
import com.example.speech.DictationRewriter
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Gemini Helium in place of Gemini 4 Hydrogen (docs/MODELOS-IA.md, «Gemini Helium»): catalog, migration, wire. */
class GeminiHeliumTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  private val hydrogen = "gemini-4-hydrogen"
  private val helium = AiModelCatalog.HELIUM

  private fun gemini(text: String) = JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("finishReason", "STOP").put("content", JSONObject().put("parts", JSONArray()
      .put(JSONObject().put("text", text)))))).toString()

  private fun thinking(body: String) = JSONObject(body).getJSONObject("generationConfig")
    .getJSONObject("thinkingConfig").getString("thinkingLevel")

  /** A configuration as an older Insto saved it, with Hydrogen. */
  private fun saved(functions: String) = """{"v":1,"profile":"custom","functions":{$functions}}"""

  // ---- Catalog ----

  @Test fun noModelOfTheCatalogIsHydrogenAndItCannotBePlanned() {
    assertTrue(AiModelCatalog.models.none { it.id == hydrogen })
    assertNull(AiModelCatalog.model(hydrogen))
    // Whatever was chosen, every function of every profile plans without it.
    AiProfile.entries.forEach { profile ->
      val config = AiModelConfig(profile, AiFunction.entries.associateWith { AiFunctionChoice(hydrogen, hydrogen, true, AiReasoning.LOW) },
        explicit = true)
      AiModelPlanner.all(config).forEach { assertFalse("$profile ${it.function}", it.models().contains(hydrogen)) }
    }
  }

  @Test fun heliumAcceptsTheFiveLevelsAndStartsAtMinimal() {
    assertEquals(listOf(AiReasoning.MINIMAL, AiReasoning.LOW, AiReasoning.MEDIUM, AiReasoning.HIGH, AiReasoning.XHIGH),
      helium.reasoning)
    assertEquals(AiReasoning.MINIMAL, helium.defaultReasoning)
    AiReasoning.entries.forEach { level ->
      assertEquals(level, AiModelCatalog.sanitize(AiFunction.EXTRACTION, AiFunctionChoice(helium.id, null, false, level)).reasoning)
    }
    // No level chosen: the recommended one, never Google's «high».
    assertEquals(AiReasoning.MINIMAL, AiModelCatalog.sanitize(AiFunction.CONTEXT, AiFunctionChoice(helium.id, null, false, null)).reasoning)
    // Rápido never picks Helium, but its rule (the lowest level) would be minimal.
    assertEquals(AiReasoning.MINIMAL, helium.reasoning.first())
  }

  @Test fun recommendedProfilesAreUnchanged() {
    val auto = AiModelConfig()
    assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite"), AiModelPlanner.plan(AiFunction.EXTRACTION, auto).models())
    assertEquals(listOf("gemini-3.5-flash-lite", "openai/gpt-oss-20b"), AiModelPlanner.plan(AiFunction.REWRITE, auto).models())
    assertEquals(listOf("gemini-3.5-flash-lite"), AiModelPlanner.plan(AiFunction.CONTEXT, auto).models())
    assertEquals(listOf("gemini-decision-2", "gemini-decision-1"), AiModelPlanner.plan(AiFunction.CLASSIFICATION, auto).models())
  }

  // ---- Migration ----

  @Test fun aSavedHydrogenPrimaryBecomesHeliumKeepingFallbackAndReasoning() {
    val config = AiModelConfig.decode(saved(
      """"extraction":{"primary":"$hydrogen","fallback":"gemini-3.5-flash-lite","fallbackEnabled":true,"reasoning":"high"}"""))
    assertEquals(AiProfile.CUSTOM, config.profile)
    assertEquals(AiFunctionChoice(helium.id, "gemini-3.5-flash-lite", true, AiReasoning.HIGH), config.choice(AiFunction.EXTRACTION))
    val plan = AiModelPlanner.plan(AiFunction.EXTRACTION, config)
    assertEquals(listOf(helium.id, "gemini-3.5-flash-lite"), plan.models())
    assertEquals(listOf(AiReasoning.HIGH, AiReasoning.HIGH), plan.steps.map { it.reasoning })
  }

  @Test fun everyLevelHydrogenAcceptedIsKept() {
    listOf(AiReasoning.LOW, AiReasoning.MEDIUM, AiReasoning.HIGH, AiReasoning.XHIGH).forEach { level ->
      val config = AiModelConfig.decode(saved(""""context":{"primary":"$hydrogen","fallbackEnabled":false,"reasoning":"${level.id}"}"""))
      assertEquals(level, config.choice(AiFunction.CONTEXT).reasoning)
    }
  }

  @Test fun aSavedHydrogenFallbackBecomesHelium() {
    val config = AiModelConfig.decode(saved(
      """"rewrite":{"primary":"gemini-3.5-flash-lite","fallback":"$hydrogen","fallbackEnabled":true,"reasoning":"minimal"},""" +
        """"complex":{"primary":"gemini-3.1-flash-lite","fallback":"$hydrogen","fallbackEnabled":true,"reasoning":"low"}"""))
    assertEquals(AiFunctionChoice("gemini-3.5-flash-lite", helium.id, true, AiReasoning.MINIMAL), config.choice(AiFunction.REWRITE))
    assertEquals(AiFunctionChoice("gemini-3.1-flash-lite", helium.id, true, AiReasoning.LOW), config.choice(AiFunction.COMPLEX))
    // The fallback is asked at the same level when it accepts it.
    assertEquals(listOf(AiReasoning.MINIMAL, AiReasoning.MINIMAL), AiModelPlanner.plan(AiFunction.REWRITE, config).steps.map { it.reasoning })
  }

  @Test fun migrationKeepsEveryOtherPreference() {
    val text = """{"v":1,"profile":"custom","decisionsArchitecture":"multidimensional","functions":{""" +
      """"classification":{"primary":"gemini-decision-1","fallbackEnabled":false},""" +
      """"verification":{"primary":"openai/gpt-oss-20b","fallbackEnabled":false,"reasoning":"medium"},""" +
      """"extraction":{"primary":"$hydrogen","fallbackEnabled":false,"reasoning":"low"}}}"""
    assertTrue(AiModelConfig.valid(text))
    val config = AiModelConfig.decode(text)
    assertEquals(DecisionsArchitecture.MULTIDIMENSIONAL, config.decisionsArchitecture)
    assertEquals(listOf("gemini-decision-1"), AiModelPlanner.plan(AiFunction.CLASSIFICATION, config).models())
    assertEquals(AiReasoning.MEDIUM, config.choice(AiFunction.VERIFICATION).reasoning)
    assertEquals(AiFunctionChoice(helium.id, null, false, AiReasoning.LOW), config.choice(AiFunction.EXTRACTION))
    // Saved again, the configuration names Helium and reads back the same.
    val encoded = config.encode()
    assertFalse(encoded.contains(hydrogen))
    assertEquals(config.custom, AiModelConfig.decode(encoded).custom)
    assertEquals(config.profile, AiModelConfig.decode(encoded).profile)
  }

  @Test fun automaticProfilesWithAnOldHydrogenChoiceStayAutomatic() {
    // A choice kept from Personalizado does not change the profile the person is in.
    val config = AiModelConfig.decode("""{"v":1,"profile":"auto","functions":{"extraction":{"primary":"$hydrogen","fallbackEnabled":false,"reasoning":"low"}}}""")
    assertEquals(AiProfile.AUTO, config.profile)
    assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite"), AiModelPlanner.plan(AiFunction.EXTRACTION, config).models())
  }

  @Test fun historyStillNamesHydrogen() {
    assertEquals("Gemini 4 Hydrogen", AiModelCatalog.label(hydrogen))
    assertEquals("Gemini Helium", AiModelCatalog.label(helium.id))
    assertEquals("modelo-desconocido", AiModelCatalog.label("modelo-desconocido"))
    assertEquals("Gemini 4 Hydrogen", AiProbe.modelLabel(hydrogen))
    AiFunctionStats.answered(AiFunction.EXTRACTION, hydrogen, 120)
    assertTrue(AiCenterText.diagnostics(AiFunctionStats.snapshot().getValue(AiFunction.EXTRACTION)).contains("Gemini 4 Hydrogen"))
  }

  // ---- Requests on the wire ----

  @Test fun extractionSendsEachLevelExplicitlyToHelium() = runBlocking {
    AiReasoning.entries.forEach { level ->
      AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION, AiFunctionChoice(helium.id, null, false, level)))
      val http = FakeHttp.json(200, gemini("""{"kind":"instinct","steps":[]}"""))
      StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido"))
      assertEquals("/v1beta/models/gemini-helium:generateContent", http.last.path)
      val body = http.last.bodyText()
      assertEquals(level.id, thinking(body))
      assertFalse(body.contains(hydrogen))
      val config = JSONObject(body).getJSONObject("generationConfig")
      assertEquals(level.outputTokens(StructuredCommandClient.OUTPUT_TOKENS), config.getInt("maxOutputTokens"))
      assertEquals("application/json", config.getString("responseMimeType"))
      // Google asks Helium's requests to leave the sampling to the model.
      listOf("temperature", "topP", "topK").forEach { assertFalse(it, config.has(it)) }
    }
  }

  @Test fun rewriteSendsTheChosenLevelToHelium() = runBlocking {
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.REWRITE, AiFunctionChoice(helium.id, null, false, AiReasoning.MEDIUM)))
    val http = FakeHttp.json(200, gemini("hola"))
    val outcome = DictationRewriter({ "key" }, { null }, http, null).rewrite("hola eh", "sacale las muletillas")
    assertEquals("hola", (outcome as DictationRewriter.Outcome.Done).text)
    assertEquals("/v1beta/models/gemini-helium:generateContent", http.last.path)
    assertEquals("medium", thinking(http.last.bodyText()))
  }

  @Test fun contextRequestCarriesTheLevelAndRoomForItsThinking() {
    val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
    AiReasoning.entries.forEach { level ->
      val body = ContextExtractionClient.request("turno el lunes a las 10", null, 0L, zone, level.id).toString()
      assertEquals(level.id, thinking(body))
      assertEquals(level.outputTokens(1024), JSONObject(body).getJSONObject("generationConfig").getInt("maxOutputTokens"))
    }
    assertEquals(AiReasoning.MINIMAL, AiModelPlanner.plan(AiFunction.CONTEXT, AiModelConfig().withChoice(AiFunction.CONTEXT,
      AiFunctionChoice(helium.id, null, false, null))).steps.single().reasoning)
  }

  @Test fun outputBudgetGrowsWithReasoningAndIsCapped() {
    assertEquals(2048, AiReasoning.MINIMAL.outputTokens(2048))
    assertEquals(2048, AiReasoning.LOW.outputTokens(2048))
    assertEquals(4096, AiReasoning.MEDIUM.outputTokens(2048))
    assertEquals(8192, AiReasoning.HIGH.outputTokens(2048))
    assertEquals(16384, AiReasoning.XHIGH.outputTokens(2048))
    assertEquals(AiReasoning.MAX_OUTPUT_TOKENS, AiReasoning.XHIGH.outputTokens(16384))
    assertEquals(512, AiReasoning.outputTokens("desconocido", 512))
  }

  // ---- Fallbacks ----

  @Test fun heliumRejectedAsAModelFallsBackToFlashLite() = runBlocking {
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION,
      AiFunctionChoice(helium.id, AiModelCatalog.FLASH_LITE_35.id, true, AiReasoning.LOW)))
    val missing = """{"error":{"status":"NOT_FOUND","message":"models/gemini-helium is not found for API version v1beta, or is not supported for generateContent."}}"""
    val http = FakeHttp { exchange ->
      if (exchange.path.contains("gemini-helium")) FakeHttp.Reply(404, missing)
      else FakeHttp.Reply(200, gemini("""{"kind":"instinct","steps":[]}"""))
    }
    StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido"))
    assertEquals(listOf("/v1beta/models/gemini-helium:generateContent", "/v1beta/models/gemini-3.5-flash-lite:generateContent"),
      http.exchanges.map { it.path })
    // Each model is asked with its own valid level.
    assertEquals(listOf("low", "low"), http.exchanges.map { thinking(it.bodyText()) })
    assertEquals(AiModelCatalog.FLASH_LITE_35.id, AiFunctionStats.snapshot().getValue(AiFunction.EXTRACTION).lastModel)
  }

  @Test fun flashLiteRejectedFallsBackToHeliumAtMinimal() = runBlocking {
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION,
      AiFunctionChoice(AiModelCatalog.FLASH_LITE_35.id, helium.id, true, AiReasoning.MINIMAL)))
    val missing = """{"error":{"status":"NOT_FOUND","message":"models/gemini-3.5-flash-lite is not found for API version v1beta, or is not supported for generateContent."}}"""
    val http = FakeHttp { exchange ->
      if (exchange.path.contains("flash-lite")) FakeHttp.Reply(404, missing)
      else FakeHttp.Reply(200, gemini("""{"kind":"instinct","steps":[]}"""))
    }
    StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido"))
    assertEquals("/v1beta/models/gemini-helium:generateContent", http.last.path)
    assertEquals("minimal", thinking(http.last.bodyText()))
  }

  @Test fun aQuotaErrorOnHeliumDoesNotRepeatTheCallOnTheSameKey() = runBlocking {
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION,
      AiFunctionChoice(helium.id, AiModelCatalog.FLASH_LITE_35.id, true, AiReasoning.MINIMAL)))
    val http = FakeHttp { FakeHttp.Reply(429, """{"error":{"status":"RESOURCE_EXHAUSTED","message":"quota"}}""") }
    val result = runCatching { StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido")) }
    assertTrue(result.isFailure)
    assertEquals(1, http.exchanges.size)
  }
}
