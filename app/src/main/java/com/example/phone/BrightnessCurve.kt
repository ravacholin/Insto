package com.example.phone

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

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

  /** The bar's position (0..100) for a `SCREEN_BRIGHTNESS` [setting]: the inverse of [setting] (1.90.0). */
  fun percent(setting: Int): Int {
    val hlg = setting.coerceIn(0, MAX_SETTING) / MAX_SETTING.toDouble() * 12.0
    val position = if (hlg <= 1.0) sqrt(hlg) * R else A * ln(hlg - B) + C
    return (position * 100).roundToInt().coerceIn(0, 100)
  }
}

/**
 * 1.90.0: «subí el brillo», «bajá el brillo»: [STEP] points from the current brightness. It travels as the argument of
 * the brightness action («+20»), without a percentage, so nothing takes it for a level. Pure.
 */
object RelativeBrightness {
  const val STEP = 20
  private val shape = Regex("[+-][1-9][0-9]?")
  private val phrase = Regex("^(subi|aumenta|baja|reduce) (?:el )?brillo(?: de (?:la )?pantalla)?$")

  fun command(up: Boolean) = PhoneCommand.Platform(PlatformAction.BRIGHTNESS, if (up) "+$STEP" else "-$STEP")

  /** Reads canonical text; null when it says anything else (a level, an amount, a time). */
  fun parse(canonical: String): PhoneCommand.Platform? =
    phrase.matchEntire(canonical)?.let { command(up = it.groupValues[1] in setOf("subi", "aumenta")) }

  /** The signed points of [command], or null when it is not a relative brightness. */
  fun points(command: PhoneCommand?): Int? = (command as? PhoneCommand.Platform)
    ?.takeIf { it.action == PlatformAction.BRIGHTNESS && it.percent == null && it.content == null }
    ?.argument?.takeIf(shape::matches)?.toInt()

  /** The new level, 1..100, or null when [setting] is not a value Android can have: the current one is never guessed. */
  fun target(setting: Int?, points: Int): Int? =
    setting?.takeIf { it in 0..BrightnessCurve.MAX_SETTING }?.let { (BrightnessCurve.percent(it) + points).coerceIn(1, 100) }
}
