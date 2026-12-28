package com.example.ai

import com.example.phone.DecisionException
import com.example.phone.FakeHttp
import com.example.phone.GeminiFailureKind
import com.example.phone.HealthCode
import com.example.phone.ProviderCircuit
import com.example.phone.ProviderHttp
import com.example.speech.DictationRewriter
import com.example.speech.TranscriptionFallbackPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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

/** The shared recovery policy, budgets and circuit table (docs/MODELOS-IA.md, «Respaldo y plazos»). JVM only. */
class AiRecoveryTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  @Test fun everyProviderErrorHasOneCategory() {
    assertEquals(AiFailure.AUTH, AiFailure.of(GeminiFailureKind.AUTH))
    assertEquals(AiFailure.QUOTA, AiFailure.of(GeminiFailureKind.QUOTA))
    assertEquals(AiFailure.CONNECTION, AiFailure.of(GeminiFailureKind.NETWORK))
    assertEquals(AiFailure.TIMEOUT, AiFailure.of(GeminiFailureKind.TIMEOUT))
    assertEquals(AiFailure.MODEL_MISSING, AiFailure.of(GeminiFailureKind.UNAVAILABLE, HealthCode.MODEL))
    assertEquals(AiFailure.INVALID_FORMAT, AiFailure.of(GeminiFailureKind.INVALID_RESPONSE))
    assertEquals(AiFailure.INTERRUPTED, AiFailure.of(GeminiFailureKind.INVALID_RESPONSE, HealthCode.GENERATION))
    assertEquals(AiFailure.SEMANTIC_REJECTION, AiFailure.of(GeminiFailureKind.INVALID_RESPONSE, HealthCode.SEMANTIC_REJECTION))
    assertEquals(AiFailure.REQUEST_REJECTED, AiFailure.of(GeminiFailureKind.INVALID_REQUEST, HealthCode.HTTP_REQUEST_REJECTED))
    assertEquals(AiFailure.INVALID_INPUT, AiFailure.of(GeminiFailureKind.INVALID_REQUEST))
    assertEquals(AiFailure.DISABLED, AiFailure.of(GeminiFailureKind.UNAVAILABLE, HealthCode.DISABLED))
    assertEquals(AiFailure.BUDGET_EXHAUSTED, AiFailure.of(GeminiFailureKind.TIMEOUT, HealthCode.BUDGET_EXHAUSTED))
    assertEquals(AiFailure.CANCELLED, AiFailure.of(CancellationException()))
    assertEquals(AiFailure.INVALID_FORMAT, AiFailure.of(IllegalStateException()))
    for (kind in ProviderHttp.FailureKind.entries) AiFailure.of(kind)
  }

  @Test fun theSameProviderIsAskedAgainOnlyForAModelItRejected() {
    for (failure in AiFailure.entries) {
      assertEquals(failure.name, failure == AiFailure.MODEL_MISSING,
        AiRecoveryPolicy.allowsNext(failure, AiProvider.GEMINI, AiProvider.GEMINI))
    }
    // A key, a quota, the host, the time or a 5xx is shared by every model of the provider: no repeated call.
    for (shared in listOf(AiFailure.AUTH, AiFailure.QUOTA, AiFailure.CONNECTION, AiFailure.TIMEOUT, AiFailure.SERVER))
      assertTrue(AiRecoveryPolicy.sharedByProvider(shared))
    assertFalse(AiRecoveryPolicy.sharedByProvider(AiFailure.MODEL_MISSING))
  }

  @Test fun anotherProviderAnswersTechnicalFailuresOnly() {
    val never = setOf(AiFailure.CANCELLED, AiFailure.SEMANTIC_REJECTION, AiFailure.SAFETY_BLOCK, AiFailure.INVALID_INPUT,
      AiFailure.BUDGET_EXHAUSTED)
    for (failure in AiFailure.entries) {
      assertEquals(failure.name, failure !in never, AiRecoveryPolicy.allowsNext(failure, AiProvider.GEMINI, AiProvider.GROQ))
      // The phone would not fix a request the provider rejected as such.
      assertEquals(failure.name, failure !in never && failure != AiFailure.REQUEST_REJECTED,
        AiRecoveryPolicy.allowsNext(failure, AiProvider.GROQ, AiProvider.PHONE))
    }
  }

  @Test fun eachCategorySaysWhatRemains() {
    assertEquals(AiDisposition.WAIT, AiRecoveryPolicy.disposition(AiFailure.QUOTA))
    assertEquals(AiDisposition.WAIT, AiRecoveryPolicy.disposition(AiFailure.CIRCUIT_OPEN))
    assertEquals(AiDisposition.CLARIFY, AiRecoveryPolicy.disposition(AiFailure.SEMANTIC_REJECTION))
    assertEquals(AiDisposition.CLARIFY, AiRecoveryPolicy.disposition(AiFailure.INVALID_INPUT))
    for (failure in listOf(AiFailure.AUTH, AiFailure.CONNECTION, AiFailure.TIMEOUT, AiFailure.MODEL_MISSING,
        AiFailure.INVALID_FORMAT, AiFailure.INTERRUPTED, AiFailure.SERVER))
      assertEquals(AiDisposition.RETAIN, AiRecoveryPolicy.disposition(failure))
  }

  /** The transcription policy, now read from the shared table, decides exactly as before. */
  @Test fun transcriptionKeepsItsEligibility() {
    fun error(kind: ProviderHttp.FailureKind) = com.example.speech.TranscriptionException("x", false, HealthCode.RESPONSE, kind)
    for (kind in ProviderHttp.FailureKind.entries) {
      val local = kind != ProviderHttp.FailureKind.INVALID_REQUEST && kind != ProviderHttp.FailureKind.CANCELLED
      assertEquals(kind.name, local, TranscriptionFallbackPolicy.eligible(error(kind)))
      assertEquals(kind.name, kind != ProviderHttp.FailureKind.CANCELLED, TranscriptionFallbackPolicy.eligibleForNextRemote(error(kind)))
    }
    assertFalse(TranscriptionFallbackPolicy.eligible(CancellationException()))
    assertTrue(TranscriptionFallbackPolicy.eligible(IllegalStateException()))
  }

  @Test fun circuitTableKeepsEachServicesRules() {
    val decisions = AiCircuitPolicy.Service.DECISIONS
    assertEquals(ProviderCircuit.Outcome.Success, AiCircuitPolicy.outcome(decisions, AiFailure.AUTH))
    assertEquals(ProviderCircuit.Outcome.Failure, AiCircuitPolicy.outcome(decisions, AiFailure.TIMEOUT))
    assertEquals(ProviderCircuit.Outcome.Neutral, AiCircuitPolicy.outcome(decisions, AiFailure.BUDGET_EXHAUSTED))
    assertEquals(ProviderCircuit.Outcome.Open(5_000), AiCircuitPolicy.outcome(decisions, AiFailure.QUOTA, 5_000))
    val groq = AiCircuitPolicy.Service.GROQ_CHAT
    assertEquals(ProviderCircuit.Outcome.Open(AiCircuitPolicy.GROQ_AUTH_MILLIS), AiCircuitPolicy.outcome(groq, AiFailure.AUTH))
    assertEquals(ProviderCircuit.Outcome.Open(9_000), AiCircuitPolicy.outcome(groq, AiFailure.SERVER, 9_000))
    assertEquals(ProviderCircuit.Outcome.Neutral, AiCircuitPolicy.outcome(groq, AiFailure.REQUEST_REJECTED))
    assertEquals(ProviderCircuit.Outcome.Neutral, AiCircuitPolicy.outcome(AiCircuitPolicy.Service.GEMINI_CHAT, AiFailure.AUTH))
    assertEquals(ProviderCircuit.Outcome.Open(ProviderCircuit.UNTIL_RESET),
      AiCircuitPolicy.outcome(AiCircuitPolicy.Service.TRANSCRIPTION, AiFailure.AUTH))
  }

  @Test fun budgetsDependOnTheKindOfRequest() {
    assertEquals(AiBudgets.COMMAND_MILLIS, AiBudgets.command { 0 }.totalMillis)
    assertTrue(AiBudgets.rewrite(20_000) { 0 }.totalMillis > AiBudgets.rewrite(100) { 0 }.totalMillis)
    assertEquals(AiBudgets.REWRITE_MAX_MILLIS, AiBudgets.rewrite(1_000_000) { 0 }.totalMillis)
    assertTrue(AiBudgets.context(image = true) { 0 }.totalMillis > AiBudgets.context(image = false) { 0 }.totalMillis)
    // A long recording keeps transcription's own, longer chain budget.
    assertTrue(AiBudgets.transcription(8_000L * 120, 2, true) { 0 }.totalMillis > AiBudgets.COMMAND_MILLIS)
  }

  @Test fun aFallbackUsesWhatIsLeftNeverANewWindow() {
    var now = 0L
    val deadline = AiDeadline(AiBudgets.Kind.COMMAND, 10_000) { now }
    // With a successor, the first model may use 60 % of the budget.
    assertEquals(6_000, deadline.attempt(successors = 1))
    now = 6_000
    // The fallback has the 4 s left, even if its own cap is longer.
    assertEquals(4_000, deadline.attempt(capMillis = 8_000))
    now = 9_700
    try { deadline.attempt(); fail("No attempt with less than the minimum left") } catch (_: AiBudgetExhausted) {}
  }

  @Test fun aSpentBudgetSendsNothing() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(200, "{}") }
    val spent = AiDeadline(AiBudgets.Kind.COMMAND, 100) { 0 }
    val error = runCatching {
      kotlinx.coroutines.withContext(spent) {
        com.example.phone.StructuredCommandClient({ "key" }, http).interpret(com.example.phone.InterpretationRequest("pedido"))
      }
    }.exceptionOrNull() as DecisionException
    assertEquals(AiFailure.BUDGET_EXHAUSTED, AiFailure.of(error))
    assertTrue(http.exchanges.isEmpty())
  }

  @Test fun theRewriteDoesNotRepeatACauseBothModelsShare() = runBlocking {
    // Personalizado: Helium then 3.5 Flash-Lite, both Gemini. A rejected key would fail the second too.
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.REWRITE,
      AiFunctionChoice(AiModelCatalog.HELIUM.id, AiModelCatalog.FLASH_LITE_35.id, true, AiReasoning.LOW)))
    val http = FakeHttp { FakeHttp.Reply(403, "") }
    val outcome = DictationRewriter({ "key" }, { null }, http, null).rewrite("hola eh", "sacale las muletillas")
    assertTrue(outcome is DictationRewriter.Outcome.Failed)
    assertEquals(1, http.exchanges.size)
  }

  @Test fun theRewriteAsksTheSiblingWhenGoogleRejectsTheModel() = runBlocking {
    AiModelCenter.publish(AiModelConfig().withChoice(AiFunction.REWRITE,
      AiFunctionChoice(AiModelCatalog.HELIUM.id, AiModelCatalog.FLASH_LITE_35.id, true, AiReasoning.LOW)))
    val http = FakeHttp { exchange ->
      if (exchange.path.contains("helium")) FakeHttp.Reply(404, "") else FakeHttp.Reply(200, gemini("hola"))
    }
    val outcome = DictationRewriter({ "key" }, { null }, http, null).rewrite("hola eh", "sacale las muletillas")
    assertEquals("hola", (outcome as DictationRewriter.Outcome.Done).text)
    assertEquals(2, http.exchanges.size)
  }

  @Test fun theCenterDescribesWhenEachFallbackIsAsked() {
    val auto = AiModelConfig()
    assertTrue(AiRecoveryPolicy.describe(AiModelPlanner.plan(AiFunction.EXTRACTION, auto))!!.contains("rechaza el modelo"))
    assertTrue(AiRecoveryPolicy.describe(AiModelPlanner.plan(AiFunction.REWRITE, auto))!!.contains("Groq"))
    assertNull(AiRecoveryPolicy.describe(AiModelPlanner.plan(AiFunction.VERIFICATION, auto)))
  }

  private fun gemini(text: String) = JSONObject().put("candidates", JSONArray().put(JSONObject().put("finishReason", "STOP")
    .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))))).toString()
}
