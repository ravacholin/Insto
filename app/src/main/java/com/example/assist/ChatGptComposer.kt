package com.example.assist

import java.text.Normalizer

/**
 * What Insto reads of ChatGPT's screen when it hands it a query ([ChatGptTextDispatcher]) or a screenshot with its query
 * ([ChatGptImageDispatcher]): the message box, its text, whether the image is attached to that box, the Send button and
 * how many messages of the conversation already hold the query. Pure: it decides on detached [UiNode] snapshots, so the
 * accessibility driver ([ChatGptHandoffDriver]) acts only on the node it names, and tests use synthetic screens.
 *
 * Fail closed: two message boxes that nothing tells apart, two Send buttons next to the box, an image that is not inside
 * the composer, or a Send label on something that cannot be clicked are «not found», never a guess. No resource id of
 * ChatGPT is assumed: none was observed on a device yet (docs/ENRUTAMIENTO-SEMANTICO.md «Validación en un teléfono»),
 * so the box is the editable field and Send is an exact label (English or Spanish) on a clickable node or on the
 * content of one. A button with an arrow and no such label is never taken for Send.
 *
 * Nothing here is ever logged: the composer holds the person's private query.
 */
internal object ChatGptComposer {
  const val PACKAGE = "com.openai.chatgpt"

  enum class Text { EMPTY, MATCHES, OTHER }

  /** One look at the screen. Indexes point into the list given to [inspect]; null when absent or ambiguous. */
  data class Inspection(
    val composer: Int?,
    val text: Text,
    val imageAttached: Boolean,
    /** The one enabled Send of the composer. */
    val send: Int?,
    /** A Send of the composer is there but disabled (an image still uploading, a box ChatGPT has not taken yet). */
    val sendDisabled: Boolean = false,
    /** Messages outside the box whose whole text is the query: compared between looks, never alone. */
    val copies: Int = 0,
  ) {
    /** Everything the automatic send needs: one box with exactly the query, the image, and one enabled Send. */
    val readyToSend: Boolean get() = readyToSend(requiresImage = true)

    /** A text-only query (1.83.0) needs no image: one box with exactly the query and one enabled Send. */
    fun readyToSend(requiresImage: Boolean): Boolean =
      composer != null && text == Text.MATCHES && (imageAttached || !requiresImage) && send != null
  }

  private val sendLabel = Regex("^(send|send message|send prompt|enviar|enviar mensaje|enviar prompt)$", RegexOption.IGNORE_CASE)
  /** Words of an attached image's preview («Image», «Imagen 1», «Quitar imagen», the file's own name). */
  private val imageLabel = Regex("\\b(image|imagen|photo|foto|picture|attachment|adjunto|archivo adjunto)\\b|captura-[^\\s]*\\.jpe?g",
    RegexOption.IGNORE_CASE)
  /** Controls that offer to add one («Add photos», «Agregar fotos y archivos», «Cámara»): not an attached image. */
  private val addLabel = Regex("\\b(add|agregar|añadir|attach|adjuntar|upload|subir|camera|cámara|choose|elegir|take|tomar|create|crear|generate|generar)\\b",
    RegexOption.IGNORE_CASE)
  /** Every kind of blank, the no-break ones included, is one space for the comparison. */
  private val blanks = Regex("[\\s\\u00A0\\u2007\\u202F\\u2028\\u2029]+")

  /**
   * The text as compared, never as sent: Unicode in one form (an «é» typed or composed is the same), blanks collapsed
   * (ChatGPT may rewrap a long or multiline query), ends trimmed. What Insto writes is always the original.
   */
  fun normalize(text: String?): String =
    Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFC).replace(blanks, " ").trim()

  /** Before filling an empty composer: whether the query is visible as a message (kept for callers and tests). */
  fun alreadyVisible(nodes: List<UiNode>, composer: Int, expected: String): Boolean =
    copies(nodes, listOf(nodes[composer].bounds), normalize(expected)) > 0

  fun inspect(nodes: List<UiNode>, expected: String): Inspection {
    val target = normalize(expected)
    val boxes = nodes.indices.filter { index ->
      val node = nodes[index]
      node.visible && node.enabled && node.editable && node.bounds.area > 0
    }.distinctBy { nodes[it].bounds }
    // Send labels first: with two editable fields, the one next to Send is the composer.
    val labelled = sendCandidates(nodes)
    val composer = when {
      boxes.size <= 1 -> boxes.singleOrNull()
      else -> boxes.singleOrNull { nodes[it].focused }
        ?: boxes.filter { box -> labelled.any { near(nodes[it].bounds, nodes[box].bounds) } }.singleOrNull()
    }
    val text = composer?.let { index -> textOf(nodes[index], target) } ?: Text.OTHER
    val box = composer?.let { nodes[it].bounds }
    val sends = if (box == null) labelled else labelled.filter { near(nodes[it].bounds, box) }
    val enabled = sends.filter { nodes[it].enabled }
    val send = enabled.singleOrNull()
    val card = if (box != null && sends.size == 1) card(nodes, box, nodes[sends.single()].bounds) else null
    val image = card != null && nodes.indices.any { index ->
      val node = nodes[index]
      if (!node.visible || node.editable || index == composer) return@any false
      if (!card.contains(node.bounds) || box!!.contains(node.bounds)) return@any false
      val label = listOfNotNull(node.description, node.text).joinToString(" ")
      label.isNotBlank() && imageLabel.containsMatchIn(label) && !addLabel.containsMatchIn(label)
    }
    val outside = listOfNotNull(card, box)
    return Inspection(
      composer = composer,
      text = text,
      imageAttached = image,
      send = send,
      sendDisabled = send == null && enabled.isEmpty() && sends.size == 1,
      copies = copies(nodes, outside, target),
    )
  }

  private fun textOf(node: UiNode, target: String): Text {
    val current = normalize(node.text)
    val hint = normalize(node.hint)
    return when {
      node.showingHint || current.isEmpty() || (hint.isNotEmpty() && current == hint) -> Text.EMPTY
      current == target -> Text.MATCHES
      else -> Text.OTHER
    }
  }

  /**
   * Every distinct node that a Send label names and that can take a click: the labelled node itself, or the smallest
   * clickable node that holds it and is no bigger than a button around it (Compose may put the label on the icon).
   */
  private fun sendCandidates(nodes: List<UiNode>): List<Int> = nodes.indices.mapNotNull { index ->
    val node = nodes[index]
    if (!node.visible || node.editable) return@mapNotNull null
    val labelled = listOfNotNull(node.description, node.text).any { sendLabel.matches(normalize(it)) }
    if (!labelled) return@mapNotNull null
    if (node.canClick) return@mapNotNull index
    nodes.indices.filter { other ->
      val candidate = nodes[other]
      other != index && candidate.visible && candidate.canClick && !candidate.editable &&
        candidate.bounds.contains(node.bounds) && candidate.bounds.area <= node.bounds.area.coerceAtLeast(1) * BUTTON_GROWTH
    }.minByOrNull { nodes[it].bounds.area }
  }.distinctBy { nodes[it].bounds }

  /**
   * A Send that belongs to [box]: on its row or right under it (an expanded box keeps Send at its bottom corner). The
   * margins grow with the box, so they hold at any density.
   */
  private fun near(send: UiNode.Box, box: UiNode.Box): Boolean {
    val height = (box.bottom - box.top).coerceAtLeast(1)
    val centerY = (send.top + send.bottom) / 2
    return centerY >= box.top - height && centerY <= box.bottom + height + (send.bottom - send.top)
  }

  /**
   * The composer's card: the smallest node that holds both the box and its Send, when it is not the whole screen. An
   * attachment counts only inside it, so an image of the conversation is never taken for the new one.
   */
  private fun card(nodes: List<UiNode>, box: UiNode.Box, send: UiNode.Box): UiNode.Box? {
    val screen = nodes.maxOfOrNull { it.bounds.bottom - it.bounds.top } ?: return null
    return nodes.asSequence().map { it.bounds }
      .filter { it.contains(box) && it.contains(send) && (it.bottom - it.top) * 2 < screen }
      .minByOrNull { it.area }
  }

  /** Messages that hold exactly the query, outside the composer: the innermost of nested copies counts once. */
  private fun copies(nodes: List<UiNode>, outside: List<UiNode.Box>, target: String): Int {
    if (target.isEmpty()) return 0
    val holding = nodes.filter { node ->
      node.visible && !node.editable && outside.none { it.contains(node.bounds) } &&
        listOfNotNull(node.text, node.description).any { normalize(it) == target }
    }.distinctBy { it.bounds }
    return holding.count { outer -> holding.none { inner -> inner.bounds != outer.bounds && outer.bounds.contains(inner.bounds) } }
  }

  private const val BUTTON_GROWTH = 9
  private val UiNode.canClick: Boolean get() = clickable || clickAction
  private val UiNode.Box.area: Long get() = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)
  private fun UiNode.Box.contains(other: UiNode.Box): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
}

/**
 * The one ChatGPT handoff in flight: armed by the panel right before ChatGPT opens, read and ended by the
 * accessibility driver. A new handoff replaces the old one; nothing survives the process. Closing the pill does not
 * end it: only the driver does (sent, left for the person, the person's own touch, or the deadline).
 */
internal object ChatGptHandoff {
  /** Long enough for a cold start of ChatGPT on a slow phone; an image also waits for its upload. */
  const val WINDOW_MS = 15_000L
  const val IMAGE_WINDOW_MS = 20_000L

  class Pending(val id: Long, val text: String, val autoSend: Boolean, val deadline: Long, val requiresImage: Boolean,
    val armedAt: Long = deadline - WINDOW_MS)

  @Volatile var pending: Pending? = null
    private set
  private var next = 0L

  @Synchronized fun arm(text: String, autoSend: Boolean, now: Long, requiresImage: Boolean = true): Pending =
    Pending(++next, text, autoSend, now + if (requiresImage) IMAGE_WINDOW_MS else WINDOW_MS, requiresImage, now)
      .also { pending = it }

  /** Claims the current handoff once, without consuming a newer request. */
  @Synchronized fun end(id: Long): Boolean {
    if (pending?.id != id) return false
    pending = null
    return true
  }
}
