package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.RecentActions

/** What the list of recent actions can do; each one goes to the view model, which checks it again. */
class RecentActionsCallbacks(
  val onClose: () -> Unit = {},
  val onRepeat: (String) -> Unit = {},
  val onPin: (String) -> Unit = {},
  val onRunQuick: (String) -> Unit = {},
  val onUnpinQuick: (String) -> Unit = {},
  val onClear: () -> Unit = {},
)

/**
 * The panel's recent actions, compact: the quick actions first (run or remove), then the last actions with when, what
 * was observed and «Repetir» / «Fijar». Same quiet card as the answers; scrolls inside itself.
 */
@Composable
fun RecentActionsList(recent: RecentActions, callbacks: RecentActionsCallbacks, modifier: Modifier = Modifier) {
  val enabled = recent.blocked == null
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Surface(shape = MaterialTheme.shapes.medium, color = colors.surface, contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outline), modifier = modifier.fillMaxWidth().testTag("overlay_recent")) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ACCIONES RECIENTES", style = type.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = callbacks.onClose, modifier = Modifier.testTag("overlay_recent_close")) { Text("Cerrar") }
      }
      recent.message?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.testTag("overlay_recent_message")) }
      recent.blocked?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.testTag("overlay_recent_blocked")) }
      Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (recent.quick.isNotEmpty()) {
          Text("Accesos rápidos", style = type.labelSmall, color = colors.onSurfaceVariant)
          recent.quick.forEach { quick ->
            Row(verticalAlignment = Alignment.CenterVertically) {
              TextButton(onClick = { callbacks.onRunQuick(quick.name) }, enabled = enabled,
                modifier = Modifier.weight(1f).testTag("overlay_quick_run")) {
                Text(quick.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
              }
              TextButton(onClick = { callbacks.onUnpinQuick(quick.name) }, modifier = Modifier.testTag("overlay_quick_remove")) { Text("Quitar") }
            }
          }
          HorizontalDivider(color = colors.outlineVariant)
        }
        if (recent.entries.isEmpty()) Text("Todavía no hay acciones del panel.", style = type.bodyMedium, color = colors.onSurfaceVariant)
        recent.entries.forEach { item ->
          Column(Modifier.fillMaxWidth().testTag("overlay_recent_item")) {
            Text(item.title, style = type.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${item.time} · ${item.result}", style = type.bodySmall,
              color = if (item.failed) colors.error else colors.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              if (!item.stale) TextButton(onClick = { callbacks.onRepeat(item.id) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 40.dp).testTag("overlay_recent_repeat")) { Text("Repetir") }
              else Text("Su fecha ya pasó", style = type.labelSmall, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 10.dp))
              if (item.canPin) TextButton(onClick = { callbacks.onPin(item.id) },
                modifier = Modifier.heightIn(min = 40.dp).testTag("overlay_recent_pin")) { Text("Fijar") }
            }
          }
        }
        if (recent.entries.isNotEmpty()) TextButton(onClick = callbacks.onClear, modifier = Modifier.testTag("overlay_recent_clear")) {
          Text("Borrar historial")
        }
      }
    }
  }
}
