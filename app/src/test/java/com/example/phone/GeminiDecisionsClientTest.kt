package com.example.phone

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GeminiDecisionsClientTest {
  private fun response(): JSONObject {
    val probabilities = JSONObject()
    GeminiDecisionsClient.choices.keys.forEach { probabilities.put(it, if (it == "torch_on") .99 else .01 / (GeminiDecisionsClient.choices.size - 1)) }
    return JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", "torch_on").put("probabilities", probabilities).put("confidence", .99))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", .99).put("confidence", .99)))
  }
  @Test fun postsTextOnlyWithHeaderAndTypedQuestions() = runBlocking {
    val http = FakeHttp.json(200, response().toString())
    val result = GeminiDecisionsClient({ "personal-key" }, http).classify("iluminá acá")
    assertEquals("torch_on", result.choice)
    assertEquals("personal-key", http.last.header("x-goog-api-key"))
    assertEquals("https://generativelanguage.googleapis.com/v1beta/decisions", http.last.url)
    val request = JSONObject(http.last.bodyText())
    assertEquals("gemini-decision-2", request.getString("model"))
    assertEquals("iluminá acá", request.getString("input"))
    assertEquals("choice", request.getJSONObject("questions").getJSONObject("action").getString("type"))
    assertTrue(request.getJSONObject("questions").getJSONObject("action").getJSONObject("criteria").keys().asSequence().toSet().containsAll(
      LocalIntentRegistry.default.choices.keys.map(CapabilityCatalog::canonical)))
    assertFalse(request.has("generationConfig"))
    assertFalse(request.toString().contains("personal-key"))
    assertTrue(http.closed)
    // Decisions has a 4 s budget: every limit is finite and inside it. The read ends 250 ms earlier (Limits.json).
    assertEquals(4000, http.last.connectMillis)
    assertEquals(4000, http.last.writeMillis)
    assertEquals(3750, http.last.readMillis)
  }
  @Test fun rejectsMissingFieldsWrongTypesAndContradictoryProbabilities() = runBlocking {
    val wrongChoice = response().apply { getJSONObject("answers").getJSONObject("action").put("choice", "evil") }
    val wrongTop = response().apply { getJSONObject("answers").getJSONObject("action").getJSONObject("probabilities").put("torch_off", 1) }
    val wrongNumber = response().apply { getJSONObject("answers").getJSONObject("action").put("confidence", "0.99") }
    for (body in listOf("{}", "not-json", wrongChoice.toString(), wrongTop.toString(), wrongNumber.toString(), "x".repeat(65537))) {
      try { GeminiDecisionsClient({ "key" }, FakeHttp.json(200, body)).classify("pedido"); fail(body.take(20)) }
      catch (error: DecisionException) { assertEquals(GeminiFailureKind.INVALID_RESPONSE, error.kind) }
    }
  }
  @Test fun providerErrorsDoNotExposeKeyOrBodyOrRetry() = runBlocking {
    for (code in listOf(301, 401, 403, 429, 500)) {
      val http = FakeHttp.json(code, "personal-key private-provider-error")
      try { GeminiDecisionsClient({ "personal-key" }, http).classify("pedido"); fail("Must fail") }
      catch (e: DecisionException) {
        assertFalse(e.message.orEmpty().contains("personal-key"))
        assertFalse(e.message.orEmpty().contains("private-provider-error"))
        assertEquals(1, http.exchanges.size)
        assertTrue(http.closed)
      }
    }
  }
  @Test fun missingKeyDoesNotConnect() = runBlocking {
    try { GeminiDecisionsClient({ null }, FakeHttp { error("Must not connect") }).classify("pedido"); fail("Must fail") }
    catch (_: DecisionException) { }
  }
  @Test fun cancellationCancelsBlockedRequestAndCannotDeliverAnAnswer() = runBlocking {
    val entered = java.util.concurrent.CountDownLatch(1)
    val http = FakeHttp { entered.countDown(); it.awaitCancel() }
    val job = async(Dispatchers.Default) { GeminiDecisionsClient({ "key" }, http).classify("pedido") }
    assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
    job.cancelAndJoin()
    assertTrue(job.isCancelled)
    assertTrue(http.last.isCanceled)
  }

  @Test fun shortcutDecisionsAcceptOnlyNumberedCandidatesAndSendNoIdentifiers() = runBlocking {
    val shortcut = AppShortcut(ShortcutKey("com.publisher", "internal-id", 0), "Nuevo documento", "Editor",
      manifest = true, preferences = ShortcutPreferences(alias = "Nombre privado"))
    fun reply(choice: String) = JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", choice).put("confidence", .99)
        .put("probabilities", JSONObject().put("opcion_1", .99).put("ninguno", .01)))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", .99).put("confidence", .99)))
    val http = FakeHttp.json(200, reply("opcion_1").toString())
    assertEquals(shortcut, GeminiDecisionsClient({ "key" }, http).chooseShortcut("documento nuevo", listOf(shortcut)))
    val body = http.last.bodyText()
    assertTrue(body.contains("Nuevo documento"))
    listOf(shortcut.key.id, shortcut.key.token, shortcut.key.packageName, shortcut.preferences.alias).forEach {
      assertFalse(body.contains(it))
    }
    val forged = FakeHttp.json(200, reply(shortcut.key.token).toString())
    assertTrue(runCatching { GeminiDecisionsClient({ "key" }, forged).chooseShortcut("documento nuevo", listOf(shortcut)) }.isFailure)
    val privateCandidate = shortcut.copy(manifest = false, dynamic = true)
    assertNull(GeminiDecisionsClient({ "key" }, FakeHttp { error("Must stay local") }).chooseShortcut("documento nuevo", listOf(privateCandidate)))
  }

  // --- Decision 2 migration: one model per answer, a compatible fallback only on an explicit model rejection. ---

  private var now = 0L
  private val availability = DecisionsModels.Availability { now }
  private fun client(http: FakeHttp, key: String = "key", mode: () -> DecisionsModelMode = { DecisionsModelMode.AUTO }) =
    GeminiDecisionsClient({ key }, http, mode, availability)
  private fun model(exchange: FakeHttp.Exchange) = JSONObject(exchange.bodyText()).getString("model")
  private fun modelError(code: Int, model: String = DecisionsModels.PRIMARY) = FakeHttp.Reply(code, JSONObject().put("error",
    JSONObject().put("code", code).put("message", "models/$model is not found for API version v1beta, or is not supported for decisions.")
      .put("status", if (code == 404) "NOT_FOUND" else "INVALID_ARGUMENT")).toString())
  /** Decision 2 answers [primary]; Decision 1 answers 200 with a valid body. */
  private fun twoModels(primary: (FakeHttp.Exchange) -> FakeHttp.Reply) = FakeHttp { exchange ->
    if (model(exchange) == DecisionsModels.PRIMARY) primary(exchange) else FakeHttp.Reply(200, response().toString())
  }

  @Test fun decision2IsTheDefaultAndAValidAnswerTakesOneRequest() = runBlocking {
    val http = FakeHttp.json(200, response().toString())
    val answer = client(http).classifyDetailed("iluminá acá")
    assertEquals(listOf(DecisionsModels.PRIMARY), http.exchanges.map(::model))
    assertEquals(DecisionsModels.PRIMARY, answer.model)
    assertNull(answer.fallback)
    assertEquals(1, answer.requests)
    assertEquals(DecisionsModels.PRIMARY, GeminiDecisionsClient.buildRequest("x").getString("model"))
    assertEquals(DecisionsModels.ENDPOINT, http.last.url)
  }

  @Test fun anExplicitModelRejectionAsksDecision1OnceInTheSameBudget() = runBlocking {
    for (code in listOf(404, 400)) {
      val http = twoModels { modelError(code) }
      val answer = GeminiDecisionsClient({ "key-$code" }, http, { DecisionsModelMode.AUTO }, DecisionsModels.Availability { now })
        .classifyDetailed("iluminá acá")
      assertEquals("$code", listOf(DecisionsModels.PRIMARY, DecisionsModels.COMPATIBILITY), http.exchanges.map(::model))
      assertEquals(DecisionsModels.COMPATIBILITY, answer.model)
      assertEquals(DecisionsFallbackReason.MODEL_REJECTED, answer.fallback)
      assertEquals(2, answer.requests)
      assertEquals("torch_on", answer.decision.choice)
      // The same request but the model, and both inside the original 4 s budget.
      assertEquals(JSONObject(http.exchanges[0].bodyText()).getJSONObject("questions").toString(),
        JSONObject(http.exchanges[1].bodyText()).getJSONObject("questions").toString())
      assertTrue(http.exchanges.all { it.readMillis <= DecisionsModels.BUDGET_MILLIS })
      assertTrue(http.closed)
    }
  }

  @Test fun genericFailuresAndValidAnswersNeverTryAnotherModel() = runBlocking {
    val lowConfidence = response().apply {
      val action = getJSONObject("answers").getJSONObject("action")
      val probabilities = action.getJSONObject("probabilities")
      probabilities.keys().asSequence().toList().forEach { probabilities.put(it, if (it == "torch_on") .4 else .6 / (GeminiDecisionsClient.choices.size - 1)) }
      action.put("confidence", .4)
    }
    val replies = listOf(
      FakeHttp.Reply(404, ""), // Endpoint unavailability: no model named.
      FakeHttp.Reply(404, """{"error":{"code":404,"message":"Not Found","status":"NOT_FOUND"}}"""),
      FakeHttp.Reply(400, """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""),
      FakeHttp.Reply(400, """{"error":{"code":400,"message":"Request payload size exceeds the limit for model gemini-decision-2.","status":"INVALID_ARGUMENT"}}"""),
      FakeHttp.Reply(400, """{"error":{"code":"safety","message":"Blocked","status":"INVALID_ARGUMENT"}}"""),
      FakeHttp.Reply(401, "{}"), FakeHttp.Reply(403, "{}"),
      FakeHttp.Reply(429, """{"error":{"code":429,"message":"Quota exceeded for model gemini-decision-2 is not available","status":"RESOURCE_EXHAUSTED"}}"""),
      FakeHttp.Reply(500, "{}"), FakeHttp.Reply(503, "{}"),
      FakeHttp.Reply(200, "not-json"),
      FakeHttp.Reply(200, lowConfidence.toString()),
    )
    for (reply in replies) {
      val http = twoModels { reply }
      runCatching { client(http).classifyDetailed("pedido") }
      assertEquals("${reply.code} ${reply.body.take(40)}", listOf(DecisionsModels.PRIMARY), http.exchanges.map(::model))
    }
    // None of them made Decision 2 «unavailable»: the next request asks it first.
    val http = FakeHttp.json(200, response().toString())
    client(http).classify("pedido")
    assertEquals(listOf(DecisionsModels.PRIMARY), http.exchanges.map(::model))
  }

  @Test fun aRejectedModelIsNotAskedAgainDuringItsRecoveryWindow() = runBlocking {
    var primaryServed = false
    val http = twoModels { if (primaryServed) FakeHttp.Reply(200, response().toString()) else modelError(404) }
    assertEquals(DecisionsFallbackReason.MODEL_REJECTED, client(http).classifyDetailed("pedido").fallback)
    val recovering = client(http).classifyDetailed("pedido")
    assertEquals(DecisionsFallbackReason.MODEL_RECOVERING, recovering.fallback)
    assertEquals(1, recovering.requests)
    assertEquals(listOf(DecisionsModels.PRIMARY, DecisionsModels.COMPATIBILITY, DecisionsModels.COMPATIBILITY), http.exchanges.map(::model))
    // Another credential may have access: its own memory.
    val other = FakeHttp.json(200, response().toString())
    client(other, key = "other-key").classify("pedido")
    assertEquals(listOf(DecisionsModels.PRIMARY), other.exchanges.map(::model))
    // After the window, the next real request is the single probe; no background check happened meanwhile.
    now += DecisionsModels.MODEL_RECOVERY_MILLIS
    primaryServed = true
    val recovered = client(http).classifyDetailed("pedido")
    assertEquals(DecisionsModels.PRIMARY, recovered.model)
    assertNull(recovered.fallback)
    assertEquals(4, http.exchanges.size)
  }

  @Test fun theManualRollbackAsksOnlyDecision1AndAppliesToTheNextRequest() = runBlocking {
    var mode = DecisionsModelMode.DECISION_1
    val http = FakeHttp.json(200, response().toString())
    val client = client(http, mode = { mode })
    assertEquals(DecisionsModels.COMPATIBILITY, client.classifyDetailed("pedido").model)
    mode = DecisionsModelMode.AUTO
    assertEquals(DecisionsModels.PRIMARY, client.classifyDetailed("pedido").model)
    // Rolled back, Decision 1's own rejection is final: there is no model after it.
    val rejected = FakeHttp { modelError(404, DecisionsModels.COMPATIBILITY) }
    try { client(rejected, mode = { DecisionsModelMode.DECISION_1 }).classify("pedido"); fail("Must fail") }
    catch (error: DecisionException) { assertEquals(GeminiFailureKind.UNAVAILABLE, error.kind) }
    assertEquals(1, rejected.exchanges.size)
  }

  @Test fun theFallbackGetsOnlyWhatIsLeftOfTheStageBudget() = runBlocking {
    val http = twoModels { Thread.sleep(400); modelError(404) }
    withContext(ProviderStageLimit(1_000)) { client(http).classify("pedido") }
    assertEquals(2, http.exchanges.size)
    assertTrue("${http.exchanges[0].readMillis}", http.exchanges[0].readMillis <= 1_000)
    assertTrue("${http.exchanges[1].readMillis}", http.exchanges[1].readMillis <= 600)
    // With nothing left, the classification ends as a timeout without a second request. (Another credential: the
    // first one's Decision 2 is now in its recovery window and would not be asked.)
    val slow = twoModels { Thread.sleep(300); modelError(404) }
    try { withContext(ProviderStageLimit(250)) { client(slow, key = "slow-key").classify("pedido") }; fail("Must time out") }
    catch (error: DecisionException) { assertEquals(GeminiFailureKind.TIMEOUT, error.kind) }
    assertEquals(1, slow.exchanges.size)
  }

  @Test fun cancellationDuringTheFallbackStopsItAndDeliversNothing() = runBlocking {
    val entered = java.util.concurrent.CountDownLatch(1)
    val http = FakeHttp { exchange ->
      if (model(exchange) == DecisionsModels.PRIMARY) modelError(404) else { entered.countDown(); exchange.awaitCancel() }
    }
    val job = async(Dispatchers.Default) { client(http).classify("pedido") }
    assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
    job.cancelAndJoin()
    assertTrue(job.isCancelled)
    assertTrue(http.last.isCanceled)
    assertEquals(2, http.exchanges.size)
  }

  @Test fun bothModelsKeepTheStrictContractAcrossTheWholeInterval() = runBlocking {
    fun reply(noul: Double, safetyConfidence: Double, top: Double = 1.0) = response().apply {
      val answers = getJSONObject("answers")
      val probabilities = answers.getJSONObject("action").getJSONObject("probabilities")
      probabilities.keys().asSequence().toList().forEach { probabilities.put(it, if (it == "torch_on") top else (1 - top) / (GeminiDecisionsClient.choices.size - 1)) }
      answers.getJSONObject("action").put("confidence", top)
      answers.getJSONObject("unconditional").put("noul", noul).put("confidence", safetyConfidence)
    }
    val policy = DecisionsPolicy()
    for (mode in DecisionsModelMode.entries) {
      // Decision 2 may answer exactly 0 or 1, and below .01 or above .99.
      for ((noul, affirmative) in listOf(0.0 to false, .004 to false, .5 to false, .996 to true, 1.0 to true)) {
        val decision = client(FakeHttp.json(200, reply(noul, maxOf(noul, 1 - noul)).toString()), mode = { mode }).classify("pedido")
        assertEquals(noul, decision.unconditional, 0.0)
        // A confident «no» (noul 0, confidence 1) never counts as an affirmative safety answer.
        assertEquals("$mode noul=$noul", affirmative, policy.hasAffirmativeSafety(decision))
        if (!affirmative) assertEquals(DecisionAction.RETAIN, policy.action(decision, true, "pedido"))
      }
      for (bad in listOf(reply(0.0, .5), reply(1.0, .9), reply(-0.001, 1.0), reply(1.001, 1.0), reply(.99, .99, top = 1.2))) {
        try { client(FakeHttp.json(200, bad.toString()), mode = { mode }).classify("pedido"); fail(bad.toString().take(60)) }
        catch (error: DecisionException) { assertEquals(GeminiFailureKind.INVALID_RESPONSE, error.kind) }
      }
    }
  }

  @Test fun shortcutsUseTheSameModelsWithTheSamePrivacyAndBar() = runBlocking {
    val shortcut = AppShortcut(ShortcutKey("com.publisher", "internal-id", 0), "Nuevo documento", "Editor",
      manifest = true, preferences = ShortcutPreferences(alias = "Nombre privado"))
    fun reply(confidence: Double) = JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", "opcion_1").put("confidence", confidence)
        .put("probabilities", JSONObject().put("opcion_1", confidence).put("ninguno", 1 - confidence)))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", 1.0).put("confidence", 1.0)))
    val http = FakeHttp { exchange ->
      if (model(exchange) == DecisionsModels.PRIMARY) modelError(404) else FakeHttp.Reply(200, reply(1.0).toString())
    }
    assertEquals(shortcut, client(http).chooseShortcut("documento nuevo", listOf(shortcut)))
    assertEquals(listOf(DecisionsModels.PRIMARY, DecisionsModels.COMPATIBILITY), http.exchanges.map(::model))
    http.exchanges.forEach { exchange ->
      listOf(shortcut.key.id, shortcut.key.token, shortcut.key.packageName, shortcut.preferences.alias).forEach {
        assertFalse(exchange.bodyText().contains(it))
      }
    }
    // Below .95 the shortcut is not opened, and the answer is not asked again of another model.
    val unsure = FakeHttp.json(200, reply(.94).toString())
    assertNull(client(unsure).chooseShortcut("documento nuevo", listOf(shortcut)))
    assertEquals(1, unsure.exchanges.size)
  }

  @Test fun diagnosticsTellClassificationsFromRequestsAndNameTheModelThatAnswered() = runBlocking {
    val before = GeminiDiagnostics.snapshot()
    client(twoModels { modelError(404) }).classify("pedido")
    val after = GeminiDiagnostics.snapshot()
    assertEquals(1, after.decisionsCalls - before.decisionsCalls)
    assertEquals(2, after.decisionsRequests - before.decisionsRequests)
    assertEquals(1, after.decisionsModelFallbacks - before.decisionsModelFallbacks)
    assertEquals(1, after.decisionsModelRejections - before.decisionsModelRejections)
    assertEquals(DecisionsModels.COMPATIBILITY, after.lastDecisionsModel)
    assertEquals(DecisionsFallbackReason.MODEL_REJECTED, after.lastDecisionsFallback)
    runCatching { client(FakeHttp.json(429, "{}")).classify("pedido") }
    runCatching { client(FakeHttp.json(200, "{}")).classify("pedido") }
    val failures = GeminiDiagnostics.snapshot()
    assertEquals(1, failures.decisionsQuotaFailures - after.decisionsQuotaFailures)
    assertEquals(1, failures.decisionsInvalidResponses - after.decisionsInvalidResponses)
    // Nothing of the request, the key or the provider's body is kept.
    assertFalse(failures.toString().contains("pedido"))
    assertFalse(failures.toString().contains("key"))
  }

  @Test fun modelRejectionNeedsAMessageAboutTheModel() {
    fun error(message: String) = JSONObject().put("error", JSONObject().put("message", message)).toString()
    assertTrue(DecisionsModels.isModelRejection(error("models/gemini-decision-2 is not found for API version v1beta")))
    assertTrue(DecisionsModels.isModelRejection(error("Model gemini-decision-2 is not supported for this API key.")))
    assertTrue(DecisionsModels.isModelRejection(error("Unsupported model: gemini-decision-2")))
    assertFalse(DecisionsModels.isModelRejection(error("API key not valid. Please pass a valid API key.")))
    assertFalse(DecisionsModels.isModelRejection(error("Request payload size exceeds the limit for model gemini-decision-2.")))
    assertFalse(DecisionsModels.isModelRejection(error("The requested URL was not found on this server.")))
    assertFalse(DecisionsModels.isModelRejection("not-json"))
  }
}
