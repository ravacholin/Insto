package com.example.assist

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * [textLimit]: how much of each text is copied ([AccessibilityUiTree.TEXT_LIMIT], or more to compare a long message whole).
 *
 * [UiTree] over a live accessibility window. Every node is copied into a [UiNode] and recycled immediately, so the
 * selectors never hold framework nodes. The traversal limits are those the service always used.
 */
class AccessibilityUiTree(private val root: AccessibilityNodeInfo, private val textLimit: Int = TEXT_LIMIT) : UiTree {
  private var walked: List<UiNode>? = null
  /**
   * One tree is one check of one screen: the same id is asked several times in it (headers for the recipient and the
   * chat, the composer, Send), and each lookup is a cross-process call. The first answer is kept for the check.
   */
  private val lookups = HashMap<String, List<UiNode>>()

  override fun byId(fullId: String): List<UiNode> = lookups.getOrPut(fullId) {
    val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull().orEmpty()
    if (nodes.isNotEmpty()) nodes.map { node -> snapshot(node, textLimit).also { node.recycle() } }
    // The framework searches the whole window; when it finds nothing, the bounded walk (shared per check) cannot
    // find more in practice. It does matter for detached snapshots, such as the synthetic trees of the tests.
    else walk().filter { it.id == fullId }.toList()
  }

  /** Walked once per tree: several selectors share the same snapshot in one check. */
  override fun walk(): Sequence<UiNode> = (walked ?: collect().also { walked = it }).asSequence()

  private fun collect(): List<UiNode> {
    val result = mutableListOf<UiNode>()
    var visited = 0
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
      if (visited++ >= MAX_NODES || depth > MAX_DEPTH) return
      result += snapshot(node, textLimit)
      for (i in 0 until node.childCount) {
        val child = node.getChild(i) ?: continue
        try { visit(child, depth + 1) } finally { child.recycle() }
      }
    }
    visit(root, 0)
    return result
  }

  companion object {
    const val MAX_NODES = 800
    const val MAX_DEPTH = 28
    /** What a node's text and description keep in a snapshot: enough for labels and WhatsApp's checks. */
    const val TEXT_LIMIT = 512

    /** Enough to compare [expected] whole, and to notice that the screen has more than it. */
    fun limitFor(expected: String): Int = maxOf(TEXT_LIMIT, expected.length + 1)

    /**
     * [textLimit] bounds the copied text and description. Only a caller that must compare a whole message (ChatGPT's
     * composer, [ChatGptScreen]) asks for more, and only for the nodes it needs.
     */
    fun snapshot(node: AccessibilityNodeInfo, textLimit: Int = TEXT_LIMIT): UiNode {
      val rect = Rect()
      node.getBoundsInScreen(rect)
      return UiNode(
        id = node.viewIdResourceName,
        text = node.text?.toString()?.take(textLimit),
        description = node.contentDescription?.toString()?.take(textLimit),
        className = node.className?.toString(),
        clickable = node.isClickable,
        editable = node.isEditable,
        visible = node.isVisibleToUser,
        enabled = node.isEnabled,
        showingHint = node.isShowingHintText,
        hint = node.hintText?.toString()?.take(TEXT_LIMIT),
        focused = node.isFocused,
        clickAction = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
        bounds = UiNode.Box(rect.left, rect.top, rect.right, rect.bottom),
      )
    }
  }
}
