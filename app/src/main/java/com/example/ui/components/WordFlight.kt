package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.example.ui.WordFlightMatch
import com.example.ui.theme.InstoMotion
import kotlinx.coroutines.delay

/**
 * «La frase se convierte en la acción» (1.49.0): up to three words of the phrase heard ([HeardPhrase]) fly to their
 * place on the result card ([ResultCard]). Nothing in the layout moves or is measured for it: the phrase and the card
 * only register where their text is, and the panel draws the copies over everything ([wordFlightLayer]), reading the
 * positions on every frame, so the words follow the card while it still comes in. Something not measured, or a word
 * out of the scroll's view, does not fly. One clock, read only while drawing. Null [LocalWordFlight] (the Inicio, the
 * tests): nothing flies.
 */
@Stable
class WordFlight {
  /** Where a text is: its layout and its node. Plain fields: registering never recomposes. */
  internal class Placed(var layout: TextLayoutResult? = null, var coords: LayoutCoordinates? = null) {
    fun ready(): Boolean = layout != null && coords?.isAttached == true
  }

  private class CardTexts(val title: Placed = Placed(), val line: Placed = Placed())

  /** One word on its way, with its two copies measured once. */
  private class Leg(val pair: WordFlightMatch.Pair, val index: Int) {
    var from: TextLayoutResult? = null
    var to: TextLayoutResult? = null
  }

  private class Run(val cardId: Long, val phrase: String, val legs: List<Leg>)

  internal var phrase: String? = null
  internal val phraseText = Placed()
  private val cards = HashMap<Long, CardTexts>()
  internal var panel: LayoutCoordinates? = null
  internal var viewport: LayoutCoordinates? = null

  /** The words chosen, hidden on the card from the moment they are chosen until each one lands. */
  private var run by mutableStateOf<Run?>(null)
  /** Milliseconds since the first word left; -1 while waiting for the card to settle. */
  private val clock = Animatable(-1f)
  /** The phrase's words already flown, which stay at [USED_ALPHA]: they were «used». */
  private var used by mutableStateOf<Pair<String, List<IntRange>>?>(null)

  internal fun card(id: Long, line: Boolean): Placed = cards.getOrPut(id) { CardTexts() }.let { if (line) it.line else it.title }

  internal fun forget(id: Long) { cards.remove(id) }

  /**
   * Flies the words [card] shares with the phrase on screen: chosen now (and hidden on the card), the flight itself
   * after [InstoMotion.Medium], once the card's [androidx.compose.animation.AnimatedContent] is in. Cancelled with the
   * card; whatever happens, the card shows whole at the end.
   */
  suspend fun fly(cardId: Long, title: String, line: String) {
    val heard = phrase ?: return
    val pairs = WordFlightMatch.pairs(heard, title, line)
    if (pairs.isEmpty()) return
    clock.snapTo(-1f)
    run = Run(cardId, heard, pairs.mapIndexed { i, p -> Leg(p, i) })
    try {
      delay(InstoMotion.Medium.toLong())
      val legs = pairs.filter { visible(it, heard, cardId, title, line) }.mapIndexed { i, p -> Leg(p, i) }
      if (legs.isEmpty()) return
      run = Run(cardId, heard, legs)
      val total = (legs.size - 1) * InstoMotion.Stagger + InstoMotion.Long
      clock.snapTo(0f)
      clock.animateTo(total.toFloat(), tween(total, easing = LinearEasing))
    } finally {
      run?.let { done ->
        val flown = done.legs.filter { progress(it) > 0f }.map { it.pair.sourceStart until it.pair.sourceEnd }
        if (flown.isNotEmpty()) used = done.phrase to ((used?.takeIf { it.first == done.phrase }?.second ?: emptyList()) + flown)
      }
      // No suspension here: this also runs when the card leaves mid-flight. The next flight resets the clock.
      run = null
    }
  }

  /** Everything measured, the texts still the ones the pair was made from, and the word inside the scroll's view. */
  private fun visible(pair: WordFlightMatch.Pair, heard: String, cardId: Long, title: String, line: String): Boolean {
    val panel = panel?.takeIf { it.isAttached } ?: return false
    val source = phraseText.takeIf { it.ready() } ?: return false
    if (source.layout?.layoutInput?.text?.text != "«$heard»") return false
    val target = card(cardId, pair.target == WordFlightMatch.Target.LINE).takeIf { it.ready() } ?: return false
    val expected = if (pair.target == WordFlightMatch.Target.LINE) line else title
    if (target.layout?.layoutInput?.text?.text != expected) return false
    val box = runCatching { bounds(source.layout!!, pair.sourceStart + 1, pair.sourceEnd + 1) }.getOrNull() ?: return false
    val view = viewport?.takeIf { it.isAttached } ?: return panel.isAttached
    val inView = runCatching { view.localPositionOf(source.coords!!, box.topLeft) }.getOrNull() ?: return false
    return inView.y >= 0f && inView.y + box.height <= view.size.height
  }

  private fun progress(leg: Leg): Float {
    val ms = clock.value
    if (ms < 0f) return 0f
    return ((ms - leg.index * InstoMotion.Stagger) / InstoMotion.Long).coerceIn(0f, 1f)
  }

  /** The ranges of the card's title or line still hidden: chosen, and not landed yet. Read while drawing. */
  internal fun hidden(cardId: Long, line: Boolean): List<IntRange> {
    val current = run?.takeIf { it.cardId == cardId } ?: return emptyList()
    val target = if (line) WordFlightMatch.Target.LINE else WordFlightMatch.Target.TITLE
    return current.legs.filter { it.pair.target == target && progress(it) < 1f }.map { it.pair.targetStart until it.pair.targetEnd }
  }

  /** The phrase's ranges dimmed, each with its alpha: down to [USED_ALPHA] as it leaves, and there it stays. */
  internal fun dimmed(heard: String): List<Pair<IntRange, Float>> {
    val out = ArrayList<Pair<IntRange, Float>>()
    used?.takeIf { it.first == heard }?.second?.forEach { out += it to USED_ALPHA }
    run?.takeIf { it.phrase == heard }?.legs?.forEach { leg ->
      val k = progress(leg)
      if (k > 0f) out += (leg.pair.sourceStart until leg.pair.sourceEnd) to (1f - (1f - USED_ALPHA) * (k * 3f).coerceAtMost(1f))
    }
    return out
  }

  /** The copies in flight, over the panel at [panel]'s coordinates. */
  internal fun DrawScope.drawFlight(measurer: TextMeasurer) {
    val current = run ?: return
    if (clock.value < 0f) return
    val panel = panel?.takeIf { it.isAttached } ?: return
    val source = phraseText.takeIf { it.ready() } ?: return
    val sourceLayout = source.layout!!
    if (sourceLayout.layoutInput.text.text != "«${current.phrase}»") return
    for (leg in current.legs) {
      val k = progress(leg)
      if (k <= 0f || k >= 1f) continue
      val target = card(current.cardId, leg.pair.target == WordFlightMatch.Target.LINE).takeIf { it.ready() } ?: continue
      val targetLayout = target.layout!!
      runCatching {
        val fromBox = bounds(sourceLayout, leg.pair.sourceStart + 1, leg.pair.sourceEnd + 1)
        val toBox = bounds(targetLayout, leg.pair.targetStart, leg.pair.targetEnd)
        val start = panel.localPositionOf(source.coords!!, fromBox.topLeft)
        val end = panel.localPositionOf(target.coords!!, toBox.topLeft)
        val from = leg.from ?: measurer.measure(AnnotatedString(sourceLayout.layoutInput.text.text
          .substring(leg.pair.sourceStart + 1, leg.pair.sourceEnd + 1)), sourceLayout.layoutInput.style).also { leg.from = it }
        val to = leg.to ?: measurer.measure(AnnotatedString(targetLayout.layoutInput.text.text
          .substring(leg.pair.targetStart, leg.pair.targetEnd)), targetLayout.layoutInput.style).also { leg.to = it }
        val e = InstoMotion.Emphasized.transform(k)
        // A barely curved arc: one quadratic control point, ARC_LIFT above the middle.
        val control = Offset((start.x + end.x) / 2f, (start.y + end.y) / 2f - ARC_LIFT.toPx())
        val u = 1f - e
        val at = Offset(
          u * u * start.x + 2f * u * e * control.x + e * e * end.x,
          u * u * start.y + 2f * u * e * control.y + e * e * end.y,
        )
        val fromSize = sourceLayout.layoutInput.style.fontSize
        val toSize = targetLayout.layoutInput.style.fontSize
        val ratio = if (fromSize.isSpecified && toSize.isSpecified && fromSize.value > 0f) toSize.value / fromSize.value else 1f
        // The spoken words become the written ones: same place, same size, one fades into the other.
        translate(at.x, at.y) {
          scale(1f + (ratio - 1f) * e, pivot = Offset.Zero) { drawText(from, alpha = 1f - e) }
          scale((1f / ratio) + (1f - 1f / ratio) * e, pivot = Offset.Zero) { drawText(to, alpha = e) }
        }
      }
    }
  }

  companion object {
    /** The alpha a word of the phrase keeps once it flew. */
    const val USED_ALPHA = 0.45f
    /** How far above the straight line the arc's control point sits. */
    private val ARC_LIFT = 12.dp

    internal fun bounds(layout: TextLayoutResult, start: Int, end: Int): Rect {
      val length = layout.layoutInput.text.length
      return layout.getPathForRange(start.coerceIn(0, length), end.coerceIn(0, length)).getBounds()
    }

    /** The union of the paths of [ranges] in [layout], for clipping. */
    internal fun paths(layout: TextLayoutResult, ranges: List<IntRange>, shift: Int = 0): Path {
      val length = layout.layoutInput.text.length
      return Path().apply {
        ranges.forEach { r ->
          runCatching { addPath(layout.getPathForRange((r.first + shift).coerceIn(0, length), (r.last + 1 + shift).coerceIn(0, length))) }
        }
      }
    }
  }
}

/** The panel's flight, provided by [com.example.ui.screens.AssistOverlayScreen]; null elsewhere. */
val LocalWordFlight = staticCompositionLocalOf<WordFlight?> { null }

/** Where the panel is and the copies drawn over all of it. */
fun Modifier.wordFlightLayer(flight: WordFlight?, measurer: TextMeasurer): Modifier =
  if (flight == null) this else this.onGloballyPositioned { flight.panel = it }.drawWithContent {
    drawContent()
    with(flight) { drawFlight(measurer) }
  }

/** The scroll's viewport, to tell whether a word of the phrase is in view. */
fun Modifier.wordFlightViewport(flight: WordFlight?): Modifier =
  if (flight == null) this else this.onGloballyPositioned { flight.viewport = it }
