package com.example.ui.screens

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.ContextChip
import com.example.ui.FloatingAssistantState
import com.example.ui.PanelExtrasCallbacks

/**
 * Insto Context on the panel (1.47.0): what Insto understood from what was shown, as one row of plain chips and at
 * most one line; no card of its own, no animation. A tap proposes the action (reviewed as always); a long press keeps,
 * discards or corrects what Insto is using.
 */
@Composable
internal fun ContextUnderstanding(state: FloatingAssistantState, extras: PanelExtrasCallbacks, enabled: Boolean) {
  if (!state.contextImage && state.contextChips.isEmpty() && state.contextNote == null && !state.contextReading) return
  val colors = MaterialTheme.colorScheme
  Column(Modifier.fillMaxWidth().testTag("overlay_context_understanding"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val line = when {
      state.contextReading -> "Leyendo con Gemini…"
      state.contextNote != null -> state.contextNote
      state.contextImage && state.contextChips.isEmpty() -> "Imagen compartida"
      else -> null
    }
    line?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    if (state.contextChips.isNotEmpty()) {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.contextChips, key = { it.id }) { chip -> ContextChipView(chip, extras, enabled) }
      }
    }
  }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ContextChipView(chip: ContextChip, extras: PanelExtrasCallbacks, enabled: Boolean) {
  var menu by remember { mutableStateOf(false) }
  var correcting by remember { mutableStateOf(false) }
  val editable = chip.entityId != null && chip.action != ContextChip.Action.CHOOSE
  Box {
    Surface(
      shape = MaterialTheme.shapes.small,
      color = MaterialTheme.colorScheme.surfaceVariant,
      border = if (chip.kept) androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
      modifier = Modifier.heightIn(min = 32.dp).testTag("overlay_context_chip")
        .combinedClickable(enabled = enabled, onClick = { extras.onContextChip(chip) },
          onLongClick = if (editable) ({ menu = true }) else null, onLongClickLabel = "Conservar, descartar o corregir"),
    ) {
      Text(chip.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
    }
    androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      com.example.ui.theme.DropdownMenuItem(text = { Text(if (chip.kept) "Olvidar" else "Conservar") },
        onClick = { menu = false; extras.onContextKeep(chip) })
      com.example.ui.theme.DropdownMenuItem(text = { Text("Descartar") }, onClick = { menu = false; extras.onContextDiscard(chip) })
      com.example.ui.theme.DropdownMenuItem(text = { Text("Corregir") }, onClick = { menu = false; correcting = true })
    }
  }
  if (correcting) {
    var value by remember { mutableStateOf(chip.label.substringAfter(" · ")) }
    AlertDialog(
      onDismissRequest = { correcting = false },
      title = { Text("Corregir") },
      text = {
        com.example.ui.components.TracedTextField(value = value, onValueChange = { value = it }, maxLines = 2,
          modifier = Modifier.fillMaxWidth().testTag("overlay_context_correct_field"))
      },
      dismissButton = { TextButton(onClick = { correcting = false }) { Text("Cancelar") } },
      confirmButton = {
        TextButton(enabled = value.isNotBlank(), onClick = { correcting = false; extras.onContextCorrect(chip, value) }) { Text("Corregir") }
      },
    )
  }
}
