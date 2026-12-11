package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import com.example.ui.theme.IconButton
import com.example.ui.theme.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberReducedMotion

/** The same top bar, with «Volver», on every settings screen (Ajustes, Voz e IA, Frases aprendidas). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
  TopAppBar(
    title = { Text(title) },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    navigationIcon = {
      IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_button")) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
      }
    },
    actions = actions,
  )
}

/** Heading of a settings group (Activación, Voz e IA, …). */
@Composable
fun SettingsGroupHeader(title: String, modifier: Modifier = Modifier) {
  Text(
    title,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.semantics { heading() }.padding(start = 4.dp, top = 16.dp),
  )
}

/**
 * A settings row that unfolds its content below the header (1.40.1): it grows from the top and fades in, and folds
 * back faster; the one chevron turns half a turn. [animate] false (or reduced motion) opens and closes it at once,
 * as when the search opens a section for you.
 */
@Composable
fun SettingsCategory(
  title: String,
  expanded: Boolean,
  onClick: () -> Unit,
  status: String? = null,
  modifier: Modifier = Modifier,
  animate: Boolean = true,
  content: @Composable ColumnScope.() -> Unit,
) {
  val moving = animate && !rememberReducedMotion()
  val turn by animateFloatAsState(
    targetValue = if (expanded) 180f else 0f,
    animationSpec = if (moving) tween(if (expanded) InstoMotion.Medium else InstoMotion.Short,
      easing = if (expanded) InstoMotion.Emphasized else InstoMotion.Exit) else snap(),
    label = "settings_chevron",
  )
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column {
      Row(
        Modifier.fillMaxWidth()
          .clickable(role = Role.Button, onClick = onClick)
          .semantics { stateDescription = if (expanded) "Expandido" else "Contraído" }
          .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
          )
          // One line of state, readable without expanding the row («Accesibilidad: activa»).
          status?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
          }
        }
        Icon(
          Icons.Filled.ExpandMore,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.graphicsLayer { rotationZ = turn },
        )
      }
      AnimatedVisibility(
        visible = expanded,
        enter = if (moving) expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized),
          expandFrom = Alignment.Top) + fadeIn(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
          else EnterTransition.None,
        exit = if (moving) shrinkVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit),
          shrinkTowards = Alignment.Top) + fadeOut(tween(InstoMotion.Short, easing = InstoMotion.Exit))
          else ExitTransition.None,
      ) {
        Column {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
      }
    }
  }
}

@Composable
fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
    Text(
      title,
      style = MaterialTheme.typography.titleMedium,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.semantics { heading() }.padding(horizontal = 4.dp),
    )
    Surface(
      modifier = Modifier.fillMaxWidth(),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
      Column(
        Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
      )
    }
  }
}

@Composable
fun SettingsDescription(text: String, modifier: Modifier = Modifier) {
  Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun SettingsSwitch(
  title: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  description: String? = null,
  enabled: Boolean = true,
) {
  Row(
    Modifier.fillMaxWidth()
      .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
      .heightIn(min = 48.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      description?.let { SettingsDescription(it) }
    }
    Switch(checked = checked, onCheckedChange = null, enabled = enabled)
  }
}

@Composable
fun <T> SettingsChoices(
  options: List<T>,
  selected: T,
  onSelect: (T) -> Unit,
  label: (T) -> String,
  description: (T) -> String? = { null },
  itemModifier: (T) -> Modifier = { Modifier },
  enabled: (T) -> Boolean = { true },
) {
  Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    options.forEach { option ->
      val isSelected = option == selected
      val isEnabled = enabled(option)
      Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp,
          if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
      ) {
        Row(
          Modifier.fillMaxWidth().then(itemModifier(option))
            .selectable(isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = { onSelect(option) })
            .graphicsLayer { alpha = if (isEnabled) 1f else 0.5f }
            .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          RadioButton(selected = isSelected, onClick = null, enabled = isEnabled)
          Column(Modifier.weight(1f)) {
            Text(label(option), style = MaterialTheme.typography.bodyLarge)
            description(option)?.let { SettingsDescription(it) }
          }
        }
      }
    }
  }
}
