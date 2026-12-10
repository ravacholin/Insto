package com.example.ui.theme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlin.math.floor

/**
 * A character of [RollingDigits] and its place, counted from the right: numbers grow to the left («9 s» → «10 s»,
 * «9:59» → «10:00»), so the units, the colon and the suffix keep their key when the text gets longer.
 */
internal data class RollingCell(val key: Int, val char: Char)

/** The cells of [text], left to right, each keyed by its distance from the last character. */
internal fun rollingCells(text: String): List<RollingCell> =
  text.mapIndexed { i, c -> RollingCell(text.length - 1 - i, c) }

/** The keys whose character is new or different from [old] to [new]: the only cells that roll. */
internal fun rollingChanges(old: String, new: String): Set<Int> {
  val before = rollingCells(old).associate { it.key to it.char }
  return rollingCells(new).filter { before[it.key] != it.char }.mapTo(mutableSetOf()) { it.key }
}

/**
 * How far each digit of [text] has rolled at [progress] (0 → 1) when it comes up from 0, as (index, whole digit shown,
 * fraction of the way to the next one). Characters that are not digits are not listed: they stay still (1.41.0).
 */
internal fun rollInFrames(text: String, progress: Float): List<Triple<Int, Int, Float>> =
  text.mapIndexedNotNull { i, c ->
    if (c !in '0'..'9') return@mapIndexedNotNull null
    val v = (c - '0') * progress.coerceIn(0f, 1f)
    val whole = floor(v).toInt().coerceAtMost(c - '0')
    Triple(i, whole, if (whole == c - '0') 0f else v - whole)
  }

/**
 * A number that changes by itself (a timer, a countdown), drawn character by character in JetBrains Mono: a character
 * that changes comes up from below and the old one leaves upwards, like the status board of [InstoMotion]; the rest
 * stay still and, being monospaced, nothing shifts sideways.
 *
 * The whole thing is one node for accessibility with the full text as its description: the cells under it are
 * cleared, so a tick never adds or removes nodes, and nothing here is a live region (TalkBack does not read every
 * second, and the screenshot's capture does not take a tick as a change of the screen, 1.35.1). With reduced motion it
 * is plain text.
 *
 * [instantCells]: the last characters that change faster than a roll lasts (the orb's tenths, every 100 ms) swap in
 * place, so they neither blur nor keep the panel animating without pause.
 */
@Composable
fun RollingDigits(
  text: String,
  style: TextStyle,
  color: Color,
  modifier: Modifier = Modifier,
  instantCells: Int = 0,
  monospace: Boolean = true,
  rollIn: Boolean = false,
) {
  // [monospace] false keeps the style's own face (the answer's datum is Plus Jakarta Sans, never mono) with tabular
  // figures, which Plus Jakarta Sans has: every digit as wide as the others, so nothing shifts sideways (1.41.0).
  val mono = if (monospace) style.copy(fontFamily = JetBrainsMono) else style.copy(fontFeatureSettings = "tnum")
  if (rollIn) {
    RollInText(text, mono, color, modifier, rememberReducedMotion())
    return
  }
  val semantics = modifier.clearAndSetSemantics { contentDescription = text }
  if (rememberReducedMotion()) {
    Text(text, style = mono, color = color, modifier = semantics)
    return
  }
  Row(semantics, verticalAlignment = Alignment.CenterVertically) {
    rollingCells(text).forEach { cell ->
      key(cell.key) {
        if (cell.key < instantCells) Text(cell.char.toString(), style = mono, color = color)
        else AnimatedContent(
          targetState = cell.char,
          transitionSpec = {
            (slideInVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) { it } +
              fadeIn(tween(InstoMotion.Medium))) togetherWith
              (slideOutVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) { -it } +
                fadeOut(tween(InstoMotion.Short))) using SizeTransform(clip = true)
          },
          label = "rolling_digit",
        ) { shown -> Text(shown.toString(), style = mono, color = color) }
      }
    }
  }
}

/**
 * [rollIn] (1.41.0): the whole text is laid out once, as plain text, and only its digits roll up from 0 to their value,
 * once, in [InstoMotion.Long]; the rest (°, %, «−», letters) is drawn still from the first frame. Everything is read
 * while drawing, so the roll neither recomposes nor measures anything, and the node keeps the full text for
 * accessibility and tests. A new [text] rolls again; the same text recomposed does not. With reduced motion it is
 * plain text.
 */
@Composable
private fun RollInText(text: String, style: TextStyle, color: Color, modifier: Modifier, reduced: Boolean) {
  val roll = remember(text) { Animatable(if (reduced || text.none { it in '0'..'9' }) 1f else 0f) }
  LaunchedEffect(roll) {
    if (roll.value < 1f) roll.animateTo(1f, tween(InstoMotion.Long, easing = InstoMotion.Emphasized))
  }
  val measurer = rememberTextMeasurer()
  val ink = color.takeOrElse { style.color }
  // Read only while drawing: a new layout redraws, it never recomposes.
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Text(
    // A long datum («Viernes 25 de diciembre») wraps to a second line and, if it still does not fit, shrinks: never
    // cut off. Short ones (a temperature, a count) stay one line at the full size.
    text, style = style, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, onTextLayout = { layout = it },
    autoSize = TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = style.fontSize, stepSize = 2.sp),
    modifier = modifier.drawWithContent {
      val shown = layout
      val p = roll.value
      if (p >= 1f || shown == null) {
        drawContent()
        return@drawWithContent
      }
      val frames = rollInFrames(text, p).filter { it.first < shown.layoutInput.text.length }
      val cells = frames.map { shown.getBoundingBox(it.first) }
      // The digits in the size the text was laid out at (it may have shrunk to fit); the measurer caches them.
      val sized = shown.layoutInput.style
      val digits = ('0'..'9').map { measurer.measure(it.toString(), sized, maxLines = 1) }
      clipRect {
        // The still characters, with the digits' cells cut out.
        val holes = Path().apply { cells.forEach { addRect(it) } }
        clipPath(holes, ClipOp.Difference) { this@drawWithContent.drawContent() }
        // Each digit: the one shown leaves upwards while the next comes up from below, inside its own cell.
        frames.forEachIndexed { n, (_, whole, fraction) ->
          val cell = cells[n]
          clipRect(cell.left, cell.top, cell.right, cell.bottom) {
            drawText(digits[whole], ink, Offset(cell.left, cell.top - fraction * cell.height))
            if (fraction > 0f) drawText(digits[whole + 1], ink, Offset(cell.left, cell.top + (1f - fraction) * cell.height))
          }
        }
      }
    },
  )
}
