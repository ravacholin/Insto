package com.example.ui.theme

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle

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
fun RollingDigits(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, instantCells: Int = 0) {
  val mono = style.copy(fontFamily = JetBrainsMono)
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
