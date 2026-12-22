package com.example.phone

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Calendar
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GeminiTransportTest {
  private fun response(content: String) = JSONObject().put("candidates", org.json.JSONArray().put(JSONObject()
    .put("finishReason", "STOP").put("content", JSONObject().put("parts", org.json.JSONArray().put(JSONObject().put("text", content)))))).toString()

  @Test fun structuredRequestKeepsJsonSchemaAndUsesMinimalThinking() {
    val config = StructuredCommandClient.buildRequest("pedido", Calendar.getInstance()).getJSONObject("generationConfig")
    assertFalse(config.has("temperature"))
    assertEquals("minimal", config.getJSONObject("thinkingConfig").getString("thinkingLevel"))
    assertEquals(2048, config.getInt("maxOutputTokens"))
    assertEquals("application/json", config.getString("responseMimeType"))
    assertEquals(StructuredCommandClient.proposalSchema().toString(), config.getJSONObject("responseJsonSchema").toString())
  }

  @Test fun structuredClientRetriesOnlyModelErrorsAndReportsTheRespondingModel() = runBlocking {
    val missing = """{"error":{"status":"INVALID_ARGUMENT","message":"models/gemini-3.5-flash-lite is not found for API version v1beta, or is not supported for generateContent."}}"""
    val unsupported = """{"error":{"status":"INVALID_ARGUMENT","message":"Model is not supported."}}"""
    val invalidConfig = """{"error":{"status":"INVALID_ARGUMENT","message":"Thinking level is not supported for this model."}}"""
    for ((status, body, retries) in listOf(
      Triple(404, "", true), Triple(400, missing, true), Triple(400, unsupported, true),
      Triple(400, """{"error":{"message":"Unsupported model: gemini-3.5-flash-lite"}}""", true),
      Triple(400, invalidConfig, false), Triple(400, "bad JSON", false),
      Triple(401, missing, false), Triple(403, missing, false), Triple(429, missing, false),
      Triple(408, missing, false), Triple(405, missing, false), Triple(501, missing, false),
      Triple(200, response("""{"kind":"instinct","steps":[]}"""), false),
    )) {
      val http = FakeHttp { exchange ->
        if (exchange.path.contains("gemini-3.5")) FakeHttp.Reply(status, body)
        else FakeHttp.Reply(200, response("""{"kind":"instinct","steps":[]}"""))
      }
      val client = StructuredCommandClient({ "key" }, http)
      val result = runCatching { client.interpret(InterpretationRequest("pedido")) }
      assertEquals(retries || status == 200, result.getOrNull() is InterpretationResult.External)
      val expected = listOf("/v1beta/models/gemini-3.5-flash-lite:generateContent")
      assertEquals(if (retries) expected + "/v1beta/models/gemini-3.1-flash-lite:generateContent" else expected,
        http.exchanges.map { it.path })
      if (retries || status == 200) {
        assertEquals(if (retries) "gemini-3.1-flash-lite" else "gemini-3.5-flash-lite",
          GeminiDiagnostics.snapshot().lastExtractionModel)
      }
    }
  }

  @Test fun twoMissingModelsStopAfterTheFallback() = runBlocking {
    val http = FakeHttp { check(it.path.isNotEmpty()); FakeHttp.Reply(404, "") }
    val error = runCatching { StructuredCommandClient({ "key" }, http).extract("pedido") }.exceptionOrNull() as DecisionException
    assertEquals(GeminiFailureKind.UNAVAILABLE, error.kind)
    assertEquals(2, http.exchanges.size)
  }

  @Test fun socketTimeoutDoesNotRetry() = runBlocking {
    val http = FakeHttp { throw SocketTimeoutException() }
    val error = runCatching { StructuredCommandClient({ "key" }, http).extract("pedido") }.exceptionOrNull() as DecisionException
    assertEquals(GeminiFailureKind.TIMEOUT, error.kind)
    assertEquals(1, http.exchanges.size)
  }

  @Test fun fallbackHasOnlyTheTimeRemainingInThePrimaryDeadline() = runBlocking {
    val http = FakeHttp { exchange ->
      if (exchange.path.contains("gemini-3.5")) { Thread.sleep(350); FakeHttp.Reply(404, "") }
      else exchange.awaitCancel()
    }
    val error = runCatching { StructuredCommandClient({ "key" }, http, 1000).extract("pedido") }.exceptionOrNull()
    assertEquals(GeminiFailureKind.TIMEOUT, (error as DecisionException).kind)
    assertEquals(2, http.exchanges.size)
    val fallback = http.exchanges[1]
    assertTrue(fallback.isCanceled)
    assertTrue(fallback.readMillis in 1..750)
    assertTrue(fallback.connectMillis in 1..750)
    assertTrue(fallback.writeMillis in 1..750)
  }

  @Test fun structuredClientUsesTypedDraftInsteadOfTreatingMissingDataAsNetworkFailure() = runBlocking {
    val http = FakeHttp.json(200, response("""{"kind":"draft","steps":[{"id":"s1","command":{"type":"timer","label":"Fideos"}}]}"""))
    val result = StructuredCommandClient({ "private-key" }, http).interpret(InterpretationRequest("un aviso para fideos")) as InterpretationResult.Incomplete
    assertEquals(setOf("seconds"), result.draft.steps.single().missing())
    assertEquals("Fideos", result.draft.steps.single().json().getString("label"))
    assertTrue(http.closed)
    assertEquals("private-key", http.last.header("x-goog-api-key"))
    assertFalse(http.last.bodyText().contains("private-key"))
  }
  @Test fun groqUsesBearerAuthAndAcceptsOnlyAnExplicitConfirmation() = runBlocking {
    for ((answer, expected) in listOf("""{"confirmed":true}""" to VerificationResult.Confirmed,
      """{"confirmed":false}""" to VerificationResult.Denied, """{"confirmed":"true"}""" to null, "SI" to null)) {
      val http = FakeHttp.json(200, JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
        .put("finish_reason", "stop").put("message", JSONObject().put("content", answer)))).toString())
      val verifier = GroqIntentVerifier({ "private-key" }, http)
      val result = verifier.confirm(InterpretationRequest("cortá Spotify"), "media_stop_spotify")
      if (expected != null) assertEquals(expected, result)
      else assertEquals(GeminiFailureKind.INVALID_RESPONSE, (result as VerificationResult.Failed).failure.kind)
      assertEquals("Bearer private-key", http.last.header("Authorization"))
      assertNull(http.last.header("x-goog-api-key"))
      assertFalse(http.last.bodyText().contains("private-key"))
      val request = JSONObject(http.last.bodyText())
      assertEquals("openai/gpt-oss-20b", request.getString("model"))
      assertEquals("low", request.getString("reasoning_effort"))
      assertEquals(192, request.getInt("max_completion_tokens"))
      assertFalse(request.getBoolean("include_reasoning"))
      assertFalse(request.has("reasoning_format"))
      val format = request.getJSONObject("response_format")
      assertEquals("json_schema", format.getString("type"))
      assertTrue(format.getJSONObject("json_schema").getBoolean("strict"))
      assertEquals("cortá Spotify", request.getJSONArray("messages").getJSONObject(1).getString("content"))
    }
    val missing = GroqIntentVerifier({ null }, FakeHttp { error("No network without credentials") })
      .confirm(InterpretationRequest("cortá Spotify"), "media_stop_spotify")
    assertEquals(HealthCode.CREDENTIAL_MISSING, (missing as VerificationResult.Failed).failure.healthCode())
  }

  @Test fun verificationDistinguishesQuotaRateLimitAndTransport() = runBlocking {
    val request = InterpretationRequest("dejalo solo con vibraciones")
    val cases = listOf(
      FakeHttp.json(429, """{"error":{"code":"insufficient_quota"}}""") to HealthCode.QUOTA,
      FakeHttp.json(429, "{}") to HealthCode.RATE_LIMIT,
      FakeHttp { throw java.io.IOException("offline") } to HealthCode.NETWORK,
      FakeHttp { throw java.net.ConnectException() } to HealthCode.CONNECT,
      FakeHttp { throw javax.net.ssl.SSLException("test") } to HealthCode.TLS,
      FakeHttp { throw java.net.ProtocolException() } to HealthCode.HTTP_RESPONSE,
      FakeHttp.json(200, """{"choices":[{"finish_reason":"length","message":{"content":""}}]}""") to HealthCode.GENERATION,
    )
    for ((http, expected) in cases) {
      val verified = GroqIntentVerifier({ "groq-key" }, http).confirm(request, "vibrate_on")
      assertEquals(expected, (verified as VerificationResult.Failed).failure.healthCode())
      assertEquals(1, http.exchanges.size)
    }
  }

  @Test fun groqCircuitHandlesConnectionTimeoutAndOneRecoveryProbe() = runBlocking {
    var now = 0L
    val circuits = GeminiTransport.ModelQuotas { now }
    suspend fun post(http: FakeHttp, timeout: Long = 1_000): String =
      GeminiTransport.post({ "key" }, "{}", "https://api.groq.com/openai/v1/chat/completions",
        http, timeout, GeminiTransport.Provider.GROQ, model = "model", circuits = circuits)

    val dns = FakeHttp { throw java.net.UnknownHostException("test") }
    assertEquals(HealthCode.DNS, (runCatching { post(dns) }.exceptionOrNull() as DecisionException).operationalCode)
    val stalled = FakeHttp { it.awaitCancel() }
    assertEquals(HealthCode.TIMEOUT, (runCatching { post(stalled, 150) }.exceptionOrNull() as DecisionException).operationalCode)
    val ok = FakeHttp.json(200, "{}")
    assertEquals(HealthCode.CIRCUIT_OPEN, (runCatching { post(ok) }.exceptionOrNull() as DecisionException).operationalCode)
    assertTrue(ok.exchanges.isEmpty())

    now = 30_000
    val probeHttp = FakeHttp { it.awaitCancel() }
    val probe = async { post(probeHttp, 5_000) }
    withTimeout(2_000) { while (probeHttp.exchanges.isEmpty()) delay(5) }
    assertEquals(HealthCode.CIRCUIT_OPEN, (runCatching { post(ok) }.exceptionOrNull() as DecisionException).operationalCode)
    probe.cancelAndJoin()
    assertEquals("{}", post(ok))
    assertEquals("{}", post(ok))
  }

  @Test fun anOldNeutralProbeCannotReleaseTheNextProbe() {
    var now = 0L
    val circuit = ProviderCircuit(1, 100, clock = { now })
    circuit.complete(checkNotNull(circuit.acquire()), ProviderCircuit.Outcome.Failure)
    now = 100
    val first = checkNotNull(circuit.acquire())
    circuit.complete(first, ProviderCircuit.Outcome.Neutral)
    val second = checkNotNull(circuit.acquire())
    assertTrue(second.probe)
    circuit.abandon(first)
    assertNull(circuit.acquire())
    circuit.complete(second, ProviderCircuit.Outcome.Success)
    assertFalse(checkNotNull(circuit.acquire()).probe)
  }

  @Test fun groqCircuitDistinguishesQuotaAuthModelAndServer() = runBlocking {
    var now = 0L
    val circuits = GeminiTransport.ModelQuotas { now }
    suspend fun post(http: FakeHttp, key: String = "key"): String =
      GeminiTransport.post({ key }, "{}", "https://api.groq.com/openai/v1/chat/completions",
        http, 1_000, GeminiTransport.Provider.GROQ, model = "model", circuits = circuits)
    suspend fun error(http: FakeHttp) = (runCatching { post(http) }.exceptionOrNull() as DecisionException).operationalCode

    val quota = FakeHttp { FakeHttp.Reply(429, "{}", headers = mapOf("Retry-After" to "2")) }
    val ok = FakeHttp.json(200, "{}")
    assertEquals(HealthCode.RATE_LIMIT, error(quota))
    now = 1_999
    assertEquals(HealthCode.CIRCUIT_OPEN, error(ok))
    now = 2_000
    assertEquals(HealthCode.MODEL, error(FakeHttp.json(400, """{"error":{"code":"model_decommissioned"}}""")))
    now += 60_000
    assertEquals(HealthCode.PROVIDER_DOWN, error(FakeHttp.json(500, "{}")))
    assertEquals(HealthCode.CIRCUIT_OPEN, error(ok))
    now += 30_000
    assertEquals(HealthCode.CREDENTIAL_REJECTED, error(FakeHttp.json(401, "{}")))
    assertEquals(HealthCode.CIRCUIT_OPEN, error(ok))
    assertEquals("{}", post(ok, "replacement"))
    assertEquals(1, ok.exchanges.size)
  }

  @Test fun manualAiProbeInterpretsTheFixedRequestWithFourCalls() = runBlocking {
    val proposal = """{"kind":"plan","steps":[{"id":"s1","command":{"type":"timer","seconds":600}}]}"""
    val probabilities = JSONObject()
    val choices = GeminiDecisionsClient.choices.keys
    choices.forEach { probabilities.put(it, if (it == "timer") .99 else .01 / (choices.size - 1)) }
    val decision = JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", "timer")
        .put("probabilities", probabilities).put("confidence", .99))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", .99).put("confidence", .99)))
    val gemini = FakeHttp { exchange ->
      FakeHttp.Reply(200, if (exchange.path.endsWith("/decisions")) decision.toString() else response(proposal))
    }
    val groq = FakeHttp { exchange ->
      val type = JSONObject(exchange.bodyText()).getJSONObject("response_format").getString("type")
      val content = if (type == "json_schema") """{"confirmed":true}""" else proposal
      FakeHttp.Reply(200, JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
        .put("finish_reason", "stop").put("message", JSONObject().put("content", content)))).toString())
    }
    val report = AiHealthProbe.run({ "gemini-private" }, { "groq-private" }, gemini, groq)
    assertEquals(2, gemini.exchanges.size)
    assertEquals(2, groq.exchanges.size)
    assertEquals(1, gemini.exchanges.count { it.path.endsWith("/decisions") })
    assertEquals(4, report.lines().count { HealthCode.VERIFIED.detail in it && " ms " in it })
    assertFalse(report.contains("-private"))
  }

  @Test fun aDecision1FallbackIsNotReportedAsAWorkingDecision2() = runBlocking {
    val probabilities = JSONObject()
    val choices = GeminiDecisionsClient.choices.keys
    choices.forEach { probabilities.put(it, if (it == "timer") 1.0 else 0.0) }
    val decision = JSONObject().put("answers", JSONObject()
      .put("action", JSONObject().put("type", "choice").put("choice", "timer").put("probabilities", probabilities).put("confidence", 1.0))
      .put("unconditional", JSONObject().put("type", "noul").put("noul", 1.0).put("confidence", 1.0)))
    val gemini = FakeHttp { exchange ->
      when {
        !exchange.path.endsWith("/decisions") -> FakeHttp.Reply(500, "{}")
        JSONObject(exchange.bodyText()).getString("model") == DecisionsModels.PRIMARY -> FakeHttp.Reply(404,
          """{"error":{"code":404,"message":"models/gemini-decision-2 is not found for API version v1beta.","status":"NOT_FOUND"}}""")
        else -> FakeHttp.Reply(200, decision.toString())
      }
    }
    val report = AiHealthProbe.run({ "gemini-fallback-private" }, { null }, gemini, FakeHttp { error("No Groq key") })
    val line = report.lines().first { it.startsWith("Gemini Decisions") }
    assertTrue(line, line.contains("configurado gemini-decision-2") && line.contains(HealthCode.MODEL.detail))
    assertTrue(line, line.contains("Respondió gemini-decision-1") && line.contains("Decision 2 rechazado por Google"))
    assertFalse(line, line.contains(HealthCode.VERIFIED.detail))
    // Rolled back by hand, Decision 1 answering is the configured model: a passed check.
    val rolledBack = AiHealthProbe.run({ "gemini-rollback-private" }, { null }, gemini, FakeHttp { error("No Groq key") },
      decisionsMode = { DecisionsModelMode.DECISION_1 })
    val rollbackLine = rolledBack.lines().first { it.startsWith("Gemini Decisions") }
    assertTrue(rollbackLine, rollbackLine.contains(HealthCode.VERIFIED.detail) && rollbackLine.contains("configurado gemini-decision-1"))
    assertFalse(report.contains("-private") || rolledBack.contains("-private"))
  }

  @Test fun independentGroqInterpretsTypedJsonWithTheExistingDraftValidation() = runBlocking {
    fun completion(payload: String) = JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
      .put("finish_reason", "stop").put("message", JSONObject().put("content", payload)))).toString()
    val cases = listOf(
      """{"kind":"plan","steps":[{"id":"s1","command":{"type":"timer","seconds":600}}]}""" to InterpretationResult.Plan::class.java,
      """{"kind":"draft","steps":[{"id":"s1","command":{"type":"timer","label":"Fideos"}}]}""" to InterpretationResult.Incomplete::class.java,
      """{"kind":"unsupported","steps":[]}""" to InterpretationResult.Rejected::class.java,
      """{"kind":"instinct","steps":[]}""" to InterpretationResult.External::class.java,
      """{"kind":"draft","steps":[{"id":"s1","command":{"type":"timer","seconds":600}}]}""" to null,
      """{"kind":"plan","steps":[{"id":"s1","command":{"type":"shell","command":"anything"}}]}""" to null
    )
    for ((payload, expected) in cases) {
      val http = FakeHttp.json(200, completion(payload))
      val client = GroqIntentVerifier({ "groq-key" }, http)
      val result = try { client.interpret(InterpretationRequest("un aviso para fideos")) }
      catch (error: DecisionException) {
        assertEquals(GeminiFailureKind.INVALID_RESPONSE, error.kind)
        null
      }
      assertEquals(expected, result?.javaClass)
      val body = JSONObject(http.last.bodyText())
      assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
      assertEquals("openai/gpt-oss-20b", body.getString("model"))
      assertEquals("Bearer groq-key", http.last.header("Authorization"))
      assertNull(http.last.header("x-goog-api-key"))
      assertTrue(http.closed)
    }
  }

  /** 1.83.0: a fallback provider names a destination only as a suggestion to confirm, never one to deliver. */
  @Test fun fallbackDestinationKindsAreSuggestionsOnly() = runBlocking {
    fun completion(payload: String) = JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
      .put("finish_reason", "stop").put("message", JSONObject().put("content", payload)))).toString()
    val fallback = { destination: Destination ->
      InterpretationResult.External(destination, DeliveryMode.CONFIRM, DestinationBasis.FALLBACK, reason = ExternalReason.FALLBACK)
    }
    for ((kind, expected) in listOf(
      "general_query" to fallback(Destination.CHATGPT),
      "instinct" to fallback(Destination.CHATGPT),
      "delegated_task" to fallback(Destination.DOT),
      "ambiguous" to InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS),
    )) {
      val client = GroqIntentVerifier({ "groq-key" }, FakeHttp.json(200, completion("""{"kind":"$kind","steps":[]}""")))
      assertEquals(kind, expected, client.interpret(InterpretationRequest("algo para consultar")))
    }
  }

  @Test fun decisionsHttpErrorsAndBadJsonCallOnlyGroqForTheBackup() = runBlocking {
    for (status in listOf(400, 429, 500, 502, 503, 504, 404, 200)) {
      val google = FakeHttp.json(status, "invalid-provider-response")
      val router = HybridPhoneRouter({ true }, GeminiDecisionsClient({ "gemini-key" }, google))
      var groqCalls = 0
      val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
        fallback = StructuredCommandExtractor { groqCalls++; listOf(PhoneCommand.Timer(600)) })
      val proposal = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      assertEquals(status.toString(), listOf(PhoneCommand.Timer(600)), (proposal as InterpretationResult.Plan).commands)
      assertTrue(proposal.fallback)
      assertEquals(1, groqCalls)
      assertEquals("Decisions is sent once, never retried", 1, google.exchanges.size)
    }
  }

  @Test fun bothClientsClassifyHttpFailuresWithoutProviderBodyLeakage() = runBlocking {
    for ((status, kind) in listOf(401 to GeminiFailureKind.AUTH, 403 to GeminiFailureKind.AUTH,
      429 to GeminiFailureKind.QUOTA, 404 to GeminiFailureKind.UNAVAILABLE, 405 to GeminiFailureKind.UNAVAILABLE,
      501 to GeminiFailureKind.UNAVAILABLE, 500 to GeminiFailureKind.SERVER, 503 to GeminiFailureKind.SERVER,
      408 to GeminiFailureKind.TIMEOUT, 422 to GeminiFailureKind.INVALID_REQUEST, 302 to GeminiFailureKind.INVALID_RESPONSE)) {
      for (structured in listOf(false, true)) {
        val http = FakeHttp.json(status, "private-key secret-provider-body")
        try {
          if (structured) StructuredCommandClient({ "private-key" }, http).interpret(InterpretationRequest("pedido"))
          else GeminiDecisionsClient({ "private-key" }, http).classify("pedido")
          fail("Expected HTTP rejection")
        } catch (error: DecisionException) {
          assertEquals("$status", kind, error.kind)
          assertFalse(error.message.orEmpty().contains("private-key"))
          assertFalse(error.message.orEmpty().contains("secret-provider-body"))
          assertTrue(http.closed)
          // Only a missing extraction model moves to the documented fallback model; nothing else is resent.
          val expected = if (structured && status == 404) 2 else 1
          assertEquals("No automatic retry after $status", expected, http.exchanges.size)
          assertEquals(expected, http.exchanges.map { it.path }.distinct().size)
        }
      }
    }
  }
  @Test fun malformedOversizeAndTransportErrorsAreSanitized() = runBlocking {
    for (body in listOf("not-json", "x".repeat(65537))) {
      val http = FakeHttp.json(200, body)
      try { StructuredCommandClient({ "key" }, http).extract("pedido"); fail() }
      catch (error: DecisionException) { assertEquals(GeminiFailureKind.INVALID_RESPONSE, error.kind); assertTrue(http.closed) }
    }
    try { StructuredCommandClient({ "key" }, FakeHttp { throw IOException("private-key") }).extract("pedido"); fail() }
    catch (error: DecisionException) { assertEquals(GeminiFailureKind.NETWORK, error.kind); assertFalse(error.message.orEmpty().contains("private-key")) }
  }
  @Test fun cancellationCancelsStructuredRequestsAndDropsLateResponses() = runBlocking {
    val entered = java.util.concurrent.CountDownLatch(1)
    val http = FakeHttp { entered.countDown(); it.awaitCancel() }
    val job = async(Dispatchers.Default) { StructuredCommandClient({ "key" }, http).extract("pedido") }
    assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS)); job.cancelAndJoin()
    assertTrue(job.isCancelled); assertTrue(http.last.isCanceled)
    assertEquals(1, http.exchanges.size)
  }

  @Test fun cancellationIsNeverAProviderFailureAndNeverTriesGroq() = runBlocking {
    val entered = java.util.concurrent.CountDownLatch(1)
    val gemini = FakeHttp { entered.countDown(); it.awaitCancel() }
    var groqCalls = 0
    val router = HybridPhoneRouter({ true }, GeminiDecisionsClient({ "key" }, gemini))
    val coordinator = GeminiCoordinator(router, StructuredCommandClient({ "key" }, gemini),
      fallback = StructuredCommandExtractor { groqCalls++; listOf(PhoneCommand.Timer(600)) })
    val outcome = async(Dispatchers.Default) {
      runCatching { coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct) }
    }
    assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
    outcome.cancel()
    outcome.join()
    assertTrue(outcome.isCancelled)
    assertTrue(gemini.exchanges.all { it.isCanceled })
    // The speculative Groq request may have started before the cancellation, never after it.
    val started = groqCalls
    delay(200)
    assertEquals(started, groqCalls)
  }
}
