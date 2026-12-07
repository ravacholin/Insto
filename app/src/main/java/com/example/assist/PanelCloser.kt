package com.example.assist

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How the floating panel leaves (1.42.0), as a rule free of Android so it can be tested on the JVM.
 *
 * Two ways out, and [finish] is called once whatever happens:
 * - [close]: the person closed it (back, the X, a tap outside, the result card's own close). [release] runs at once
 *   (the microphone is let go there), then the panel animates out and finishes when the animation ends, or after
 *   [timeoutMillis] if frames stop coming. Not resumed (screen off, another app in front) or with reduced motion: it
 *   finishes right away, without animating.
 * - [finishNow]: a send or a handoff to another window (WhatsApp, the dialer, Ajustes…). That window covers the panel,
 *   so nothing animates and the theme's transition stays: never through [close].
 *
 * [finish] receives whether the exit was the panel's own animation, so the activity can drop the system's closing
 * animation only then. Once closing, any other request is ignored.
 */
class PanelCloser(
  private val scope: CoroutineScope,
  private val finish: (ownExit: Boolean) -> Unit,
  private val timeoutMillis: Long = TIMEOUT_MILLIS,
) {
  enum class Route { ANIMATED, DIRECT }

  /** True from the first request on: the panel takes no more touches and back does nothing else. */
  var closing = false
    private set
  private var finished = false
  private var timeout: Job? = null

  /** The person's close. Null when a close is already under way (ignored). */
  fun close(resumed: Boolean, reducedMotion: Boolean, release: () -> Unit = {}): Route? {
    if (closing) return null
    closing = true
    release()
    if (!resumed || reducedMotion) {
      finishOnce(ownExit = false)
      return Route.DIRECT
    }
    // The hard limit runs on the activity's own scope, not on Compose's frames.
    timeout = scope.launch {
      delay(timeoutMillis)
      finishOnce(ownExit = true)
    }
    return Route.ANIMATED
  }

  /** The exit animation reached its end. */
  fun animationEnded() {
    if (closing) finishOnce(ownExit = true)
  }

  /** A send or a handoff: finish now, with the theme's transition. */
  fun finishNow() {
    closing = true
    finishOnce(ownExit = false)
  }

  private fun finishOnce(ownExit: Boolean) {
    if (finished) return
    finished = true
    timeout?.cancel()
    timeout = null
    finish(ownExit)
  }

  companion object {
    /** The exit lasts [com.example.ui.theme.InstoMotion.Medium]; past this, the panel finishes anyway. */
    const val TIMEOUT_MILLIS = 400L
  }
}
