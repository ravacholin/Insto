package com.example.phone

import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * «Brillo al 50 %» as the brightness bar shows it (1.38.1). Since Android 9 the bar is perceptual: SystemUI maps its
 * position to `SCREEN_BRIGHTNESS` with the inverse of the HLG curve (AOSP `BrightnessUtils.convertGammaToLinear`).
 * Writing `255 * percent / 100` left «50 %» near 80 % of the bar; this writes the value the bar uses for that
 * position. 0 % and 100 % stay the minimum and the maximum.
 */
object BrightnessCurve {
  private const val R = 0.5
  private const val A = 0.17883277
  private const val B = 0.28466892
  private const val C = 0.55991073
  const val MAX_SETTING = 255

  /** The `SCREEN_BRIGHTNESS` value (0..255) for [percent] of the bar. [perceptual]: false before Android 9 (linear bar). */
  fun setting(percent: Int, perceptual: Boolean = true): Int {
    val p = percent.coerceIn(0, 100)
    if (!perceptual) return MAX_SETTING * p / 100
    val position = p / 100.0
    val hlg = if (position <= R) (position / R) * (position / R) else exp((position - C) / A) + B
    return (MAX_SETTING * (hlg.coerceIn(0.0, 12.0) / 12.0)).roundToInt().coerceIn(0, MAX_SETTING)
  }
}
