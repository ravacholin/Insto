package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.InstoMotion

/** A piece of the quoted phrase, [start] to [end] (exclusive), that comes in at [delayMs]. */
internal data class RevealSpan(val start: Int, val end: Int, val delayMs: Int)

/**
 * When each piece of «[phrase]» comes in (1.41.0): both quotes first, then each word [WORD_STEP_MS] after the one
 * before. The step shrinks for long phrases so the last word starts by [REVEAL_LAST_START_MS] (the whole thing ends
 * by about 600 ms), and from the [REVEAL_MAX_WORDS]th word on the rest comes in at once, as one piece that also
 * covers whatever the ellipsis hides. Pure, for the tests.
 */
internal fun wordRevealPlan(phrase: String): List<RevealSpan> {
  val quoted = "«$phrase»"
  val words = Regex("\\S+").findAll(phrase).map { (it.range.first + 1) until (it.range.last + 2) }.toList()
  val spans = mutableListOf(RevealSpan(0, 1, 0), RevealSpan(quoted.length - 1, quoted.length, 0))
  if (words.isEmpty()) return spans
  val animated = words.size.coerceAtMost(REVEAL_MAX_WORDS)
  val step = WORD_STEP_MS.coerceAtMost(REVEAL_LAST_START_MS / animated)
  words.take(animated - 1).forEachIndexed { i, word -> spans += RevealSpan(word.first, word.last + 1, (i + 1) * step) }
  // The last animated word and everything after it, up to the closing quote, in one go.
  spans += RevealSpan(words[animated - 1].first, quoted.length - 1, animated * step)
  return spans
}

/**
 * The phrase heard, quoted, in titleMedium and up to three lines (1.41.0). The full text is laid out from the first
 * frame, so the lines never move; while drawing, each word fades in and rises [WORD_RISE] in its own place, in
 * [InstoMotion.Medium] with [InstoMotion.Emphasized], one clock for all of them. Nothing here recomposes per frame.
 * A new [phrase] starts over; the same one recomposed does not. With [reducedMotion] it is plain text.
 */
@Composable
fun HeardPhrase(phrase: String, style: TextStyle, color: Color, reducedMotion: Boolean, modifier: Modifier = Modifier) {
  val quoted = "«$phrase»"
  val plan = remember(phrase) { wordRevealPlan(phrase) }
  val totalMs = plan.maxOf { it.delayMs } + InstoMotion.Medium
  val clock = remember(phrase) { Animatable(if (reducedMotion) 1f else 0f) }
  LaunchedEffect(clock) { if (clock.value < 1f) clock.animateTo(1f, tween(totalMs, easing = LinearEasing)) }
  // Read only while drawing.
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Text(
    quoted, color = color, style = style, maxLines = 3, overflow = TextOverflow.Ellipsis,
    onTextLayout = { layout = it },
    modifier = modifier.drawWithContent {
      val ms = clock.value * totalMs
      if (ms >= totalMs) {
        drawContent()
        return@drawWithContent
      }
      val shown = layout?.takeIf { it.layoutInput.text.text == quoted } ?: return@drawWithContent
      val rise = WORD_RISE.toPx()
      val length = shown.layoutInput.text.length
      val paths = plan.map { span ->
        runCatching { shown.getPathForRange(span.start.coerceAtMost(length), span.end.coerceAtMost(length)) }.getOrElse { Path() }
      }
      plan.forEachIndexed { n, span ->
        val k = InstoMotion.Emphasized.transform(((ms - span.delayMs) / InstoMotion.Medium).coerceIn(0f, 1f))
        if (k <= 0f) return@forEachIndexed
        translate(top = (1f - k) * rise) {
          if (n == plan.lastIndex) {
            // The last piece is everything the others do not cover, the ellipsis included.
            val others = Path().apply { paths.dropLast(1).forEach { addPath(it) } }
            clipPath(others, ClipOp.Difference) { drawText(shown, color, Offset.Zero, alpha = k) }
          } else clipPath(paths[n]) { drawText(shown, color, Offset.Zero, alpha = k) }
        }
      }
    },
  )
}

/** Between one word and the next. */
private const val WORD_STEP_MS = 30
/** Words that come in one by one; the rest come in together. */
internal const val REVEAL_MAX_WORDS = 20
/** The latest a piece starts, so the phrase is whole by about 600 ms. */
internal const val REVEAL_LAST_START_MS = 600 - InstoMotion.Medium
/** How far a word rises as it comes in. */
private val WORD_RISE = 4.dp
