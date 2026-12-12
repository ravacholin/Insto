package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Insto Carbon outside the pill (1.77.0): the materials, type and measures the pill introduced in 1.74.0, for Inicio,
 * Ajustes, dialogs and sheets. The pill keeps its own slab (graphite gradient, grain, shadow); everything else takes
 * the cheaper plate below, so a list of twenty cards draws no shader. Same palette, same two faces, same clock.
 */
internal object InstoCarbon {
  /** A slab's outer corners: the pill, sheets, dialogs. */
  val slab = RoundedCornerShape(28.dp)
  /** Only the upper corners (a slab docked to the bottom edge: Inicio's composer, a sheet). */
  val dock = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
  /** A card on a page (Ajustes' rows and categories). */
  val card = RoundedCornerShape(20.dp)
  /** A field cut into a slab, a choice inside a card. */
  val field = RoundedCornerShape(16.dp)
  val choice = RoundedCornerShape(12.dp)

  /** The well a field is cut into: darker than the plate. */
  val well: Color = lerp(Ink, Carbon, 0.4f)
  /** The plate's fill, from a hint of Graphite at the top to Carbon. */
  val plateTop: Color = Graphite
  val plateBottom: Color = lerp(Graphite, Carbon, 0.6f)
  /** A choice that is selected, inside a plate. */
  val raised: Color = Iron

  /** The editorial cut of the pill's question: SemiBold, tight. [size] in sp. */
  @Composable
  fun editorial(size: Float = 30f): TextStyle = MaterialTheme.typography.headlineMedium.copy(
    fontWeight = FontWeight.SemiBold, fontSize = size.sp, lineHeight = (size * 1.14f).sp,
    letterSpacing = (-size * 0.036f).sp)

  /** A kicker or a state: mono capitals with wide tracking, as the pill's phase. */
  @Composable
  fun kicker(): TextStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, letterSpacing = 1.6.sp)
}

/**
 * The plate (1.77.0): a flat fill in [shape] with a gradient from [InstoCarbon.plateTop] to [InstoCarbon.plateBottom]
 * too faint to name and the pill's hairline of light along the upper edge. No border, no shadow, no shader: one path
 * and two brushes cached per size.
 */
internal fun Modifier.carbonPlate(shape: Shape, sheen: Boolean = true): Modifier = this.then(
  Modifier.drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val body = Brush.verticalGradient(0f to InstoCarbon.plateTop, 1f to InstoCarbon.plateBottom)
    val line = Brush.horizontalGradient(
      0f to Color.Transparent, 0.5f to Paper.copy(alpha = 0.09f), 1f to Color.Transparent,
      startX = radius * 0.5f, endX = size.width - radius * 0.5f)
    onDrawBehind {
      drawPath(path, body)
      if (sheen) drawLine(line, Offset(radius * 0.5f, 0.5f), Offset(size.width - radius * 0.5f, 0.5f), strokeWidth = 1f)
    }
  },
)
