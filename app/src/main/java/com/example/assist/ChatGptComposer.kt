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

  /**
   * What a look after tapping Send shows (1.84.0, differential since 1.85.0). An empty box alone is not evidence:
   * ChatGPT may clear it on a failed send, a new conversation or a closed composer. A node with the query is not either:
   * the same question may already be in the conversation. [SENT] needs the box emptied by the tap and a change against
   * the look right before it ([atTap]): one more copy of the query in the conversation, or the control to stop an answer
   * that was not there. [NOT_SENT]: the box still holds exactly the query (the tap did not take). Anything else is
   * [UNCERTAIN].
   */
  enum class AfterSend { SENT, NOT_SENT, UNCERTAIN }

  private val stopLabel = Regex("^(stop|stop generating|stop streaming|stop response|detener|detener generación|" +
    "detener respuesta|dejar de generar)$", RegexOption.IGNORE_CASE)

  fun afterSend(nodes: List<UiNode>, expected: String, atTap: Evidence): AfterSend {
    val inspection = inspect(nodes, expected)
    if (inspection.composer != null && inspection.text == Text.MATCHES) return AfterSend.NOT_SENT
    if (inspection.composer == null || inspection.text != Text.EMPTY) return AfterSend.UNCERTAIN
    if (normalize(expected).isEmpty()) return AfterSend.UNCERTAIN
    val now = evidence(nodes, expected)
    val newCopy = now.copies > atTap.copies && comparable(atTap, now)
    val newAnswer = now.answering && !atTap.answering
    return if (newCopy || newAnswer) AfterSend.SENT else AfterSend.UNCERTAIN
  }

  /**
   * One look at the conversation for [Evidence] (1.85.0): how many distinct message nodes hold exactly the query
   * (outside any text box, innermost only, so a bubble and its text count once), whether an answer is being written,
   * and a few other texts on screen to tell one conversation from another. Never logged.
   */
  data class Evidence(val copies: Int, val answering: Boolean, val context: Set<String> = emptySet())

  fun evidence(nodes: List<UiNode>, expected: String): Evidence {
    val target = normalize(expected)
    val boxes = nodes.filter { it.visible && it.editable }.map { it.bounds }
    fun inBox(node: UiNode) = boxes.any { box -> contains(box, node.bounds) }
    fun holds(node: UiNode) = listOfNotNull(node.text, node.description).any { normalize(it) == target }
    val holding = if (target.isEmpty()) emptyList()
      else nodes.filter { it.visible && !it.editable && holds(it) && !inBox(it) }.distinctBy { it.bounds }
    val innermost = holding.filter { outer -> holding.none { inner -> inner !== outer && inner.bounds != outer.bounds &&
      contains(outer.bounds, inner.bounds) } }
    val answering = nodes.any { node ->
      node.visible && !node.editable && listOfNotNull(node.description, node.text).any { stopLabel.matches(normalize(it)) }
    }
    val context = nodes.asSequence().filter { it.visible && !it.editable && !inBox(it) }
      .mapNotNull { it.text ?: it.description }.map(::normalize)
      .filter { it.length >= CONTEXT_MIN && it != target }.distinct().take(CONTEXT_MAX).toSet()
    return Evidence(innermost.size, answering, context)
  }

  /**
   * Whether two looks show the same conversation, as far as their texts tell: they share a text, or the earlier one had
   * none (a new chat). A switch to another conversation that holds the same question is never a delivery.
   */
  fun sameConversation(earlier: Evidence, later: Evidence): Boolean =
    earlier.context.isEmpty() || earlier.context.any { it in later.context }

  /**
   * Whether a later look may be compared with an earlier one by its copies. With no copy before, a new chat's texts
   * (suggestions) go away when the message is sent, so any conversation will do; with copies before, a later look
   * counts only in the same conversation ([sameConversation]).
   */
  fun comparable(earlier: Evidence, later: Evidence): Boolean = earlier.copies == 0 || sameConversation(earlier, later)

  private fun contains(outer: UiNode.Box, inner: UiNode.Box) = inner.left >= outer.left && inner.top >= outer.top &&
    inner.right <= outer.right && inner.bottom <= outer.bottom

  private const val CONTEXT_MIN = 12
  private const val CONTEXT_MAX = 40

  /**
   * Whether the query is in the conversation at all: a visible node outside any text box with exactly the query, and no
   * box holding it. Since 1.85.0 this alone is never taken as a delivery (the same question may have been asked before):
   * [ChatGptHandoff.Pending.observe] compares looks of the same attempt.
   */
  fun inConversation(nodes: List<UiNode>, expected: String): Boolean {
    val target = normalize(expected)
    if (target.isEmpty()) return false
    fun holds(node: UiNode) = listOfNotNull(node.text, node.description).any { normalize(it) == target }
    if (nodes.any { it.editable && !it.showingHint && holds(it) }) return false
    return nodes.any { it.visible && !it.editable && holds(it) }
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
  /** How long the driver looks for ChatGPT's composer before leaving the query in the clipboard. */
  const val WINDOW_MS = 12_000L

  /**
   * How a handoff ended, as far as Insto can see. Only [SENT] says the message left: an opened ChatGPT is never «sent».
   * [UNCONFIRMED]: Send was tapped once and its effect could not be verified; it is never tapped again.
   * [UNSEEN] (2026-12 audit): ChatGPT opened with the query, but Insto never saw it in a message box it could read
   * (no single box, or a write it could not see take). Uncertain: the person may well see it written and send it.
   * Before, this was reported as [NOT_WRITTEN] («No se entregó») after the 12 s window, even when the query was there.
   */
  enum class Outcome { SENT, PREPARED, NOT_WRITTEN, OTHER_TEXT, UNCONFIRMED, UNSEEN }

  /**
   * How an attempt that ran out of [WINDOW_MS] ended. [delivered]: the last look found a new copy of the query in the
   * conversation. «Not written» only when Insto saw the box empty and nothing it wrote: not seeing the box is unknown.
   */
  fun timedOut(delivered: Boolean, pending: Pending): Outcome = when {
    delivered -> if (pending.requiresImage) Outcome.UNCONFIRMED else Outcome.SENT
    pending.placed -> Outcome.PREPARED
    pending.textWritten || pending.composerSeenAt == 0L -> Outcome.UNSEEN
    else -> Outcome.NOT_WRITTEN
  }

  /**
   * The box shows empty after Insto wrote the query: ChatGPT may not have shown it yet. Only past [WRITE_SETTLE_MS]
   * since the write is it «not written» (it is never written twice). Before, the first look (80 ms after the content
   * change) decided.
   */
  /**
   * The person touched ChatGPT while Insto waited (the handoff is theirs now): what Insto already saw still counts.
   * The query held in the box is [Outcome.PREPARED], as when auto-send is off; anything less stays as it was (opened,
   * nothing verified). Before, the handoff ended with no report at all, and a query Insto had seen in the box stayed
   * «ChatGPT abierto» in the activity.
   */
  fun takenOver(pending: Pending): Outcome? = if (pending.placed) Outcome.PREPARED else null

  fun writeSettled(pending: Pending, now: Long): Boolean = now - pending.writtenAt >= WRITE_SETTLE_MS

  const val WRITE_SETTLE_MS = 1_500L

  /**
   * [requiresImage]: a screenshot's handoff waits for the image before sending; a text query (1.83.0) does not.
   */
  class Pending(val id: Long, val text: String, val autoSend: Boolean, val deadline: Long, val requiresImage: Boolean = true,
    /** The routed request this handoff carries ([com.example.phone.RoutedRequests]); null for a screenshot. */
    val requestId: String? = null,
    /** Which attempt of that request: a report never moves another attempt's state. */
    val attempt: Int = 0) {
    /**
     * The earliest look of this attempt that the next ones are compared with (1.85.0): the fewest copies of the query
     * seen with ChatGPT's composer on screen, so a question already in the conversation is never a new delivery.
     */
    var reference: ChatGptComposer.Evidence? = null
      private set

    /**
     * Records one look with the composer on screen. True when it shows a copy of the query that no earlier look of this
     * attempt showed, in the same conversation: evidence of a new message. The first look only sets the reference;
     * fewer copies, or another conversation, become the new reference.
     */
    fun observe(evidence: ChatGptComposer.Evidence): Boolean {
      val earlier = reference
      if (earlier == null || evidence.copies < earlier.copies || !ChatGptComposer.comparable(earlier, evidence)) {
        reference = evidence
        return false
      }
      return evidence.copies > earlier.copies
    }

    /** Copies of the query were already there before Insto did anything, so an empty box may hide an automatic send. */
    val sawCopies: Boolean get() = (reference?.copies ?: 0) > 0

    /** Insto wrote the query into the box itself (ChatGPT ignored EXTRA_TEXT): never written twice. */
    var textWritten = false
    /** When Insto wrote it ([writeSettled]). */
    var writtenAt = 0L
    /** When the composer was first seen: a late EXTRA_TEXT gets a moment before Insto writes. */
    var composerSeenAt = 0L
    /** The box held exactly the query at least once. */
    var placed = false
    /** When the box first held the query: the image and Send get a moment to appear. */
    var matchedAt = 0L
  }

  @Volatile var pending: Pending? = null
    private set
  private var next = 0L

  @Synchronized fun arm(text: String, autoSend: Boolean, now: Long, requiresImage: Boolean = true, requestId: String? = null,
    attempt: Int = 0): Pending =
    Pending(++next, text, autoSend, now + WINDOW_MS, requiresImage, requestId, attempt).also { pending = it }

  /** Observes how each handoff ended (diagnostics only; never the text). Set once by the app. */
  @Volatile var observer: ((Outcome, Boolean) -> Unit)? = null

  /** Follows how the handoff of a routed request ended, by its id and attempt (the activity's state). Set once by the app. */
  @Volatile var routeObserver: ((String, Int, Outcome) -> Unit)? = null

  /** Reports [outcome] of a handoff; [textOnly] tells a text query from a screenshot's. */
  fun report(outcome: Outcome, textOnly: Boolean, requestId: String? = null, attempt: Int = 0) {
    runCatching { observer?.invoke(outcome, textOnly) }
    if (requestId != null) runCatching { routeObserver?.invoke(requestId, attempt, outcome) }
  }

  fun report(outcome: Outcome, pending: Pending) =
    report(outcome, !pending.requiresImage, pending.requestId, pending.attempt)

  /** Ends [id] only: a newer handoff is never ended by an older check. Returns whether it was still current. */
  @Synchronized fun end(id: Long): Boolean {
    val current = pending ?: return false
    if (current.id != id) return false
    pending = null
    return true
  }
}
