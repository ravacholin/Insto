package com.example.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.Executors

/**
 * «Manos» (Insto mira, fase 4) on the live screen, owned by the Accessibility service. Every tree walk and every action
 * runs on the service's thread (its main looper); only the image reduction runs on a background thread.
 *
 * It never decides by itself: it reads marks, shows them, and performs one action the panel asked for after the
 * person confirmed it, re-resolving the node first. Nothing it reads or writes is logged.
 */
internal class ScreenActuator(private val service: AccessibilityService, private val handler: Handler) {
  /** One reading of the target window: its marks, its identity and, for the planner, a reduced capture. */
  class Reading(
    val windowId: Int,
    val packageName: String,
    val appLabel: String,
    val marks: List<Mark>,
    val signature: Int,
    val jpeg: ByteArray?,
  ) {
    override fun toString() = "Reading(window=$windowId, marks=${marks.size}, image=${jpeg != null})"
  }

  sealed interface ReadResult {
    data class Ok(val reading: Reading) : ReadResult
    data class Refused(val reason: ScreenForbidden.Reason) : ReadResult
  }

  enum class Action { TAP, TYPE, SCROLL_FORWARD, SCROLL_BACKWARD, TOGGLE_ON, TOGGLE_OFF, BACK }

  data class Result(val outcome: ScreenActionMetrics.Outcome, val gesture: Boolean = false, val alreadyThere: Boolean = false)

  private val overlay = ScreenMarksOverlay(service)
  private val reducer = Executors.newSingleThreadExecutor { Thread(it, "insto-hands-image").apply { isDaemon = true } }
  @Volatile private var eventsFrom: String? = null
  @Volatile private var eventSeen = false
  private var busy = false
  @Volatile private var released = false

  // --- window and marks ---

  /**
   * The highest application window that is not Insto's, the keyboard or the system: from the service's windows
   * (flagRetrieveInteractiveWindows is already on), so it works with the panel open on top.
   */
  fun targetWindow(): AccessibilityWindowInfo? {
    val own = service.packageName
    return service.windows.orEmpty()
      .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
      .sortedByDescending { it.layer }
      .firstOrNull { window ->
        val root = window.root ?: return@firstOrNull false
        try { root.packageName?.toString().let { it != null && it != own } } finally { recycle(root) }
      }
  }

  /** Insto's own windows on screen (the compact panel): no mark under them, no gesture into them. */
  fun obstructions(): List<UiNode.Box> = service.windows.orEmpty().mapNotNull { window ->
    val root = window.root ?: return@mapNotNull null
    try {
      if (root.packageName?.toString() != service.packageName) return@mapNotNull null
      val rect = Rect().also(window::getBoundsInScreen)
      UiNode.Box(rect.left, rect.top, rect.right, rect.bottom)
    } finally { recycle(root) }
  }

  /** The marks of [window]: [ScreenMarks.actionables] over the same bounded walk the selectors use. */
  fun actionables(window: AccessibilityWindowInfo): List<Mark> {
    val root = window.root ?: return emptyList()
    return try { ScreenMarks.actionables(AccessibilityUiTree(root).walk().toList(), screen(), obstructions()) } finally { recycle(root) }
  }

  /**
   * Reads the target window and checks every rule before anything is shown. [withImage]: keep a reduced capture for
   * the planner (the badges are on screen by then and help the model). The capture also tells protected windows
   * (FLAG_SECURE) apart; without it Insto cannot tell, and refuses.
   */
  fun read(excluded: Set<String>, withImage: Boolean, done: (ReadResult) -> Unit) {
    val refuse = { reason: ScreenForbidden.Reason -> done(ReadResult.Refused(reason)) }
    val locked = service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    val window = targetWindow() ?: return refuse(ScreenForbidden.Reason.NO_WINDOW)
    val root = window.root ?: return refuse(ScreenForbidden.Reason.NO_WINDOW)
    val packageName = root.packageName?.toString()
    val early = ScreenForbidden.window(packageName, service.packageName, excluded, locked, secure = false)
    if (packageName == null || early != null) { recycle(root); return refuse(early ?: ScreenForbidden.Reason.NO_WINDOW) }
    val nodes = try { AccessibilityUiTree(root).walk().toList() } finally { recycle(root) }
    val marks = ScreenMarks.actionables(nodes, screen(), obstructions())
    val signature = ScreenMarks.signature(nodes)
    val windowId = window.id
    val label = runCatching {
      service.packageManager.getApplicationLabel(service.packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)
    probe(withImage, retry = true) { secure, jpeg ->
      ScreenForbidden.window(packageName, service.packageName, excluded, locked, secure)?.let { refuse(it); return@probe }
      done(ReadResult.Ok(Reading(windowId, packageName, label, marks, signature, jpeg)))
    }
  }

  /** takeScreenshot as a check for protected windows and, when asked, as the planner's image. Main thread. */
  private fun probe(withImage: Boolean, retry: Boolean, done: (Boolean?, ByteArray?) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { done(null, null); return }
    val capable = service.serviceInfo?.let {
      it.capabilities and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
    } == true
    if (!capable) { done(null, null); return }
    capture(withImage, retry, done)
  }

  @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
  private fun capture(withImage: Boolean, retry: Boolean, done: (Boolean?, ByteArray?) -> Unit) {
    try {
      service.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
        override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
          val buffer = result.hardwareBuffer
          if (!withImage) { runCatching { buffer.close() }; done(false, null); return }
          reducer.execute {
            val jpeg = try {
              Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.let { wrapped ->
                try { ScreenBitmaps.reduce(wrapped)?.jpeg } finally { wrapped.recycle() }
              }
            } catch (_: Exception) { null } finally { runCatching { buffer.close() } }
            handler.post { done(false, jpeg) }
          }
        }

        override fun onFailure(errorCode: Int) {
          when {
            errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> done(true, null)
            errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && retry ->
              handler.postDelayed({ probe(withImage, retry = false, done) }, 400L)
            else -> done(null, null)
          }
        }
      })
    } catch (_: Exception) {
      done(null, null)
    }
  }

  // --- overlay ---

  fun showMarks(marks: List<Mark>, onTouch: (Int?) -> Unit) = overlay.show(marks, emptyList(), null, reservedBottom(), onTouch)

  /** The marks to confirm or choose from, highlighted, with [caption] (the label) next to them. */
  fun highlight(marks: List<Mark>, all: List<Mark>, caption: String?, onTouch: (Int?) -> Unit) =
    overlay.show(all, marks, caption, reservedBottom(), onTouch)

  fun clearOverlay() = overlay.remove()

  private fun reservedBottom(): Int? = obstructions().filter { it.top > screen().height / 3 }.minOfOrNull { it.top }

  // --- action ---

  /**
   * Performs [action] on [confirmed] (null for «volvé» and a scroll without a mark) in the window of [reading].
   * First the node is found again by view id, class, label and bounds; if it is not the confirmed one, the result is
   * [ScreenActionMetrics.Outcome.CHANGED] and nothing is done. performAction first; a single tap gesture on its center
   * only as a fallback for a tap, only when [allowGesture] and nothing of Insto is over it, never repeated.
   * Verification follows by the window changing or the node's state; an uncertain result is reported, never retried.
   */
  fun perform(reading: Reading, confirmed: Mark?, action: Action, text: String?, excluded: Set<String>, allowGesture: Boolean,
    done: (Result) -> Unit) {
    if (busy) { done(Result(ScreenActionMetrics.Outcome.FAILED)); return }
    val window = targetWindow()
    val root = window?.root
    if (window == null || root == null || window.id != reading.windowId || root.packageName?.toString() != reading.packageName) {
      root?.let { recycle(it) }; done(Result(ScreenActionMetrics.Outcome.CHANGED)); return
    }
    val locked = service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    if (ScreenForbidden.window(reading.packageName, service.packageName, excluded, locked, secure = false) != null) {
      recycle(root); done(Result(ScreenActionMetrics.Outcome.FORBIDDEN)); return
    }
    if (action == Action.BACK) {
      recycle(root)
      // «Volvé» goes to the focused window: if that is Insto's panel, it would close the panel instead.
      if (service.windows.orEmpty().firstOrNull { it.isFocused }?.id != window.id) { done(Result(ScreenActionMetrics.Outcome.FAILED)); return }
      val before = reading.signature
      begin(reading.packageName)
      if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) { end(); done(Result(ScreenActionMetrics.Outcome.FAILED)); return }
      verify(reading, null, action, text, before, done)
      return
    }
    val live = LiveWalk(root)
    try {
      val mark = confirmed ?: run { done(Result(ScreenActionMetrics.Outcome.FAILED)); return }
      val fresh = ScreenMarks.actionables(live.nodes, screen(), obstructions())
      val again = ScreenMarks.resolve(mark, fresh) ?: run { done(Result(ScreenActionMetrics.Outcome.CHANGED)); return }
      val index = live.nodes.indexOfFirst { ScreenMarks.typeOf(it) == again.type && it.bounds == again.bounds && it.id == again.viewId &&
        it.className == again.className }
      if (index < 0) { done(Result(ScreenActionMetrics.Outcome.CHANGED)); return }
      val snapshot = live.nodes[index]
      if (ScreenForbidden.node(snapshot) != null || snapshot.password) { done(Result(ScreenActionMetrics.Outcome.FORBIDDEN)); return }
      val node = live.infos[index]
      val before = ScreenMarks.signature(live.nodes)
      if ((action == Action.TOGGLE_ON && snapshot.checked) || (action == Action.TOGGLE_OFF && !snapshot.checked)) {
        done(Result(ScreenActionMetrics.Outcome.DONE, alreadyThere = true)); return
      }
      begin(reading.packageName)
      val performed = when (action) {
        Action.TAP, Action.TOGGLE_ON, Action.TOGGLE_OFF -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Action.TYPE -> node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
          putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.orEmpty())
        })
        Action.SCROLL_FORWARD -> node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        Action.SCROLL_BACKWARD -> node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        Action.BACK -> false
      }
      if (performed) { verify(reading, again, action, text, before, done); return }
      if (action == Action.TAP && allowGesture && tapOnce(again, reading, before, done)) return
      end()
      done(Result(ScreenActionMetrics.Outcome.FAILED))
    } finally {
      live.recycleAll()
    }
  }

  /** The fallback gesture: one short tap on the center, only if no Insto window covers it. Never repeated. */
  private fun tapOnce(mark: Mark, reading: Reading, before: Int, done: (Result) -> Unit): Boolean {
    val x = mark.bounds.centerX; val y = mark.bounds.centerY
    if (obstructions().any { it.containsPoint(x, y) }) return false
    if (!screen().containsPoint(x, y)) return false
    overlay.remove()
    val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
    val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        verify(reading, mark, Action.TAP, null, before) { done(it.copy(gesture = true)) }
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        end(); done(Result(ScreenActionMetrics.Outcome.UNCERTAIN, gesture = true))
      }
    }, handler)
    if (!accepted) { end(); done(Result(ScreenActionMetrics.Outcome.FAILED)) }
    return true
  }

  private fun verify(reading: Reading, mark: Mark?, action: Action, text: String?, before: Int, done: (Result) -> Unit) {
    val deadline = SystemClock.uptimeMillis() + VERIFY_MS
    fun check() {
      if (released) return
      val confirmed = runCatching { confirms(reading, mark, action, text, before) }.getOrDefault(false)
      if (confirmed) { end(); done(Result(ScreenActionMetrics.Outcome.DONE)); return }
      if (SystemClock.uptimeMillis() < deadline) handler.postDelayed({ check() }, 250L)
      else { end(); done(Result(ScreenActionMetrics.Outcome.UNCERTAIN)) }
    }
    handler.postDelayed({ check() }, 300L)
  }

  private fun confirms(reading: Reading, mark: Mark?, action: Action, text: String?, before: Int): Boolean {
    val window = targetWindow() ?: return action == Action.BACK
    if (window.id != reading.windowId) return action == Action.TAP || action == Action.BACK || action == Action.TOGGLE_ON || action == Action.TOGGLE_OFF
    val root = window.root ?: return false
    val nodes = try { AccessibilityUiTree(root).walk().toList() } finally { recycle(root) }
    val node = mark?.let { m -> nodes.firstOrNull { ScreenMarks.typeOf(it) == m.type && it.id == m.viewId && ScreenMarks.close(it.bounds, m.bounds) } }
    return when (action) {
      Action.TYPE -> node?.text?.toString() == text
      Action.TOGGLE_ON -> node?.checked == true || ScreenMarks.signature(nodes) != before
      Action.TOGGLE_OFF -> node?.checked == false || ScreenMarks.signature(nodes) != before
      Action.TAP, Action.BACK -> eventSeen || ScreenMarks.signature(nodes) != before
      Action.SCROLL_FORWARD, Action.SCROLL_BACKWARD -> ScreenMarks.signature(nodes) != before
    }
  }

  private fun begin(packageName: String) { busy = true; eventSeen = false; eventsFrom = packageName }
  private fun end() { busy = false; eventsFrom = null }

  /** From the service's event callback: only whether the target app changed its window, never what it shows. */
  fun onWindowEvent(packageName: String?, type: Int) {
    if (eventsFrom != null && packageName == eventsFrom && (type == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
        type == android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED)) eventSeen = true
  }

  fun release() {
    released = true
    overlay.remove()
    end()
  }

  private fun screen(): UiNode.Box {
    val metrics = service.resources.displayMetrics
    val size = ScreenBitmaps.displaySize(service)
    return UiNode.Box(0, 0, size?.first ?: metrics.widthPixels, size?.second ?: metrics.heightPixels)
  }

  /** A walk that keeps the live nodes next to their snapshots, so the confirmed one can be acted on. */
  private class LiveWalk(root: AccessibilityNodeInfo) {
    val nodes = ArrayList<UiNode>()
    val infos = ArrayList<AccessibilityNodeInfo>()

    init {
      fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (infos.size >= AccessibilityUiTree.MAX_NODES || depth > AccessibilityUiTree.MAX_DEPTH) { recycle(node); return }
        infos += node; nodes += AccessibilityUiTree.snapshot(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
      }
      visit(root, 0)
    }

    fun recycleAll() { infos.forEach { recycle(it) }; infos.clear() }
  }

  companion object {
    const val VERIFY_MS = 1_800L

    @Suppress("DEPRECATION")
    fun recycle(node: AccessibilityNodeInfo) { runCatching { node.recycle() } }
  }
}
