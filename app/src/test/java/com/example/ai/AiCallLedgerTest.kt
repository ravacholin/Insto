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
    assertEquals(AiRequestCalls.Outcome.USEFUL, call.outcome)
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
    calls.record(AiRequestCalls.Call(AiFunction.EXTRACTION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.USEFUL, "op"))
    calls.record(AiRequestCalls.Call(AiFunction.CLASSIFICATION, AiProvider.GEMINI, "m", 10, 5, AiRequestCalls.Outcome.USEFUL))
    calls.wasted("op")
    assertEquals(listOf(AiRequestCalls.Outcome.WASTED, AiRequestCalls.Outcome.USEFUL), calls.calls().map { it.outcome })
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
    val background = async { InteractivePriority.awaitIdle(); "ran" }
    kotlinx.coroutines.delay(50)
    assertFalse(background.isCompleted)
    gate.complete(Unit)
    interactive.await()
    assertEquals("ran", background.await())
  }
}
