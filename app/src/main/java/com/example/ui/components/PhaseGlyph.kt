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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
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
 *
 * When [phase] changes under the same glyph (1.41.0), the old mark shrinks to 0.6 and fades in [InstoMotion.Short]
 * while the new one grows from 0.6 and appears in [InstoMotion.Medium], one over the other. From LISTENING to THINKING
 * the breathing ring contracts to THINKING's thin ring and only then the point appears. A glyph that is composed new
 * (inside [androidx.compose.animation.AnimatedContent], whose key is the line) simply shows its phase: that container
 * already moves. Still all in the draw phase; with reduced motion the new mark replaces the old one at once.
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

  // The change of phase (1.41.0): the mark leaving, frozen where it was last drawn, and one clock for the swap. Plain
  // holders, written after composition or while drawing, so none of this asks for another composition.
  val last = remember { arrayOf(phase) }
  val drawn = remember { floatArrayOf(AT_REST, LISTENING_REST) } // last clock value, last radius of the listening ring
  val leaving = remember(phase) { last[0].takeIf { it != phase && !reduced } }
  val leavingAt = remember(phase) { drawn.copyOf() }
  SideEffect { last[0] = phase }
  val morph = leaving == AssistPhase.LISTENING && phase == AssistPhase.THINKING
  val swapMs = if (morph) InstoMotion.Medium + InstoMotion.Short else InstoMotion.Medium
  val swap = remember(phase) { Animatable(if (leaving == null) 1f else 0f) }
  // The check draws itself once, after it has come in.
  val draw = remember(phase) { Animatable(if (reduced || phase != AssistPhase.DONE) 1f else 0f) }
  LaunchedEffect(phase, reduced) {
    if (swap.value < 1f) swap.animateTo(1f, tween(swapMs, easing = LinearEasing))
    if (!reduced && phase == AssistPhase.DONE) draw.animateTo(1f, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
  }

  Canvas(modifier.size(size).clearAndSetSemantics {}) {
    // A glyph at rest (reduced motion, or a phase that does not loop) draws its still form.
    val p = t?.value ?: AT_REST
    val ms = swap.value * swapMs
    if (leaving == null || ms >= swapMs) {
      drawPhase(phase, p, ink, signal, blink?.value ?: 1f, draw.value, drawn)
      drawn[0] = p
      return@Canvas
    }
    if (morph) {
      // The ring that breathed contracts to the thin ring; only then the point comes in, already going round.
      val k = InstoMotion.Emphasized.transform((ms / InstoMotion.Medium).coerceIn(0f, 1f))
      val r = this.size.minDimension / 2
      val stroke = 1.6.dp.toPx()
      drawCircle(ink.copy(alpha = ink.alpha * (1f - 0.65f * k)), radius = r * (leavingAt[1] + (0.75f - leavingAt[1]) * k),
        center = center, style = Stroke(stroke * (1f - 0.3f * k)))
      val dot = InstoMotion.Emphasized.transform(((ms - InstoMotion.Medium) / InstoMotion.Short).coerceIn(0f, 1f))
      if (dot > 0f) withAlpha(dot) { drawThinkingPoint(if (p < 0f) 0.5f else p, ink) }
      return@Canvas
    }
    val out = InstoMotion.Exit.transform((ms / InstoMotion.Short).coerceIn(0f, 1f))
    if (out < 1f) withAlpha(1f - out) {
      scale(1f - 0.4f * out) { drawPhase(leaving, leavingAt[0], ink, signal, 1f, 1f, null) }
    }
    val inn = InstoMotion.Emphasized.transform((ms / InstoMotion.Medium).coerceIn(0f, 1f))
    if (inn > 0f) withAlpha(inn) {
      scale(0.6f + 0.4f * inn) { drawPhase(phase, p, ink, signal, blink?.value ?: 1f, draw.value, drawn) }
    }
  }
}

/** Draws [block] as one layer at [alpha], so strokes that cross inside a mark do not add up while it fades. */
private inline fun DrawScope.withAlpha(alpha: Float, block: DrawScope.() -> Unit) {
  drawIntoCanvas { it.saveLayer(androidx.compose.ui.geometry.Rect(Offset.Zero, size), Paint().apply { this.alpha = alpha }) }
  block()
  drawIntoCanvas { it.restore() }
}

/** The point of THINKING on its ring, at clock [p]. */
private fun DrawScope.drawThinkingPoint(p: Float, ink: Color) {
  val r = size.minDimension / 2
  val a = 2 * PI.toFloat() * p - PI.toFloat() / 2
  drawCircle(ink, radius = 1.6.dp.toPx() * 1.2f, center = Offset(center.x + r * 0.75f * cos(a), center.y + r * 0.75f * sin(a)))
}

/**
 * One mark. [clock] is the clock of the looping phases, [blink] the REC light, [check] how much of the check is drawn.
 * [drawn], when given, keeps the listening ring's last radius for the morph into THINKING (1.41.0).
 */
private fun DrawScope.drawPhase(
  phase: AssistPhase, clock: Float, ink: Color, signal: Color, blink: Float, check: Float, drawn: FloatArray?,
) {
  val r = size.minDimension / 2
  val c = center
  val stroke = 1.6.dp.toPx()
  val still = clock < 0f
  val p = if (still) 0.5f else clock
  when (phase) {
    // A ring that breathes: the microphone is open.
    AssistPhase.LISTENING -> {
      val k = 0.55f + 0.35f * (0.5f - 0.5f * cos(2 * PI.toFloat() * p))
      drawn?.set(1, k)
      drawCircle(ink, radius = r * k, center = c, style = Stroke(stroke))
    }
    // A square like a REC light, hard on and off.
    AssistPhase.RECORDING -> {
      val side = r * 1.1f
      drawRect(signal.copy(alpha = blink), topLeft = Offset(c.x - side / 2, c.y - side / 2), size = Size(side, side))
    }
    // Three lines of text that fill in one after the other.
    AssistPhase.TRANSCRIBING -> listOf(0.9f, 0.65f, 0.8f).forEachIndexed { i, width ->
      val y = c.y + (i - 1) * r * 0.6f
      val grown = if (still) 1f else (p * 3f - i).coerceIn(0f, 1f)
      val w = 2 * r * width * grown.coerceAtLeast(0.15f)
      drawLine(ink, Offset(c.x - r, y), Offset(c.x - r + w, y), strokeWidth = stroke, cap = StrokeCap.Butt)
    }
    // A thin ring and a point going round it.
    AssistPhase.THINKING -> {
      drawCircle(ink.copy(alpha = 0.35f), radius = r * 0.75f, center = c, style = Stroke(stroke * 0.7f))
      drawThinkingPoint(p, ink)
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
      measure.getSegment(0f, measure.length * check, partial, true)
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

/** The clock value of a glyph at rest: still marks, the transcribing lines all full. */
private const val AT_REST = -1f

/** The listening ring's radius at rest, as a fraction of the glyph's half size. */
private const val LISTENING_REST = 0.9f

private fun periodOf(phase: AssistPhase): Int = when (phase) {
  AssistPhase.LISTENING -> 1_400
  AssistPhase.TRANSCRIBING -> 1_200
  AssistPhase.THINKING -> 1_000
  AssistPhase.EXECUTING -> 900
  else -> 1_000
}
