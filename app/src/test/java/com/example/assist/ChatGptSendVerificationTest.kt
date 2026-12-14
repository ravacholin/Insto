package com.example.assist

import org.junit.Assert.assertEquals
import org.junit.Test

/** An empty composer after Send is not evidence of delivery (1.84.0): the message or the answer must be seen. */
class ChatGptSendVerificationTest {
  private val query = "¿Qué es RAG?"
  private fun box(text: String = "", hint: Boolean = text.isEmpty()) =
    UiNode(text = if (hint) "Preguntá lo que quieras" else text, editable = true, clickable = true, showingHint = hint,
      bounds = UiNode.Box(0, 900, 800, 1000))
  private val send = UiNode(description = "Enviar", clickable = true, bounds = UiNode.Box(800, 900, 900, 1000))

  @Test fun anEmptyBoxAloneIsUncertain() {
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, ChatGptComposer.afterSend(listOf(box(), send), query))
  }

  @Test fun theMessageInTheConversationOrTheStopControlIsEvidence() {
    val bubble = UiNode(text = query, bounds = UiNode.Box(100, 200, 700, 260))
    assertEquals(ChatGptComposer.AfterSend.SENT, ChatGptComposer.afterSend(listOf(bubble, box(), send), query))
    val stop = UiNode(description = "Detener generación", clickable = true, bounds = UiNode.Box(800, 900, 900, 1000))
    assertEquals(ChatGptComposer.AfterSend.SENT, ChatGptComposer.afterSend(listOf(box(), stop), query))
  }

  @Test fun theQueryStillInTheBoxWasNotSentAndAnotherTextIsUncertain() {
    assertEquals(ChatGptComposer.AfterSend.NOT_SENT, ChatGptComposer.afterSend(listOf(box(query), send), query))
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, ChatGptComposer.afterSend(listOf(box("otro borrador"), send), query))
    // No composer at all (another screen): never «sent».
    assertEquals(ChatGptComposer.AfterSend.UNCERTAIN, ChatGptComposer.afterSend(listOf(UiNode(text = query)), query))
  }
}
