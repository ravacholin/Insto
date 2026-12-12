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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.Size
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
  /*
   * 1.78.0, Carbon Materials: five depths, from the back to the finger. Everything Insto draws sits on one of them, and
   * a step up or down is the only way a surface says what it is:
   * - [matte]: the page itself (Ink). Information lives here, on negative space, ruled by [hairline]s.
   * - [carbon]: the plain fill of what is laid on the page (a sheet's body, Inicio's background under the composer).
   * - [graphite]: a plate ([carbonPlate]): a group that holds controls.
   * - [raised]: what the finger can take: a plate with a contact edge ([carbonPlate] interactive), a chosen option,
   *   a selector's indicator.
   * - [well]: a field cut into a plate ([carbonWell]): where something is written or measured.
   * The light comes from above: a hairline of Paper on the upper edge of what rises, a shadow under the upper lip of
   * what sinks, and a dark contact line at the foot of what can be pressed.
   */
  val matte: Color = Ink
  val carbon: Color = Carbon
  val graphite: Color = Graphite

  /** Spacing (1.78.0): one scale for every gap, so negative space reads as a rhythm and not as leftovers. */
  object Space {
    val hair = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    /** Between two sections of a page. */
    val section = 40.dp
  }

  /** How strong the top light is on an interactive plate and on an informational one. */
  const val LIGHT_INTERACTIVE = 0.11f
  const val LIGHT_INFORMATIONAL = 0.06f
  /** The contact line at the foot of what can be pressed. */
  const val CONTACT_ALPHA = 0.55f

  /** A slab's outer corners: the pill, sheets, dialogs. */
  val slab = RoundedCornerShape(28.dp)
  /** Only the upper corners (a slab docked to the bottom edge: Inicio's composer, a sheet). */
  val dock = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
  /** A card on a page (Ajustes' rows and categories). */
  val card = RoundedCornerShape(20.dp)
  /** A field cut into a slab, a choice inside a card. */
  val field = RoundedCornerShape(16.dp)
  val choice = RoundedCornerShape(CHOICE_RADIUS.dp)
  /** A choice's corner in dp, for what draws a choice by hand (a selector's indicator). */
  const val CHOICE_RADIUS = 12f

  /** The well a field is cut into: darker than the plate. */
  val well: Color = lerp(Ink, Carbon, 0.4f)
  /** The plate's fill, from a hint of Graphite at the top to Carbon. */
  val plateTop: Color = Graphite
  val plateBottom: Color = lerp(Graphite, Carbon, 0.6f)
  /** A choice that is selected, inside a plate. */
  val raised: Color = Iron
  /** The thin rules that replace containers between pieces of information. */
  val hairline: Color = Steel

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
 * 1.78.0 (Carbon Materials): [interactive] plates (a row that opens, a card that is a button) carry a brighter top light
 * and a dark contact line at their foot, as if they stood on the page; informational ones (a group of settings that is
 * not itself touched) keep only a faint top light. [sheen] false: neither.
 *
 * The plate (1.77.0): a flat fill in [shape] with a gradient from [InstoCarbon.plateTop] to [InstoCarbon.plateBottom]
 * too faint to name and the pill's hairline of light along the upper edge. No border, no shadow, no shader: one path
 * and two brushes cached per size.
 */
internal fun Modifier.carbonPlate(shape: Shape, sheen: Boolean = true, interactive: Boolean = false): Modifier = this.then(
  Modifier.drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val foot = (outline as? Outline.Rounded)?.roundRect?.bottomLeftCornerRadius?.x ?: 0f
    val body = Brush.verticalGradient(0f to InstoCarbon.plateTop, 1f to InstoCarbon.plateBottom)
    val light = if (interactive) InstoCarbon.LIGHT_INTERACTIVE else InstoCarbon.LIGHT_INFORMATIONAL
    val line = Brush.horizontalGradient(
      0f to Color.Transparent, 0.5f to Paper.copy(alpha = light), 1f to Color.Transparent,
      startX = radius * 0.5f, endX = size.width - radius * 0.5f)
    val contact = Brush.horizontalGradient(
      0f to Color.Transparent, 0.5f to Ink.copy(alpha = InstoCarbon.CONTACT_ALPHA), 1f to Color.Transparent,
      startX = foot * 0.5f, endX = size.width - foot * 0.5f)
    onDrawBehind {
      drawPath(path, body)
      if (!sheen) return@onDrawBehind
      drawLine(line, Offset(radius * 0.5f, 0.5f), Offset(size.width - radius * 0.5f, 0.5f), strokeWidth = 1f)
      if (interactive) drawLine(contact, Offset(foot * 0.5f, size.height - 0.5f),
        Offset(size.width - foot * 0.5f, size.height - 0.5f), strokeWidth = 1f)
    }
  },
)

/**
 * A well (1.78.0): a field cut into a plate. [InstoCarbon.well] fill, a shadow under its upper lip (the light comes
 * from above) and a faint line of light on its lower lip. For tracks and readouts; text fields draw the same well
 * with their outline ([com.example.ui.components.TracedTextField]'s `sunken`).
 */
internal fun Modifier.carbonWell(shape: Shape): Modifier = this.then(
  Modifier.drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val depth = minOf(6.dp.toPx(), size.height / 2f)
    val shade = Brush.verticalGradient(0f to Ink.copy(alpha = 0.55f), 1f to Color.Transparent, endY = depth)
    val lip = (outline as? Outline.Rounded)?.roundRect?.bottomLeftCornerRadius?.x ?: 0f
    val light = Brush.horizontalGradient(
      0f to Color.Transparent, 0.5f to Paper.copy(alpha = 0.06f), 1f to Color.Transparent,
      startX = lip, endX = size.width - lip)
    onDrawBehind {
      drawPath(path, InstoCarbon.well)
      clipPath(path) { drawRect(shade, size = Size(size.width, depth)) }
      drawLine(light, Offset(lip, size.height - 0.5f), Offset(size.width - lip, size.height - 0.5f), strokeWidth = 1f)
    }
  },
)

/**
 * A hairline rule (1.78.0) in place of a container: 1 px of [InstoCarbon.hairline] along the bottom ([top] false) or
 * the top of the element, fading in its last [fade] at both ends so it reads as a cut, not a box.
 */
internal fun Modifier.carbonRule(top: Boolean = false, fade: Float = 0.08f): Modifier = this.then(
  Modifier.drawWithCache {
    val brush = Brush.horizontalGradient(0f to Color.Transparent, fade to InstoCarbon.hairline,
      1f - fade to InstoCarbon.hairline, 1f to Color.Transparent)
    onDrawBehind {
      val y = if (top) 0.5f else size.height - 0.5f
      drawLine(brush, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
    }
  },
)

