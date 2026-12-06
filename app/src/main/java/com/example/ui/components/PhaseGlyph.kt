package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.AssistPhase
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * One small mark per phase, each with its own form or movement, in the monochrome palette: Signal red only for
 * recording and error. Everything moves in the draw phase (animated values are read inside the Canvas), so no frame
 * recomposes the panel nor touches the semantics tree: no accessibility event comes out of it, and the screenshot's
 * capture never sees it as a change of the screen (1.35.1). With reduced motion every glyph is still, at rest.
 * [color] is the ink of the monochrome marks (onSurface by default); the white primary button passes its own content
 * color so the EXECUTING rail reads black on white (1.40.1). Signal stays Signal.
 */
@Composable
fun PhaseGlyph(phase: AssistPhase, modifier: Modifier = Modifier, size: Dp = 18.dp, color: Color = Color.Unspecified) {
  val reduced = rememberReducedMotion()
  val ink = color.takeOrElse { MaterialTheme.colorScheme.onSurface }
  val signal = MaterialTheme.colorScheme.error
  val loop = rememberInfiniteTransition(label = "phase_glyph")
  // One clock for the looping phases; at rest (0.5) with reduced motion.
  val looping = phase in setOf(AssistPhase.LISTENING, AssistPhase.TRANSCRIBING, AssistPhase.THINKING, AssistPhase.EXECUTING)
  val t = if (reduced || !looping) null else loop.animateFloat(0f, 1f,
    infiniteRepeatable(tween(periodOf(phase), easing = LinearEasing), RepeatMode.Restart), label = "phase_t")
  val blink = if (reduced || phase != AssistPhase.RECORDING) null else loop.animateFloat(1f, 1f,
    infiniteRepeatable(keyframes { durationMillis = 1000; 1f at 0; 1f at 599; 0.2f at 600; 0.2f at 999 }, RepeatMode.Restart),
    label = "phase_blink")
  // The check draws itself once.
  val draw = remember(phase) { Animatable(if (reduced || phase != AssistPhase.DONE) 1f else 0f) }
  LaunchedEffect(phase, reduced) { if (!reduced && phase == AssistPhase.DONE) draw.animateTo(1f, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) }

  Canvas(modifier.size(size).clearAndSetSemantics {}) {
    val r = this.size.minDimension / 2
    val c = center
    val p = t?.value ?: 0.5f
    val stroke = 1.6.dp.toPx()
    when (phase) {
      // A ring that breathes: the microphone is open.
      AssistPhase.LISTENING -> drawCircle(ink, radius = r * (0.55f + 0.35f * (0.5f - 0.5f * cos(2 * PI.toFloat() * p))),
        center = c, style = Stroke(stroke))
      // A square like a REC light, hard on and off.
      AssistPhase.RECORDING -> {
        val side = r * 1.1f
        drawRect(signal.copy(alpha = blink?.value ?: 1f), topLeft = Offset(c.x - side / 2, c.y - side / 2), size = Size(side, side))
      }
      // Three lines of text that fill in one after the other.
      AssistPhase.TRANSCRIBING -> listOf(0.9f, 0.65f, 0.8f).forEachIndexed { i, width ->
        val y = c.y + (i - 1) * r * 0.6f
        val grown = if (t == null) 1f else ((p * 3f - i).coerceIn(0f, 1f))
        val w = 2 * r * width * grown.coerceAtLeast(0.15f)
        drawLine(ink, Offset(c.x - r, y), Offset(c.x - r + w, y), strokeWidth = stroke, cap = StrokeCap.Butt)
      }
      // A thin ring and a point going round it.
      AssistPhase.THINKING -> {
        drawCircle(ink.copy(alpha = 0.35f), radius = r * 0.75f, center = c, style = Stroke(stroke * 0.7f))
        val a = 2 * PI.toFloat() * p - PI.toFloat() / 2
        drawCircle(ink, radius = stroke * 1.2f, center = Offset(c.x + r * 0.75f * cos(a), c.y + r * 0.75f * sin(a)))
      }
      // A rail with a segment running along it.
      AssistPhase.EXECUTING -> {
        drawLine(ink.copy(alpha = 0.3f), Offset(c.x - r, c.y), Offset(c.x + r, c.y), strokeWidth = stroke)
        val x = c.x - r + 2 * r * p
        drawLine(ink, Offset((x - r * 0.4f).coerceAtLeast(c.x - r), c.y), Offset((x + r * 0.4f).coerceAtMost(c.x + r), c.y),
          strokeWidth = stroke * 1.6f, cap = StrokeCap.Butt)
      }
      // A hollow circle with a point in the middle: still, it waits for you.
      AssistPhase.AWAITING_CONFIRMATION -> {
        drawCircle(ink, radius = r * 0.8f, center = c, style = Stroke(stroke))
        drawCircle(ink, radius = stroke * 1.3f, center = c)
      }
      // A check.
      AssistPhase.DONE -> {
        val path = Path().apply {
          moveTo(c.x - r * 0.7f, c.y); lineTo(c.x - r * 0.2f, c.y + r * 0.5f); lineTo(c.x + r * 0.75f, c.y - r * 0.55f)
        }
        val measure = androidx.compose.ui.graphics.PathMeasure().apply { setPath(path, false) }
        val partial = Path()
        measure.getSegment(0f, measure.length * draw.value, partial, true)
        drawPath(partial, ink, style = Stroke(stroke * 1.2f, cap = StrokeCap.Square))
      }
      // A cross, in Signal.
      AssistPhase.ERROR -> {
        val d = r * 0.6f
        drawLine(signal, Offset(c.x - d, c.y - d), Offset(c.x + d, c.y + d), strokeWidth = stroke * 1.2f)
        drawLine(signal, Offset(c.x + d, c.y - d), Offset(c.x - d, c.y + d), strokeWidth = stroke * 1.2f)
      }
    }
  }
}

private fun periodOf(phase: AssistPhase): Int = when (phase) {
  AssistPhase.LISTENING -> 1_400
  AssistPhase.TRANSCRIBING -> 1_200
  AssistPhase.THINKING -> 1_000
  AssistPhase.EXECUTING -> 900
  else -> 1_000
}
