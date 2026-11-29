package com.example.assist

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** Main-thread handoff from an activation to the panel. Only the current invocation can receive an image. */
internal object ScreenCapture {
  const val WAIT_MS = 350L
  private const val KEEP_MS = 120_000L
  val handler = Handler(Looper.getMainLooper())
  private val ready = MutableStateFlow<String?>(null)
  val available = ready.asStateFlow()
  var panelVisible = false
  @Volatile private var invocation: String? = null
  @Volatile private var deadline = 0L
  @Volatile private var pending: PendingScreenshot? = null
  private val expire = Runnable { clear() }

  fun begin(waitMs: Long = WAIT_MS): String {
    clear()
    return UUID.randomUUID().toString().also {
      invocation = it
      deadline = SystemClock.elapsedRealtime() + waitMs
    }
  }

  fun isCurrent(id: String) = invocation == id

  fun remainingMs(id: String): Long =
    if (isCurrent(id)) (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L) else 0L

  fun waiting(id: String) = remainingMs(id) > 0L && pending?.writing != true

  fun complete(id: String, bitmap: Bitmap?): Boolean {
    val accepted = waiting(id)
    if (isCurrent(id)) deadline = 0L
    if (!accepted || bitmap == null) {
      bitmap?.recycle()
      return false
    }
    pending = PendingScreenshot(id, bitmap, SystemClock.elapsedRealtime())
    handler.postDelayed(expire, KEEP_MS)
    ready.value = id
    return true
  }

  fun image(id: String?): PendingScreenshot? = pending?.takeIf {
    it.invocationId == id && ready.value == id && SystemClock.elapsedRealtime() - it.capturedAt < KEEP_MS
  }

  fun clear(id: String? = invocation) {
    if (invocation != id) return
    handler.removeCallbacks(expire)
    invocation = null
    deadline = 0L
    if (pending?.close() != false) pending = null
    ready.value = null
  }

  fun unlocked(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
      context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

  /**
   * Only window identity and Android's sensitivity indicators are read. Inspect all visible app windows since the
   * image contains the entire display. Stop early, and fail closed when an app window cannot be inspected.
   */
  @Suppress("DEPRECATION")
  fun permits(
    windows: List<AccessibilityWindowInfo>,
    ownPackage: String,
    excluded: Set<String>,
    transparentLauncher: Boolean,
    stillWaiting: () -> Boolean,
  ): Boolean {
    var appFound = false
    var launcherAllowed = transparentLauncher
    var remainingNodes = 800
    fun safe(node: AccessibilityNodeInfo, depth: Int): Boolean {
      try {
        if (--remainingNodes < 0 || depth > 40 || !stillWaiting()) return false
        if (node.isVisibleToUser && (node.isPassword || passwordInput(node.inputType) ||
            Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)) return false
        for (index in 0 until node.childCount) {
          if (!stillWaiting()) return false
          val child = node.getChild(index) ?: return false
          if (!safe(child, depth + 1)) return false
        }
        return true
      } finally {
        node.recycle()
      }
    }

    for (window in windows) {
      if (!stillWaiting()) return false
      val application = window.type == AccessibilityWindowInfo.TYPE_APPLICATION
      val root = window.root ?: if (application || window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD)
        return false else continue
      val pkg = root.packageName?.toString()
      if (pkg == ownPackage && (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
          application && window.isFocused && launcherAllowed)) {
        if (application) launcherAllowed = false
        root.recycle()
        continue
      }
      if (pkg == null || pkg == ownPackage || pkg in excluded) {
        root.recycle()
        return false
      }
      if (application) appFound = true
      if (!safe(root, 0)) return false
    }
    return appFound
  }

  private fun passwordInput(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
      InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
      InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
      else -> false
    }
  }
}
