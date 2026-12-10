package com.example.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Edges that fade out while there is more to scroll (1.42.0): the top [edge] fades to transparent only while something
 * is hidden above, the bottom one only while something is hidden below. Each edge comes in over [InstoMotion.Short]
 * with [InstoMotion.Emphasized] and leaves with [InstoMotion.Exit]. It is information, not decoration: with reduced
 * motion the edges still show, they only appear and go without animating. Put it before `verticalScroll` (or on the
 * `LazyColumn`), so it fades the viewport and not the content. Only drawing: no semantics, nothing for TalkBack.
 */
fun Modifier.scrollFade(state: ScrollState, edge: Dp = 16.dp, horizontal: Boolean = false): Modifier =
  scrollFade(edge, { state.canScrollBackward }, { state.canScrollForward }, horizontal)

/** [scrollFade] for a `LazyColumn`. */
fun Modifier.scrollFade(state: LazyListState, edge: Dp = 16.dp): Modifier =
  scrollFade(edge, { state.canScrollBackward }, { state.canScrollForward })

/**
 * How much of each edge's fade is drawn, top and bottom, 0 (none) to 1 (fully faded), for whether there is anything
 * hidden on that side: nothing to scroll, no fade.
 */
internal fun scrollFadeTargets(canScrollBackward: Boolean, canScrollForward: Boolean): Pair<Float, Float> =
  (if (canScrollBackward) 1f else 0f) to (if (canScrollForward) 1f else 0f)

private fun Modifier.scrollFade(
  edge: Dp, backward: () -> Boolean, forward: () -> Boolean, horizontal: Boolean = false,
): Modifier = composed {
  val reduced = rememberReducedMotion()
  val top = remember { Animatable(0f) }
  val bottom = remember { Animatable(0f) }
  LaunchedEffect(reduced) {
    suspend fun Animatable<Float, AnimationVector1D>.follow(target: Float) {
      if (reduced) snapTo(target)
      else animateTo(target, tween(InstoMotion.Short, easing = if (target > value) InstoMotion.Emphasized else InstoMotion.Exit))
    }
    launch { snapshotFlow { scrollFadeTargets(backward(), forward()).first }.collectLatest { top.follow(it) } }
    launch { snapshotFlow { scrollFadeTargets(backward(), forward()).second }.collectLatest { bottom.follow(it) } }
  }
  // Offscreen, so DstIn masks this layer's own pixels and not what lies behind it.
  graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
      drawContent()
      val extent = if (horizontal) size.width else size.height
      val length = edge.toPx().coerceAtMost(extent / 2f)
      if (length <= 0f) return@drawWithContent
      val reversed = horizontal && layoutDirection == LayoutDirection.Rtl
      val start = if (reversed) bottom.value else top.value
      val end = if (reversed) top.value else bottom.value
      val stripe = if (horizontal) Size(length, size.height) else Size(size.width, length)
      fun fade(from: Float, to: Float, offset: Float) {
        val brush = if (horizontal) Brush.horizontalGradient(
          0f to Color.Black.copy(alpha = from), 1f to Color.Black.copy(alpha = to), startX = offset, endX = offset + length,
        ) else Brush.verticalGradient(
          0f to Color.Black.copy(alpha = from), 1f to Color.Black.copy(alpha = to), startY = offset, endY = offset + length,
        )
        val at = if (horizontal) Offset(offset, 0f) else Offset(0f, offset)
        drawRect(brush, topLeft = at, size = stripe, blendMode = BlendMode.DstIn)
      }
      if (start > 0f) fade(1f - start, 1f, 0f)
      if (end > 0f) fade(1f, 1f - end, extent - length)
    }
}

/**
 * A 1 dp [color] line along the top edge, shown only once the content has gone under it ([ScrollState.value] > 0):
 * at the very top there is no line (1.42.0). It fades in and out over [InstoMotion.Short]; with reduced motion it
 * just shows or goes. Drawn over the content, so nothing moves.
 */
fun Modifier.scrolledUnderLine(state: ScrollState, color: Color): Modifier = composed {
  val reduced = rememberReducedMotion()
  val shown = remember { Animatable(if (state.value > 0) 1f else 0f) }
  LaunchedEffect(reduced) {
    snapshotFlow { state.value > 0 }.collectLatest { under ->
      val target = if (under) 1f else 0f
      if (reduced) shown.snapTo(target)
      else shown.animateTo(target, tween(InstoMotion.Short, easing = if (under) InstoMotion.Emphasized else InstoMotion.Exit))
    }
  }
  drawWithContent {
    drawContent()
    val alpha = shown.value
    if (alpha > 0f) drawRect(color, size = Size(size.width, 1.dp.toPx()), alpha = alpha)
  }
}
