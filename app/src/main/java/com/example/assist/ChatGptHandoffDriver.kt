package com.example.assist

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast

/**
 * Finishes a ChatGPT handoff from Insto's accessibility service ([ChatGptHandoff]): when ChatGPT's own composer is the
 * focused app window, it writes the query if ChatGPT ignored EXTRA_TEXT and, only with the automatic send on and
 * everything verified ([ChatGptComposer.Inspection.readyToSend]), taps Send once through the node's own click action.
 * Never by coordinates, never twice: the handoff ends before the click, and an unconfirmed click is not repeated.
 * Anything it cannot verify leaves the message for the person. The query never goes to the clipboard. Nothing of the
 * screen or the query is logged.
 */
internal class ChatGptHandoffDriver(private val service: AccessibilityService, private val handler: Handler) {
  private var poll: Runnable? = null

  fun start(id: Long) {
    poll?.let { handler.removeCallbacks(it) }
    val runnable = object : Runnable {
      override fun run() {
        val pending = ChatGptHandoff.pending?.takeIf { it.id == id } ?: return
        if (step(pending)) handler.postDelayed(this, POLL_MS)
      }
    }
    poll = runnable
    // 1.85.0: ChatGPT may already be on screen (under the pill) before the launch takes effect: that look is the
    // attempt's first reference, so a question already in that conversation is never taken for the new one.
    ChatGptHandoff.pending?.takeIf { it.id == id }?.let { pending -> runCatching { look(pending) } }
    handler.postDelayed(runnable, FIRST_POLL_MS)
  }

  /** One look that only records the reference; nothing is written nor tapped. */
  private fun look(pending: ChatGptHandoff.Pending) {
    val root = chatGptRoot() ?: return
    val live = collect(root)
    try {
      val nodes = live.map { AccessibilityUiTree.snapshot(it) }
      if (ChatGptComposer.inspect(nodes, pending.text).composer != null) pending.observe(ChatGptComposer.evidence(nodes, pending.text))
    } finally {
      live.forEach { runCatching { it.recycle() } }
    }
  }

  /** ChatGPT changed its window: look sooner than the next tick. */
  fun kick() {
    val runnable = poll ?: return
    if (ChatGptHandoff.pending == null) return
    handler.removeCallbacks(runnable)
    handler.postDelayed(runnable, EVENT_DEBOUNCE_MS)
  }

  /** The person touched ChatGPT while Insto waited: it is theirs now. Insto stops quietly. */
  fun tookOver() {
    val pending = ChatGptHandoff.pending ?: return
    // Quietly (no toast: the person is using ChatGPT), but with what was already seen.
    if (ChatGptHandoff.end(pending.id)) ChatGptHandoff.takenOver(pending)?.let { ChatGptHandoff.report(it, pending) }
  }

  fun stop() {
    poll?.let { handler.removeCallbacks(it) }
    poll = null
  }

  /** One look. Returns whether to look again. */
  private fun step(pending: ChatGptHandoff.Pending): Boolean {
    val now = SystemClock.uptimeMillis()
    if (now > pending.deadline) {
      giveUp(pending)
      return false
    }
    val root = chatGptRoot() ?: return true
    val live = collect(root)
    try {
      val nodes = live.map { AccessibilityUiTree.snapshot(it) }
      val inspection = ChatGptComposer.inspect(nodes, pending.text)
      val composer = inspection.composer ?: return true
      // 1.85.0: a new copy of the query in the conversation since an earlier look of this attempt (ChatGPT sent it by
      // itself, or sent what Insto wrote and cleared the box): delivered, never written again. A copy that was already
      // there is not evidence (the same question may have been asked before).
      val evidence = ChatGptComposer.evidence(nodes, pending.text)
      if (pending.observe(evidence)) {
        if (ChatGptHandoff.end(pending.id)) finish(pending, deliveredOutcome(pending))
        return false
      }
      when (inspection.text) {
        ChatGptComposer.Text.OTHER -> {
          // Something else is in the box (an earlier draft, a reworded text): never overwritten, never sent.
          if (ChatGptHandoff.end(pending.id)) finish(pending, ChatGptHandoff.Outcome.OTHER_TEXT)
          return false
        }
        ChatGptComposer.Text.EMPTY -> {
          if (pending.textWritten) {
            // ChatGPT may not show the write yet: a moment before deciding. Never written a second time.
            if (!ChatGptHandoff.writeSettled(pending, now)) return true
            if (ChatGptHandoff.end(pending.id)) finish(pending, ChatGptHandoff.Outcome.NOT_WRITTEN)
            return false
          }
          if (pending.composerSeenAt == 0L) { pending.composerSeenAt = now; return true }
          // A moment for a late EXTRA_TEXT, so the query is never in the box twice.
          if (now - pending.composerSeenAt < SETTLE_MS) return true
          // 1.85.0: the query was already in the conversation at the first look and nothing changed since. ChatGPT may
          // have sent the shared text by itself before that look: writing it again could send it twice. Uncertain;
          // nothing is written nor tapped.
          if (pending.sawCopies) {
            if (ChatGptHandoff.end(pending.id)) finish(pending, ChatGptHandoff.Outcome.UNCONFIRMED, Messages.AMBIGUOUS)
            return false
          }
          pending.textWritten = true
          pending.writtenAt = now
          val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pending.text)
          }
          if (!live[composer].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            if (ChatGptHandoff.end(pending.id)) finish(pending, ChatGptHandoff.Outcome.NOT_WRITTEN)
            return false
          }
          return true
        }
        ChatGptComposer.Text.MATCHES -> {
          pending.placed = true
          if (pending.matchedAt == 0L) pending.matchedAt = now
          if (!pending.autoSend) {
            if (ChatGptHandoff.end(pending.id)) finish(pending, ChatGptHandoff.Outcome.PREPARED)
            return false
          }
          if (inspection.readyToSend(pending.requiresImage)) {
            send(pending, live[inspection.send!!], evidence)
            return false
          }
          // The image may still be uploading (Send disabled): wait a little, then leave it for the person.
          if (now - pending.matchedAt >= READY_WAIT_MS) {
            if (ChatGptHandoff.end(pending.id)) finish(pending, ChatGptHandoff.Outcome.PREPARED)
            return false
          }
          return true
        }
      }
    } finally {
      live.forEach { runCatching { it.recycle() } }
    }
  }

  private fun send(pending: ChatGptHandoff.Pending, button: AccessibilityNodeInfo, atTap: ChatGptComposer.Evidence) {
    // Ended first: whatever happens next, this handoff never taps again.
    if (!ChatGptHandoff.end(pending.id)) return
    if (!button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
      finish(pending, ChatGptHandoff.Outcome.PREPARED)
      return
    }
    handler.postDelayed({
      // An empty box is not enough (ChatGptComposer.afterSend): a change against the look at the tap is (one more copy
      // of the query, or an answer that started). Whatever the look says, Send is never tapped again.
      val seen = runCatching {
        val root = chatGptRoot() ?: return@runCatching null
        val live = collect(root)
        try {
          ChatGptComposer.afterSend(live.map { AccessibilityUiTree.snapshot(it) }, pending.text, atTap)
        } finally {
          live.forEach { runCatching { it.recycle() } }
        }
      }.getOrNull()
      when (seen) {
        ChatGptComposer.AfterSend.SENT -> ChatGptHandoff.report(ChatGptHandoff.Outcome.SENT, pending)
        ChatGptComposer.AfterSend.NOT_SENT -> finish(pending, ChatGptHandoff.Outcome.PREPARED)
        ChatGptComposer.AfterSend.UNCERTAIN, null -> finish(pending, ChatGptHandoff.Outcome.UNCONFIRMED)
      }
    }, CONFIRM_MS)
  }

  private fun giveUp(pending: ChatGptHandoff.Pending) {
    if (!ChatGptHandoff.end(pending.id)) return
    // One last look: a new copy of the query since an earlier look was delivered, whatever the box showed meanwhile.
    val delivered = runCatching {
      val root = chatGptRoot() ?: return@runCatching false
      val live = collect(root)
      try {
        val nodes = live.map { AccessibilityUiTree.snapshot(it) }
        ChatGptComposer.inspect(nodes, pending.text).composer != null && pending.observe(ChatGptComposer.evidence(nodes, pending.text))
      } finally {
        live.forEach { runCatching { it.recycle() } }
      }
    }.getOrDefault(false)
    finish(pending, ChatGptHandoff.timedOut(delivered, pending))
  }

  /** The query is in the conversation: sent, for a text; a screenshot's image is not verified that way. */
  private fun deliveredOutcome(pending: ChatGptHandoff.Pending) =
    if (pending.requiresImage) ChatGptHandoff.Outcome.UNCONFIRMED else ChatGptHandoff.Outcome.SENT

  /** Tells the person how it ended (never «enviada» unless verified) and reports it for diagnostics. */
  private fun finish(pending: ChatGptHandoff.Pending, outcome: ChatGptHandoff.Outcome, message: String? = null) {
    ChatGptHandoff.report(outcome, pending)
    toast(message ?: when (outcome) {
      ChatGptHandoff.Outcome.PREPARED -> Messages.PREPARED
      ChatGptHandoff.Outcome.NOT_WRITTEN -> Messages.NOT_WRITTEN
      ChatGptHandoff.Outcome.OTHER_TEXT -> Messages.OTHER_TEXT
      ChatGptHandoff.Outcome.UNCONFIRMED -> Messages.UNCONFIRMED
      ChatGptHandoff.Outcome.UNSEEN -> Messages.UNSEEN
      ChatGptHandoff.Outcome.SENT -> return
    })
  }

  /** The focused application window, only when it is ChatGPT's (the keyboard may own the active window). */
  private fun chatGptRoot(): AccessibilityNodeInfo? {
    val window = runCatching { service.windows }.getOrNull().orEmpty()
      .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (it.isFocused || it.isActive) }
      .maxByOrNull { it.layer }
    val root = window?.root ?: return null
    if (root.packageName?.toString() != ChatGptComposer.PACKAGE) {
      root.recycle()
      return null
    }
    return root
  }

  /** Live nodes of one window, bounded as [AccessibilityUiTree]; the caller recycles them all. */
  private fun collect(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
    val result = mutableListOf<AccessibilityNodeInfo>()
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
      result += node
      if (result.size >= AccessibilityUiTree.MAX_NODES || depth >= AccessibilityUiTree.MAX_DEPTH) return
      for (i in 0 until node.childCount) {
        if (result.size >= AccessibilityUiTree.MAX_NODES) return
        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
        visit(child, depth + 1)
      }
    }
    visit(root, 0)
    return result
  }

  private fun toast(message: String) = Toast.makeText(service, message, Toast.LENGTH_LONG).show()

  /** The texts it shows. «Consulta preparada» never says the message was sent. */
  object Messages {
    const val PREPARED = "Consulta preparada en ChatGPT. Revisala y tocá Enviar."
    const val NOT_WRITTEN = "No se pudo escribir la consulta en ChatGPT. Revisala antes de enviar."
    const val OTHER_TEXT = "ChatGPT ya tenía otro texto. No se tocó."
    const val UNSEEN = "Abrí ChatGPT con la consulta, pero no pude comprobar si quedó escrita. Revisala antes de enviar."
    const val UNCONFIRMED = "No se pudo confirmar el envío en ChatGPT. No se repetirá el toque para evitar duplicados."
    const val AMBIGUOUS = "ChatGPT ya mostraba esa misma consulta: no se pudo saber si llegó la nueva. No se escribió ni se tocó nada."
  }

  private companion object {
    const val FIRST_POLL_MS = 500L
    const val POLL_MS = 250L
    const val EVENT_DEBOUNCE_MS = 80L
    const val SETTLE_MS = 1_200L
    const val READY_WAIT_MS = 5_000L
    const val CONFIRM_MS = 1_500L
  }
}
