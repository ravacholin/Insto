package com.example.ai

import com.example.phone.FakeHttp
import com.example.phone.InterpretationRequest
import com.example.phone.StructuredCommandClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiCallLedgerTest {
  @Before fun setUp() = AiCallLedger.resetForTest()
  @After fun tearDown() = AiCallLedger.resetForTest()

  private fun ok() = FakeHttp.Reply(200, JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("finishReason", "STOP").put("content", JSONObject().put("parts", JSONArray()
      .put(JSONObject().put("text", """{"kind":"instinct","steps":[]}""")))))).toString())

  @Test fun eachCallKeepsFunctionModelProviderAndOutcomeButNoText() = runBlocking {
    val http = FakeHttp { ok() }
    AiCallLedger.request {
      forAiFunction(AiFunction.EXTRACTION) { StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("llamá a mi hermana")) }
    }
    val call = AiCallLedger.recent().single().calls.single()
    assertEquals(AiFunction.EXTRACTION, call.function)
    assertEquals(AiProvider.GEMINI, call.provider)
    assertTrue(call.model.isNotBlank())
    assertEquals(AiRequestCalls.Outcome.USED, call.outcome)
    assertFalse(AiCallLedger.summary().contains("hermana"))
    assertFalse(call.toString().contains("hermana"))
  }

  @Test fun aFailedCallIsNotCountedAsUseful() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(500, "") }
    AiCallLedger.request { runCatching { StructuredCommandClient({ "key" }, http).extract("pedido") } }
    assertTrue(AiCallLedger.recent().single().calls.all { it.outcome == AiRequestCalls.Outcome.FAILED })
  }

  @Test fun aCallAbandonedWhileWaitingIsCancelledNotFailed() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val http = FakeHttp { started.complete(Unit); it.awaitCancel() }
    AiCallLedger.request {
      withTimeoutOrNull(300) { StructuredCommandClient({ "key" }, http).extract("pedido") }
    }
    assertTrue(started.isCompleted)
    assertEquals(AiRequestCalls.Outcome.CANCELLED, AiCallLedger.recent().single().calls.single().outcome)
  }

  @Test fun anAnswerFetchedAheadAndNeverUsedIsWasted() {
    val calls = AiRequestCalls()
    calls.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.RECEIVED, "op"))
    calls.record(AiRequestCalls.Call(AiFunction.CLASSIFICATION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.USED))
    calls.wasted("op")
    assertEquals(listOf(AiRequestCalls.Outcome.WASTED, AiRequestCalls.Outcome.USED), calls.calls().map { it.outcome })
  }

  /** A speculation declared unused while its answer was still arriving: that answer is wasted too, not «received». */
  @Test fun anAnswerThatArrivesAfterItsSpeculationWasDroppedIsWasted() {
    val calls = AiRequestCalls()
    calls.wasted("op")
    calls.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.RECEIVED, "op"))
    calls.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 0, AiRequestCalls.Outcome.CANCELLED, "op"))
    assertEquals(listOf(AiRequestCalls.Outcome.WASTED, AiRequestCalls.Outcome.CANCELLED), calls.calls().map { it.outcome })
  }

  /** An awaited speculation: its answer was used, even though its own stage ended before anyone read it. */
  @Test fun anAwaitedSpeculationIsUsed() = runBlocking {
    val calls = AiRequestCalls()
    kotlinx.coroutines.withContext(calls) {
      forAiFunction(AiFunction.EXTRACTION) {
        calls.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.RECEIVED,
          "op", currentCoroutineContextPurpose()))
      }
    }
    assertEquals(AiRequestCalls.Outcome.RECEIVED, calls.calls().single().outcome)
    calls.used("op")
    assertEquals(AiRequestCalls.Outcome.USED, calls.calls().single().outcome)
  }

  /** An answer that arrived but could not be read is discarded, not useful and not a provider failure. */
  @Test fun anAnswerThatFailsValidationIsDiscarded() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(200, JSONObject().put("candidates", JSONArray().put(JSONObject()
      .put("finishReason", "STOP").put("content", JSONObject().put("parts", JSONArray()
        .put(JSONObject().put("text", "esto no es JSON")))))).toString()) }
    AiCallLedger.request {
      runCatching { forAiFunction(AiFunction.EXTRACTION) { StructuredCommandClient({ "key" }, http).interpret(InterpretationRequest("pedido")) } }
    }
    assertEquals(AiRequestCalls.Outcome.DISCARDED, AiCallLedger.recent().single().calls.single().outcome)
  }

  @Test fun aValidationAfterTheStageDiscardsItsLatestAnswer() {
    val calls = AiRequestCalls()
    calls.record(AiRequestCalls.Call(AiFunction.CLASSIFICATION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.USED))
    calls.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.USED))
    calls.discardLast(AiFunction.CLASSIFICATION)
    assertEquals(listOf(AiRequestCalls.Outcome.DISCARDED, AiRequestCalls.Outcome.USED), calls.calls().map { it.outcome })
  }

  /** A call still in flight when its request ended (a cancelled speculation) is kept with it when it ends. */
  @Test fun aCallThatEndsAfterItsRequestIsStillKept() = runBlocking {
    var calls: AiRequestCalls? = null
    AiCallLedger.request {
      calls = AiRequestCalls.current()
      calls!!.record(AiRequestCalls.Call(AiFunction.CLASSIFICATION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.USED))
    }
    calls!!.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 0, AiRequestCalls.Outcome.CANCELLED, "op"))
    assertEquals(listOf(AiRequestCalls.Outcome.USED, AiRequestCalls.Outcome.CANCELLED),
      AiCallLedger.recent().single().calls.map { it.outcome })
  }

  @Test fun onlyTheLastThirtyRequestsAreKept() = runBlocking {
    val http = FakeHttp { ok() }
    repeat(AiCallLedger.MAX + 5) {
      AiCallLedger.request { runCatching { StructuredCommandClient({ "key" }, http).extract("pedido") } }
    }
    assertEquals(AiCallLedger.MAX, AiCallLedger.recent().size)
  }

  @Test fun aRequestWithoutAiCallsLeavesNothing() = runBlocking {
    AiCallLedger.request { "local" }
    assertTrue(AiCallLedger.recent().isEmpty())
  }

  @Test fun anInteractiveRequestHoldsTheBackgroundWork() = runBlocking {
    val gate = CompletableDeferred<Unit>()
    val interactive = async { InteractivePriority.interactive { gate.await() } }
    while (InteractivePriority.inFlight == 0) kotlinx.coroutines.yield()
    val background = async { InteractivePriority.awaitIdle() }
    kotlinx.coroutines.delay(50)
    assertFalse(background.isCompleted)
    gate.complete(Unit)
    interactive.await()
    assertTrue(background.await())
  }

  /** The wait ran out with the interactive request still going: «not idle», so the experiment does not start. */
  @Test fun aWaitThatRunsOutSaysTheProviderIsStillBusy() = runBlocking {
    val gate = CompletableDeferred<Unit>()
    val interactive = async { InteractivePriority.interactive { gate.await() } }
    while (InteractivePriority.inFlight == 0) kotlinx.coroutines.yield()
    try {
      assertFalse(InteractivePriority.awaitIdle(20))
    } finally {
      gate.complete(Unit)
      interactive.await()
    }
    assertTrue(InteractivePriority.awaitIdle(20))
  }

  /** Each experimental HTTP request is admitted on its own: one that began after the wait is still held. */
  @Test fun anExperimentalCallIsRefusedWhileAnInteractiveRequestRuns() = runBlocking {
    val gate = CompletableDeferred<Unit>()
    val interactive = async { InteractivePriority.interactive { gate.await() } }
    while (InteractivePriority.inFlight == 0) kotlinx.coroutines.yield()
    try {
      val http = FakeHttp { ok() }
      val refused = runCatching {
        InteractivePriority.background {
          InteractivePriority.admitBackground(20)
          StructuredCommandClient({ "key" }, http).extract("pedido")
        }
      }.exceptionOrNull()
      assertTrue(refused is InteractivePriority.Busy)
      assertEquals(AiFailure.CANCELLED, AiFailure.of(refused!!))
      assertEquals(0, http.exchanges.size)
      // Outside the background mark nothing waits: the interactive request's own calls are never held.
      InteractivePriority.admitBackground(0)
    } finally {
      gate.complete(Unit)
      interactive.await()
    }
  }
}

class InteractivePriorityTransportTest {
  /** The transport holds an experimental request until the interactive one ends, then sends it once. */
  @Test fun theTransportHoldsAnExperimentalRequestUntilTheInteractiveOneEnds() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(500, "") }
    val gate = CompletableDeferred<Unit>()
    val interactive = async { InteractivePriority.interactive { gate.await() } }
    while (InteractivePriority.inFlight == 0) kotlinx.coroutines.yield()
    val experiment = async(kotlinx.coroutines.Dispatchers.Default) {
      InteractivePriority.background { runCatching { StructuredCommandClient({ "key" }, http).extract("pedido") } }
    }
    kotlinx.coroutines.delay(100)
    assertEquals(0, http.exchanges.size)
    gate.complete(Unit)
    interactive.await()
    experiment.await()
    assertEquals(1, http.exchanges.size)
  }
}

private suspend fun currentCoroutineContextPurpose(): AiCallPurpose? =
  kotlinx.coroutines.currentCoroutineContext()[AiCallPurpose]
