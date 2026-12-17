package com.example.assist

/**
 * What Insto reads of ChatGPT's screen after handing it a screenshot ([ChatGptImageDispatcher]): the message box, its
 * text, whether an image is attached and the Send button. Pure: it decides on detached [UiNode] snapshots, so the
 * accessibility driver ([ChatGptHandoffDriver]) acts only on the node it names, and tests use synthetic screens.
 *
 * Fail closed: two message boxes, two Send buttons, or no sign of the image are «not verified», never a guess.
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
    val send: Int?,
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

  /** Before filling an empty composer, avoid writing a query already visible as a message. */
  fun alreadyVisible(nodes: List<UiNode>, composer: Int, expected: String): Boolean {
    val target = normalize(expected)
    val box = nodes[composer].bounds
    return target.isNotEmpty() && nodes.any { node ->
      val bounds = node.bounds
      val insideComposer = bounds.left >= box.left && bounds.top >= box.top &&
        bounds.right <= box.right && bounds.bottom <= box.bottom
      node.visible && !node.editable && !insideComposer &&
        (normalize(node.text) == target || normalize(node.description) == target)
    }
  }

  fun normalize(text: String?): String = text.orEmpty().trim().replace(Regex("\\s+"), " ")

  fun inspect(nodes: List<UiNode>, expected: String): Inspection {
    val boxes = nodes.indices.filter { nodes[it].visible && nodes[it].enabled && nodes[it].editable }
      .distinctBy { nodes[it].bounds }
    val composer = boxes.singleOrNull()
    val text = composer?.let { index ->
      val node = nodes[index]
      val current = if (node.showingHint) "" else normalize(node.text)
      when {
        current.isEmpty() -> Text.EMPTY
        current == normalize(expected) -> Text.MATCHES
        else -> Text.OTHER
      }
    } ?: Text.OTHER
    val sends = nodes.indices.filter { index ->
      val node = nodes[index]
      node.visible && node.enabled && node.clickable && !node.editable &&
        (node.description?.let { sendLabel.matches(normalize(it)) } == true ||
          node.text?.let { sendLabel.matches(normalize(it)) } == true)
    }.distinctBy { nodes[it].bounds }
    val image = nodes.indices.any { index ->
      val node = nodes[index]
      if (!node.visible || node.editable || index == composer) return@any false
      val label = listOfNotNull(node.description, node.text).joinToString(" ")
      label.isNotBlank() && imageLabel.containsMatchIn(label) && !addLabel.containsMatchIn(label)
    }
    return Inspection(composer, text, image, sends.singleOrNull())
  }
}

/**
 * The one ChatGPT handoff in flight: armed by the panel right before ChatGPT opens, read and ended by the
 * accessibility driver. A new handoff replaces the old one; nothing survives the process.
 */
internal object ChatGptHandoff {
  private const val WINDOW_MS = 12_000L

  class Pending(val id: Long, val text: String, val autoSend: Boolean, val deadline: Long, val requiresImage: Boolean) {
    var composerSeenAt = 0L
    var writtenAt: Long? = null
    var matchedAt = 0L
  }

  @Volatile var pending: Pending? = null
    private set
  private var next = 0L

  @Synchronized fun arm(text: String, autoSend: Boolean, now: Long, requiresImage: Boolean = true): Pending =
    Pending(++next, text, autoSend, now + WINDOW_MS, requiresImage).also { pending = it }

  /** Claims the current handoff once, without consuming a newer request. */
  @Synchronized fun end(id: Long): Boolean {
    if (pending?.id != id) return false
    pending = null
    return true
  }
}
