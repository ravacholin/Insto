package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.NowStrip
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.RollingDigits
import com.example.ui.theme.TextButton
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/** What the strip's rows can do; the panel and the Inicio give their own. */
data class NowStripActions(
  val onToggle: () -> Unit = {},
  val onAct: (NowStrip.Item) -> Unit = {},
  val onDiscard: (NowStrip.Item) -> Unit = {},
)

/**
 * La franja «Ahora» (1.44.0): one compact line («Ahora · Timer 4:12 · No molestar hasta 18:30 · 2 pendientes»); a touch
 * opens one row per thing with its one-touch action. The timer's seconds roll ([RollingDigits]); the clock ticks only
 * while a timer is shown, and only for the drawing: TalkBack hears one stable line without the seconds, and no node
 * comes or goes on a tick. [single]: in the car or with Bluetooth audio, only the first thing. Nothing: nothing drawn.
 */
@Composable
fun NowStripView(
  items: List<NowStrip.Item>,
  expanded: Boolean,
  actions: NowStripActions,
  modifier: Modifier = Modifier,
  single: Boolean = false,
  enabled: Boolean = true,
) {
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  val shown = NowStrip.live(items, now).let { if (single) it.take(1) else it }
  val ticking = shown.any { it.kind == NowStrip.Kind.TIMER }
  LaunchedEffect(ticking) {
    while (ticking) {
      now = System.currentTimeMillis()
      delay(1_000L - now % 1_000L)
    }
    now = System.currentTimeMillis()
  }
  if (shown.isEmpty()) return
  val colors = MaterialTheme.colorScheme
  val reduced = rememberReducedMotion()
  val segments = NowStrip.segments(shown, now)
  // One stable sentence for TalkBack: the timer without its seconds, so a tick changes nothing it hears.
  val spokenLine = "Ahora: " + segments.joinToString(", ") { it.text }
  var discarding by remember { mutableStateOf<NowStrip.Item?>(null) }
  Surface(
    shape = MaterialTheme.shapes.medium, color = colors.surface, contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outlineVariant),
    modifier = modifier.fillMaxWidth().testTag("now_strip"),
  ) {
    Column {
      Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = actions.onToggle)
          .heightIn(min = 48.dp).padding(horizontal = 12.dp)
          .clearAndSetSemantics {
            contentDescription = spokenLine
            stateDescription = if (expanded) "Abierta" else "Cerrada"
            role = Role.Button
            onClick(label = if (expanded) "Cerrar" else "Ver y actuar") { actions.onToggle(); true }
          }
          .testTag("now_strip_line"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text("Ahora", style = MaterialTheme.typography.labelLarge)
        segments.forEach { segment ->
          Text("·", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
          Text(segment.text, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          segment.countdownUntil?.let { until ->
            RollingDigits(NowStrip.remaining(until, now), MaterialTheme.typography.labelLarge, colors.onSurface)
          }
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
          Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = colors.onSurfaceVariant)
        }
      }
      AnimatedVisibility(
        expanded,
        enter = if (reduced) EnterTransition.None else
          expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized), expandFrom = Alignment.Top) +
            fadeIn(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)),
        exit = if (reduced) ExitTransition.None else
          shrinkVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit), shrinkTowards = Alignment.Top) +
            fadeOut(tween(InstoMotion.Short, easing = InstoMotion.Exit)),
      ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp)) {
          shown.forEach { item -> NowRow(item, now, enabled, actions.onAct) { discarding = item } }
        }
      }
    }
  }
  discarding?.let { item ->
    AlertDialog(
      onDismissRequest = { discarding = null },
      title = { Text("¿Descartar el pedido?") },
      text = { Text("${item.label} se borra y no se hace.") },
      dismissButton = { TextButton(onClick = { discarding = null }) { Text("Conservar") } },
      confirmButton = {
        TextButton(onClick = { discarding = null; actions.onDiscard(item) }, modifier = Modifier.testTag("now_discard_confirm")) {
          Text("Descartar", color = MaterialTheme.colorScheme.error)
        }
      },
    )
  }
}

@Composable
private fun NowRow(item: NowStrip.Item, now: Long, enabled: Boolean, onAct: (NowStrip.Item) -> Unit, onDiscard: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("now_row"), verticalAlignment = Alignment.CenterVertically) {
    Text(NowStrip.rowText(item, now), style = MaterialTheme.typography.bodyMedium, maxLines = 2,
      overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (item.kind == NowStrip.Kind.TIMER) {
      RollingDigits(NowStrip.remaining(item.until, now), MaterialTheme.typography.bodyMedium, colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp))
    }
    TextButton(onClick = { onAct(item) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
      Text(when (item.kind) {
        NowStrip.Kind.TIMER -> "Cancelar"
        NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> "Terminar ahora"
        NowStrip.Kind.PENDING -> "Enviar ahora"
        NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> "Pausar"
      })
    }
    if (item.kind == NowStrip.Kind.PENDING) {
      TextButton(onClick = onDiscard, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Descartar") }
    }
  }
}
