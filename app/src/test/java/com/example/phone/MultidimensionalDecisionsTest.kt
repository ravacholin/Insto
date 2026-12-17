package com.example.phone

import com.example.ai.AiModelCenter
import com.example.ai.AiModelConfig
import com.example.ai.AiProfile
import com.example.ai.AiRequestConfig
import com.example.ai.DecisionsArchitecture
import com.example.lab.DecisionsModelComparison
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Gemini Decisions' multidimensional architecture (docs/DECISIONS-MULTIDIMENSIONAL.md): schema, contract and policy. */
class MultidimensionalDecisionsTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  private val policy = DecisionsPolicy()

  private fun spread(keys: Collection<String>, chosen: String, p: Double): Map<String, Double> {
    val rest = (1 - p) / (keys.size - 1)
    return keys.associateWith { if (it == chosen) p else rest }
  }

  private fun dims(
    destination: String, pDestination: Double = .97, intent: String = DecisionsDimensions.OTHER, pIntent: Double = .97,
    request: Double = .99, prohibition: Double = .01, condition: Double = .01, compound: Double = .01, context: Double = .01,
  ): DecisionDimensions {
    val d = spread(DecisionsDimensions.destinations.keys, destination, pDestination)
    val i = spread(DecisionsDimensions.intents.keys, intent, pIntent)
    return DecisionDimensions(linkedMapOf(destination to pDestination) + d.filterKeys { it != destination },
      linkedMapOf(intent to pIntent) + i.filterKeys { it != intent }, request, prohibition, condition, compound, context)
  }

  private fun response(d: DecisionDimensions): String {
    fun choice(values: Map<String, Double>) = JSONObject().put("type", "choice").put("choice", values.keys.first())
      .put("probabilities", JSONObject(values)).put("confidence", values.values.first())
    fun noul(value: Double) = JSONObject().put("type", "noul").put("noul", value).put("confidence", maxOf(value, 1 - value))
    return JSONObject().put("answers", JSONObject()
      .put("destination", choice(d.destination)).put("intent", choice(d.intent))
      .put("request", noul(d.request)).put("prohibition", noul(d.prohibition)).put("condition", noul(d.condition))
      .put("compound", noul(d.compound)).put("context", noul(d.needsContext)))
      .put("usage", JSONObject().put("total_input_tokens", 1500).put("total_output_tokens", 0)).toString()
  }

  // --- Schema

  @Test fun everyDimensionTravelsInOneVersionedRequest() {
    val request = DecisionsDimensions.buildRequest("prendé la linterna")
    val questions = request.getJSONObject("questions")
    assertEquals(setOf("destination", "intent", "request", "prohibition", "condition", "compound", "context"),
      questions.keys().asSequence().toSet())
    assertEquals("md-1", DecisionsDimensions.VERSION)
    assertEquals(setOf("insto", "chatgpt", "doto", "ambiguous", "unsupported"),
      questions.getJSONObject("destination").getJSONObject("criteria").keys().asSequence().toSet())
    val intents = questions.getJSONObject("intent").getJSONObject("criteria").keys().asSequence().toSet()
    // Destination and intent are separate: the intent offers only the phone's actions and a catch-all.
    assertTrue(intents.none { it in ExternalChoices.ids })
    assertTrue("other" in intents && "torch_on" in intents && "app_open" in intents)
    assertFalse("open_app" in intents || "temporary_mode_end" in intents)
    // Questions are independent: no instruction names another question.
    for (key in questions.keys()) {
      val instructions = questions.getJSONObject(key).getString("instructions")
      assertTrue(key, (questions.keys().asSequence().toSet() - key).none { Regex("\\b$it\\b").containsMatchIn(instructions) })
    }
    // A parameter check stays deterministic: it was considered and left out.
    assertTrue("has_parameters" in DecisionsDimensions.discarded)
    assertFalse(questions.has("has_parameters"))
    // Option and question keys within the API's documented limits.
    assertTrue(questions.keys().asSequence().all { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) })
    assertTrue(intents.size in 2..255)
  }

  @Test fun anAnswerMustCoverExactlyTheQuestionsAndKeepTheirContract() {
    val good = JSONObject(response(dims(DecisionsDimensions.INSTO, intent = "torch_on")))
    assertEquals("torch_on", DecisionsDimensions.parse(good).intentChoice)
    val missing = JSONObject(good.toString()).apply { getJSONObject("answers").remove("context") }
    val extra = JSONObject(good.toString()).apply { getJSONObject("answers").put("has_parameters", JSONObject().put("type", "noul")) }
    val wrongTop = JSONObject(good.toString()).apply {
      getJSONObject("answers").getJSONObject("destination").put("choice", "chatgpt")
    }
    val outOfRange = JSONObject(good.toString()).apply {
      getJSONObject("answers").getJSONObject("prohibition").put("noul", 1.2)
    }
    val badConfidence = JSONObject(good.toString()).apply {
      getJSONObject("answers").getJSONObject("condition").put("confidence", .5)
    }
    for (body in listOf(missing, extra, wrongTop, outOfRange, badConfidence))
      try { DecisionsDimensions.parse(body); fail(body.toString().take(40)) } catch (_: Exception) { }
  }

  // --- Policy: the six phrases of the brief, with the answers a calibrated classifier is expected to give

  @Test fun aProhibitionNeverBecomesTheActionItForbids() {
    // «No prendas la linterna»
    val combined = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = "torch_on", prohibition = .98), false)
    assertEquals(ExternalChoices.UNSUPPORTED, combined.decision.choice)
    assertFalse(policy.hasAffirmativeSafety(combined.decision))
    assertTrue("prohibición" in combined.notes)
  }

  @Test fun aDoubtAndAnExplanationAreQuestionsNotActions() {
    // «No sé cómo prender la linterna», «Explicame por qué no funciona la linterna»
    val doubt = MultidimensionalPolicy.combine(dims(DecisionsDimensions.CHATGPT, intent = "torch_on", prohibition = .03), false)
    assertEquals(ExternalChoices.GENERAL_QUERY, doubt.decision.choice)
    assertTrue(policy.hasAffirmativeSafety(doubt.decision))
    // Even a doubt read as a hypothetical question still goes to ChatGPT: a condition never holds a question.
    val why = MultidimensionalPolicy.combine(dims(DecisionsDimensions.CHATGPT, intent = "torch_on", condition = .6), false)
    assertEquals(ExternalChoices.GENERAL_QUERY, why.decision.choice)
  }

  @Test fun aCorrectionKeepsTheLastAction() {
    // «Prendé la linterna, no, mejor apagala»
    val combined = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = "torch_off", prohibition = .02), false)
    assertEquals("torch_off", combined.decision.choice)
    assertEquals(DecisionAction.ACCEPT, policy.action(combined.decision, true, "Prendé la linterna, no, mejor apagala"))
  }

  @Test fun aPendingConditionHoldsAPhoneActionButNotATask() {
    // «Si se corta la luz, prendé la linterna»
    val phone = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = "torch_on", condition = .97), false)
    assertEquals(ExternalChoices.UNSUPPORTED, phone.decision.choice)
    // «Avisame si baja el dólar blue»: a watch over an external event is a legitimate task.
    val task = MultidimensionalPolicy.combine(dims(DecisionsDimensions.DOTO, condition = .97), false)
    assertEquals(ExternalChoices.DELEGATED_TASK, task.decision.choice)
    assertTrue(policy.hasAffirmativeSafety(task.decision))
  }

  @Test fun aPhoneActionWithAConditionIsNotATaskEvenWhenTheDestinationSaysAgent() {
    // «Si llueve, prendé la linterna», sent by the destination question to the agent: the agent cannot run it later.
    val held = MultidimensionalPolicy.combine(dims(DecisionsDimensions.DOTO, .77, intent = "torch_on", pIntent = .98,
      request = .44, condition = .98), false)
    assertEquals(ExternalChoices.UNSUPPORTED, held.decision.choice)
    assertEquals(listOf("condición en una acción del teléfono"), held.notes)
    assertFalse(policy.hasAffirmativeSafety(held.decision))
    policy.validate(held.decision)
    // «Cuando llegue a casa, revisá mis correos»: no phone action, so the agent waits and does it.
    val task = MultidimensionalPolicy.combine(dims(DecisionsDimensions.DOTO, condition = .96), false)
    assertEquals(ExternalChoices.DELEGATED_TASK, task.decision.choice)
    // A task with no condition keeps its destination whatever action the intent question named.
    val plain = MultidimensionalPolicy.combine(dims(DecisionsDimensions.DOTO, intent = "file_search", pIntent = .78), false)
    assertEquals(ExternalChoices.DELEGATED_TASK, plain.decision.choice)
  }

  @Test fun aDestinationCorrectionNeedsSomethingToCorrect() {
    // «No lo mandes a Doto, mandalo a ChatGPT»: alone, «lo» has no referent; with a source context, it does.
    val alone = MultidimensionalPolicy.combine(dims(DecisionsDimensions.CHATGPT, context = .9), contextual = false)
    assertEquals(ExternalChoices.AMBIGUOUS, alone.decision.choice)
    val withContext = MultidimensionalPolicy.combine(dims(DecisionsDimensions.CHATGPT, context = .9), contextual = true)
    assertEquals(ExternalChoices.GENERAL_QUERY, withContext.decision.choice)
  }

  @Test fun riskyActionsNeedEveryDimensionConfidentlyAbsent() {
    val unsure = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = "message_send", condition = .2), false)
    assertEquals("message_send", unsure.decision.choice)
    assertFalse(policy.hasAffirmativeSafety(unsure.decision))
    val sure = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = "message_send"), false)
    assertTrue(policy.hasAffirmativeSafety(sure.decision))
  }

  @Test fun severalActionsUnderOneCategoryAreNeverAcceptedAsOne() {
    // «Poné un timer y contame un chiste»: the destination doubts that everything is the phone's.
    val combined = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, .6, intent = "timer", compound = .9), false)
    assertTrue(combined.decision.probability <= .1 + 1e-9)
    assertEquals(DecisionAction.RETAIN, policy.action(combined.decision, true, "poné un timer y contame un chiste"))
    val workflow = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = "workflow", compound = .95), false)
    assertEquals("workflow", workflow.decision.choice)
    assertTrue(workflow.decision.probability > .9)
  }

  @Test fun severalPhoneActionsWithACertainDestinationAreAWorkflow() {
    // «Prendé la linterna y subí el volumen»: the intent question names only the last action.
    val both = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, .98, intent = "volume_up", pIntent = .92,
      compound = .99), false)
    assertEquals("workflow", both.decision.choice)
    assertEquals(.92, both.decision.probability, 1e-9)
    assertEquals(listOf("varias acciones del teléfono: flujo de trabajo"), both.notes)
    policy.validate(both.decision)
    // A workflow is risky: any doubt about context still asks.
    val unclear = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, .98, intent = "volume_up",
      compound = .99, context = .2), false)
    assertEquals("workflow", unclear.decision.choice)
    assertTrue(unclear.decision.unconditional <= .5)
    // Just under the destination's bar, it stays one doubtful action.
    val doubtful = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, .89, intent = "volume_up", compound = .99), false)
    assertEquals("volume_up", doubtful.decision.choice)
    assertTrue(doubtful.decision.probability <= .01 + 1e-9)
  }

  @Test fun thePhoneWithoutACatalogActionIsUnsupported() {
    val combined = MultidimensionalPolicy.combine(dims(DecisionsDimensions.INSTO, intent = DecisionsDimensions.OTHER), false)
    assertEquals(ExternalChoices.UNSUPPORTED, combined.decision.choice)
  }

  @Test fun theDimensionsOnlyEverMakeAPhoneActionMoreCareful() {
    val random = Random(20261217)
    val intents = DecisionsDimensions.intents.keys.filter { it != DecisionsDimensions.OTHER }
    repeat(2_000) {
      val d = dims(DecisionsDimensions.INSTO, .5 + random.nextDouble() / 2, intents.random(random), .5 + random.nextDouble() / 2,
        random.nextDouble(), random.nextDouble(), random.nextDouble(), random.nextDouble(), random.nextDouble())
      val decision = MultidimensionalPolicy.combine(d, contextual = random.nextBoolean()).decision
      if (decision.choice !in ExternalChoices.ids) {
        assertTrue(decision.probability <= minOf(d.destinationProbability(), d.intentProbability()) + 1e-9)
        assertTrue(decision.unconditional <= d.request + 1e-9)
        assertTrue(decision.unconditional <= 1 - d.prohibition + 1e-9)
      }
      policy.validate(decision)
    }
  }

  // --- Client: one HTTP request, the request's architecture

  @Test fun theMultidimensionalArchitectureSendsOneRequestAndCombinesIt() = runBlocking {
    val http = FakeHttp.json(200, response(dims(DecisionsDimensions.INSTO, intent = "torch_on", prohibition = .98)))
    val config = AiModelConfig().withArchitecture(DecisionsArchitecture.MULTIDIMENSIONAL)
    val answer = withContext(AiRequestConfig(config)) { GeminiDecisionsClient({ "k" }, http).classifyDetailed("No prendas la linterna") }
    assertEquals(1, http.exchanges.size)
    assertEquals(7, JSONObject(http.last.bodyText()).getJSONObject("questions").length())
    assertEquals(DecisionsArchitecture.MULTIDIMENSIONAL, answer.architecture)
    assertEquals(ExternalChoices.UNSUPPORTED, answer.decision.choice)
    assertNotNull(answer.decision.dimensions)
    assertTrue(answer.notes.isNotEmpty())
  }

  @Test fun theClassicArchitectureIsUnchangedAndTheDefault() = runBlocking {
    val probabilities = JSONObject()
    GeminiDecisionsClient.choices.keys.forEach { probabilities.put(it, if (it == "torch_on") 1.0 else 0.0) }
    val body = JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", "torch_on").put("probabilities", probabilities).put("confidence", 1.0))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", 1.0).put("confidence", 1.0))).toString()
    val http = FakeHttp.json(200, body)
    val answer = GeminiDecisionsClient({ "k" }, http).classifyDetailed("iluminá acá")
    assertEquals(DecisionsArchitecture.CLASSIC, answer.architecture)
    assertEquals(setOf("action", "unconditional"), JSONObject(http.last.bodyText()).getJSONObject("questions").keys().asSequence().toSet())
    assertNull(answer.decision.dimensions)
    assertEquals(DecisionsArchitecture.CLASSIC, AiModelConfig().decisionsArchitecture)
  }

  @Test fun aChangeOfArchitectureAppliesFromTheNextRequestWithoutRestarting() = runBlocking {
    val http = FakeHttp.json(200, response(dims(DecisionsDimensions.CHATGPT)))
    val client = GeminiDecisionsClient({ "k" }, http)
    AiModelCenter.publish(AiModelConfig().withArchitecture(DecisionsArchitecture.MULTIDIMENSIONAL))
    assertEquals(DecisionsArchitecture.MULTIDIMENSIONAL, client.classifyDetailed("¿qué es RAG?").architecture)
    // A request already started keeps its own architecture.
    val started = AiModelConfig()
    val kept = withContext(AiRequestConfig(started)) {
      runCatching { client.classifyDetailed("¿qué es RAG?") }.exceptionOrNull()
    }
    // The classic parser rejects a multidimensional body: the request asked the classic questions.
    assertTrue(kept is DecisionException)
    assertEquals(setOf("action", "unconditional"), JSONObject(http.last.bodyText()).getJSONObject("questions").keys().asSequence().toSet())
  }

  // --- Configuration: stored, restored, compatible

  @Test fun theArchitectureIsStoredOnlyWhenChosenAndReadsBackCompatibly() {
    assertFalse(AiModelConfig(explicit = true).encode().contains("decisionsArchitecture"))
    val multi = AiModelConfig(AiProfile.FAST, explicit = true).withArchitecture(DecisionsArchitecture.MULTIDIMENSIONAL)
    val decoded = AiModelConfig.decode(multi.encode())
    assertEquals(DecisionsArchitecture.MULTIDIMENSIONAL, decoded.decisionsArchitecture)
    assertEquals(AiProfile.FAST, decoded.profile)
    assertTrue(AiModelConfig.valid(multi.encode()))
    assertEquals(DecisionsArchitecture.CLASSIC, AiModelConfig.decode("""{"v":1,"profile":"auto","functions":{}}""").decisionsArchitecture)
    assertEquals(DecisionsArchitecture.CLASSIC,
      AiModelConfig.decode("""{"v":1,"profile":"auto","decisionsArchitecture":"quantum"}""").decisionsArchitecture)
  }

  // --- Lab: the same phrases for every variant, nothing of normal use moves

  @Test fun theComparisonAsksEveryVariantTheSamePhrases() = runBlocking {
    val asked = HashMap<String, MutableList<String>>()
    val models = listOf("d1", "d2", "d2-md").map { name ->
      DecisionsModelComparison.Model(name) { text ->
        asked.getOrPut(name) { ArrayList() } += text
        DecisionsModelComparison.Classified(SemanticDecision(ExternalChoices.AMBIGUOUS, .9, .9, .99, .99),
          notes = if (name == "d2-md") listOf("referencia sin resolver") else emptyList())
      }
    }
    val corpus = DecisionsModelComparison.CORPUS
    val summaries = DecisionsModelComparison(models).run(corpus) { 0L }
    assertEquals(3, summaries.size)
    assertTrue(asked.values.all { it == corpus.map(DecisionsModelComparison.Case::text) })
    assertEquals(corpus.size, summaries.last().policyChanges)
    assertTrue(summaries.all { it.byGroup.values.sumOf { v -> v.second } == corpus.size })
    assertTrue(DecisionsModelComparison.text(summaries).contains("Por grupo"))
  }
}
