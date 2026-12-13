package com.example.ui.components

import androidx.compose.ui.draw.clip
import com.example.ui.theme.carbonPlate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.RoutineDraft
import com.example.ui.theme.Button
import com.example.ui.theme.Checkbox
import com.example.ui.theme.OutlinedButton

/** The card's callbacks (1.48.0). */
data class RoutineDraftActions(
  val onRename: (String) -> Unit = {},
  val onToggle: (Int) -> Unit = {},
  val onSave: () -> Unit = {},
  val onCancel: () -> Unit = {},
)

/**
 * «Guardá eso como…» (1.48.0): the name (editable), one row per step with its box, the ones that cannot go in crossed out
 * with why («tiene hora fija»), «Guardar» (off with no step marked) and «Cancelar». The panel's own card: a thin
 * outline on the dark surface, small capitals for the heading, nothing else.
 */
@Composable
fun RoutineDraftCard(draft: RoutineDraft, actions: RoutineDraftActions, enabled: Boolean, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Surface(
    shape = com.example.ui.theme.InstoCarbon.choice,
    color = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = colors.onSurface,
    border = null,
    modifier = modifier.fillMaxWidth().clip(com.example.ui.theme.InstoCarbon.choice).carbonPlate(com.example.ui.theme.InstoCarbon.choice).testTag("overlay_routine_draft"),
  ) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("RUTINA", style = type.labelMedium, color = colors.onSurfaceVariant)
      CarbonTextField(draft.name, actions.onRename, singleLine = true, enabled = enabled && !draft.saving,
        isError = draft.problem != null, label = { Text("Nombre") },
        modifier = Modifier.fillMaxWidth().testTag("overlay_routine_name"))
      draft.problem?.let { Text(it, style = type.bodySmall, color = colors.error) }
      Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        draft.steps.forEachIndexed { index, step ->
          val checked = index in draft.checked
          Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
              .toggleable(checked, enabled = enabled && step.included && !draft.saving, role = Role.Checkbox) { actions.onToggle(index) }
              .testTag("overlay_routine_step"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Checkbox(checked = checked, onCheckedChange = null, enabled = step.included)
            Column(Modifier.weight(1f)) {
              Text(step.label, style = type.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (step.included) colors.onSurface else colors.onSurfaceVariant,
                textDecoration = if (step.included) null else TextDecoration.LineThrough)
              step.excluded?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant) }
            }
          }
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = actions.onSave, enabled = enabled && draft.canSave, shape = MaterialTheme.shapes.small,
          modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("overlay_routine_save")) {
          Text(if (draft.replaces) "Reemplazar" else "Guardar")
        }
        OutlinedButton(onClick = actions.onCancel, enabled = !draft.saving, shape = MaterialTheme.shapes.small,
          modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancelar") }
      }
    }
  }
}
