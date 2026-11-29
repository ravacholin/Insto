package com.example.assist

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager

/** Closes Quick Settings before capture and keeps the previous window visible until the pill is ready. */
class TileTrampolineActivity : Activity() {
  private val handler = Handler(Looper.getMainLooper())
  private var done = false
  private var visible = false
  private var started = 0L
  private val fallback = Runnable { proceed(false) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    started = SystemClock.elapsedRealtime()
    handler.postDelayed(fallback, ScreenCapture.WAIT_MS)
  }

  override fun onStart() {
    super.onStart()
    visible = true
  }

  override fun onStop() {
    visible = false
    super.onStop()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) proceed(true)
  }

  private fun proceed(focused: Boolean) {
    if (done) return
    done = true
    handler.removeCallbacks(fallback)
    val action = intent.action.takeIf { it == AssistActivity.ACTION_RECORD_AUDIO } ?: Intent.ACTION_ASSIST
    val remaining = (ScreenCapture.WAIT_MS - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0L)
    PingAutoSendAccessibilityService.launchPanel(this, action, transparentWindow = true,
      capture = focused, waitMs = remaining, shouldOpen = { visible && !isFinishing && !isDestroyed },
      onOpened = { finish() })
  }

  override fun onDestroy() {
    handler.removeCallbacks(fallback)
    super.onDestroy()
  }
}
