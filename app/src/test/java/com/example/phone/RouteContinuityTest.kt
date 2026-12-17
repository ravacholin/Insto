package com.example.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Continuity and corrections after a request left the phone (docs/ENRUTAMIENTO-SEMANTICO.md, «Continuidad» and
 * «Correcciones»): the record's context, its expiry and invalidation, the follow-up forms and what each one does with
 * every delivery state. Nothing is resent silently.
 */
class RouteContinuityTest {
  private class Memory : RoutedRequests.Storage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
  }

  private var now = 1_000_000L
  private val log = RoutedRequests(Memory()) { now }
  private fun parse(text: String) = RouteFollowUp.parse(text, "Dot")

  private fun entry(id: String, destination: Destination?, state: RouteState, text: String = "Revisá los últimos PR de Insto") =
    RoutedRequest(id, text, destination, DestinationBasis.DECISIONS, now, state, why = "Gemini Decisions lo clasificó.")

  private fun decide(followUp: RouteFollowUp, entry: RoutedRequest?, thread: String? = null, context: RoutedRequest? = entry) =
    RouteFollowUpPolicy.decide(followUp, context, entry, thread, "Dot") { "10:00" }

  @Test fun theContextIsTheLatestRequestForTenMinutes() {
    log.record(entry("a", Destination.DOT, RouteState.DELIVERED))
    assertEquals("a", log.context()?.id)
    now += RoutedRequests.CONTEXT_MILLIS - 1
    assertEquals("a", log.context()?.id)
    now += 1
    assertNull("expired", log.context())
    assertEquals("a", log.latest()?.id)
  }

  @Test fun aNewIndependentRequestEndsTheContextAndANewRouteStartsAnother() {
    log.record(entry("a", Destination.DOT, RouteState.DELIVERED))
    now += 1_000
    log.endContext() // «Poné una alarma a las siete»
    assertNull(log.context())
    now += 1_000
    log.record(entry("b", Destination.CHATGPT, RouteState.HANDED_OFF, "¿Qué es RAG?"))
    assertEquals("b", log.context()?.id)
  }

  @Test fun aCancelledRequestIsNoContextAndAnAnswerIsNeverDowngraded() {
    log.record(entry("a", Destination.DOT, RouteState.ANSWERED))
    log.update("a", RouteState.DELIVERED)
    assertEquals(RouteState.ANSWERED, log.get("a")?.state)
    now += 1_000
    log.record(entry("b", null, RouteState.ASKING))
    log.update("b", RouteState.CANCELLED)
    assertNull(log.context())
  }

  @Test fun retentionAndClearForgetTheTexts() {
    log.record(entry("a", Destination.DOT, RouteState.DELIVERED))
    now += RoutedRequests.RETENTION_MILLIS
    log.record(entry("b", Destination.CHATGPT, RouteState.HANDED_OFF, "qué es RAG"))
    assertEquals(listOf("b"), log.list().map { it.id })
    log.clear()
    assertTrue(log.list().isEmpty())
  }

  @Test fun followUpFormsAreReadOnThePhone() {
    assertEquals(RouteFollowUp.Continue("Que revise las pruebas."), parse("Decile también que revise las pruebas"))
    assertEquals(RouteFollowUp.Continue("Que mire el CI."), parse("agregale que mire el CI"))
    assertEquals(RouteFollowUp.Continue("¿Cómo va?"), parse("Preguntale cómo va"))
    assertEquals(RouteFollowUp.Continue("Continuá con lo anterior."), parse("Continuá con lo anterior"))
    for (text in listOf("¿Ya respondió?", "ya contestó", "¿Qué pasó con el pedido anterior?", "cómo va"))
      assertEquals(text, RouteFollowUp.Status, parse(text))
    assertEquals(RouteFollowUp.ShowReply, parse("Mostrame qué contestó"))
    assertEquals(RouteFollowUp.ShowLast, parse("Mostrame el último pedido"))
    assertEquals(RouteFollowUp.Explain, parse("¿Por qué lo mandaste ahí?"))
    assertEquals(RouteFollowUp.Redirect(Destination.CHATGPT, false), parse("Eso era para ChatGPT"))
    assertEquals(RouteFollowUp.Redirect(Destination.DOT, false), parse("Eso era para el Dot"))
    assertEquals(RouteFollowUp.Redirect(Destination.CHATGPT, false), parse("Mandáselo a ChatGPT mejor"))
    assertEquals(RouteFollowUp.Redirect(Destination.CHATGPT, true), parse("Repetí el último pedido en ChatGPT"))
    assertEquals(RouteFollowUp.Teach(Destination.DOT, false), parse("La próxima vez mandalo al Dot"))
    assertEquals(RouteFollowUp.Teach(Destination.DOT, true), parse("Siempre mandá este tipo de pedidos al Dot"))
    assertEquals(RouteFollowUp.Forbid(Destination.DOT), parse("No al Dot"))
  }

  @Test fun newRequestsAreNeverFollowUps() {
    for (text in listOf("Poné una alarma a las siete", "Decile a Juan que llego tarde", "Mandale un WhatsApp a Juan",
      "Revisá los últimos PR de Insto", "¿Qué es RAG?", "preguntale a ChatGPT qué es RAG", "Avisame en diez minutos"))
      assertNull(text, parse(text))
  }

  @Test fun aContinuationGoesToTheAgentsThreadOnlyWithAVerifiedThread() {
    val delivered = entry("a", Destination.DOT, RouteState.DELIVERED)
    assertEquals(RouteFollowUpPolicy.Action.ContinueInThread("a", "Que revise las pruebas.", "171.2"),
      decide(RouteFollowUp.Continue("Que revise las pruebas."), delivered, thread = "171.2"))
    // Still queued: no thread yet. A separate message that names the previous one, said as such.
    val queued = decide(RouteFollowUp.Continue("Que revise las pruebas."), entry("a", Destination.DOT, RouteState.QUEUED))
    assertTrue(queued is RouteFollowUpPolicy.Action.Deliver && queued.parentId == "a" && queued.note != null)
  }

  @Test fun aContinuationForChatGptNeverWritesIntoAConversationInstoCannotVerify() {
    val action = decide(RouteFollowUp.Continue("¿Y en Kotlin?"), entry("a", Destination.CHATGPT, RouteState.HANDED_OFF, "Qué es RAG"))
    assertTrue(action is RouteFollowUpPolicy.Action.Deliver)
    action as RouteFollowUpPolicy.Action.Deliver
    assertEquals(Destination.CHATGPT, action.destination)
    assertTrue(action.text.contains("Qué es RAG") && action.text.endsWith("¿Y en Kotlin?"))
    assertTrue(action.note!!.contains("consulta nueva"))
  }

  @Test fun anExpiredContinuationIsANewRequest() {
    assertEquals(RouteFollowUpPolicy.Action.Pass, decide(RouteFollowUp.Continue("x"), entry("a", Destination.DOT, RouteState.DELIVERED),
      context = null))
  }

  @Test fun aCorrectionNeverResendsSilently() {
    for (state in RouteState.entries.filter { it.mayHaveArrived && it.appliesTo(Destination.DOT) }) {
      val action = decide(RouteFollowUp.Redirect(Destination.CHATGPT, false), entry("a", Destination.DOT, state))
      assertTrue("$state -> $action", action is RouteFollowUpPolicy.Action.Confirm)
      assertTrue((action as RouteFollowUpPolicy.Action.Confirm).reason.contains("no se puede retirar"))
    }
    for (state in listOf(RouteState.FAILED, RouteState.ASKING)) {
      val action = decide(RouteFollowUp.Redirect(Destination.DOT, false), entry("a", Destination.CHATGPT, state))
      assertTrue("$state -> $action", action is RouteFollowUpPolicy.Action.Deliver)
    }
    assertTrue(decide(RouteFollowUp.Redirect(Destination.DOT, false), entry("a", Destination.CHATGPT, RouteState.HANDED_OFF))
      is RouteFollowUpPolicy.Action.Confirm)
  }

  @Test fun theSameDestinationIsNotSentTwice() {
    val action = decide(RouteFollowUp.Redirect(Destination.DOT, false), entry("a", Destination.DOT, RouteState.DELIVERED))
    assertTrue(action is RouteFollowUpPolicy.Action.Answer && action.message.contains("No se mandó de nuevo"))
  }

  @Test fun anExplicitRepeatIsASecondDeliveryThatSaysSo() {
    val action = decide(RouteFollowUp.Redirect(Destination.CHATGPT, true), entry("a", Destination.DOT, RouteState.DELIVERED))
    assertTrue(action is RouteFollowUpPolicy.Action.Deliver)
    assertTrue((action as RouteFollowUpPolicy.Action.Deliver).note!!.contains("no se puede retirar"))
  }

  @Test fun aForbiddenDestinationAfterDeliveryPromisesNoCancellation() {
    val action = decide(RouteFollowUp.Forbid(Destination.DOT), entry("a", Destination.DOT, RouteState.DELIVERED))
    assertTrue(action is RouteFollowUpPolicy.Action.Answer && action.message.contains("no puede retirarlo"))
  }

  @Test fun statusNeverEquatesAReplyWithADoneTask() {
    val answered = decide(RouteFollowUp.Status, entry("a", Destination.DOT, RouteState.ANSWERED)) as RouteFollowUpPolicy.Action.Answer
    assertTrue(answered.message.contains("no quiere decir que la tarea esté terminada"))
    val chatGpt = entry("a", Destination.CHATGPT, RouteState.HANDED_OFF, "¿Qué es RAG?")
    val summary = decide(RouteFollowUp.ShowLast, chatGpt)
    assertEquals(summary, decide(RouteFollowUp.Status, chatGpt))
    assertEquals(summary, decide(RouteFollowUp.Explain, chatGpt))
    assertEquals(summary, decide(RouteFollowUp.ShowReply, chatGpt))
    val display = (summary as RouteFollowUpPolicy.Action.Answer).display!!
    assertEquals("ChatGPT", display.label)
    assertTrue(display.caption!!.contains("Derivada"))
    assertEquals(chatGpt.original, display.rows.single().text)
    assertNull(display.source)
    assertEquals(RouteFollowUpPolicy.Action.Answer(RouteFollowUpPolicy.NOTHING), decide(RouteFollowUp.Status, null))
  }

  @Test fun theAgentsStateComesFromItsFollowUp() {
    val routed = entry("a", Destination.DOT, RouteState.QUEUED).copy(dotRequestId = "op")
    val tracked = DotTrackedRequest("op", "Revisá", now, outbox = DotOutboxItem.State.SENT, sentAt = now, ts = "171.2",
      channelId = "D1", replyAt = now + 1)
    val effective = RouteActivity.effective(routed, tracked, now + 2, reading = true, inFlight = false)
    assertEquals(RouteState.ANSWERED, effective.entry.state)
    assertEquals("171.2", effective.thread)
    val queued = RouteActivity.effective(routed, tracked.copy(outbox = DotOutboxItem.State.PENDING, replyAt = null), now, true, false)
    assertNull("no thread before Slack accepted it", queued.thread)
    assertEquals(RouteState.QUEUED, queued.entry.state)
    assertEquals(RouteState.UNCERTAIN, RouteActivity.stateOf(DotTrackState.UNCERTAIN))
  }

  @Test fun teachingUsesTheLatestRequest() {
    assertEquals(RouteFollowUpPolicy.Action.Learn(Destination.DOT, "Revisá los últimos PR de Insto", true),
      decide(RouteFollowUp.Teach(Destination.DOT, true), entry("a", Destination.CHATGPT, RouteState.HANDED_OFF)))
  }

  @Test fun activityLinesNeverClaimMoreThanTheEvidence() {
    val derived = entry("a", Destination.CHATGPT, RouteState.HANDED_OFF).copy(why = "Clasificación", parentId = "parent")
    assertTrue(RouteActivity.showInRecent(derived))
    assertTrue(RouteActivity.showInRecent(derived.copy(state = RouteState.FAILED)))
    assertFalse(RouteActivity.showInRecent(derived.copy(state = RouteState.ASKING)))
    assertFalse(RouteActivity.showInRecent(derived.copy(state = RouteState.CANCELLED)))
    assertTrue(RouteActivity.showInRecent(derived.copy(destination = Destination.DOT, state = RouteState.ASKING)))
    assertTrue(RouteActivity.lines(RouteActivity.Effective(derived, null, null)).isEmpty())
    val answered = RouteActivity.lines(RouteActivity.Effective(entry("b", Destination.DOT, RouteState.ANSWERED), null, null))
    assertTrue(answered.any { "no quiere decir que la tarea esté terminada" in it })
    val failed = RouteActivity.lines(RouteActivity.Effective(
      entry("c", Destination.DOT, RouteState.FAILED).copy(failure = "Slack no respondió."), null, null))
    assertTrue("Slack no respondió." in failed)
    assertEquals("Dot", RouteActivity.destinationLabel(Destination.DOT, "Dot"))
    assertEquals("Sin destino", RouteActivity.destinationLabel(null, "Dot"))
  }

  @Test fun activityStatesMapToCarbonWithoutSuccessMarks() {
    assertEquals(com.example.ui.CarbonActivity.DELIVERED, com.example.ui.CarbonActivity.ofRoute(RouteState.HANDED_OFF))
    assertEquals(com.example.ui.CarbonActivity.REPLIED, com.example.ui.CarbonActivity.ofRoute(RouteState.ANSWERED))
    RouteState.entries.forEach { assertNotEquals(com.example.ui.CarbonActivity.CONFIRMED, com.example.ui.CarbonActivity.ofRoute(it)) }
  }

  @Test fun reinterpretingAndTeachingNeverTouchAnOldUnrelatedRequest() {
    for (text in listOf("Corregí la interpretación anterior", "corregí la interpretación", "Eso era para Insto",
      "La próxima vez resolvelo vos", "eso era una orden del teléfono")) assertEquals(text, RouteFollowUp.Reinterpret, parse(text))
    assertEquals(RouteFollowUpPolicy.Action.Reinterpret, decide(RouteFollowUp.Reinterpret, null))
    // «La próxima vez mandalo al Dot» outside the ten minutes: nothing is taught by accident.
    val old = entry("a", Destination.CHATGPT, RouteState.HANDED_OFF)
    val answer = decide(RouteFollowUp.Teach(Destination.DOT, false), old, context = null)
    assertTrue(answer.toString(), answer is RouteFollowUpPolicy.Action.Answer)
    assertEquals(RouteFollowUpPolicy.Action.Learn(Destination.DOT, old.preview, false),
      decide(RouteFollowUp.Teach(Destination.DOT, false), old))
  }
}
