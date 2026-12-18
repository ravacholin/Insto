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

  /**
   * Why the last [open] found no ChatGPT window, for the person's diagnosis: the lock screen, or the windows Android
   * listed (type, package, focus, layer). Packages and flags only, never content. Null after a look that found it.
   */
  val lastMiss: String? get() = null

  /** A tap at the center of [box], which the caller found in a look made right before. False when Android refused it. */
  fun tap(box: UiNode.Box, done: (completed: Boolean) -> Unit): Boolean

  interface Window : AutoCloseable {
    val nodes: List<UiNode>
    /** ACTION_SET_TEXT on [index] with [text] as given; the result is the framework's own. */
    fun setText(index: Int, text: String): Boolean
    /** ACTION_CLICK on [index]; the result is the framework's own. */
    fun click(index: Int): Boolean
    /** How the window was read (node counts, depth, limits, input focus), for the diagnosis. No content. */
    val stats: String? get() = null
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

  override var lastMiss: String? = null
    private set

  override fun open(textLimit: Int): ChatGptScreen.Window? {
    if (!ScreenCapture.unlocked(service)) { lastMiss = "pantalla apagada o bloqueada"; return null }
    val root = chatGptRoot() ?: return null
    lastMiss = null
    val (live, stats) = collect(root)
    val nodes = live.map { node ->
      AccessibilityUiTree.snapshot(node,
        if (node.isEditable || node.className?.endsWith("EditText") == true) Int.MAX_VALUE else textLimit)
    }
    return LiveWindow(live, nodes, stats)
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

  /**
   * ChatGPT's window when it is the app on screen: the topmost application window that is not Insto's own (Insto's
   * panel may still be closing over it), only when it is ChatGPT's. Android 16 does not always mark that window focused
   * or active while ChatGPT starts or the keyboard opens, so neither is required; another app above it always wins and
   * nothing is done. Last resort: the active window's root, when it is ChatGPT's.
   */
  private fun chatGptRoot(): AccessibilityNodeInfo? {
    val windows = runCatching { service.windows }.getOrNull().orEmpty()
    val own = service.packageName
    val seen = mutableListOf<String>()
    for (window in windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.sortedByDescending { it.layer }) {
      val root = runCatching { window.root }.getOrNull()
      val pkg = root?.packageName?.toString()
      seen += describe(window, pkg)
      when (pkg) {
        ChatGptComposer.PACKAGE -> return root
        own, null -> root?.recycle()
        else -> { root.recycle(); break }
      }
    }
    val active = runCatching { service.rootInActiveWindow }.getOrNull()
    if (active?.packageName?.toString() == ChatGptComposer.PACKAGE) return active
    active?.recycle()
    val others = windows.filter { it.type != AccessibilityWindowInfo.TYPE_APPLICATION }.map { describe(it, null) }
    lastMiss = (seen + others).joinToString("; ").ifEmpty { "Android no informó ventanas" }
    return null
  }

  private fun describe(window: AccessibilityWindowInfo, pkg: String?): String {
    val type = when (window.type) {
      AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
      AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "teclado"
      AccessibilityWindowInfo.TYPE_SYSTEM -> "sistema"
      AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "accesibilidad"
      AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "división"
      else -> "tipo ${window.type}"
    }
    val flags = listOfNotNull("foco".takeIf { window.isFocused }, "activa".takeIf { window.isActive }).joinToString(" ")
    return listOfNotNull(type, pkg ?: (if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) "sin raíz" else null),
      flags.ifEmpty { null }, "capa ${window.layer}").joinToString(" ")
  }

  /**
   * Live nodes of one window, recycled when the window closes. Deeper than [AccessibilityUiTree]'s walk: ChatGPT's
   * Compose tree can hold its composer past depth 28. If the walk still finds no editable field, the field with input
   * focus (the keyboard's) is looked up directly, and the subtree of its nearest ancestors is added: the composer's card
   * with Send. Returns the nodes and how the read went.
   */
  private fun collect(root: AccessibilityNodeInfo): Pair<List<AccessibilityNodeInfo>, String> {
    val result = mutableListOf<AccessibilityNodeInfo>()
    var deepest = 0
    var depthCut = false
    fun visit(node: AccessibilityNodeInfo, depth: Int, limit: Int, maxDepth: Int) {
      result += node
      deepest = maxOf(deepest, depth)
      if (result.size >= limit) return
      if (depth >= maxDepth) { if (node.childCount > 0) depthCut = true; return }
      for (i in 0 until node.childCount) {
        if (result.size >= limit) return
        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
        visit(child, depth + 1, limit, maxDepth)
      }
    }
    visit(root, 0, MAX_NODES, MAX_DEPTH)
    val walked = result.size
    var focus = "no buscado"
    if (result.none { it.isEditable }) {
      val input = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
      focus = if (input == null) "sin foco de entrada" else "foco de entrada ${input.className?.toString()?.substringAfterLast('.')}" +
        (if (input.isEditable) " editable" else "")
      if (input != null) {
        var top: AccessibilityNodeInfo = input
        repeat(ANCESTORS) { top = runCatching { top.parent }.getOrNull() ?: return@repeat }
        visit(top, 0, result.size + EXTRA_NODES, MAX_DEPTH)
        if (result.none { it === input }) result += input
      }
    }
    val stats = "nodos ${result.size} (recorrido $walked de $MAX_NODES), profundidad ${deepest}" +
      (if (depthCut) " (cortada en $MAX_DEPTH)" else "") + ", raíz ${root.className?.toString()?.substringAfterLast('.')} " +
      "con ${root.childCount} hijos, visibles ${result.count { it.isVisibleToUser }}, editables ${result.count { it.isEditable }}, " +
      "con clic ${result.count { it.isClickable }}, $focus"
    return result to stats
  }

  private class LiveWindow(
    private val live: List<AccessibilityNodeInfo>,
    override val nodes: List<UiNode>,
    override val stats: String?,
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
    const val MAX_NODES = 1_200
    const val MAX_DEPTH = 64
    const val ANCESTORS = 6
    const val EXTRA_NODES = 300
    const val TAP_MS = 70L
  }
}
