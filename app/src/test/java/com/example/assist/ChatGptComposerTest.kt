package com.example.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Insto reads of ChatGPT's composer before it writes or sends (1.75.0): fail closed on every doubt. */
class ChatGptComposerTest {
  private val query = "¿Qué dice este error?"
  private fun box(text: String?, hint: Boolean = false, top: Int = 900) =
    UiNode(className = "android.widget.EditText", text = text, editable = true, clickable = true, showingHint = hint,
      bounds = UiNode.Box(0, top, 800, top + 100))
  private fun send(label: String = "Send prompt", enabled: Boolean = true, left: Int = 900) =
    UiNode(className = "android.widget.Button", description = label, clickable = true, enabled = enabled,
      bounds = UiNode.Box(left, 900, left + 100, 1000))
  private val image = UiNode(className = "android.widget.ImageView", description = "Imagen", bounds = UiNode.Box(0, 700, 200, 880))
  private val addPhotos = UiNode(className = "android.widget.Button", description = "Agregar fotos y archivos", clickable = true,
    bounds = UiNode.Box(0, 1000, 100, 1100))

  @Test fun `the query, the image and one Send make it ready`() {
    val screen = listOf(image, box(query), send(), addPhotos)
    val inspection = ChatGptComposer.inspect(screen, query)
    assertEquals(1, inspection.composer)
    assertEquals(ChatGptComposer.Text.MATCHES, inspection.text)
    assertTrue(inspection.imageAttached)
    assertEquals(2, inspection.send)
    assertTrue(inspection.readyToSend)
  }

  @Test fun `spacing differences still match, any other text does not`() {
    assertEquals(ChatGptComposer.Text.MATCHES, ChatGptComposer.inspect(listOf(box("  ¿Qué dice\neste error? ")), query).text)
    assertEquals(ChatGptComposer.Text.OTHER, ChatGptComposer.inspect(listOf(box("Otro borrador")), query).text)
  }

  @Test fun `a hint or an empty box reads as empty`() {
    assertEquals(ChatGptComposer.Text.EMPTY, ChatGptComposer.inspect(listOf(box("Preguntá lo que quieras", hint = true)), query).text)
    assertEquals(ChatGptComposer.Text.EMPTY, ChatGptComposer.inspect(listOf(box(null)), query).text)
  }

  @Test fun `without a sign of the image it is not ready`() {
    val inspection = ChatGptComposer.inspect(listOf(box(query), send(), addPhotos), query)
    assertFalse(inspection.imageAttached)
    assertFalse(inspection.readyToSend)
  }

  @Test fun `two boxes or two Send buttons are ambiguous`() {
    assertNull(ChatGptComposer.inspect(listOf(image, box(query), box(query, top = 200), send()), query).composer)
    assertNull(ChatGptComposer.inspect(listOf(image, box(query), send(), send("Enviar", left = 600)), query).send)
  }

  @Test fun `a disabled Send, while the image uploads, is not ready`() {
    assertFalse(ChatGptComposer.inspect(listOf(image, box(query), send(enabled = false)), query).readyToSend)
  }

  @Test fun `other buttons are never taken for Send`() {
    assertNull(ChatGptComposer.inspect(listOf(image, box(query), send("Send feedback")), query).send)
  }

  @Test fun `a newer handoff is never ended by an older one`() {
    val first = ChatGptHandoff.arm("uno", autoSend = true, now = 0L)
    val second = ChatGptHandoff.arm("dos", autoSend = false, now = 0L)
    assertFalse(ChatGptHandoff.end(first.id))
    assertEquals(second, ChatGptHandoff.pending)
    assertTrue(ChatGptHandoff.end(second.id))
    assertNull(ChatGptHandoff.pending)
    assertFalse(ChatGptHandoff.end(second.id))
  }

  @Test fun `a text-only query needs no image but still exactly its text and one enabled Send`() {
    assertTrue(ChatGptComposer.inspect(listOf(box(query), send(), addPhotos), query).readyToSend(requiresImage = false))
    assertFalse(ChatGptComposer.inspect(listOf(box("Otro borrador"), send()), query).readyToSend(requiresImage = false))
    assertFalse(ChatGptComposer.inspect(listOf(box(query), send(enabled = false)), query).readyToSend(requiresImage = false))
    assertFalse(ChatGptComposer.inspect(listOf(box(query), box(query, top = 200), send()), query).readyToSend(requiresImage = false))
  }

  @Test fun `a text handoff is armed without an image and reports its outcome once per call`() {
    val outcomes = mutableListOf<Pair<ChatGptHandoff.Outcome, Boolean>>()
    ChatGptHandoff.observer = { outcome, textOnly -> outcomes += outcome to textOnly }
    try {
      val pending = ChatGptHandoff.arm("¿Qué es RAG?", autoSend = true, now = 0L, requiresImage = false)
      assertFalse(pending.requiresImage)
      ChatGptHandoff.report(ChatGptHandoff.Outcome.SENT, textOnly = true)
      assertEquals(listOf(ChatGptHandoff.Outcome.SENT to true), outcomes)
      assertTrue(ChatGptHandoff.end(pending.id))
    } finally { ChatGptHandoff.observer = null }
  }
}
