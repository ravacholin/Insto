package com.example.assist

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Insto reads of ChatGPT's composer before it writes or sends: fail closed on every doubt. The screens are
 * synthetic (no ChatGPT resource id is assumed), shaped like ChatGPT's composer card: attachments on top, the box,
 * and Send next to it, under the conversation.
 */
class ChatGptComposerTest {
  private val query = "¿Qué dice este error?"
  private val root = UiNode(className = "android.widget.FrameLayout", bounds = UiNode.Box(0, 0, 1080, 2400))
  private val card = UiNode(className = "android.view.View", bounds = UiNode.Box(0, 1750, 1080, 2100))
  private fun box(text: String?, hint: Boolean = false, top: Int = 1950, focused: Boolean = false, hintText: String? = null) =
    UiNode(className = "android.widget.EditText", text = text, editable = true, clickable = true, showingHint = hint,
      focused = focused, hint = hintText, bounds = UiNode.Box(40, top, 900, top + 100))
  private fun send(label: String = "Send prompt", enabled: Boolean = true, left: Int = 920, top: Int = 1960) =
    UiNode(className = "android.widget.Button", description = label, clickable = true, enabled = enabled,
      bounds = UiNode.Box(left, top, left + 120, top + 80))
  private val image = UiNode(className = "android.widget.ImageView", description = "Imagen", bounds = UiNode.Box(40, 1770, 200, 1930))
  private val addPhotos = UiNode(className = "android.widget.Button", description = "Agregar fotos y archivos", clickable = true,
    bounds = UiNode.Box(40, 2060, 120, 2095))
  private fun message(text: String, top: Int = 400) = UiNode(className = "android.widget.TextView", text = text,
    bounds = UiNode.Box(100, top, 1000, top + 150))

  @After fun reset() { ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) } }

  @Test fun `the query, the image and one Send make it ready`() {
    val screen = listOf(root, card, image, box(query), send(), addPhotos)
    val inspection = ChatGptComposer.inspect(screen, query)
    assertEquals(3, inspection.composer)
    assertEquals(ChatGptComposer.Text.MATCHES, inspection.text)
    assertTrue(inspection.imageAttached)
    assertEquals(4, inspection.send)
    assertTrue(inspection.readyToSend)
  }

  @Test fun `a short query, alone, is ready without an image`() {
    val inspection = ChatGptComposer.inspect(listOf(root, card, box(query), send()), query)
    assertTrue(inspection.readyToSend(requiresImage = false))
    assertFalse(inspection.readyToSend(requiresImage = true))
  }

  @Test fun `a query far longer than 512 characters is compared whole`() {
    val long = buildString { repeat(40) { append("Línea $it: fun main() { println(\"¡hola, 世界! 🚀\") }\n") } }
    assertTrue(long.length > 1_500)
    assertEquals(ChatGptComposer.Text.MATCHES, ChatGptComposer.inspect(listOf(root, card, box(long), send()), long).text)
    // The same text cut where a 512-character snapshot used to cut it is another text: never taken for the query.
    assertEquals(ChatGptComposer.Text.OTHER, ChatGptComposer.inspect(listOf(root, card, box(long.take(512)), send()), long).text)
    assertEquals(ChatGptComposer.Text.OTHER, ChatGptComposer.inspect(listOf(root, card, box(long + "más"), send()), long).text)
  }

  @Test fun `spacing, line breaks, no-break spaces and Unicode forms still match, any other text does not`() {
    assertEquals(ChatGptComposer.Text.MATCHES, ChatGptComposer.inspect(listOf(box("  ¿Qué dice\neste error? ")), query).text)
    assertEquals(ChatGptComposer.Text.MATCHES, ChatGptComposer.inspect(listOf(box("¿Qué\u00A0dice\r\neste error?")), query).text)
    val decomposed = "¿Que\u0301 dice este error?"
    assertEquals(ChatGptComposer.Text.MATCHES, ChatGptComposer.inspect(listOf(box(decomposed)), query).text)
    assertEquals(ChatGptComposer.Text.OTHER, ChatGptComposer.inspect(listOf(box("Otro borrador")), query).text)
    assertEquals(ChatGptComposer.Text.OTHER, ChatGptComposer.inspect(listOf(box("¿Que dice este error?")), query).text)
  }

  @Test fun `a hint, an empty box or a box whose text is its own placeholder reads as empty`() {
    assertEquals(ChatGptComposer.Text.EMPTY, ChatGptComposer.inspect(listOf(box("Preguntá lo que quieras", hint = true)), query).text)
    assertEquals(ChatGptComposer.Text.EMPTY, ChatGptComposer.inspect(listOf(box(null)), query).text)
    assertEquals(ChatGptComposer.Text.EMPTY,
      ChatGptComposer.inspect(listOf(box("Ask anything", hintText = "Ask anything")), query).text)
  }

  @Test fun `without a sign of the image in the composer it is not ready`() {
    val inspection = ChatGptComposer.inspect(listOf(root, card, box(query), send(), addPhotos), query)
    assertFalse(inspection.imageAttached)
    assertFalse(inspection.readyToSend)
  }

  @Test fun `an image of the conversation is not the attachment`() {
    val history = UiNode(className = "android.widget.ImageView", description = "Imagen", bounds = UiNode.Box(100, 1400, 600, 1700))
    assertFalse(ChatGptComposer.inspect(listOf(root, history, card, box(query), send()), query).imageAttached)
    // Without a composer card to hold it, no image counts: the send waits instead of guessing.
    assertFalse(ChatGptComposer.inspect(listOf(root, image, box(query), send()), query).imageAttached)
  }

  @Test fun `two boxes or two Send buttons next to the box are ambiguous`() {
    assertNull(ChatGptComposer.inspect(listOf(root, image, box(query), box(query, top = 200), send(), send(top = 210)), query).composer)
    assertNull(ChatGptComposer.inspect(listOf(root, card, image, box(query), send(), send("Enviar", left = 600)), query).send)
  }

  @Test fun `with several editable fields, the focused one or the one next to Send is the composer`() {
    val search = box(null, top = 100)
    assertEquals(2, ChatGptComposer.inspect(listOf(root, search, box(query, focused = true), send()), query).composer)
    // The keyboard is closed and nothing has focus: the box beside Send is still the composer.
    assertEquals(2, ChatGptComposer.inspect(listOf(root, search, box(query), send()), query).composer)
  }

  @Test fun `with the keyboard open the composer moves up and is still found`() {
    val raised = listOf(root, card.copy(bounds = UiNode.Box(0, 900, 1080, 1250)), box(query, top = 1100), send(top = 1110))
    val inspection = ChatGptComposer.inspect(raised, query)
    assertTrue(inspection.readyToSend(requiresImage = false))
  }

  @Test fun `a Send label on the icon inside a clickable button names the button`() {
    val button = UiNode(className = "android.view.View", clickable = true, bounds = UiNode.Box(920, 1960, 1040, 2040))
    val icon = UiNode(className = "android.view.View", description = "Enviar", bounds = UiNode.Box(950, 1980, 1010, 2020))
    assertEquals(3, ChatGptComposer.inspect(listOf(root, box(query), card, button, icon), query).send)
    // A node offering ACTION_CLICK without saying it is clickable (Compose) is a button too.
    val compose = send().copy(clickable = false, clickAction = true)
    assertEquals(2, ChatGptComposer.inspect(listOf(root, box(query), compose), query).send)
  }

  @Test fun `a disabled Send, while the image uploads, is not ready and says so`() {
    val inspection = ChatGptComposer.inspect(listOf(root, card, image, box(query), send(enabled = false)), query)
    assertFalse(inspection.readyToSend)
    assertNull(inspection.send)
    assertTrue(inspection.sendDisabled)
  }

  @Test fun `other buttons are never taken for Send`() {
    assertNull(ChatGptComposer.inspect(listOf(root, image, box(query), send("Send feedback")), query).send)
    // An arrow with no label is Send only by its place, which the driver confirms over two looks; a voice button never.
    val arrow = send(label = "").copy(description = null)
    assertTrue(ChatGptComposer.inspect(listOf(root, box(query), arrow), query).sendByPosition)
    assertNull(ChatGptComposer.inspect(listOf(root, box(query), arrow.copy(bounds = UiNode.Box(0, 1960, 30, 2040))), query).send)
    assertNull(ChatGptComposer.inspect(listOf(root, box(query), send("Start voice mode")), query).send)
    // A Send far from the box (another screen's toolbar) is not the composer's.
    assertNull(ChatGptComposer.inspect(listOf(root, box(query), send(top = 50)), query).send)
  }

  @Test fun `copies of the query in the conversation are counted outside the composer only`() {
    val screen = listOf(root, message(query), message("Otra cosa", top = 700), card, box(query), send())
    assertEquals(1, ChatGptComposer.inspect(screen, query).copies)
    // A message and its own text node are one copy.
    val bubble = UiNode(className = "android.view.View", description = query, bounds = UiNode.Box(50, 380, 1050, 580))
    assertEquals(1, ChatGptComposer.inspect(listOf(root, bubble, message(query), card, box(null), send()), query).copies)
    assertEquals(0, ChatGptComposer.inspect(listOf(root, card, box(query), send()), query).copies)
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

  @Test fun `an image handoff waits longer than a text one`() {
    val text = ChatGptHandoff.arm("uno", autoSend = true, now = 1_000L, requiresImage = false)
    assertEquals(1_000L + ChatGptHandoff.WINDOW_MS, text.deadline)
    assertEquals(1_000L, text.armedAt)
    val image = ChatGptHandoff.arm("dos", autoSend = true, now = 1_000L, requiresImage = true)
    assertEquals(1_000L + ChatGptHandoff.IMAGE_WINDOW_MS, image.deadline)
  }

  @Test fun `a text-only query needs no image but still exactly its text and one enabled Send`() {
    assertTrue(ChatGptComposer.inspect(listOf(box(query), send(), addPhotos), query).readyToSend(requiresImage = false))
    assertFalse(ChatGptComposer.inspect(listOf(box("Otro borrador"), send()), query).readyToSend(requiresImage = false))
    assertFalse(ChatGptComposer.inspect(listOf(box(query), send(enabled = false)), query).readyToSend(requiresImage = false))
    assertFalse(ChatGptComposer.inspect(listOf(box(query), box(query, top = 200), send(), send(top = 210)), query)
      .readyToSend(requiresImage = false))
  }

  @Test fun `fallback avoids inserting a second copy of a query already on screen`() {
    val empty = box(null)
    val shown = message(query)
    assertTrue(ChatGptComposer.alreadyVisible(listOf(empty, shown), 0, query))
    assertFalse(ChatGptComposer.alreadyVisible(listOf(empty, shown.copy(text = "Otra consulta")), 0, query))
    assertFalse(ChatGptComposer.alreadyVisible(listOf(empty, shown.copy(bounds = empty.bounds)), 0, query))
  }

  /**
   * Shaped after a real screenshot of ChatGPT on a Motorola (Android 16, Gboard open, December 2026): the box with the
   * query, then a row with «+», the model chip, dictation and a round Send with an arrow. The labels of those controls
   * were not observable in the screenshot, so Send carries none here.
   */
  private val phoneRoot = UiNode(bounds = UiNode.Box(0, 0, 918, 1999))
  private val phoneCard = UiNode(className = "android.view.View", bounds = UiNode.Box(22, 1153, 896, 1373))
  private fun phoneBox(text: String?) = UiNode(className = "android.widget.EditText", text = text, editable = true,
    focused = true, bounds = UiNode.Box(40, 1180, 870, 1280))
  private val plus = UiNode(className = "android.view.View", clickable = true, bounds = UiNode.Box(40, 1302, 95, 1357))
  private val chip = UiNode(className = "android.view.View", text = "6.2 Sol High", clickable = true,
    bounds = UiNode.Box(115, 1305, 300, 1355))
  private val dictate = UiNode(className = "android.view.View", description = "Dictate", clickable = true,
    bounds = UiNode.Box(735, 1301, 790, 1357))
  private val roundSend = UiNode(className = "android.view.View", clickable = true, bounds = UiNode.Box(820, 1301, 875, 1357))
  private val phoneQuery = "a qué hora, qué día y quien televisa la despedida de Tévez?"
  private fun phone(vararg extra: UiNode, box: String? = phoneQuery) =
    listOf(phoneRoot, message("Morning! What’s on the agenda today?", top = 620), phoneCard, phoneBox(box), plus, chip) + extra

  @Test fun `without a known label, Send is the round button at the right end of the composer`() {
    val screen = phone(dictate, roundSend)
    val inspection = ChatGptComposer.inspect(screen, phoneQuery)
    assertEquals(screen.indexOf(roundSend), inspection.send)
    assertTrue(inspection.sendByPosition)
    assertTrue(inspection.readyToSend(requiresImage = false))
  }

  @Test fun `a known label wins over the place`() {
    val labelled = roundSend.copy(description = "Send prompt")
    val inspection = ChatGptComposer.inspect(phone(dictate, labelled), phoneQuery)
    assertFalse(inspection.sendByPosition)
    assertTrue(inspection.readyToSend(requiresImage = false))
  }

  @Test fun `by its place, voice, dictation, the model chip or two buttons at the end are never Send`() {
    // With the box empty ChatGPT shows voice mode where Send goes; it is excluded by its label.
    val voice = roundSend.copy(description = "Start voice mode")
    assertNull(ChatGptComposer.inspect(phone(dictate, voice), phoneQuery).send)
    assertNull(ChatGptComposer.inspect(phone(dictate.copy(bounds = roundSend.bounds)), phoneQuery).send)
    assertNull(ChatGptComposer.inspect(phone(chip.copy(bounds = UiNode.Box(600, 1305, 875, 1355))), phoneQuery).send)
    val twin = roundSend.copy(bounds = UiNode.Box(822, 1240, 875, 1296))
    assertNull(ChatGptComposer.inspect(phone(roundSend, twin), phoneQuery).send)
    // Left of the box's middle («+»): never.
    assertNull(ChatGptComposer.inspect(phone(), phoneQuery).send)
  }

  @Test fun `a disabled round button is waited for`() {
    val inspection = ChatGptComposer.inspect(phone(dictate, roundSend.copy(enabled = false)), phoneQuery)
    assertNull(inspection.send)
    assertTrue(inspection.sendDisabled)
  }

  @Test fun `an EditText that does not say it is editable is still the composer`() {
    val screen = phone(dictate, roundSend).map { if (it.className == "android.widget.EditText") it.copy(editable = false) else it }
    assertTrue(ChatGptComposer.inspect(screen, phoneQuery).readyToSend(requiresImage = false))
  }

  @Test fun `the description of the screen carries no text of the person's`() {
    val screen = phone(dictate, roundSend) + UiNode(description = phoneQuery, clickable = true, bounds = UiNode.Box(100, 400, 800, 500))
    val lines = ChatGptComposer.describe(screen, phoneQuery)
    val all = lines.joinToString("\n")
    assertFalse(all, all.contains("Tévez"))
    assertFalse(all.contains("Morning"))
    assertTrue(all, lines.any { it.contains("editable") && it.contains("es la consulta") && it.contains("← caja") })
    assertTrue(all, lines.any { it.contains("← Enviar (por posición)") })
    assertTrue(all, lines.any { it.contains("«Dictate»") })
  }
}
