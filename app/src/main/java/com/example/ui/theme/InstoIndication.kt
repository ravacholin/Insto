package com.example.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Insto's own touch (1.42.0), in place of Material's ripple everywhere: while pressed, the block goes one grey step
 * lighter (one step darker on a white block) and a 1 dp [Paper] outline follows its [shape]. It comes in over
 * [InstoMotion.Short] with [InstoMotion.Emphasized] and leaves over [InstoMotion.Short] with [InstoMotion.Exit]; no
 * circle and nothing grows from the finger. A quick tap still shows the whole entrance before it leaves; a cancelled
 * press (a scroll) leaves at once. With reduced motion the change is instant. Only drawing: no semantics, no layout.
 *
 * 1.78.0 (Carbon Interaction): the block also sinks, drawn only. Its content scales towards its centre so that no
 * edge moves in more than the profile's depth ([MotionProfile.pressDepthDp]) and nothing gets smaller than
 * [MotionProfile.pressScale]: a 48 dp icon and a full-width card answer the finger with the same physical give
 * ([sinkScale]). None with reduced motion. It never delays the click: the click is the clickable's, this only draws.
 *
 * [PingAssistTheme] provides it as `LocalIndication`, so every foundation `clickable`, `toggleable` and
 * `combinedClickable` takes it. Material's own buttons draw `ripple()` themselves: the theme turns that off and
 * [InstoControls] puts this indicator on them instead.
 */
class InstoIndication(private val shape: Shape = PressShape) : IndicationNodeFactory {
  override fun create(interactionSource: InteractionSource): DelegatableNode = InstoPressNode(interactionSource, shape)

  override fun equals(other: Any?): Boolean = other is InstoIndication && other.shape == shape

  override fun hashCode(): Int = shape.hashCode()

  companion object {
    /** The shape a plain clickable gets: the panel's medium corner. */
    val PressShape: Shape = RoundedCornerShape(2.dp)

    /**
     * How much of [Paper] the pressed overlay mixes in, by difference: on Carbon or Graphite that is one step of the
     * grey scale (Carbon → Graphite, Graphite → Iron), and on a Paper block the same step towards black.
     */
    const val STEP_ALPHA = 0.045f

    /**
     * The scale of a pressed block of [width] × [height] px at [pressed] (0..1) with [profile], [depthPx] being the
     * profile's depth in pixels: the edge moves in at most [depthPx], and the block never goes under the profile's
     * scale. Pure, for the tests.
     */
    fun sinkScale(width: Float, height: Float, pressed: Float, profile: MotionProfile, depthPx: Float): Float {
      val longest = maxOf(width, height)
      if (longest <= 0f || pressed <= 0f) return 1f
      val full = maxOf(profile.pressScale, 1f - 2f * depthPx / longest)
      return 1f - (1f - full) * pressed.coerceIn(0f, 1f)
    }
  }
}

private class InstoPressNode(
  private val source: InteractionSource,
  private val shape: Shape,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
  private val pressed = Animatable(0f)
  /** The profile and the stillness of the last press, read once per press (not per frame). */
  private var profile: MotionProfile = MotionProfile.DEFAULT
  private var still = false
  private var entering: Job? = null
  private var leaving: Job? = null

  /** Read at each press, so a change to the system's animations applies to the next touch. */
  private fun reducedMotion(): Boolean = isReducedMotion(currentValueOf(LocalContext))

  override fun onAttach() {
    coroutineScope.launch {
      val presses = mutableListOf<PressInteraction.Press>()
      source.interactions.collect { interaction ->
        when (interaction) {
          is PressInteraction.Press -> {
            presses += interaction
            leaving?.cancel()
            val reduced = reducedMotion()
            profile = InstoMotion.profile
            still = reduced
            entering = launch {
              if (reduced) pressed.snapTo(1f)
              else pressed.animateTo(1f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
            }
          }
          is PressInteraction.Release, is PressInteraction.Cancel -> {
            val press = if (interaction is PressInteraction.Release) interaction.press
              else (interaction as PressInteraction.Cancel).press
            presses -= press
            if (presses.isNotEmpty()) return@collect
            // A tap shows its whole entrance first; a cancelled press (the list started to scroll) just leaves.
            val wait = entering.takeIf { interaction is PressInteraction.Release }
            if (wait == null) entering?.cancel()
            leaving?.cancel()
            val reduced = reducedMotion()
            leaving = launch {
              wait?.join()
              if (reduced) pressed.snapTo(0f)
              else pressed.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Exit))
            }
          }
        }
      }
    }
  }

  override fun ContentDrawScope.draw() {
    val p = pressed.value
    if (p <= 0f) {
      drawContent()
      return
    }
    val sink = if (still) 1f
      else InstoIndication.sinkScale(size.width, size.height, p, profile, profile.pressDepthDp.dp.toPx())
    scale(sink, pivot = center) {
      this@draw.drawContent()
      // One grey step over whatever is there (read while drawing: a press never recomposes anything).
      drawOutline(shape.createOutline(size, layoutDirection, this), Paper, alpha = InstoIndication.STEP_ALPHA * p,
        blendMode = BlendMode.Difference)
      // The 1 dp outline, inset like a border so it lies exactly over one.
      val stroke = 1.dp.toPx()
      val inset = shape.createOutline(Size(size.width - stroke, size.height - stroke), layoutDirection, this)
      translate(stroke / 2, stroke / 2) { drawOutline(inset, Paper, alpha = p, style = Stroke(stroke)) }
    }
  }
}
