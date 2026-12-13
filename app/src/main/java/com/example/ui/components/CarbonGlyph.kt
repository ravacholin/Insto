package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.AssistPhase
import com.example.ui.CarbonActivity
import com.example.ui.theme.rememberCalmMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Carbon Alive's small mark (1.78.0), for the status line, the result card and the rows of «Ahora». The phases that
 * already had a mark keep it ([PhaseGlyph]); the three Carbon Alive adds draw their own geometry, in the same ink:
 * - [CarbonActivity.SENDING]: a ring with a point leaving it upwards, again and again: it left, nothing ran.
 * - [CarbonActivity.VERIFYING]: a dashed ring that turns slowly: Android is being asked.
 * - [CarbonActivity.UNCERTAIN]: an open ring, still: neither check nor cross.
 * - [CarbonActivity.DELIVERED] (1.81.0): the sending ring, still, with its point resting above it: it arrived.
 * - [CarbonActivity.REPLIED] (1.81.0): a closed thin ring with a point at its centre: something came back.
 * [CarbonActivity.AVAILABLE] draws nothing. Decorative for TalkBack (the line says it). With calm motion
 * ([rememberCalmMotion]) the loops hold a still form; nothing loops at all while the mark is not composed.
 */
@Composable
fun CarbonGlyph(
  activity: CarbonActivity,
  modifier: Modifier = Modifier,
  phase: AssistPhase? = null,
  size: Dp = 18.dp,
  color: Color = Color.Unspecified,
) {
  val mapped = when (activity) {
    CarbonActivity.AVAILABLE -> return
    CarbonActivity.LISTENING -> phase?.takeIf { it == AssistPhase.RECORDING } ?: AssistPhase.LISTENING
    CarbonActivity.TRANSCRIBING -> AssistPhase.TRANSCRIBING
    CarbonActivity.INTERPRETING -> AssistPhase.THINKING
    CarbonActivity.EXECUTING -> AssistPhase.EXECUTING
    CarbonActivity.AWAITING -> AssistPhase.AWAITING_CONFIRMATION
    CarbonActivity.CONFIRMED -> AssistPhase.DONE
    CarbonActivity.ERROR -> AssistPhase.ERROR
    CarbonActivity.SENDING, CarbonActivity.VERIFYING, CarbonActivity.UNCERTAIN, CarbonActivity.DELIVERED,
    CarbonActivity.REPLIED -> null
  }
  if (mapped != null) {
    PhaseGlyph(mapped, modifier, size, color)
    return
  }
  val ink = color.takeOrElse { MaterialTheme.colorScheme.onSurface }
  val calm = rememberCalmMotion()
  val t = if (calm || !activity.loops) null else rememberInfiniteTransition(label = "carbon_glyph").animateFloat(0f, 1f,
    infiniteRepeatable(tween(if (activity == CarbonActivity.SENDING) SEND_PERIOD else VERIFY_PERIOD, easing = LinearEasing),
      RepeatMode.Restart), label = "carbon_glyph_t")
  Canvas(modifier.size(size).clearAndSetSemantics {}) {
    drawCarbonMark(activity, t?.value, ink)
  }
}

/** One of Carbon Alive's own marks at clock [p] (null: its still form). */
private fun DrawScope.drawCarbonMark(activity: CarbonActivity, p: Float?, ink: Color) {
  val r = size.minDimension / 2
  val c = center
  val stroke = 1.6.dp.toPx()
  when (activity) {
    CarbonActivity.SENDING -> {
      // The ring stays where it is; the point leaves it towards the top and fades: on its way, nothing done yet.
      drawCircle(ink.copy(alpha = 0.45f), radius = r * 0.55f, center = Offset(c.x, c.y + r * 0.2f), style = Stroke(stroke))
      val k = p ?: 0.5f
      val y = c.y + r * 0.2f - r * 0.55f - (r * 0.6f) * k
      drawLine(ink.copy(alpha = 1f - 0.7f * k), Offset(c.x, y + r * 0.35f), Offset(c.x, y), strokeWidth = stroke,
        cap = StrokeCap.Round)
    }
    CarbonActivity.VERIFYING -> {
      val dash = (2 * PI.toFloat() * r * 0.8f) / 12f
      val turn = (p ?: 0f) * 360f
      rotateAround(turn) {
        drawCircle(ink, radius = r * 0.8f, center = c,
          style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash * 0.55f, dash * 0.45f))))
      }
    }
    CarbonActivity.UNCERTAIN -> {
      // An open ring: three quarters, its gap at the top right, where a check would have closed.
      drawArc(ink.copy(alpha = 0.75f), startAngle = -20f, sweepAngle = 290f, useCenter = false,
        topLeft = Offset(c.x - r * 0.8f, c.y - r * 0.8f), size = Size(r * 1.6f, r * 1.6f),
        style = Stroke(stroke, cap = StrokeCap.Butt))
      drawCircle(ink, radius = stroke * 0.9f, center = Offset(c.x + r * 0.8f * cos(-PI.toFloat() / 4f),
        c.y + r * 0.8f * sin(-PI.toFloat() / 4f)))
    }
    CarbonActivity.DELIVERED -> {
      drawCircle(ink.copy(alpha = 0.45f), radius = r * 0.55f, center = Offset(c.x, c.y + r * 0.2f), style = Stroke(stroke))
      drawCircle(ink, radius = stroke * 1.1f, center = Offset(c.x, c.y - r * 0.75f))
    }
    CarbonActivity.REPLIED -> {
      drawCircle(ink.copy(alpha = 0.75f), radius = r * 0.8f, center = c, style = Stroke(stroke))
      drawCircle(ink, radius = stroke * 1.3f, center = c)
    }
    else -> Unit
  }
}

private inline fun DrawScope.rotateAround(degrees: Float, block: DrawScope.() -> Unit) {
  drawContext.transform.rotate(degrees, center)
  block()
  drawContext.transform.rotate(-degrees, center)
}

/** One climb of the sending point. */
private const val SEND_PERIOD = 1_100
/** One turn of the verifying ring: slow, it is waiting for an answer. */
private const val VERIFY_PERIOD = 2_400
