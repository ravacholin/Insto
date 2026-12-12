package com.example.assist

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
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
   * Only the person's own exclusions are honoured: no scan of the screen's content, no sensitive-field check, and a
   * window that cannot be read is no reason to skip the image. False only when a visible window belongs to an app
   * they excluded.
   */
  fun permits(
    windows: List<AccessibilityWindowInfo>,
    ownPackage: String,
    excluded: Set<String>,
  ): Boolean {
    if (excluded.isEmpty()) return true
    for (window in windows) {
      @Suppress("DEPRECATION")
      val root = window.root ?: continue
      val pkg = try { root.packageName?.toString() } finally { @Suppress("DEPRECATION") root.recycle() }
      if (pkg != null && pkg != ownPackage && pkg in excluded) return false
    }
    return true
  }
}
