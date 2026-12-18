package com.example.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalContentColor

/**
 * Insto's own glyphs (1.65.0), so Inicio needs no Material icon: drawn on a 20 dp grid with a 1,5 dp stroke, square
 * ends ([StrokeCap.Butt]) and mitred joins, in the content colour unless told otherwise. Each is one node with its
 * [contentDescription] (none when decorative). Also the ↗ that JetBrains Mono does not have.
 */
object InstoGlyphs {
  /** The grid every glyph is drawn on. */
  val Grid: Dp = 20.dp
  /** The stroke of every glyph. */
  val StrokeWidth: Dp = 1.5.dp

  @Composable
  fun Search(contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = Grid) =
    Glyph(contentDescription, tint, size, modifier) { stroke, color ->
      // A ring in the upper left and a handle to the lower right corner, on the 20-unit grid.
      val u = this.size.width / 20f
      drawCircle(color, radius = 5.5f * u, center = Offset(8.5f * u, 8.5f * u), style = stroke)
      drawLine(color, Offset(12.4f * u, 12.4f * u), Offset(17f * u, 17f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
    }

  /** A simplified gear: a square with a notch in the middle of each side and a square hole. */
  @Composable
  fun Settings(contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = Grid) =
    Glyph(contentDescription, tint, size, modifier) { stroke, color ->
      val u = this.size.width / 20f
      val path = Path().apply {
        // Clockwise from the top left, each side with a 2-unit notch, 4 units wide, at its middle.
        moveTo(4f * u, 4f * u)
        lineTo(8f * u, 4f * u); lineTo(8f * u, 2f * u); lineTo(12f * u, 2f * u); lineTo(12f * u, 4f * u)
        lineTo(16f * u, 4f * u)
        lineTo(16f * u, 8f * u); lineTo(18f * u, 8f * u); lineTo(18f * u, 12f * u); lineTo(16f * u, 12f * u)
        lineTo(16f * u, 16f * u)
        lineTo(12f * u, 16f * u); lineTo(12f * u, 18f * u); lineTo(8f * u, 18f * u); lineTo(8f * u, 16f * u)
        lineTo(4f * u, 16f * u)
        lineTo(4f * u, 12f * u); lineTo(2f * u, 12f * u); lineTo(2f * u, 8f * u); lineTo(4f * u, 8f * u)
        close()
      }
      drawPath(path, color, style = stroke)
      drawRect(color, topLeft = Offset(8.5f * u, 8.5f * u), size = androidx.compose.ui.geometry.Size(3f * u, 3f * u), style = stroke)
    }

  @Composable
  fun Close(contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = Grid) =
    Glyph(contentDescription, tint, size, modifier) { stroke, color ->
      val u = this.size.width / 20f
      drawLine(color, Offset(4f * u, 4f * u), Offset(16f * u, 16f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
      drawLine(color, Offset(16f * u, 4f * u), Offset(4f * u, 16f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
    }

  @Composable
  fun Plus(contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = Grid) =
    Glyph(contentDescription, tint, size, modifier) { stroke, color ->
      val u = this.size.width / 20f
      drawLine(color, Offset(10f * u, 3f * u), Offset(10f * u, 17f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
      drawLine(color, Offset(3f * u, 10f * u), Offset(17f * u, 10f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
    }

  /**
   * Modo bancario: a banknote, a 16 × 10 rectangle with a ring at its centre and a short stroke at each end, on the
   * same grid and stroke as the gear beside it.
   */
  @Composable
  fun Money(contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = Grid) =
    Glyph(contentDescription, tint, size, modifier) { stroke, color ->
      val u = this.size.width / 20f
      drawRect(color, topLeft = Offset(2f * u, 5f * u), size = androidx.compose.ui.geometry.Size(16f * u, 10f * u), style = stroke)
      drawCircle(color, radius = 2.5f * u, center = Offset(10f * u, 10f * u), style = stroke)
      drawLine(color, Offset(5f * u, 10f * u), Offset(6f * u, 10f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
      drawLine(color, Offset(14f * u, 10f * u), Offset(15f * u, 10f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
    }

  /** ↗, which JetBrains Mono lacks: «sent to the app». Usually decorative, sized to the text it goes with. */
  @Composable
  fun ArrowUpRight(contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = Grid) =
    Glyph(contentDescription, tint, size, modifier) { stroke, color ->
      val u = this.size.width / 20f
      drawLine(color, Offset(4f * u, 16f * u), Offset(15f * u, 5f * u), strokeWidth = stroke.width, cap = StrokeCap.Butt)
      val head = Path().apply {
        moveTo(7f * u, 5f * u); lineTo(15f * u, 5f * u); lineTo(15f * u, 13f * u)
      }
      drawPath(head, color, style = stroke)
    }

  @Composable
  private fun Glyph(
    contentDescription: String?, tint: Color, size: Dp, modifier: Modifier = Modifier,
    draw: DrawScope.(Stroke, Color) -> Unit,
  ) {
    val color = tint.takeOrElse { LocalContentColor.current }
    val semantics = if (contentDescription == null) Modifier.clearAndSetSemantics {}
      else Modifier.clearAndSetSemantics {
        this.contentDescription = contentDescription
        role = Role.Image
      }
    Canvas(modifier.then(semantics).size(size)) {
      // The stroke scales with the glyph, so a 14 dp ↗ keeps the proportion of the 20 dp grid.
      val width = StrokeWidth.toPx() * this.size.width / Grid.toPx()
      draw(Stroke(width = width, cap = StrokeCap.Butt, join = StrokeJoin.Miter), color)
    }
  }
}
