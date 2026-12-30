package com.example.phone

import com.example.ai.AiCallPurpose
import com.example.ai.AiProvider
import com.example.ai.AiRequestCalls
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 1.114.0: Groq asked while Gemini is slow. Virtual time and scripted readers: who is asked, when, and whose answer stands. */
class ParallelReadingTest {
  private var saved: Map<LocalCounters.Key, Long> = emptyMap()
  @Before fun counters() { saved = LocalCounters.drain() }
  @After fun restore() { LocalCounters.drain(); LocalCounters.restore(saved) }

  private fun now(): Calendar = Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply { clear(); set(2026, 11, 16, 10, 0) }

  /** One provider: answers [answer] after [millis], and says in the request's ledger what became of its call, as the transport does. */
  private class Reader(private val scope: TestScope, val provider: AiProvider, val millis: Long, val answer: () -> ModelReading) : RequestReader {
    var calls = 0
    var startedAt = -1L
    var cancelledAt = -1L
    override fun ready() = true
    override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(provider, "m") { _ ->
      calls++
      startedAt = scope.testScheduler.currentTime
      val stage = currentCoroutineContext()[AiCallPurpose]
      val ledger = AiRequestCalls.current()
      fun ended(outcome: AiRequestCalls.Outcome) = ledger?.record(AiRequestCalls.Call(stage?.function, provider, "m", 1, 0, outcome, stage = stage))
      try {
        if (millis == NEVER) awaitCancellation() else delay(millis)
      } catch (cancelled: CancellationException) {
        cancelledAt = scope.testScheduler.currentTime
        ended(AiRequestCalls.Outcome.CANCELLED)
        throw cancelled
      }
      try { answer().also { ended(AiRequestCalls.Outcome.RECEIVED) } }
      catch (error: DecisionException) { ended(AiRequestCalls.Outcome.FAILED); throw error }
    })
  }

  private fun plan(command: String): () -> ModelReading = {
    RequestContract.parse(JSONObject().put("kind", "plan").put("unrepresented", JSONArray())
      .put("steps", JSONArray().put(JSONObject().put("id", "s1").put("command", JSONObject(command)))))
  }
  private val torch = plan("""{"type":"torch","enabled":true}""")
  private val louder = plan("""{"type":"volume","operation":"UP"}""")
  private fun says(kind: String): () -> ModelReading = { RequestContract.parse(JSONObject().put("kind", kind)) }
  private fun fails(kind: GeminiFailureKind, code: HealthCode? = null): () -> ModelReading =
    { throw if (code == null) DecisionException("falla", kind) else DecisionException("falla", kind, code) }

  private class Run(val outcome: ModelFirstStage.Outcome, val at: Long, val ledger: List<AiRequestCalls.Call>, val by: AiStage?)

  private fun stage(vararg readers: Reader, breaker: DecisionsCircuitBreaker = DecisionsCircuitBreaker()): ModelFirstStage {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions") })
    val local = LocalInterpretationStage(router, null, null, { null }, { null }, { null }, { _, _ -> false })
    return ModelFirstStage(local, readers.toList(), breaker)
  }

  private suspend fun TestScope.read(stage: ModelFirstStage, text: String = "necesito luz acá"): Run {
    val from = testScheduler.currentTime
    val calls = AiRequestCalls()
    val timings = InterpretationTimings()
    val outcome = withContext(calls + timings) { stage.interpret(InterpretationRequest(text, now = now()), PhoneRoute.Instinct) {} }
    return Run(outcome, testScheduler.currentTime - from, calls.calls(), AiStage.of(timings.resolving()))
  }

  private fun TestScope.gemini(millis: Long, answer: () -> ModelReading) = Reader(this, AiProvider.GEMINI, millis, answer)
  private fun TestScope.groq(millis: Long, answer: () -> ModelReading) = Reader(this, AiProvider.GROQ, millis, answer)
  private fun command(run: Run) = (run.outcome.result as InterpretationResult.Direct).command
  private fun outcomes(run: Run) = run.ledger.associate { it.provider to it.outcome }
  private fun asked() = LocalCounters.peek()[LocalCounters.Key.AI_PARALLEL_ASKED] ?: 0L
  private fun won() = LocalCounters.peek()[LocalCounters.Key.AI_PARALLEL_WON] ?: 0L

  @Test fun aFastGeminiIsTheOnlyOneAsked() = runTest {
    val groq = groq(10, louder)
    val run = read(stage(gemini(1_400, torch), groq))
    assertTrue(command(run) is PhoneCommand.Torch)
    assertEquals(0 to 1, groq.calls to run.outcome.calls)
    assertEquals(1_400L, run.at)
    assertEquals(0L to 0L, asked() to won())
  }

  @Test fun aSlowGeminiLosesToGroqAndItsCallIsCancelled() = runTest {
    val gemini = gemini(3_000, louder); val groq = groq(500, torch)
    val breaker = DecisionsCircuitBreaker()
    val stage = stage(gemini, groq, breaker = breaker)
    repeat(4) {
      val run = read(stage)
      assertTrue(command(run) is PhoneCommand.Torch)
      assertEquals(2 to 2_000L, run.outcome.calls to run.at)
      assertEquals(AiStage.GROQ, run.by)
      assertEquals(mapOf(AiProvider.GEMINI to AiRequestCalls.Outcome.CANCELLED, AiProvider.GROQ to AiRequestCalls.Outcome.USED), outcomes(run))
    }
    // Losing the race four times is not a failure of Gemini.
    assertTrue(!breaker.degraded())
    assertEquals(4 to 4, gemini.calls to groq.calls)
    assertEquals(4L to 4L, asked() to won())
  }

  @Test fun geminiMayStillWinAfterGroqWasAsked() = runTest {
    val groq = groq(2_000, louder)
    val run = read(stage(gemini(2_000, torch), groq))
    assertTrue(command(run) is PhoneCommand.Torch)
    assertEquals(2 to 2_000L, run.outcome.calls to run.at)
    assertEquals(AiStage.EXTRACTION, run.by)
    assertEquals(1_500L to 2_000L, groq.startedAt to groq.cancelledAt)
    assertEquals(mapOf(AiProvider.GEMINI to AiRequestCalls.Outcome.USED, AiProvider.GROQ to AiRequestCalls.Outcome.CANCELLED), outcomes(run))
    assertEquals(1L to 0L, asked() to won())
  }

  @Test fun whatGroqCannotDecideAloneWaitsForGemini() = runTest {
    val question = "qué festivales cierran en enero"
    // A destination, «no se puede» and a reading the code refuses: Gemini's answer stands, and leaves without asking.
    for (first in listOf(says("delegated_task"), says("unsupported"), plan("""{"type":"message","contact":"Pedro","content":"hola"}"""))) {
      val run = read(stage(gemini(3_500, says("general_query")), groq(200, first)), question)
      val external = run.outcome.result as InterpretationResult.External
      assertEquals(DeliveryMode.AUTO to 3_500L, external.mode to run.at)
      assertEquals(AiRequestCalls.Outcome.CANCELLED, outcomes(run)[AiProvider.GROQ])
    }
    assertEquals(0L, won())
    // Without an answer of Gemini in its 4 s, Groq's stands as a backup's: it asks.
    val run = read(stage(gemini(NEVER, torch), groq(200, says("general_query"))), question)
    val external = run.outcome.result as InterpretationResult.External
    assertEquals(DeliveryMode.CONFIRM to DestinationBasis.FALLBACK, external.mode to external.basis)
    assertEquals(4_000L, run.at)
    assertEquals(1L, won())
  }

  @Test fun whenGroqFailsGeminiHasItsEightSeconds() = runTest {
    val late = read(stage(gemini(7_000, torch), groq(300, fails(GeminiFailureKind.SERVER))))
    assertTrue(command(late) is PhoneCommand.Torch)
    assertEquals(7_000L to 2, late.at to late.outcome.calls)
    val none = read(stage(gemini(NEVER, torch), groq(300, fails(GeminiFailureKind.SERVER))))
    assertNull(none.outcome.result)
    assertEquals(8_000L to 2, none.at to none.outcome.calls)
  }

  @Test fun whenGeminiFailsTheOneAlreadyAskedAnswers() = runTest {
    val groq = groq(1_500, torch)
    val run = read(stage(gemini(2_000, fails(GeminiFailureKind.SERVER)), groq))
    assertTrue(command(run) is PhoneCommand.Torch)
    assertEquals(listOf(1L, 3_000L, 2L), listOf(groq.calls.toLong(), run.at, run.outcome.calls.toLong()))
    // A failure before the threshold asks at once, as always, and is no parallel call.
    LocalCounters.drain()
    val early = read(stage(gemini(200, fails(GeminiFailureKind.SERVER)), groq(100, torch)))
    assertEquals(300L to 0L, early.at to asked())
  }

  @Test fun bothFailing() = runTest {
    val gemini = gemini(1_800, fails(GeminiFailureKind.SERVER)); val groq = groq(1_000, fails(GeminiFailureKind.QUOTA))
    val run = read(stage(gemini, groq))
    assertNull(run.outcome.result)
    assertEquals(GeminiFailureKind.QUOTA, run.outcome.failure!!.kind)
    assertEquals(listOf(1, 1, 2), listOf(gemini.calls, groq.calls, run.outcome.calls))
  }

  @Test fun aRefusalNobodyElseMayAnswerCancelsGroq() = runTest {
    val groq = groq(3_000, torch)
    val run = read(stage(gemini(2_000, fails(GeminiFailureKind.INVALID_REQUEST, HealthCode.SAFETY_BLOCK)), groq))
    assertNull(run.outcome.result)
    assertEquals(HealthCode.SAFETY_BLOCK.name, run.outcome.failure!!.operationalCode)
    assertEquals(2_000L to 2_000L, run.at to groq.cancelledAt)
  }

  @Test fun cancellingTheRequestCancelsBothAndNothingComesLate() = runTest {
    val gemini = gemini(3_000, torch); val groq = groq(3_000, torch)
    var result: ModelFirstStage.Outcome? = null
    val stage = stage(gemini, groq)
    val job = launch { result = stage.interpret(InterpretationRequest("necesito luz acá", now = now()), PhoneRoute.Instinct) {} }
    delay(2_000)
    job.cancel(); job.join()
    delay(20_000)
    assertNull(result)
    assertEquals(2_000L to 2_000L, gemini.cancelledAt to groq.cancelledAt)
  }

  @Test fun aRealExpiryOfGeminiCountsAndOpensItsCircuit() = runTest {
    val gemini = gemini(NEVER, torch); val groq = groq(200, says("general_query"))
    val stage = stage(gemini, groq)
    repeat(2) { read(stage, "qué festivales cierran en enero") }
    val open = read(stage, "qué festivales cierran en enero")
    assertEquals(listOf(2, 3, 1), listOf(gemini.calls, groq.calls, open.outcome.calls))
    assertEquals(200L, open.at)
    assertEquals(2L, asked())
  }

  @Test fun theCallThatTriesGeminiAgainIsNotRaced() = runTest {
    var clock = 0L
    val breaker = DecisionsCircuitBreaker(clock = { clock })
    repeat(2) { breaker.record(GeminiFailureKind.TIMEOUT) }
    clock = 31_000
    val groq = groq(100, louder)
    val run = read(stage(gemini(3_000, torch), groq, breaker = breaker))
    assertTrue(command(run) is PhoneCommand.Torch)
    assertEquals(0 to 3_000L, groq.calls to run.at)
    assertTrue(!breaker.degraded())
  }

  @Test fun aSingleProviderHasItsWholeTime() = runTest {
    val run = read(stage(gemini(7_000, torch)))
    assertTrue(command(run) is PhoneCommand.Torch)
    assertEquals(7_000L to 1, run.at to run.outcome.calls)
    assertEquals(0L, asked())
  }

  /** The real transport under a patience: its end is a timeout the provider's call reports itself, not a cancellation. */
  @Test fun theTransportKnowsItsTimeEnded() = runBlocking {
    val http = FakeHttp { it.awaitCancel() }
    val calls = AiRequestCalls()
    val error = withContext(calls) {
      runCatching {
        providerStage(5_000, ProviderPatience(300, 5_000)) { GeminiTransport.post({ "clave" }, "{}", "https://example.com/m", http, 5_000) }
      }.exceptionOrNull()
    }
    assertEquals(GeminiFailureKind.TIMEOUT, (error as DecisionException).kind)
    assertEquals(AiRequestCalls.Outcome.FAILED, calls.calls().single().outcome)
  }

  private companion object { const val NEVER = -1L }

  /** 1.114.1: the card and the error say why Gemini did not decide. */
  @Test fun theReasonGeminiDidNotAnswerIsSaid() = runTest {
    suspend fun read(stage: ModelFirstStage) = stage.interpret(InterpretationRequest("necesito luz acá", now = now()), PhoneRoute.Instinct) {}
    val quota = Reader(this, AiProvider.GEMINI, 10, fails(GeminiFailureKind.QUOTA))
    val stage = stage(quota, Reader(this, AiProvider.GROQ, 10, says(ExternalChoices.GENERAL_QUERY)))
    assertEquals("Gemini alcanzó su cuota", (read(stage).result as InterpretationResult.External).mainFailure)
    // The quota suspends Gemini: the next request says it was not asked, and why.
    assertEquals("Gemini está en pausa (Gemini alcanzó su cuota)", (read(stage).result as InterpretationResult.External).mainFailure)
    assertEquals(1, quota.calls)
    val both = read(stage(Reader(this, AiProvider.GEMINI, 10, fails(GeminiFailureKind.NETWORK)), Reader(this, AiProvider.GROQ, 10, fails(GeminiFailureKind.TIMEOUT))))
    assertEquals("falla Antes, Gemini no se pudo conectar.", both.failure!!.message)
  }
}
