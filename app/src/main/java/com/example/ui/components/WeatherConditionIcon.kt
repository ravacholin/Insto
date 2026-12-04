package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.example.phone.InfoAnswer.WeatherCondition
import com.example.ui.theme.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Decorative pictogram for the SMN sky. The original description is already part of the answer's accessibility text.
 *
 * Monochrome and geometric, like the rest of Insto: a solid disc for the sun, hairline clouds that hide what is behind
 * them, and the weather itself (rain, flakes, gusts, the bolt) moving slowly on one shared clock. With the system's
 * animations off the drawing stays still at a fixed, readable frame.
 *
 * After sunset ([night]) a clear or partly cloudy sky shows a crescent moon and a few twinkling stars instead of the
 * sun; the rest of the weather looks the same by day and by night.
 *
 * [ink] draws what matters, [muted] what is in the back and [ground] is the card's surface, used to cut the clouds out.
 */
@Composable
internal fun WeatherConditionIcon(
  condition: WeatherCondition,
  ink: Color,
  muted: Color,
  ground: Color,
  night: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val clock = weatherClock()
  Canvas(modifier.size(ICON_SIZE_DP.dp)) {
    val unit = size.minDimension / VIEWPORT
    scale(unit, unit, pivot = Offset.Zero) {
      // Read the clock while drawing, so a frame only redraws the canvas instead of recomposing the card.
      WeatherGlyph(this, clock.value, ink, muted, ground).draw(condition, night)
    }
  }
}

/** One loop of [LOOP_MS]; every motion turns a whole number of times per loop, so the restart never jumps. */
@Composable
private fun weatherClock(): State<Float> {
  if (rememberReducedMotion()) return remember { mutableFloatStateOf(STILL_FRAME) }
  return rememberInfiniteTransition(label = "weather_icon").animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(tween(LOOP_MS, easing = LinearEasing), RepeatMode.Restart),
    label = "weather_icon_clock",
  )
}

private const val VIEWPORT = 48f

/** Big enough to read next to the headline's display type; the drawing scales from the 48-unit viewport. */
private const val ICON_SIZE_DP = 80
private const val LOOP_MS = 12_000
private const val STILL_FRAME = 0.3f
private const val HAIRLINE = 1.5f
private const val TAU = (2 * PI).toFloat()

/** The cloud: a flat base and two domes, merged into one outline. Spans x 8..40, y 13..34 of the viewport. */
private val CloudPath: Path by lazy {
  val base = Path().apply { addRoundRect(RoundRect(8f, 24f, 40f, 34f, CornerRadius(5f))) }
  val small = Path().apply { addOval(Rect(Offset(18f, 25f), 7f)) }
  val big = Path().apply { addOval(Rect(Offset(28f, 22f), 9f)) }
  Path.combine(PathOperation.Union, Path.combine(PathOperation.Union, base, small), big)
}

private val GustPaths: List<Path> by lazy {
  listOf(
    "M6 16.5 H31.5 A4.5 4.5 0 1 0 27 12",
    "M6 24 H39 A4.5 4.5 0 1 1 34.5 28.5",
    "M6 32 H23 A4.5 4.5 0 1 1 18.5 36.5",
  ).map { PathParser().parsePathString(it).toPath() }
}

/** A disc with a bite taken out of its upper right: the crescent, centered at the origin with radius 1. */
private val CrescentPath: Path by lazy {
  val disc = Path().apply { addOval(Rect(Offset.Zero, 1f)) }
  val bite = Path().apply { addOval(Rect(Offset(0.55f, -0.42f), 0.86f)) }
  Path.combine(PathOperation.Difference, disc, bite)
}

private val BoltPath: Path by lazy {
  Path().apply {
    moveTo(26f, 27f)
    lineTo(18.5f, 38f)
    lineTo(23.5f, 38f)
    lineTo(20f, 47f)
    lineTo(30.5f, 34f)
    lineTo(25.5f, 34f)
    lineTo(29f, 27f)
    close()
  }
}

private class WeatherGlyph(
  private val scope: DrawScope,
  private val t: Float,
  private val ink: Color,
  private val muted: Color,
  private val ground: Color,
) {
  private val hairline = Stroke(width = HAIRLINE, cap = StrokeCap.Round, join = StrokeJoin.Round)

  fun draw(condition: WeatherCondition, night: Boolean) = when (condition) {
    WeatherCondition.CLEAR -> if (night) clearNight() else clear()
    WeatherCondition.PARTLY_CLOUDY -> if (night) partlyCloudyNight() else partlyCloudy()
    WeatherCondition.CLOUDY -> cloudy()
    WeatherCondition.RAIN -> rain()
    WeatherCondition.THUNDERSTORM -> thunderstorm()
    WeatherCondition.WIND -> wind()
    WeatherCondition.FOG -> fog()
    WeatherCondition.SNOW -> snow()
  }

  /** A solid disc inside a breathing ring and a dial of ticks that turns one notch per loop. */
  private fun clear() = with(scope) {
    val center = Offset(24f, 24f)
    drawCircle(ink, radius = 8f, center = center)
    val breath = sin(t * TAU * 2)
    drawCircle(muted, radius = 12.5f + 0.6f * breath, center = center, style = Stroke(1f))
    sunTicks(center, count = 12, inner = 16f, outer = 19f, major = 21.5f, turn = t * 30f)
  }

  /** The sun behind, a cloud in front that drifts a little and hides part of it. */
  private fun partlyCloudy() = with(scope) {
    val sun = Offset(17f, 17f)
    drawCircle(ink, radius = 6.5f, center = sun)
    sunTicks(sun, count = 8, inner = 9.5f, outer = 11.5f, major = 13f, turn = t * 45f)
    cloud(Offset(3f + 1.2f * sin(t * TAU), 5f), fillTone = 0f)
  }

  /** A crescent inside a faint orbit and three stars that twinkle out of step. */
  private fun clearNight() = with(scope) {
    val center = Offset(22f, 25f)
    drawCircle(muted.copy(alpha = 0.5f), radius = 15f, center = center, style = Stroke(1f))
    crescent(center, radius = 9.5f)
    star(Offset(36f, 11f), size = 2.6f, phase = 0f)
    star(Offset(40f, 26f), size = 1.8f, phase = 0.33f)
    star(Offset(11f, 9f), size = 1.6f, phase = 0.66f)
  }

  /** The crescent behind, a star beside it and the same drifting cloud as by day. */
  private fun partlyCloudyNight() = with(scope) {
    crescent(Offset(16f, 16f), radius = 7f)
    star(Offset(30f, 8f), size = 2f, phase = 0.2f)
    star(Offset(7f, 28f), size = 1.5f, phase = 0.7f)
    cloud(Offset(3f + 1.2f * sin(t * TAU), 5f), fillTone = 0f)
  }

  /** Two clouds at different depths drifting against each other. */
  private fun cloudy() {
    val sway = sin(t * TAU)
    cloud(Offset(-6f + 1.5f * sway, -7f), stroke = muted, fillTone = 0f)
    cloud(Offset(2f - 1.5f * sway, 4f), fillTone = 0.07f)
  }

  /** Slanted drops falling in four columns, out of phase, fading as they go. */
  private fun rain() = with(scope) {
    clipRect(0f, 30f, VIEWPORT, VIEWPORT) {
      val columns = floatArrayOf(14f, 20.5f, 27f, 33.5f)
      columns.forEachIndexed { i, x ->
        repeat(2) { k ->
          val p = fraction(t * 12f + i * 0.37f + k * 0.5f)
          val y = 29f + p * 20f
          val dx = -p * 4f
          drawLine(
            ink.copy(alpha = 1f - p * 0.8f),
            start = Offset(x + dx, y),
            end = Offset(x + dx - 1.6f, y + 4.5f),
            strokeWidth = HAIRLINE,
            cap = StrokeCap.Round,
          )
        }
      }
    }
    cloud(Offset(0f, -5f), fillTone = 0.07f)
  }

  /** A solid bolt under the cloud; every few seconds the cloud lights up with a double flash. */
  private fun thunderstorm() = with(scope) {
    val beat = fraction(t * 2f)
    val flash = if (beat < 0.03f || beat in 0.06f..0.08f) 1f else 0f
    drawPath(BoltPath, ink)
    clipRect(0f, 30f, VIEWPORT, VIEWPORT) {
      floatArrayOf(12f, 35f).forEachIndexed { i, x ->
        val p = fraction(t * 10f + i * 0.5f)
        val y = 29f + p * 18f
        drawLine(muted.copy(alpha = 1f - p), Offset(x - p * 3f, y), Offset(x - p * 3f - 1.4f, y + 4f),
          strokeWidth = HAIRLINE, cap = StrokeCap.Round)
      }
    }
    cloud(Offset(0f, -5f), fillTone = 0.07f + 0.3f * flash)
  }

  /** Three gust lines in grey, each crossed by a bright stretch that runs along it. */
  private fun wind() = with(scope) {
    GustPaths.forEachIndexed { i, gust ->
      drawPath(gust, muted.copy(alpha = 0.55f), style = hairline)
      val period = 64f
      val phase = -(t * 6f + i * 0.33f) * period
      drawPath(
        gust, ink,
        style = Stroke(
          width = HAIRLINE, cap = StrokeCap.Round, join = StrokeJoin.Round,
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, period - 14f), phase),
        ),
      )
    }
  }

  /** A faded cloud over bands of mist that slide past each other. */
  private fun fog() = with(scope) {
    cloud(Offset(0f, -7f), stroke = muted, fillTone = 0f)
    val bands = listOf(Triple(31f, 8f, 40f), Triple(35.5f, 12f, 36f), Triple(40f, 6f, 42f), Triple(44.5f, 14f, 32f))
    bands.forEachIndexed { i, (y, start, end) ->
      val slide = 2f * sin((t * 2f + i * 0.25f) * TAU)
      val dx = if (i % 2 == 0) slide else -slide
      drawLine(if (i % 2 == 0) ink else muted, Offset(start + dx, y), Offset(end + dx, y),
        strokeWidth = HAIRLINE, cap = StrokeCap.Round)
    }
  }

  /** Six-armed flakes that fall slowly, sway and turn. */
  private fun snow() = with(scope) {
    clipRect(0f, 30f, VIEWPORT, VIEWPORT) {
      val columns = floatArrayOf(13f, 21f, 29f, 36f)
      columns.forEachIndexed { i, x ->
        val p = fraction(t * 4f + i * 0.29f)
        val center = Offset(x + 1.5f * sin((p + i * 0.2f) * TAU), 30f + p * 17f)
        val alpha = 1f - p * 0.7f
        rotate(degrees = p * 120f + i * 20f, pivot = center) {
          repeat(3) { arm ->
            val angle = arm * PI / 3
            val reach = Offset((1.9f * cos(angle)).toFloat(), (1.9f * sin(angle)).toFloat())
            drawLine(ink.copy(alpha = alpha), center - reach, center + reach, strokeWidth = 1.1f, cap = StrokeCap.Round)
          }
        }
      }
    }
    cloud(Offset(0f, -5f), fillTone = 0.07f)
  }

  private fun crescent(center: Offset, radius: Float) = with(scope) {
    translate(center.x, center.y) {
      scale(radius, radius, pivot = Offset.Zero) { drawPath(CrescentPath, ink) }
    }
  }

  /** A four-pointed sparkle that brightens and dims twice per loop, [phase] of a beat behind the others. */
  private fun star(center: Offset, size: Float, phase: Float) = with(scope) {
    val glow = 0.5f + 0.5f * sin((t * 2f + phase) * TAU)
    val reach = size * (0.7f + 0.3f * glow)
    val color = ink.copy(alpha = 0.35f + 0.65f * glow)
    drawLine(color, center - Offset(reach, 0f), center + Offset(reach, 0f), strokeWidth = 1.1f, cap = StrokeCap.Round)
    drawLine(color, center - Offset(0f, reach), center + Offset(0f, reach), strokeWidth = 1.1f, cap = StrokeCap.Round)
  }

  /** Short ticks around [center]; every third one is longer, like the hours on a dial. */
  private fun sunTicks(center: Offset, count: Int, inner: Float, outer: Float, major: Float, turn: Float) = with(scope) {
    rotate(degrees = turn, pivot = center) {
      repeat(count) { i ->
        val angle = i * 2 * PI / count
        val reach = if (count >= 12 && i % 3 == 0) major else outer
        val dir = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        drawLine(
          if (reach == major) ink else muted,
          start = center + dir * inner,
          end = center + dir * reach,
          strokeWidth = HAIRLINE,
          cap = StrokeCap.Round,
        )
      }
    }
  }

  /**
   * The cloud moved by [offset]: cut out of what is behind it with [ground], tinted by [fillTone] of [ink] (the flash
   * of a storm raises it) and outlined with [stroke].
   */
  private fun cloud(offset: Offset, stroke: Color = ink, fillTone: Float) = with(scope) {
    translate(offset.x, offset.y) {
      drawPath(CloudPath, ground)
      if (fillTone > 0f) drawPath(CloudPath, ink.copy(alpha = fillTone.coerceAtMost(1f)))
      drawPath(CloudPath, stroke, style = hairline)
    }
  }

  private fun fraction(x: Float): Float = x - kotlin.math.floor(x)
}
