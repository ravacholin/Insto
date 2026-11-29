package com.example.assist

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.View
import com.example.context.ScreenContext
import com.example.context.ScreenContextFlattener
import com.example.context.ScreenNode
import com.example.context.ScreenWindow

/**
 * Reduces the system's [AssistStructure] to [ScreenNode]s and lets the pure flattener do the rest. Reads text only:
 * no screenshot, no accessibility. Runs off the main thread: the structure may still fetch data from the other app.
 */
internal object AssistStructureReader {
  fun read(
    context: Context,
    structure: AssistStructure,
    content: AssistContent?,
    excludedPackages: Set<String>,
    capturedAt: Long,
  ): ScreenContext? {
    val packageName = structure.activityComponent?.packageName ?: return null
    if (packageName == context.packageName || packageName in excludedPackages) return null
    var budget = ScreenContextFlattener.MAX_NODES
    val windows = (0 until structure.windowNodeCount).mapNotNull { index ->
      val window = structure.getWindowNodeAt(index)
      val root = window.rootViewNode ?: return@mapNotNull null
      fun convert(node: AssistStructure.ViewNode, parentLeft: Int, parentTop: Int): ScreenNode {
        budget--
        val left = parentLeft + node.left
        val top = parentTop + node.top
        val children = if (budget <= 0) emptyList() else (0 until node.childCount).mapNotNull { child ->
          if (budget <= 0) null else node.getChildAt(child)?.let { convert(it, left - node.scrollX, top - node.scrollY) }
        }
        return ScreenNode(
          text = node.text?.toString(),
          left = left, top = top, width = node.width, height = node.height,
          visible = node.visibility == View.VISIBLE,
          password = isPassword(node),
          assistBlocked = node.isAssistBlocked,
          children = children,
        )
      }
      ScreenWindow(window.title?.toString(), convert(root, window.left, window.top))
    }
    val label = runCatching {
      context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)
    return ScreenContextFlattener.flatten(windows, packageName, label, webUri(structure, content), context.packageName,
      excludedPackages, capturedAt)
  }

  private fun webUri(structure: AssistStructure, content: AssistContent?): String? {
    content?.webUri?.toString()?.let { return it }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    for (index in 0 until structure.windowNodeCount) {
      structure.getWindowNodeAt(index).rootViewNode?.let(::webDomain)?.let { return it }
    }
    return null
  }

  private fun webDomain(node: AssistStructure.ViewNode, depth: Int = 0): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || depth > 40) return null
    node.webDomain?.takeIf { it.isNotBlank() }?.let { return it }
    for (index in 0 until node.childCount) node.getChildAt(index)?.let { webDomain(it, depth + 1) }?.let { return it }
    return null
  }

  private fun isPassword(node: AssistStructure.ViewNode): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      if (node.autofillHints?.any { it.contains("password", ignoreCase = true) } == true) return true
      val type = node.inputType
      val variation = type and InputType.TYPE_MASK_VARIATION
      when (type and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
          variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
          variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) return true
        InputType.TYPE_CLASS_NUMBER -> if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
      }
    }
    return node.idEntry?.contains("password", ignoreCase = true) == true ||
      node.className?.contains("Password", ignoreCase = true) == true
  }
}
