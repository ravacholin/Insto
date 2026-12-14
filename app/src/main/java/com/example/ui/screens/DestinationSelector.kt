package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.ChosenDestination
import com.example.ui.theme.DropdownMenu
import com.example.ui.theme.DropdownMenuItem

/**
 * The quick destination selector (1.85.0, docs/ENRUTAMIENTO-SEMANTICO.md «Selector rápido de destino»): one compact
 * control in the composer's tool row of the pill and of Insto Main, never a row of buttons. In AUTO it is a faint mono
 * word with no outline, the lightest thing in the row; a manual choice shows its destination in a hairline tag, like the
 * destination tag the pill shows once a request is routed. A touch opens Carbon's menu with the four destinations.
 *
 * It changes nothing until a request starts: the panel reads the choice once per turn. 48 dp tall to be touched, as wide
 * as its word (the agent's name is cut with an ellipsis on a small screen), and silent with reduced motion: no animation.
 */
@Composable
internal fun DestinationSelector(
  chosen: ChosenDestination,
  agent: String,
  enabled: Boolean,
  onChoose: (ChosenDestination) -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  var menu by remember { mutableStateOf(false) }
  val title = chosen.title(agent)
  Box(modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
    Text(chosen.label(agent), style = PillType.status(), maxLines = 1, overflow = TextOverflow.Ellipsis,
      color = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        chosen.manual -> colors.onSurface
        else -> colors.onSurfaceVariant.copy(alpha = 0.6f)
      },
      modifier = Modifier
        .widthIn(max = 112.dp)
        .then(if (chosen.manual) Modifier.border(BorderStroke(1.dp, colors.outline), MaterialTheme.shapes.small) else Modifier)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Elegir destino") { menu = true }
        .padding(horizontal = 6.dp, vertical = 2.dp)
        .semantics {
          contentDescription = "Destino del pedido"
          stateDescription = if (chosen.manual) title else "Auto: Insto decide"
        }
        .testTag("overlay_destination_selector"))
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      ChosenDestination.entries.forEach { option ->
        val name = option.title(agent)
        DropdownMenuItem(
          text = { Text(if (option == chosen) "$name ✓" else name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
          onClick = { menu = false; onChoose(option) },
          modifier = Modifier.semantics { selected = option == chosen }.testTag("overlay_destination_${option.name.lowercase()}"),
        )
      }
    }
  }
}
