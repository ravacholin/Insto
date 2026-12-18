package com.example.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * What [ChatGptHandoffDriver] can do with ChatGPT's screen, and nothing more: look at its focused window, write in a
 * node of that look, click a node of that look, or tap the current center of a node it just found. The driver decides
 * on detached [UiNode] snapshots; only this layer touches the framework, so the driver's tests use a fake screen.
 */
internal interface ChatGptScreen {
  /**
   * ChatGPT's focused application window when the phone is unlocked and ChatGPT owns it, or null (another app, the
   * lock screen, ChatGPT still starting). Non-editable texts are copied up to [textLimit]; editable ones whole. The
   * caller closes it.
   */
  fun open(textLimit: Int): Window?

  /** A tap at the center of [box], which the caller found in a look made right before. False when Android refused it. */
  fun tap(box: UiNode.Box, done: (completed: Boolean) -> Unit): Boolean

  interface Window : AutoCloseable {
    val nodes: List<UiNode>
    /** ACTION_SET_TEXT on [index] with [text] as given; the result is the framework's own. */
    fun setText(index: Int, text: String): Boolean
    /** ACTION_CLICK on [index]; the result is the framework's own. */
    fun click(index: Int): Boolean
  }
}

/** The driver's clock and its one scheduled look. Monotonic: a change of the wall clock never moves a deadline. */
internal interface HandoffScheduler {
  fun now(): Long
  fun post(delayMs: Long, task: Runnable)
  fun cancel(task: Runnable)
}

internal class HandlerScheduler(private val handler: Handler) : HandoffScheduler {
  override fun now(): Long = SystemClock.uptimeMillis()
  override fun post(delayMs: Long, task: Runnable) { handler.postDelayed(task, delayMs) }
  override fun cancel(task: Runnable) = handler.removeCallbacks(task)
}

/** [ChatGptScreen] over the accessibility service's live windows. */
internal class AccessibilityChatGptScreen(
  private val service: AccessibilityService,
  private val handler: Handler,
) : ChatGptScreen {

  override fun open(textLimit: Int): ChatGptScreen.Window? {
    if (!ScreenCapture.unlocked(service)) return null
    val root = chatGptRoot() ?: return null
    val live = collect(root)
    val nodes = live.map { node ->
      AccessibilityUiTree.snapshot(node,
        if (node.isEditable || node.className?.endsWith("EditText") == true) Int.MAX_VALUE else textLimit)
    }
    return LiveWindow(live, nodes)
  }

  override fun tap(box: UiNode.Box, done: (Boolean) -> Unit): Boolean {
    val metrics = service.resources.displayMetrics
    val left = box.left.coerceAtLeast(0)
    val top = box.top.coerceAtLeast(0)
    val right = box.right.coerceAtMost(metrics.widthPixels)
    val bottom = box.bottom.coerceAtMost(metrics.heightPixels)
    if (right - left < MIN_TARGET_PX || bottom - top < MIN_TARGET_PX) return false
    val path = Path().apply { moveTo((left + right) / 2f, (top + bottom) / 2f) }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS)).build()
    return runCatching {
      service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) = done(true)
        override fun onCancelled(gestureDescription: GestureDescription?) = done(false)
      }, handler)
    }.getOrDefault(false)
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

  /** Live nodes of one window, bounded as [AccessibilityUiTree]; recycled when the window closes. */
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

  private class LiveWindow(
    private val live: List<AccessibilityNodeInfo>,
    override val nodes: List<UiNode>,
  ) : ChatGptScreen.Window {
    override fun setText(index: Int, text: String): Boolean = runCatching {
      val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
      live[index].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }.getOrDefault(false)

    override fun click(index: Int): Boolean =
      runCatching { live[index].performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)

    override fun close() = live.forEach { runCatching { it.recycle() } }
  }

  private companion object {
    const val MIN_TARGET_PX = 8
    const val TAP_MS = 70L
  }
}
