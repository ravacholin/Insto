package com.example.assist

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * The quick settings tile opens this transparent, empty activity so the shade closes before anything looks at the
 * screen. Once it has focus (the shade is gone), the connected Accessibility service reads the app underneath and
 * takes the capture exactly as for the pill; Insto's own windows are never read. Without the service the panel opens
 * as before, without the screen. It draws nothing and leaves at once.
 */
class TileTrampolineActivity : Activity() {
  private val handler = Handler(Looper.getMainLooper())
  private var done = false
  private val fallback = Runnable { proceed() }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    handler.postDelayed(fallback, FOCUS_WAIT_MS)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) proceed()
  }

  private fun proceed() {
    if (done) return
    done = true
    handler.removeCallbacks(fallback)
    if (!PingAutoSendAccessibilityService.openFromTile()) {
      runCatching {
        startActivity(Intent(this, AssistActivity::class.java).apply {
          action = Intent.ACTION_ASSIST
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
      }
    }
    finish()
    @Suppress("DEPRECATION") overridePendingTransition(0, 0)
  }

  override fun onDestroy() {
    handler.removeCallbacks(fallback)
    super.onDestroy()
  }

  companion object {
    /** The shade usually closes well before this; past it, Insto goes on anyway. */
    const val FOCUS_WAIT_MS = 600L
  }
}
