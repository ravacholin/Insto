package com.example.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An empty composer after Send is not evidence of delivery (1.84.0), and since 1.85.0 neither is a node with the same
 * text: the same question may already be in the conversation. Only a change against an earlier look of the same attempt
 * is (one more copy of the query in the same conversation, or an answer that started after the tap).
 */
class ChatGptSendVerificationTest {
  private val query = "¿Qué es RAG?"
  private fun box(text: String = "", hint: Boolean = text.isEmpty()) =
    UiNode(text = if (hint) "Preguntá lo que quieras" else text, editable = true, clickable = true, showingHint = hint,
      bounds = UiNode.Box(0, 900, 800, 1000))
  private val send = UiNode(description = "Enviar", clickable = true, bounds = UiNode.Box(800, 900, 900, 1000))
  private fun bubble(top: Int) = UiNode(text = query, bounds = UiNode.Box(100, top, 700, top + 60))
  private val earlier = UiNode(text = "Una respuesta anterior sobre otra cosa", bounds = UiNode.Box(100, 50, 700, 100))
  private val stop = UiNode(description = "Detener generación", clickable = true, bounds = UiNode.Box(800, 900, 900, 1000))

  private fun evidence(vararg nodes: UiNode) = ChatGptComposer.evidence(nodes.toList(), query)
  private fun after(atTap: ChatGptComposer.Evidence, vararg nodes: UiNode) = ChatGptComposer.afterSend(nodes.toList(), query, atTap)

  @Test fun anEmptyBoxAloneIsUncertain() {
    val atTap = evidence(box(query), send)
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, after(atTap, box(), send))
  }

  @Test fun aNewCopyOrAnAnswerThatStartedAfterTheTapIsEvidence() {
    val atTap = evidence(earlier, box(query), send)
    assertEquals(ChatGptComposer.AfterSend.SENT, after(atTap, earlier, bubble(200), box(), send))
    assertEquals(ChatGptComposer.AfterSend.SENT, after(atTap, earlier, box(), stop))
  }

  @Test fun anIdenticalQueryAlreadyInTheConversationIsNotANewDelivery() {
    // The same question was asked before: its bubble was there when Insto tapped.
    val atTap = evidence(earlier, bubble(200), box(query), send)
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, after(atTap, earlier, bubble(200), box(), send))
    // A second copy below it is new.
    assertEquals(ChatGptComposer.AfterSend.SENT, after(atTap, earlier, bubble(200), bubble(400), box(), send))
  }

  @Test fun anAnswerAlreadyBeingWrittenAtTheTapIsNotEvidence() {
    val atTap = evidence(earlier, box(query), stop)
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, after(atTap, earlier, box(), stop))
  }

  @Test fun theQueryStillInTheBoxWasNotSentAndAnotherTextIsUncertain() {
    val atTap = evidence(box(query), send)
    assertEquals(ChatGptComposer.AfterSend.NOT_SENT, after(atTap, box(query), send))
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, after(atTap, box("otro borrador"), send))
    // No composer at all (another screen): never «sent».
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, after(atTap, UiNode(text = query)))
  }

  @Test fun aBubbleAndItsTextCountOnceAndTheBoxMirrorNever() {
    val container = UiNode(description = query, bounds = UiNode.Box(90, 190, 710, 270))
    assertEquals(1, evidence(container, bubble(200), box()).copies)
    val mirror = UiNode(text = query, bounds = UiNode.Box(10, 910, 790, 990))
    assertEquals(0, evidence(box(query), mirror, send).copies)
  }

  @Test fun theHandoffComparesLooksOfTheSameAttempt() {
    val pending = ChatGptHandoff.Pending(1, query, autoSend = true, deadline = 0, requiresImage = false, requestId = "r")
    // The first look only sets the reference, even with the query already there.
    assertFalse(pending.observe(evidence(earlier, bubble(200), box())))
    assertTrue(pending.sawCopies)
    assertFalse(pending.observe(evidence(earlier, bubble(200), box())))
    assertTrue(pending.observe(evidence(earlier, bubble(200), bubble(400), box())))
  }

  @Test fun aSwitchToAnotherConversationWithTheSameQuestionIsNotADelivery() {
    val pending = ChatGptHandoff.Pending(2, query, autoSend = true, deadline = 0, requiresImage = false, requestId = "r")
    assertFalse(pending.observe(evidence(earlier, bubble(200), box())))
    val other = UiNode(text = "Texto de una conversación distinta", bounds = UiNode.Box(100, 50, 700, 100))
    assertFalse(pending.observe(evidence(other, bubble(200), bubble(400), box())))
    // From a new chat (no copy before), the first copy is the new message.
    val fresh = ChatGptHandoff.Pending(3, query, autoSend = true, deadline = 0, requiresImage = false)
    assertFalse(fresh.observe(evidence(UiNode(text = "Sugerencia: crear una imagen"), box(query))))
    assertTrue(fresh.observe(evidence(bubble(200), box())))
  }

  @Test fun inConversationOnlySaysWhetherTheQueryIsThere() {
    assertTrue(ChatGptComposer.inConversation(listOf(bubble(200), box(), send), query))
    val mirror = UiNode(text = query, bounds = UiNode.Box(0, 900, 800, 1000))
    assertFalse(ChatGptComposer.inConversation(listOf(box(query), mirror, send), query))
    assertFalse(ChatGptComposer.inConversation(listOf(UiNode(text = query, visible = false), box()), query))
    assertFalse(ChatGptComposer.inConversation(listOf(UiNode(text = ""), box()), ""))
  }

  /**
   * 2026-12 audit, reported from a phone: ChatGPT showed the query, the person sent it, and Actividad said «No se
   * entregó». Not seeing a readable box in 12 s is unknown, never «not written».
   */
  @Test fun `a handoff that never saw ChatGPT's box ends uncertain, not failed`() {
    fun pending() = ChatGptHandoff.Pending(1, "¿cuántos votos tuvo?", autoSend = false, deadline = 12_000, requiresImage = false)
    assertEquals(ChatGptHandoff.Outcome.UNSEEN, ChatGptHandoff.timedOut(delivered = false, pending()))
    assertEquals(ChatGptHandoff.Outcome.SENT, ChatGptHandoff.timedOut(delivered = true, pending()))
    assertEquals(ChatGptHandoff.Outcome.PREPARED, ChatGptHandoff.timedOut(false, pending().apply { placed = true }))
    assertEquals(ChatGptHandoff.Outcome.UNSEEN, ChatGptHandoff.timedOut(false, pending().apply { composerSeenAt = 5; textWritten = true }))
    // Seen empty and nothing written (a moment for a late EXTRA_TEXT ran out): not written.
    assertEquals(ChatGptHandoff.Outcome.NOT_WRITTEN, ChatGptHandoff.timedOut(false, pending().apply { composerSeenAt = 5 }))
  }

  @Test fun `an empty box right after writing waits before it counts as not written`() {
    val pending = ChatGptHandoff.Pending(1, "hola", autoSend = true, deadline = 12_000, requiresImage = false)
      .apply { textWritten = true; writtenAt = 1_000 }
    assertFalse(ChatGptHandoff.writeSettled(pending, 1_080))
    assertTrue(ChatGptHandoff.writeSettled(pending, 1_000 + ChatGptHandoff.WRITE_SETTLE_MS))
  }

  @Test fun `a person who takes over keeps what Insto already saw, and reports it to its own attempt`() {
    fun pending() = ChatGptHandoff.Pending(7, "¿qué es RAG?", autoSend = true, deadline = 12_000, requiresImage = false,
      requestId = "r1", attempt = 2)
    // The query was in the box when the person touched ChatGPT: prepared, as with auto-send off.
    assertEquals(ChatGptHandoff.Outcome.PREPARED, ChatGptHandoff.takenOver(pending().apply { placed = true }))
    // Nothing seen yet: no evidence to report; the activity keeps «ChatGPT abierto» (uncertain).
    assertEquals(null, ChatGptHandoff.takenOver(pending()))
    assertEquals(null, ChatGptHandoff.takenOver(pending().apply { textWritten = true }))
    val reports = mutableListOf<Triple<String, Int, ChatGptHandoff.Outcome>>()
    ChatGptHandoff.routeObserver = { id, attempt, outcome -> reports += Triple(id, attempt, outcome) }
    try {
      val p = pending().apply { placed = true }
      ChatGptHandoff.report(ChatGptHandoff.takenOver(p)!!, p)
      assertEquals(listOf(Triple("r1", 2, ChatGptHandoff.Outcome.PREPARED)), reports)
    } finally { ChatGptHandoff.routeObserver = null }
  }
}
