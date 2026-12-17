package com.example.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.85.0: the routed request's whole text apart from its preview, retention on every read, and a state that only moves
 * by valid transitions of its own attempt. Pure JVM over a memory storage; a «restart» is a new instance over it.
 */
class RoutedRequestIntegrityTest {
  private class Memory : RoutedRequests.Storage {
    var value: String? = null
    var writes = 0
    override fun read() = value
    override fun write(value: String) { this.value = value; writes++ }
  }

  private var now = 1_800_000_000_000L
  private val storage = Memory()
  private val log = RoutedRequests(storage) { now }
  private fun restarted() = RoutedRequests(storage) { now }

  private fun long(size: Int) = buildString {
    var i = 0
    while (length < size) append("palabra${i++} ")
  }.take(size)

  private fun record(id: String, text: String, state: RouteState = RouteState.DELIVERED, destination: Destination? = Destination.DOT,
    shared: Boolean = false) = log.record(RoutedRequest.of(id, text, destination, DestinationBasis.DECISIONS, now, state,
      why = "Gemini Decisions lo clasificó.", sharedContext = shared))

  private fun decide(followUp: RouteFollowUp, entry: RoutedRequest?) =
    RouteFollowUpPolicy.decide(followUp, entry, entry, null, "Dot") { "10:00" }

  @Test fun longRequestsKeepTheirWholeTextAndAShortPreview() {
    for (size in listOf(500, 2_000, 10_000)) {
      val text = long(size)
      record("r$size", text)
      val entry = restarted().get("r$size")!!
      assertEquals(size, entry.original!!.length)
      assertEquals(text, entry.original)
      assertTrue(entry.preview.length <= RoutedRequests.MAX_TEXT)
      assertEquals(size > RoutedRequests.MAX_TEXT, entry.truncated)
      assertEquals(entry.truncated, entry.shown.endsWith("…"))
    }
  }

  @Test fun aRepetitionOrACorrectionResendsTheWholeRequestAfterARestart() {
    val dictated = long(10_000)
    record("a", dictated, RouteState.ASKING, destination = null)
    val entry = restarted().context()!!
    val redirect = decide(RouteFollowUp.Redirect(Destination.CHATGPT, repeat = false), entry) as RouteFollowUpPolicy.Action.Deliver
    assertEquals(dictated, redirect.text)
    now += 1_000
    record("b", dictated, RouteState.DELIVERED)
    val repeat = decide(RouteFollowUp.Redirect(Destination.CHATGPT, repeat = true), restarted().context()) as RouteFollowUpPolicy.Action.Deliver
    assertEquals(dictated, repeat.text)
    val moved = decide(RouteFollowUp.Redirect(Destination.CHATGPT, repeat = false), restarted().context()) as RouteFollowUpPolicy.Action.Confirm
    assertEquals(dictated, moved.text)
  }

  @Test fun aPreviewIsNeverResentAsTheRequest() {
    record("a", long(2_000), RouteState.ASKING, destination = null)
    now += RoutedRequests.ORIGINAL_MILLIS
    val entry = restarted().latest()!!
    assertFalse(entry.complete)
    assertTrue(entry.shown.endsWith("…"))
    val action = RouteFollowUpPolicy.decide(RouteFollowUp.Redirect(Destination.DOT, repeat = true), null, entry, null, "Dot") { "" }
    assertTrue(action is RouteFollowUpPolicy.Action.Rewrite)
    assertEquals(entry.preview, (action as RouteFollowUpPolicy.Action.Rewrite).preview)
    // The original left the file too, not only the answer.
    assertFalse(storage.value!!.contains(long(2_000)))
  }

  @Test fun aQuoteOfAnIncompleteRequestIsMarked() {
    record("a", long(2_000), RouteState.DELIVERED)
    val action = decide(RouteFollowUp.Continue("Que revise las pruebas."), log.context()) as RouteFollowUpPolicy.Action.Deliver
    assertTrue(action.text, action.text.contains("…»"))
    val shown = decide(RouteFollowUp.ShowLast, log.latest()) as RouteFollowUpPolicy.Action.Answer
    assertTrue(shown.message.contains("…»"))
  }

  @Test fun aSharedTextIsNotKeptAndAResendSaysSo() {
    record("a", "Resumilo", RouteState.ASKING, destination = null, shared = true)
    val action = decide(RouteFollowUp.Redirect(Destination.CHATGPT, repeat = false), log.context()) as RouteFollowUpPolicy.Action.Deliver
    assertEquals("Resumilo", action.text)
    assertTrue(action.note!!.contains(RouteFollowUpPolicy.SHARED_NOT_KEPT))
  }

  @Test fun anOldRecordWithoutOriginalKeepsWhatWasComplete() {
    storage.value = JSONObject().put("entries", JSONArray()
      .put(JSONObject().put("id", "short").put("text", "¿Qué es RAG?").put("destination", "CHATGPT").put("basis", "DECISIONS")
        .put("created_at", now).put("state", "SENT"))
      .put(JSONObject().put("id", "cut").put("text", "x".repeat(RoutedRequests.MAX_TEXT)).put("destination", "DOT").put("basis", "DECISIONS")
        .put("created_at", now).put("state", "DELIVERED"))).toString()
    assertEquals("¿Qué es RAG?", log.get("short")!!.original)
    assertNull(log.get("cut")!!.original)
    assertTrue(log.get("cut")!!.truncated)
  }

  @Test fun expiredRecordsAreGoneOnReadAndLeaveTheFile() {
    record("a", "Revisá mis correos")
    val writes = storage.writes
    now += RoutedRequests.RETENTION_MILLIS
    assertTrue(log.list().isEmpty())
    assertNull(log.latest())
    assertNull(log.get("a"))
    assertTrue("written away at the read", storage.writes > writes)
    assertFalse(storage.value!!.contains("Revisá mis correos"))
    assertNull(decide(RouteFollowUp.Redirect(Destination.CHATGPT, true), log.latest()).let { (it as? RouteFollowUpPolicy.Action.Deliver) })
  }

  @Test fun aClockThatWentBackDropsRecordsFromTheFuture() {
    record("a", "Revisá mis correos")
    now -= RoutedRequests.CLOCK_SKEW_MILLIS + 1
    assertTrue(restarted().list().isEmpty())
  }

  @Test fun aDamagedFileReadsAsEmptyAndStillAcceptsRecords() {
    storage.value = "{no es json"
    assertTrue(log.list().isEmpty())
    record("a", "Revisá mis correos")
    assertEquals(listOf("a"), log.list().map { it.id })
    storage.value = JSONObject().put("entries", JSONArray().put(JSONObject().put("id", "x"))).toString()
    assertTrue(log.list().isEmpty())
  }

  @Test fun aConfirmedStateNeverGoesBack() {
    record("a", "¿Qué es RAG?", RouteState.QUEUED, Destination.CHATGPT)
    assertTrue(log.update("a", RouteState.HANDED_OFF))
    for (late in RouteState.entries.filterNot { it == RouteState.HANDED_OFF })
      assertFalse(late.name, log.update("a", late))
    assertEquals(RouteState.HANDED_OFF, log.get("a")!!.state)
    record("b", "Revisá mis correos", RouteState.QUEUED)
    assertTrue(log.update("b", RouteState.DELIVERED))
    assertFalse(log.update("b", RouteState.QUEUED))
    assertTrue(log.update("b", RouteState.ANSWERED))
    assertFalse(log.update("b", RouteState.DELIVERED))
  }

  @Test fun onlyTheAgentCanRecordAnUncertainDelivery() {
    record("chatgpt", "¿Qué es RAG?", RouteState.QUEUED, Destination.CHATGPT)
    assertFalse(log.update("chatgpt", RouteState.UNCERTAIN))
    assertTrue(log.update("chatgpt", RouteState.HANDED_OFF))
    record("dot", "Revisá mis correos", RouteState.QUEUED)
    assertTrue(log.update("dot", RouteState.UNCERTAIN))
    assertTrue(log.update("dot", RouteState.DELIVERED))
  }

  @Test fun legacyChatGptStatesMigrateOnceWithTheOriginalAndDates() {
    val original = long(2_000)
    val handoff = RoutedRequest.of("old", original, Destination.CHATGPT, DestinationBasis.DECISIONS,
      now - 100, RouteState.HANDED_OFF, why = "Clasificación", parentId = "parent").copy(updatedAt = now - 10, attempt = 2)
    val success = listOf("OPENED", "PREPARED", "SENT", "UNCERTAIN")
    val failed = handoff.copy(id = "error", state = RouteState.FAILED, failure = "No se pudo abrir ChatGPT.")
    val dot = handoff.copy(id = "dot", destination = Destination.DOT, state = RouteState.UNCERTAIN)
    val oldRows = success.map { state ->
      handoff.copy(id = state).json().put("state", state).put("failure", "Sin confirmación")
    } + listOf(failed.json(), dot.json())
    storage.value = JSONObject().put("entries", JSONArray(oldRows)).put("context_ended_at", now - 1_000).toString()

    val rows = log.list().associateBy { it.id }
    for (state in success) {
      assertEquals(handoff.copy(id = state), rows[state])
      assertEquals(RouteFollowUpPolicy.Action.Learn(Destination.DOT, original, false),
        decide(RouteFollowUp.Teach(Destination.DOT, false), rows[state]))
    }
    assertEquals(failed, rows["error"])
    assertEquals(dot, rows["dot"])
    assertEquals(1, storage.writes)
    assertEquals(rows, restarted().list().associateBy { it.id })
    assertEquals(1, storage.writes)
  }

  @Test fun aNewAttemptDoesNotInheritTheOldOnesResult() {
    record("a", "¿Qué es RAG?", RouteState.QUEUED, Destination.CHATGPT)
    assertTrue(log.update("a", RouteState.FAILED, failure = "No se pudo abrir ChatGPT.", attempt = 0))
    assertFalse(log.update("a", RouteState.ASKING, attempt = 0))
    assertFalse(log.update("a", RouteState.CANCELLED, attempt = 0))
    assertEquals("No se pudo abrir ChatGPT.", log.get("a")!!.failure)
    val attempt = log.reattempt("a", Destination.DOT, DestinationBasis.NONE, "Lo elegiste en la tarjeta.")!!
    assertEquals(1, attempt)
    assertNull(log.get("a")!!.failure)
    // The first attempt's handoff reports late: ignored.
    assertFalse(log.update("a", RouteState.UNCERTAIN, attempt = 0))
    assertTrue(log.update("a", RouteState.DELIVERED, dotRequestId = "outbox-1", attempt = 1))
    assertEquals(RouteState.DELIVERED, log.get("a")!!.state)
    // Once delivered there is no new attempt on the same record.
    assertNull(log.reattempt("a", Destination.CHATGPT, DestinationBasis.NONE, ""))
  }

  @Test fun aDismissedCardEndsWithItsReasonButADeliveryIsNotCancelled() {
    record("card", "algo", RouteState.ASKING, destination = null)
    assertTrue(log.update("card", RouteState.CANCELLED, failure = "Se cerró Insto sin elegir destino: no se envió nada."))
    val lines = RouteActivity.lines(RouteActivity.Effective(log.get("card")!!, null, null))
    assertTrue(lines.contains("Se cerró Insto sin elegir destino: no se envió nada."))
    record("sent", "Revisá mis correos", RouteState.QUEUED)
    assertFalse(log.update("sent", RouteState.CANCELLED, failure = "cerrado"))
    assertEquals(RouteState.QUEUED, log.get("sent")!!.state)
  }

  @Test fun anUpdateOnlyTouchesItsOwnRequest() {
    record("a", "uno", RouteState.QUEUED)
    now += 1
    record("b", "dos", RouteState.QUEUED)
    log.update("a", RouteState.DELIVERED, dotRequestId = "x")
    assertEquals(RouteState.QUEUED, log.get("b")!!.state)
    assertNull(log.get("b")!!.dotRequestId)
  }

  @Test fun concurrentWritersOnOneInstanceLoseNothing() {
    val threads = (0 until 8).map { t ->
      Thread { repeat(5) { i -> log.record(RoutedRequest.of("t$t-$i", "pedido $t $i", Destination.DOT, DestinationBasis.DECISIONS,
        now, RouteState.QUEUED)) } }
    }
    threads.forEach(Thread::start); threads.forEach(Thread::join)
    assertEquals(RoutedRequests.MAX_ENTRIES, log.list().size)
  }
}
