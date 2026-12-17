package com.example.assist

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Completes the optional composer actions after Android opens the share. The driver can fill the query once and
 * click Send once when the expected text and attachment are ready in ChatGPT's focused window.
 */
internal class ChatGptHandoffDriver(private val service: AccessibilityService, private val handler: Handler) {
  private var poll: Runnable? = null

  fun start(id: Long) {
    poll?.let(handler::removeCallbacks)
    val runnable = object : Runnable {
      override fun run() {
        val pending = ChatGptHandoff.pending?.takeIf { it.id == id } ?: return
        if (step(pending)) handler.postDelayed(this, POLL_MS)
        else ChatGptHandoff.end(id)
      }
    }
    poll = runnable
    handler.postDelayed(runnable, FIRST_POLL_MS)
  }

  /** A window event can make the composer ready before the next scheduled look. */
  fun kick() {
    val runnable = poll ?: return
    handler.removeCallbacks(runnable)
    handler.postDelayed(runnable, EVENT_DEBOUNCE_MS)
  }

  fun stop() {
    ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) }
    poll?.let(handler::removeCallbacks)
    poll = null
  }

  /** Waits only for the controls needed to perform the original composer actions. */
  private fun step(pending: ChatGptHandoff.Pending): Boolean {
    val now = SystemClock.uptimeMillis()
    if (now >= pending.deadline) return false
    val root = chatGptRoot() ?: return true
    val live = collect(root)
    try {
      val nodes = live.map { AccessibilityUiTree.snapshot(it) }
      val inspection = ChatGptComposer.inspect(nodes, pending.text)
      val composer = inspection.composer ?: return true
      return when (inspection.text) {
        ChatGptComposer.Text.OTHER -> false
        ChatGptComposer.Text.EMPTY -> {
          val writtenAt = pending.writtenAt
          if (writtenAt != null) return now - writtenAt < SETTLE_MS
          if (pending.composerSeenAt == 0L) pending.composerSeenAt = now
          if (now - pending.composerSeenAt < SETTLE_MS) return true
          // Some versions handle the share themselves. Avoid inserting another copy into an empty composer.
          if (ChatGptComposer.alreadyVisible(nodes, composer, pending.text)) return false
          pending.writtenAt = now
          val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pending.text)
          }
          live[composer].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        ChatGptComposer.Text.MATCHES -> {
          if (!pending.autoSend) return false
          val send = inspection.send
          if (send != null && inspection.readyToSend(pending.requiresImage)) {
            if (ChatGptHandoff.end(pending.id)) live[send].performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return false
          }
          if (pending.matchedAt == 0L) pending.matchedAt = now
          now - pending.matchedAt < READY_WAIT_MS
        }
      }
    } finally {
      live.forEach { runCatching { it.recycle() } }
    }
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

  private companion object {
    const val FIRST_POLL_MS = 500L
    const val POLL_MS = 250L
    const val EVENT_DEBOUNCE_MS = 80L
    const val SETTLE_MS = 1_200L
    const val READY_WAIT_MS = 5_000L
  }
}
