package com.example.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.ActionResultCard
import com.example.phone.OutcomeVerdict
import com.example.phone.ResultCardText
import com.example.phone.ResultUndoPolicy
import com.example.ui.AssistPhase
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.cascadeIn
import com.example.ui.theme.rememberCascade
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * The one result card for every action of the panel, always the same height: the verdict's title, one line of what
 * happened, the reason when it failed, a main button and, only when it can, «Deshacer» for about six seconds. A thin
 * line under «Deshacer» shrinks with the time left (drawn, never recomposed; absent with reduced motion). Signal red
 * only for a failure; a success flashes its outline in Paper once. TalkBack hears the title, the line and the reason once; the buttons are read on their own.
 */
@Composable
fun ResultCard(
  card: ActionResultCard,
  primaryLabel: String,
  onPrimary: () -> Unit,
  onUndo: () -> Unit,
  modifier: Modifier = Modifier,
  onAction: (com.example.phone.InfoAction) -> Unit = {},
) {
  val colors = MaterialTheme.colorScheme
  val failed = card.verdict == OutcomeVerdict.NOT_ACHIEVED
  val reduced = rememberReducedMotion()
  var undoOpen by remember(card) { mutableStateOf(ResultUndoPolicy.open(card, SystemClock.elapsedRealtime())) }
  val left = remember(card) { Animatable(1f) }
  LaunchedEffect(card) {
    val until = card.undoUntil ?: return@LaunchedEffect
    val remaining = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    if (!reduced) left.animateTo(0f, tween(remaining.toInt(), easing = LinearEasing)) else delay(remaining)
    undoOpen = false
  }
  // Success flash (1.40.1): the outline starts in Paper and settles back to its color, once per card. Keyed by id, so
  // neither a recomposition nor a return from «Comprobando…» to the same card plays it again. Read while drawing: no
  // frame recomposes the card. None with reduced motion. No extra haptic: the DONE phase already has its own.
  val flash = remember(card.id) { Animatable(0f) }
  var flashed by remember(card.id) { mutableStateOf(false) }
  val succeeded = card.verdict == OutcomeVerdict.VERIFIED && !card.verifying
  LaunchedEffect(card.id, succeeded) {
    // Back to «Comprobando…» halfway through: the outline returns to its color at once, and the flash is spent.
    if (!succeeded || reduced) { flash.snapTo(0f); return@LaunchedEffect }
    if (flashed) return@LaunchedEffect
    flashed = true
    flash.snapTo(1f)
    flash.animateTo(0f, tween(FLASH_MILLIS, easing = InstoMotion.Emphasized))
  }
  val shape = MaterialTheme.shapes.medium
  Surface(
    shape = shape,
    color = colors.surface,
    contentColor = colors.onSurface,
    border = BorderStroke(1.dp, if (failed) colors.error else colors.outline),
    modifier = modifier.fillMaxWidth().height(CARD_HEIGHT).testTag("overlay_result").drawWithContent {
      drawContent()
      val alpha = flash.value
      if (alpha <= 0f) return@drawWithContent
      // Over the 1 dp border, inset like it, so outline → Paper is a plain blend of the same line.
      val stroke = 1.dp.toPx()
      val outline = shape.createOutline(Size(size.width - stroke, size.height - stroke), layoutDirection, this)
      translate(stroke / 2, stroke / 2) { drawOutline(outline, colors.onSurface.copy(alpha = alpha), style = Stroke(stroke)) }
    },
  ) {
    // The verdict, then the buttons, one after the other (1.42.0); once per card: neither «Comprobando…» → «Hecho» nor
    // a recomposition plays it again.
    val cascade = rememberCascade("result:${card.id}")
    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.cascadeIn(cascade, 0).fillMaxWidth().clearAndSetSemantics {
          liveRegion = LiveRegionMode.Polite
          contentDescription = listOfNotNull(card.title, card.line, card.reason ?: card.note).joinToString(". ")
        }) {
        (if (card.verifying) AssistPhase.EXECUTING else glyphOf(card.verdict))?.let { PhaseGlyph(it) }
        Column(Modifier.weight(1f)) {
          // «Comprobando…» is discreet: the secondary color until Android reports the new state.
          Text(card.title, style = MaterialTheme.typography.titleSmall,
            color = if (failed) colors.error else if (card.verifying) colors.onSurfaceVariant else colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(card.line, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
          // The reason's slot is always there, empty or not: the card never changes height.
          Text((card.reason ?: card.note).orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
      Spacer(Modifier.weight(1f))
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.cascadeIn(cascade, 1)) {
        OutlinedButton(onClick = onPrimary, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 40.dp)
          .testTag("overlay_result_primary")) { Text(primaryLabel) }
        // No disabled «Deshacer»: when it cannot be undone, there is no button at all.
        // Follow-ups on the device just used (Omniremote): never together with «Deshacer», at most two.
        if (!(undoOpen && !card.isUndo)) card.actions.take(2).forEach { action ->
          TextButton(onClick = { onAction(action) }, modifier = Modifier.testTag("overlay_result_action")) {
            Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        if (undoOpen && !card.isUndo) Box {
          TextButton(onClick = { undoOpen = false; onUndo() }, modifier = Modifier.testTag("overlay_result_undo")) {
            Text(ResultCardText.UNDO)
          }
          if (!reduced) Box(Modifier.align(Alignment.BottomCenter).width(56.dp).height(2.dp).drawBehind {
            drawRect(colors.onSurface, size = Size(size.width * left.value, size.height))
          })
        }
      }
    }
  }
}

private val CARD_HEIGHT = 148.dp
private const val FLASH_MILLIS = 600

private fun glyphOf(verdict: OutcomeVerdict): AssistPhase? = when (verdict) {
  OutcomeVerdict.VERIFIED -> AssistPhase.DONE
  OutcomeVerdict.NOT_ACHIEVED -> AssistPhase.ERROR
  // Handed over or unconfirmed: no check, no cross.
  OutcomeVerdict.NOT_OBSERVABLE, OutcomeVerdict.INDETERMINATE -> null
}
