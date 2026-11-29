package com.example.assist

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

/**
 * The numbered badges over the real screen, in a TYPE_ACCESSIBILITY_OVERLAY window (the type the pill already uses).
 * The window stops above Insto's compact panel so its microphone and «Parar» stay reachable. A touch on a badge picks
 * that mark; any other touch is the person's and is reported as such (it stops a running plan).
 */
internal class ScreenMarksOverlay(private val service: AccessibilityService) {
  private var view: MarksView? = null
  private val windowManager get() = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

  fun show(all: List<Mark>, highlighted: List<Mark>, caption: String?, reservedBottom: Int?, onTouch: (Int?) -> Unit) {
    val wm = windowManager ?: return
    val existing = view
    if (existing != null) {
      existing.update(all, highlighted, caption, onTouch)
      return
    }
    val created = MarksView(service).also { it.update(all, highlighted, caption, onTouch) }
    val height = reservedBottom?.takeIf { it > 0 } ?: WindowManager.LayoutParams.MATCH_PARENT
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT, height,
      WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
      PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 0 }
    runCatching { wm.addView(created, params); view = created }
  }

  fun remove() {
    val current = view ?: return
    view = null
    runCatching { windowManager?.removeView(current) }
  }

  private class MarksView(context: Context) : View(context) {
    private var marks: List<Mark> = emptyList()
    private var highlighted: List<Mark> = emptyList()
    private var caption: String? = null
    private var onTouch: (Int?) -> Unit = {}
    private val origin = IntArray(2)
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private val radius = dp(13f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E6111111") }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = dp(1.5f) }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = dp(13f); textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFFFD54F"); style = Paint.Style.STROKE; strokeWidth = dp(3f) }
    private val dim = Paint().apply { color = Color.parseColor("#33000000") }
    private val captionBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F0FFD54F") }
    private val captionText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = dp(14f) }

    fun update(all: List<Mark>, focus: List<Mark>, text: String?, touch: (Int?) -> Unit) {
      marks = all; highlighted = focus; caption = text; onTouch = touch
      contentDescription = if (focus.isEmpty()) "${all.size} elementos numerados" else text
      invalidate()
    }

    private fun center(mark: Mark): Pair<Float, Float> {
      getLocationOnScreen(origin)
      val x = (mark.bounds.left + radius + dp(2f)).coerceAtMost(mark.bounds.right.toFloat()) - origin[0]
      val y = (mark.bounds.top + radius + dp(2f)).coerceAtMost(mark.bounds.bottom.toFloat()) - origin[1]
      return x to y
    }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      getLocationOnScreen(origin)
      if (highlighted.isNotEmpty()) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
      for (mark in highlighted) {
        val rect = RectF(mark.bounds.left.toFloat() - origin[0], mark.bounds.top.toFloat() - origin[1],
          mark.bounds.right.toFloat() - origin[0], mark.bounds.bottom.toFloat() - origin[1])
        canvas.drawRoundRect(rect, dp(6f), dp(6f), frame)
      }
      val shown = if (highlighted.isEmpty()) marks else highlighted
      for (mark in shown) {
        val (x, y) = center(mark)
        canvas.drawCircle(x, y, radius, fill)
        canvas.drawCircle(x, y, radius, ring)
        canvas.drawText(mark.n.toString(), x, y - (number.descent() + number.ascent()) / 2, number)
      }
      val text = caption ?: return
      val single = highlighted.singleOrNull() ?: return
      val clipped = if (text.length > 60) text.take(59) + "…" else text
      val w = captionText.measureText(clipped) + dp(16f)
      val left = (single.bounds.left - origin[0].toFloat()).coerceIn(0f, (width - w).coerceAtLeast(0f))
      val below = single.bounds.bottom - origin[1] + dp(6f)
      val top = if (below + dp(30f) < height) below else (single.bounds.top - origin[1] - dp(36f)).coerceAtLeast(0f)
      canvas.drawRoundRect(RectF(left, top, left + w, top + dp(30f)), dp(6f), dp(6f), captionBg)
      canvas.drawText(clipped, left + dp(8f), top + dp(20f), captionText)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
      if (event.actionMasked != MotionEvent.ACTION_UP) return true
      val shown = if (highlighted.isEmpty()) marks else highlighted
      val hit = shown.firstOrNull { mark ->
        val (x, y) = center(mark)
        val dx = event.x - x; val dy = event.y - y
        dx * dx + dy * dy <= (radius * 2.2f) * (radius * 2.2f)
      }
      onTouch(hit?.n)
      return true
    }
  }
}
