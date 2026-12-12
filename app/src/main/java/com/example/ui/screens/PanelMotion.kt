package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The panel's way out (1.42.0), held by its activity and drawn by [AssistOverlayScreen]: [back] follows the back
 * gesture (0 to 1, already eased) and [exit] the panel's own exit. Both are read while drawing. While [closing], the
 * panel takes no touches.
 */
@Stable
class PanelMotion(expanded: Float = 0f) {
  val back = Animatable(0f)
  val exit = Animatable(0f)
  /**
   * 1.63.0: how far the panel is stretched towards Inicio (0 the pill, 1 the whole screen). The pill drives it from 0
   * when «Ampliar» hands the session over; Inicio holds it at 1 and lowers it when it goes back to the pill.
   */
  val expand = Animatable(expanded)
  var dragProgress by mutableFloatStateOf(0f)
  val progress: Float get() = (expand.value - dragProgress).coerceIn(0f, 1f)
  var pillHeightFraction by mutableFloatStateOf(0.35f)
  var arrivingFromHandoff = false
  var arrivalTarget by mutableStateOf<Float?>(null)
  var closing by mutableStateOf(false)

  fun restorePillHeight(fraction: Float) {
    if (fraction in 0f..1f) pillHeightFraction = fraction
  }

  companion object {
    // 1.63.0: both windows use the same stretch at the handoff boundary.
    const val TO_HOME = 0.84f
    const val TO_PILL = 0.16f
    const val PILL_HEIGHT = "assistant_pill_height"

    /** How far the gesture takes the panel: scale, drop (dp). The veil fades in the same proportion. */
    const val BACK_SCALE = 0.94f
    const val BACK_DROP_DP = 24f
    /** The exit: drop (dp) and scale, while it fades out with the veil. */
    const val EXIT_DROP_DP = 40f
    const val EXIT_SCALE = 0.97f
    /** How much of the expansion Inicio's top bar gives back while dragged down to return to the pill. */
    const val DRAG_PREVIEW = 0.3f

    /**
     * The gesture's progress, decelerated (like Android's own back preview): it answers the first centimetres of the
     * finger and settles towards the end, never linear.
     */
    /**
     * A sheet's drag with resistance (1.78.0): the sheet's offset (px, positive down) after the finger moved [delta]
     * from [current]. Down it follows the finger; up, past its resting place, it gives only [SHEET_RESIST] of each
     * pixel and never more than [upLimit], like something held at its top. Pure.
     */
    fun sheetDrag(current: Float, delta: Float, upLimit: Float): Float {
      val raw = current + delta
      if (raw >= 0f) return raw
      val over = if (current > 0f) raw else delta
      val base = if (current > 0f) 0f else current
      return (base + over * SHEET_RESIST).coerceAtLeast(-upLimit)
    }

    /** Of each pixel a sheet is pushed up past its rest, how much it moves. */
    const val SHEET_RESIST = 0.25f

    fun easeBack(progress: Float): Float {
      val p = progress.coerceIn(0f, 1f)
      return 1f - (1f - p) * (1f - p)
    }
  }
}
