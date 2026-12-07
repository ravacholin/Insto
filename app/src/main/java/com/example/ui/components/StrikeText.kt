package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.launch

/**
 * A list item's text with a drawn strike (1.42.0) instead of `TextDecoration.LineThrough`. Crossing out: a 1 dp line in
 * the text's colour runs left to right in [STRIKE_MILLIS] (Emphasized), line after line, at the middle of the x-height;
 * then the text greys to onSurfaceVariant ([InstoMotion.Short]). Bringing it back: the line folds right to left and the
 * text returns. Only a change seen on screen animates: what was already crossed out when the text appeared is drawn
 * still. With reduced motion, everything is drawn in its final state. [onStrikeStart] hears each animated change
 * (true: crossing out), the moment it starts, so a touch can go with it.
 */
@Composable
fun StrikeText(
  text: String,
  struck: Boolean,
  style: TextStyle,
  modifier: Modifier = Modifier,
  color: Color = MaterialTheme.colorScheme.onSurface,
  struckColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
  maxLines: Int = Int.MAX_VALUE,
  overflow: TextOverflow = TextOverflow.Clip,
  onStrikeStart: ((Boolean) -> Unit)? = null,
) {
  val reduced = rememberReducedMotion()
  val line = remember { Animatable(if (struck) 1f else 0f) }
  val dim = remember { Animatable(if (struck) 1f else 0f) }
  // Not state: only the effect reads it.
  val seen = remember { booleanArrayOf(false) }
  val notify by rememberUpdatedState(onStrikeStart)
  LaunchedEffect(struck, reduced) {
    val target = if (struck) 1f else 0f
    if (!seen[0] || reduced) {
      seen[0] = true
      line.snapTo(target)
      dim.snapTo(target)
      return@LaunchedEffect
    }
    if (line.value == target && dim.value == target) return@LaunchedEffect
    notify?.invoke(struck)
    if (struck) {
      line.animateTo(1f, tween(STRIKE_MILLIS, easing = InstoMotion.Emphasized))
      dim.animateTo(1f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
    } else {
      launch { dim.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized)) }
      line.animateTo(0f, tween(STRIKE_MILLIS, easing = InstoMotion.Emphasized))
    }
  }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val shown = lerp(color, struckColor, dim.value)
  Text(
    text,
    style = style,
    color = shown,
    maxLines = maxLines,
    overflow = overflow,
    onTextLayout = { layout = it },
    modifier = modifier.drawWithContent {
      drawContent()
      val result = layout ?: return@drawWithContent
      val progress = line.value
      if (progress <= 0f) return@drawWithContent
      // One line after another: each starts where the one above ended.
      val widths = (0 until result.lineCount).map { (result.getLineRight(it) - result.getLineLeft(it)).coerceAtLeast(0f) }
      var left = widths.sum() * progress
      val stroke = 1.dp.toPx()
      val lift = result.layoutInput.style.fontSize.let { if (it.isSpecified) it.toPx() else 0f } * X_HEIGHT_MIDDLE_EM
      for (index in widths.indices) {
        if (left <= 0f) break
        val drawn = minOf(left, widths[index])
        left -= drawn
        val start = result.getLineLeft(index)
        val y = result.getLineBaseline(index) - lift
        drawLine(lerp(color, struckColor, dim.value), Offset(start, y), Offset(start + drawn, y), strokeWidth = stroke)
      }
    },
  )
}

/** How long the strike takes to cross the item (1.42.0). */
private const val STRIKE_MILLIS = 180
/** The middle of the x-height above the baseline, in ems (Plus Jakarta Sans' x-height is about half an em). */
private const val X_HEIGHT_MIDDLE_EM = 0.27f
