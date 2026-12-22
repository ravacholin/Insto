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
    /**
     * Send was found by its place, not its label ([positionalSend]): no control of the composer carries a known Send
     * label. The driver acts on it only when two looks in a row agree.
     */
    val sendByPosition: Boolean = false,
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
      node.visible && node.enabled && node.isField && node.bounds.area > 0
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
    val byLabel = if (box == null) labelled else labelled.filter { near(nodes[it].bounds, box) }
    val byPosition = if (byLabel.isEmpty() && composer != null) positionalSend(nodes, composer) else null
    val sends = byPosition?.let(::listOf) ?: byLabel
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
      sendByPosition = byPosition != null && send != null,
    )
  }

  /** Labels of the composer's other controls: never taken for Send by their place. */
  private val notSendLabel = Regex(
    "\\b(voice|voz|audio|waveform|dictat\\w*|dictar|dictado|mic\\w*|micrófono|stop|detener|parar|cancel\\w*|add|agregar|" +
      "añadir|attach\\w*|adjuntar|upload|subir|model\\w*|modelo|tools?|herramientas?|search|buscar|camera|cámara|photos?|" +
      "fotos?|files?|archivos?|keyboard|teclado|menu|menú|more|más|options?|opciones|close|cerrar|plus|think\\w*|razon\\w*|" +
      // A label that says send but is not exactly Send («Send feedback») names another control.
      "send|enviar|feedback|comentarios?)\\b",
    RegexOption.IGNORE_CASE)

  /**
   * Send when no control carries a known Send label (a ChatGPT version that names it otherwise, or not at all): the one
   * button at the right end of the composer's bottom row. The composer's region is its card when there is one (the
   * smallest node holding the box that is not half the screen), else the box's own row and the row under it. The
   * button must be about square, no bigger than the row, offer a click, sit right of the box's middle and on or under
   * its first line, and carry none of the labels of the composer's other controls (voice, dictation, add, model…). It
   * is only ever used with the box holding exactly the query, which is when ChatGPT shows Send there; two buttons
   * equally at the right end are no answer.
   */
  private fun positionalSend(nodes: List<UiNode>, composer: Int): Int? {
    val box = nodes[composer].bounds
    val boxHeight = (box.bottom - box.top).coerceAtLeast(1)
    val screen = nodes.maxOfOrNull { it.bounds.bottom - it.bounds.top } ?: return null
    // Innermost first: a wrapper of the field alone holds no button, the card does; the row zone is the last resort.
    val regions = nodes.asSequence().map { it.bounds }
      .filter { it != box && it.contains(box) && (it.bottom - it.top) * 2 < screen }
      .distinct().sortedBy { it.area }.toList() +
      UiNode.Box(box.left, box.top, Int.MAX_VALUE, box.bottom + boxHeight * 2)
    val rowLimit = boxHeight * 3
    fun eligible(index: Int, region: UiNode.Box): Boolean {
      val node = nodes[index]
      val b = node.bounds
      val width = b.right - b.left
      val height = b.bottom - b.top
      return index != composer && node.visible && !node.editable && node.canClick && width > 0 && height > 0 &&
        region.contains(b) && !b.contains(box) && !box.contains(b) &&
        width * 10 >= height * 6 && width * 6 <= height * 10 && height <= rowLimit &&
        (b.left + b.right) / 2 > (box.left + box.right) / 2 && (b.top + b.bottom) / 2 >= box.top &&
        listOfNotNull(node.description, node.text).none { notSendLabel.containsMatchIn(it) }
    }
    for (region in regions) {
      val candidates = nodes.indices.filter { eligible(it, region) }.distinctBy { nodes[it].bounds }
      if (candidates.isEmpty()) continue
      val rightmost = candidates.maxOf { nodes[it].bounds.right }
      return candidates.filter { nodes[it].bounds.right >= rightmost - EDGE_TOLERANCE }.singleOrNull()
    }
    return null
  }

  /**
   * A structural description of the screen for the person's own diagnosis (Ajustes → Envío en ChatGPT →
   * «Compartir diagnóstico»): the editable fields, the controls that take a click and the ids ChatGPT exposes, with
   * their flags and bounds. Never a text: a field shows only its length and whether it is the query; a control's label
   * only when it is short and not part of the query. The marks name what [inspect] chose.
   */
  fun describe(nodes: List<UiNode>, expected: String, limit: Int = DESCRIBE_LINES): List<String> {
    val target = normalize(expected)
    val inspection = inspect(nodes, expected)
    val lines = mutableListOf<String>()
    for (index in nodes.indices) {
      val node = nodes[index]
      if (!node.visible) continue
      if (!node.isField && !node.canClick && node.id == null) continue
      val b = node.bounds
      val parts = mutableListOf("#$index ${node.className?.substringAfterLast('.') ?: "?"}")
      node.id?.let { parts += "id=$it" }
      if (node.isField) {
        val current = normalize(node.text)
        parts += "editable, ${current.length} caracteres, " + when (textOf(node, target)) {
          Text.EMPTY -> "vacío"
          Text.MATCHES -> "es la consulta"
          Text.OTHER -> "otro texto"
        }
        if (node.hint != null) parts += "con placeholder"
      } else {
        val label = listOfNotNull(node.description, node.text).firstOrNull { it.isNotBlank() }?.let(::normalize)
        when {
          label == null -> parts += "sin etiqueta"
          label.length <= LABEL_MAX && (target.isEmpty() || !target.contains(label, ignoreCase = true) || label.length < 4) ->
            parts += "«$label»"
          else -> parts += "etiqueta de ${label.length} caracteres"
        }
      }
      parts += listOfNotNull("clic".takeIf { node.clickable }, "ACTION_CLICK".takeIf { node.clickAction && !node.clickable },
        "deshabilitado".takeIf { !node.enabled }, "foco".takeIf { node.focused }).joinToString(" ")
      parts += "[${b.left},${b.top},${b.right},${b.bottom}]"
      when (index) {
        inspection.composer -> parts += "← caja"
        inspection.send -> parts += if (inspection.sendByPosition) "← Enviar (por posición)" else "← Enviar"
      }
      lines += parts.filter { it.isNotBlank() }.joinToString(" ")
      if (lines.size >= limit) { lines += "…"; break }
    }
    return lines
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
  private const val EDGE_TOLERANCE = 4
  private const val LABEL_MAX = 40
  private const val DESCRIBE_LINES = 80
  private val UiNode.canClick: Boolean get() = clickable || clickAction
  /** A text field: editable, or an EditText that does not say so (some Compose versions). */
  private val UiNode.isField: Boolean get() = editable || className?.endsWith("EditText") == true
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
      .also { pending = it; AutomationArmed.changed() }

  /** Claims the current handoff once, without consuming a newer request. */
  @Synchronized fun end(id: Long): Boolean {
    if (pending?.id != id) return false
    pending = null
    AutomationArmed.changed()
    return true
  }
}
