package com.example.ai

import com.example.phone.DecisionException
import com.example.phone.DecisionsModelMode
import com.example.phone.FakeHttp
import com.example.phone.HealthCode
import com.example.phone.InterpretationRequest
import com.example.phone.StructuredCommandClient
import com.example.speech.DictationRewriter
import com.example.speech.GroqWhisperModel
import com.example.speech.TranscriptionProvider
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

/** Modelos de IA (docs/MODELOS-IA.md): catalog, profiles, validation, storage and the Solo local guard. */
class AiModelCenterTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  private fun extractionResponse() = JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("finishReason", "STOP").put("content", JSONObject().put("parts", JSONArray()
      .put(JSONObject().put("text", """{"kind":"instinct","steps":[]}""")))))).toString()

  @Test fun recommendedConfigurationKeepsTheModelsInstoUsedAndOnlyFreeProviders() {
    val auto = AiModelConfig()
    assertEquals(listOf("gemini-decision-2", "gemini-decision-1"), AiModelPlanner.plan(AiFunction.CLASSIFICATION, auto).models())
    assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite"), AiModelPlanner.plan(AiFunction.EXTRACTION, auto).models())
    assertEquals(listOf("openai/gpt-oss-20b"), AiModelPlanner.plan(AiFunction.VERIFICATION, auto).models())
    assertEquals(listOf("gemini-3.5-flash-lite", "openai/gpt-oss-20b"), AiModelPlanner.plan(AiFunction.REWRITE, auto).models())
    assertEquals(listOf("gemini-3.5-flash-lite"), AiModelPlanner.plan(AiFunction.CONTEXT, auto).models())
    assertEquals(AiReasoning.MINIMAL, AiModelPlanner.plan(AiFunction.EXTRACTION, auto).steps.first().reasoning)
    AiFunction.entries.forEach { function ->
      val choice = AiModelCatalog.recommended(function)
      listOfNotNull(choice.primary, choice.fallback).forEach { id ->
        val model = AiModelCatalog.model(id)!!
        assertTrue("$id for $function", model.free && function in model.functions)
      }
    }
  }

  @Test fun everyFunctionOffersOnlyCompatibleModels() {
    AiFunction.entries.forEach { function ->
      val compatible = AiModelCatalog.compatible(function)
      assertTrue(function.name, compatible.isNotEmpty())
      assertTrue(function.name, compatible.all { function in it.functions })
    }
    assertFalse(AiModelCatalog.WHISPER_TURBO in AiModelCatalog.compatible(AiFunction.EXTRACTION))
    assertEquals(listOf(AiModelCatalog.GPT_OSS_20B), AiModelCatalog.compatible(AiFunction.VERIFICATION))
  }

  @Test fun incompatibleChoicesAreReplacedNeverPassedOn() {
    // A transcription model for extraction, a fallback equal to the primary and a reasoning Groq does not take.
    val bad = AiFunctionChoice("whisper-large-v3", "gemini-3.5-flash-lite", true, AiReasoning.HIGH)
    val clean = AiModelCatalog.sanitize(AiFunction.EXTRACTION, bad)
    assertEquals("gemini-3.5-flash-lite", clean.primary)
    assertNull(clean.fallback)
    assertFalse(clean.fallbackEnabled)
    assertEquals(AiReasoning.HIGH, clean.reasoning)
    val groq = AiModelCatalog.sanitize(AiFunction.VERIFICATION, AiFunctionChoice("openai/gpt-oss-20b", null, false, AiReasoning.MINIMAL))
    assertEquals(AiReasoning.LOW, groq.reasoning)
    val unknown = AiModelCatalog.sanitize(AiFunction.CONTEXT, AiFunctionChoice("gpt-9-ultra", "otro", true, null))
    assertEquals(AiModelCatalog.recommended(AiFunction.CONTEXT).primary, unknown.primary)
    // The phone's rules are never a fallback: a fallback is a second model, not «do nothing».
    assertFalse(AiModelCatalog.PHONE_RULES in AiModelCatalog.fallbacks(AiFunction.EXTRACTION, AiModelCatalog.FLASH_LITE_35))
  }

  @Test fun customChoicesAreUsedAsChosen() {
    val config = AiModelConfig().withChoice(AiFunction.EXTRACTION,
      AiFunctionChoice("gemini-3.1-flash-lite", "gemini-3.5-flash-lite", false, AiReasoning.MEDIUM))
    assertEquals(AiProfile.CUSTOM, config.profile)
    val plan = AiModelPlanner.plan(AiFunction.EXTRACTION, config)
    assertEquals(listOf("gemini-3.1-flash-lite"), plan.models())
    assertEquals(AiReasoning.MEDIUM, plan.steps.single().reasoning)
    // Untouched functions keep the recommended models.
    assertEquals(listOf("gemini-decision-2", "gemini-decision-1"), AiModelPlanner.plan(AiFunction.CLASSIFICATION, config).models())
  }

  @Test fun routingFollowsClassificationBecauseItIsTheSameCall() {
    val config = AiModelConfig().withChoice(AiFunction.CLASSIFICATION, AiFunctionChoice("gemini-decision-1", null, false, null))
    assertEquals(listOf("gemini-decision-1"), AiModelPlanner.plan(AiFunction.ROUTING, config).models())
    assertEquals(AiFunction.CLASSIFICATION, AiFunction.ROUTING.sharesCallWith)
  }

  @Test fun localOnlyNeverPlansARemoteModelWhateverWasChosen() {
    val config = AiModelConfig().withChoice(AiFunction.REWRITE, AiFunctionChoice("openai/gpt-oss-20b", null, false, null))
      .copy(profile = AiProfile.LOCAL_ONLY)
    AiFunction.entries.forEach { function ->
      val plan = AiModelPlanner.plan(function, config)
      assertFalse(function.name, plan.remote)
    }
    assertEquals(listOf("insto-local"), AiModelPlanner.plan(AiFunction.CLASSIFICATION, config).models())
    assertEquals(AiModelPlanner.LOCAL_ONLY_REASON, AiModelPlanner.plan(AiFunction.REWRITE, config).unavailable)
  }

  @Test fun fastDropsTheSecondOpinionButNeverTheVerification() {
    val fast = AiModelConfig(AiProfile.FAST)
    assertTrue(AiModelPlanner.plan(AiFunction.ALTERNATIVE, fast).steps.isEmpty())
    assertEquals(listOf("openai/gpt-oss-20b"), AiModelPlanner.plan(AiFunction.VERIFICATION, fast).models())
    assertEquals(AiReasoning.MINIMAL, AiModelPlanner.plan(AiFunction.COMPLEX, fast).steps.first().reasoning)
    assertEquals(AiReasoning.LOW, AiModelPlanner.plan(AiFunction.VERIFICATION, fast).steps.first().reasoning)
  }

  @Test fun elPerfilInteligenteGuardadoSeLeeComoAutomaticoYConservaLoDemas() {
    val saved = AiModelConfig().withChoice(AiFunction.CONTEXT,
      AiFunctionChoice("gemini-3.1-flash-lite", "gemini-3.5-flash-lite", true, AiReasoning.LOW))
    val smart = org.json.JSONObject(saved.encode()).put("profile", "smart").toString()
    assertTrue(AiModelConfig.valid(smart))
    assertEquals(saved.copy(profile = AiProfile.AUTO), AiModelConfig.decode(smart))
    assertEquals("auto", org.json.JSONObject(AiModelConfig.decode(smart).encode()).getString("profile"))
    // Una reconsideración por pedido en Automático y Personalizado; ninguna en Rápido y Solo local.
    assertEquals(mapOf(AiProfile.AUTO to 1, AiProfile.FAST to 0, AiProfile.LOCAL_ONLY to 0, AiProfile.CUSTOM to 1),
      AiProfile.entries.associateWith { it.semanticBudget })
  }

  @Test fun laArquitecturaMultidimensionalGuardadaSeIgnoraYConservaLoDemas() {
    val saved = AiModelConfig().withChoice(AiFunction.CONTEXT,
      AiFunctionChoice("gemini-3.1-flash-lite", "gemini-3.5-flash-lite", true, AiReasoning.LOW))
    for (profile in listOf(AiProfile.CUSTOM, AiProfile.FAST)) {
      val config = saved.copy(profile = profile)
      val old = org.json.JSONObject(config.encode()).put("decisionsArchitecture", "multidimensional").toString()
      assertTrue(AiModelConfig.valid(old))
      assertEquals(config, AiModelConfig.decode(old))
      assertEquals(config.encode(), AiModelConfig.decode(old).encode())
    }
  }

  @Test fun storedFormRoundTripsAndDamageReadsAsRecommended() {
    val config = AiModelConfig().withChoice(AiFunction.CONTEXT,
      AiFunctionChoice("gemini-3.1-flash-lite", "gemini-3.5-flash-lite", true, AiReasoning.LOW))
    val read = AiModelConfig.decode(config.encode())
    assertEquals(config.profile, read.profile)
    assertEquals(config.choice(AiFunction.CONTEXT), read.choice(AiFunction.CONTEXT))
    assertTrue(read.explicit)
    assertEquals(AiProfile.AUTO, AiModelConfig.decode("{no es json").profile)
    assertEquals(AiProfile.AUTO, AiModelConfig.decode(null).profile)
    // An installation that chose a recognizer by hand before the center stays as it was.
    assertEquals(AiProfile.CUSTOM, AiModelConfig.decode(null, legacyCustom = true).profile)
    assertFalse(AiModelConfig.decode(null, legacyCustom = true).explicit)
    assertTrue(AiModelConfig.valid(config.encode()))
    assertFalse(AiModelConfig.valid("""{"profile":"turbo"}"""))
    assertFalse(AiModelConfig.valid("x".repeat(9_000)))
  }

  @Test fun speechFollowsTheProfileAndTheStoredChoiceOnlyInCustom() {
    val stored = TranscriptionProvider.GROQ
    assertEquals(TranscriptionProvider.DEFAULT, AiSpeech.provider(AiModelConfig(AiProfile.AUTO), stored))
    assertEquals(TranscriptionProvider.LOCAL, AiSpeech.provider(AiModelConfig(AiProfile.LOCAL_ONLY), stored))
    assertEquals(stored, AiSpeech.provider(AiModelConfig(AiProfile.CUSTOM), stored))
    assertEquals(GroqWhisperModel.DEFAULT, AiSpeech.whisper(AiModelConfig(AiProfile.FAST), GroqWhisperModel.LARGE_V3))
    assertEquals(GroqWhisperModel.LARGE_V3, AiSpeech.whisper(AiModelConfig(AiProfile.CUSTOM), GroqWhisperModel.LARGE_V3))
    assertTrue(AiSpeech.localFallback(AiModelConfig(AiProfile.LOCAL_ONLY), stored = false))
    assertEquals(listOf("whisper-large-v3"),
      AiSpeech.plan(AiFunction.FILE_TRANSCRIPTION, stored, GroqWhisperModel.LARGE_V3, true).models())
  }

  @Test fun legacyDecisionOneStillAppliesUntilTheCenterIsUsed() {
    AiModelCenter.publish(AiModelConfig())
    assertEquals(listOf("gemini-decision-1"), AiModelCenter.decisionsModels(DecisionsModelMode.DECISION_1))
    AiModelCenter.publish(AiModelConfig(explicit = true))
    assertEquals(listOf("gemini-decision-2", "gemini-decision-1"), AiModelCenter.decisionsModels(DecisionsModelMode.DECISION_1))
    AiModelCenter.publish(AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true))
    assertTrue(AiModelCenter.decisionsModels(DecisionsModelMode.AUTO).isEmpty())
  }

  @Test fun localOnlyStopsEveryUploadBeforeItLeaves() = runBlocking {
    AiModelCenter.publish(AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true))
    val http = FakeHttp.json(200, extractionResponse())
    val error = runCatching { StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido")) }
      .exceptionOrNull() as DecisionException
    assertEquals(HealthCode.DISABLED, error.operationalCode)
    assertTrue(http.exchanges.isEmpty())
    // The guard itself, for any client that reaches the shared HTTP layer.
    val guard = runCatching { AiModelCenter.requireRemote() }.exceptionOrNull() as DecisionException
    assertEquals(AiModelCenter.LOCAL_ONLY_MESSAGE, guard.message)
    val rewrite = DictationRewriter({ "g" }, { "q" }, http, http).rewrite("texto", "corregí")
    assertTrue(rewrite is DictationRewriter.Outcome.Failed)
    assertTrue(http.exchanges.isEmpty())
  }

  @Test fun theGuardWaitsForTheStoredConfigurationBeforeTheFirstUpload() = runBlocking {
    AiModelCenter.loader = { AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true) }
    assertTrue(runCatching { AiModelCenter.requireRemote() }.isFailure)
    assertEquals(AiProfile.LOCAL_ONLY, AiModelCenter.config().profile)
  }

  @Test fun clientsAskTheChosenModelOnTheNextRequestWithoutRestarting() = runBlocking {
    val http = FakeHttp.json(200, extractionResponse())
    val client = StructuredCommandClient({ "key" }, http)
    client.interpret(InterpretationRequest("pedido"))
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION,
      AiFunctionChoice("gemini-3.1-flash-lite", null, false, AiReasoning.HIGH)))
    client.interpret(InterpretationRequest("pedido"))
    assertEquals(listOf("/v1beta/models/gemini-3.5-flash-lite:generateContent", "/v1beta/models/gemini-3.1-flash-lite:generateContent"),
      http.exchanges.map { it.path })
    val sent = JSONObject(http.last.bodyText()).getJSONObject("generationConfig").getJSONObject("thinkingConfig")
    assertEquals("high", sent.getString("thinkingLevel"))
    assertEquals("gemini-3.1-flash-lite", AiFunctionStats.snapshot()[AiFunction.EXTRACTION]?.lastModel)
    assertEquals(100, AiFunctionStats.snapshot()[AiFunction.EXTRACTION]?.successPercent)
  }

  @Test fun severalStepsUseTheComplexRequestModel() = runBlocking {
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.COMPLEX,
      AiFunctionChoice("gemini-3.1-flash-lite", null, false, AiReasoning.LOW)))
    val http = FakeHttp.json(200, extractionResponse())
    StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("poné una alarma a las 7 y después bajá el volumen"))
    assertEquals("/v1beta/models/gemini-3.1-flash-lite:generateContent", http.last.path)
  }

  @Test fun heliumIsOfferedWithItsFiveReasoningLevelsButNeverByDefault() = runBlocking {
    val helium = AiModelCatalog.HELIUM
    assertEquals("gemini-helium", helium.id)
    assertTrue(helium.free)
    listOf(AiFunction.EXTRACTION, AiFunction.COMPLEX, AiFunction.REWRITE, AiFunction.CONTEXT).forEach {
      assertTrue(it.name, helium in AiModelCatalog.compatible(it))
    }
    assertFalse(helium in AiModelCatalog.compatible(AiFunction.VERIFICATION))
    assertFalse(helium in AiModelCatalog.compatible(AiFunction.CLASSIFICATION))
    AiFunction.entries.forEach { assertFalse(it.name, AiModelPlanner.plan(it, AiModelConfig()).models().contains(helium.id)) }
    assertEquals(AiReasoning.MINIMAL, helium.defaultReasoning)
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.EXTRACTION, AiFunctionChoice(helium.id, null, false, AiReasoning.XHIGH)))
    val http = FakeHttp.json(200, extractionResponse())
    StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido"))
    assertEquals("/v1beta/models/gemini-helium:generateContent", http.last.path)
    assertEquals("xhigh", JSONObject(http.last.bodyText()).getJSONObject("generationConfig")
      .getJSONObject("thinkingConfig").getString("thinkingLevel"))
  }

  @Test fun availabilitySaysWhatIsMissing() {
    val plan = AiModelPlanner.plan(AiFunction.REWRITE, AiModelConfig())
    assertEquals("Disponible", AiCenterText.availability(plan, AiCenterText.Readiness(true, true, true)))
    assertEquals("Responde el respaldo: falta la clave de Gemini",
      AiCenterText.availability(plan, AiCenterText.Readiness(false, false, true)))
    assertEquals("No disponible: Gemini está en pausa", AiCenterText.availability(plan, AiCenterText.Readiness(true, false, false)))
    assertEquals("Todavía sin uso desde que se abrió Insto.", AiCenterText.diagnostics(null))
  }

  /** «Interpretación: IA primero / Clásica»: IA primero unless chosen otherwise, also for what an older version stored. */
  @Test fun theInterpretationPathIsModelFirstUnlessClassicWasChosen() {
    assertTrue(AiModelConfig().modelFirst && AiModelConfig.decode(null).modelFirst)
    assertTrue(AiModelConfig.decode("""{"v":1,"profile":"fast","functions":{}}""").modelFirst)
    assertFalse(AiModelConfig.decode(AiModelConfig(modelFirst = false).encode()).modelFirst)
  }
}
