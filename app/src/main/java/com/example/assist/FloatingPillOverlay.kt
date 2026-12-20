package com.example.assist

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.example.R
import kotlin.math.abs

/**
 * The floating accessibility pill: its window, position (kept per edge and height), entrance and exit, idle dimming,
 * the drag that snaps to an edge, the tap that opens the assistant and the hold that opens it recording. Moved out of
 * [PingAutoSendAccessibilityService], which decides when it shows ([show], [remove]); looks and behaves as before.
 */
internal class FloatingPillOverlay(
  private val context: Context,
  private val handler: Handler,
  private val windowManager: () -> WindowManager?,
  /** Opens the assistant (recording when [record]); false when it could not open. */
  private val open: (record: Boolean) -> Boolean,
) {
  private var pillView: ImageView? = null
  private var pillParams: WindowManager.LayoutParams? = null
  private var pillHoldRunnable: Runnable? = null
  private var isPillRecording = false
  private var pillDimRunnable: Runnable? = null
  private var pillSnapAnimator: android.animation.ValueAnimator? = null
  private var pillPulseAnimator: android.animation.ValueAnimator? = null
  /** A pill playing its exit animation; removed at once if the service stops first. */
  private var pillExiting: View? = null
  private fun dp(value: Float): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

  fun screenBounds(): Rect {
    val wm = windowManager()
    if (wm != null) {
      return Rect(wm.currentWindowMetrics.bounds)
    }
    val metrics = context.resources.displayMetrics
    return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
  }

  /** Top and bottom space taken by the status and navigation bars, so the pill never sits under them. */
  private fun systemBarInsets(): Pair<Int, Int> {
    val wm = windowManager()
    if (wm != null) {
      val insets = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
      )
      return insets.top to insets.bottom
    }
    fun dimen(name: String): Int {
      val id = context.resources.getIdentifier(name, "dimen", "android")
      return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
    }
    return dimen("status_bar_height") to dimen("navigation_bar_height")
  }

  /** The area the pill may occupy: inside every edge, below the status bar and above the navigation bar. */
  private fun pillLimits(sizePx: Int): Rect {
    val screen = screenBounds()
    val (top, bottom) = systemBarInsets()
    val margin = dp(PILL_EDGE_MARGIN_DP)
    val maxX = (screen.width() - sizePx - margin).coerceAtLeast(margin)
    val maxY = (screen.height() - bottom - sizePx - margin).coerceAtLeast(top + margin)
    return Rect(margin, top + margin, maxX, maxY)
  }

  private val pillPositions by lazy { context.getSharedPreferences(PILL_PREFS, Context.MODE_PRIVATE) }

  private fun savePillPosition(params: WindowManager.LayoutParams, sizePx: Int) {
    val limits = pillLimits(sizePx)
    val onRight = params.x > (limits.left + limits.right) / 2
    val fraction = if (limits.height() > 0) (params.y - limits.top).toFloat() / limits.height() else 0f
    pillPositions.edit().putBoolean(KEY_PILL_RIGHT, onRight).putFloat(KEY_PILL_Y, fraction.coerceIn(0f, 1f)).apply()
  }

  private fun restorePillPosition(params: WindowManager.LayoutParams, sizePx: Int) {
    val limits = pillLimits(sizePx)
    val onRight = pillPositions.getBoolean(KEY_PILL_RIGHT, true)
    val fraction = pillPositions.getFloat(KEY_PILL_Y, DEFAULT_PILL_Y)
    params.x = if (onRight) limits.right else limits.left
    params.y = (limits.top + fraction * limits.height()).toInt().coerceIn(limits.top, limits.bottom)
  }

  fun show() {
    if (pillView != null) return
    val wm = windowManager() ?: return

    val sizePx = dp(52f)
    val view =
      PillView(context).apply {
        setImageResource(R.drawable.ic_mic_pulse)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = (sizePx * 0.24f).toInt()
        setPadding(pad, pad, pad, pad)
        background = buildPillDrawable(isRecording = false)
        contentDescription = context.getString(R.string.pill_description)
        isClickable = true
        isFocusable = true
        // A plain click (TalkBack double tap, Switch Access, a keyboard) opens the assistant like a tap.
        setOnClickListener { open(false) }
      }
    androidx.core.view.ViewCompat.addAccessibilityAction(view, context.getString(R.string.pill_action_open)) { _, _ ->
      open(false)
    }
    androidx.core.view.ViewCompat.addAccessibilityAction(view, context.getString(R.string.pill_action_record)) { _, _ ->
      open(true)
    }

    val params =
      WindowManager.LayoutParams(
          sizePx,
          sizePx,
          WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
          WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
          PixelFormat.TRANSLUCENT,
        )
        .apply {
          gravity = Gravity.TOP or Gravity.LEFT
        }
    restorePillPosition(params, sizePx)

    attachPillTouchListener(view, params, wm, sizePx)

    runCatching {
      // Arrives small and transparent and opens to full size with a slight overshoot.
      view.alpha = 0f
      view.scaleX = PILL_ENTER_SCALE
      view.scaleY = PILL_ENTER_SCALE
      wm.addView(view, params)
      pillView = view
      pillParams = params
      view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(PILL_ENTER_MS)
        .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
      scheduleIdleDim(view)
    }
  }

  private fun animationsEnabled(): Boolean =
    android.animation.ValueAnimator.areAnimatorsEnabled()

  /** While the pill records it breathes, so it reads as live even at a glance. */
  private fun startPillPulse(view: View) {
    stopPillPulse(view)
    if (!animationsEnabled()) return
    pillPulseAnimator = android.animation.ValueAnimator.ofFloat(1f, PILL_PULSE_SCALE).apply {
      duration = 560L
      repeatMode = android.animation.ValueAnimator.REVERSE
      repeatCount = android.animation.ValueAnimator.INFINITE
      interpolator = android.view.animation.AccelerateDecelerateInterpolator()
      addUpdateListener {
        val scale = it.animatedValue as Float
        view.scaleX = scale
        view.scaleY = scale
      }
      start()
    }
  }

  private fun stopPillPulse(view: View?) {
    pillPulseAnimator?.cancel()
    pillPulseAnimator = null
    view?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(160L)
      ?.setInterpolator(android.view.animation.DecelerateInterpolator())?.start()
  }

  /** After a few seconds untouched the pill fades so it covers less of the app below. */
  private fun scheduleIdleDim(view: View) {
    pillDimRunnable?.let { handler.removeCallbacks(it) }
    val dim = Runnable { view.animate().alpha(PILL_IDLE_ALPHA).setDuration(300L).start() }
    pillDimRunnable = dim
    handler.postDelayed(dim, PILL_IDLE_DIM_MS)
  }

  private fun wakePill(view: View) {
    pillDimRunnable?.let { handler.removeCallbacks(it) }
    pillDimRunnable = null
    view.animate().cancel()
    view.alpha = 1f
  }

  /** The finger presses the pill in; on release it springs back. */
  private fun pressPill(view: View, pressed: Boolean) {
    if (pressed) {
      view.animate().scaleX(PILL_PRESSED_SCALE).scaleY(PILL_PRESSED_SCALE).setDuration(90L)
        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    } else {
      view.animate().scaleX(1f).scaleY(1f).setDuration(220L)
        .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
    }
  }

  /** On release the pill snaps to the nearer side edge with a short animation, then its position is saved. */
  private fun snapPillToEdge(view: View, params: WindowManager.LayoutParams, wm: WindowManager, sizePx: Int) {
    val limits = pillLimits(sizePx)
    params.y = params.y.coerceIn(limits.top, limits.bottom)
    val target = if (params.x + sizePx / 2 > (limits.left + limits.right + sizePx) / 2) limits.right else limits.left
    pillSnapAnimator?.cancel()
    pillSnapAnimator = android.animation.ValueAnimator.ofInt(params.x, target).apply {
      duration = 260L
      // Lands against the edge with a small give, like a magnet catching it.
      interpolator = android.view.animation.OvershootInterpolator(0.9f)
      addUpdateListener {
        if (pillView !== view) return@addUpdateListener
        params.x = it.animatedValue as Int
        runCatching { wm.updateViewLayout(view, params) }
      }
      addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) {
          if (pillView === view) savePillPosition(params, sizePx)
        }
      })
      start()
    }
  }

  private fun attachPillTouchListener(
    view: PillView,
    params: WindowManager.LayoutParams,
    wm: WindowManager,
    sizePx: Int,
  ) {
    val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(36f)
    var downRawX = 0f
    var downRawY = 0f
    var startX = 0
    var startY = 0
    var moved = false

    view.setOnTouchListener { touched, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          wakePill(view)
          pressPill(view, pressed = true)
          pillSnapAnimator?.cancel()
          downRawX = event.rawX
          downRawY = event.rawY
          startX = params.x
          startY = params.y
          moved = false
          isPillRecording = false

          val holdTask = Runnable {
            if (!moved) {
              isPillRecording = open(false)
              if (isPillRecording) {
                view.background = buildPillDrawable(isRecording = true)
                startPillPulse(view)
              }
            }
          }
          pillHoldRunnable = holdTask
          handler.postDelayed(holdTask, 320L)
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - downRawX
          val dy = event.rawY - downRawY
          if (!isPillRecording && (moved || abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
            if (!moved) pressPill(view, pressed = false)
            moved = true
            pillHoldRunnable?.let { handler.removeCallbacks(it) }
            val limits = pillLimits(sizePx)
            params.x = (startX + dx.toInt()).coerceIn(limits.left, limits.right)
            params.y = (startY + dy.toInt()).coerceIn(limits.top, limits.bottom)
            runCatching { wm.updateViewLayout(view, params) }
          }
          true
        }
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
          pillHoldRunnable?.let { handler.removeCallbacks(it) }
          pillHoldRunnable = null

          if (isPillRecording) {
            isPillRecording = false
            view.background = buildPillDrawable(isRecording = false)
            stopPillPulse(view)
          } else if (moved) {
            snapPillToEdge(view, params, wm, sizePx)
          } else {
            pressPill(view, pressed = false)
            if (event.actionMasked == MotionEvent.ACTION_UP) {
              // Goes through the click listener, so accessibility services see the same click.
              touched.performClick()
            }
          }
          scheduleIdleDim(view)
          true
        }
        else -> false
      }
    }
  }

  fun remove(animate: Boolean = true) {
    pillHoldRunnable?.let { handler.removeCallbacks(it) }
    pillHoldRunnable = null
    pillDimRunnable?.let { handler.removeCallbacks(it) }
    pillDimRunnable = null
    pillSnapAnimator?.cancel()
    pillSnapAnimator = null
    pillPulseAnimator?.cancel()
    pillPulseAnimator = null
    val wm = windowManager()
    // Only one pill leaves at a time: an older one still fading goes now (or when the service stops).
    if (!animate || pillView != null) pillExiting?.let { leaving ->
      leaving.animate().cancel()
      runCatching { wm?.removeView(leaving) }
      pillExiting = null
    }
    val view = pillView ?: return
    pillView = null
    pillParams = null
    view.setOnTouchListener(null)
    view.animate().cancel()
    if (animate && animationsEnabled() && view.isAttachedToWindow) {
      // Shrinks and fades before the window goes, instead of vanishing mid-frame.
      pillExiting = view
      view.animate().alpha(0f).scaleX(PILL_ENTER_SCALE).scaleY(PILL_ENTER_SCALE).setDuration(PILL_EXIT_MS)
        .setInterpolator(android.view.animation.AccelerateInterpolator())
        .withEndAction {
          if (pillExiting === view) {
            pillExiting = null
            runCatching { wm?.removeView(view) }
          }
        }
        .start()
    } else {
      runCatching { wm?.removeView(view) }
    }
  }

  private fun buildPillDrawable(isRecording: Boolean): GradientDrawable {
    val strokePx = dp(1f)
    return GradientDrawable().apply {
      shape = GradientDrawable.OVAL
      setColor(
        ContextCompat.getColor(
          context,
          if (isRecording) R.color.insto_signal else R.color.insto_surface_translucent,
        )
      )
      setStroke(
        strokePx,
        ContextCompat.getColor(
          context,
          if (isRecording) R.color.insto_on_signal else R.color.insto_accent,
        ),
      )
    }
  }


  private companion object {
    const val PILL_PREFS = "insto_floating_pill"
    const val KEY_PILL_RIGHT = "right_edge"
    const val KEY_PILL_Y = "y_fraction"
    const val DEFAULT_PILL_Y = 0.3f
    const val PILL_EDGE_MARGIN_DP = 8f
    const val PILL_IDLE_DIM_MS = 4_000L
    const val PILL_IDLE_ALPHA = 0.45f
    const val PILL_ENTER_SCALE = 0.6f
    const val PILL_ENTER_MS = 280L
    const val PILL_EXIT_MS = 160L
    const val PILL_PRESSED_SCALE = 0.88f
    const val PILL_PULSE_SCALE = 1.1f
  }
}

/**
 * The floating pill: an [ImageView] whose touch listener ends a tap in [performClick], so accessibility services see
 * the same click (1.58.0, lint ClickableViewAccessibility). Looks and behaves as before.
 */
private class PillView(context: android.content.Context) : ImageView(context) {
  override fun performClick(): Boolean = super.performClick()
}
