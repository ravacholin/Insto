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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import com.example.ui.theme.Ash
import com.example.ui.theme.Fog
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.carbonPlate
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.playHapticNow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import kotlinx.coroutines.launch

/**
 * The same top bar, with «Volver», on every settings screen (Ajustes, Voz e IA, Frases aprendidas).
 * 1.77.0 (Insto Carbon): the title in the pill's editorial cut, smaller; the icons in Fog, as the pill's header.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
  TopAppBar(
    title = { Text(title, style = InstoCarbon.editorial(20f), maxLines = 1,
      overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background,
      navigationIconContentColor = Fog, actionIconContentColor = Fog),
    navigationIcon = {
      IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_button")) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
      }
    },
    actions = actions,
  )
}

/** Heading of a settings group: 1.77.0, a mono kicker in capitals, as the pill's states. */
@Composable
fun SettingsGroupHeader(title: String, modifier: Modifier = Modifier) {
  Text(
    title.uppercase(),
    style = InstoCarbon.kicker(),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.semantics { heading(); contentDescription = title }.padding(start = 4.dp, top = 20.dp, bottom = 2.dp),
  )
}

/** The shape of a settings card, for whoever outlines one (the search's highlight). */
val SettingsCardShape: androidx.compose.ui.graphics.Shape get() = InstoCarbon.card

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
  // 1.77.0 (Insto Carbon): a graphite plate with the pill's card corners, no border and no divider; the content
  // unfolds inside the same plate, on the pill's clock.
  // 1.78.0 (Carbon Materials): its header is a button, so the plate stands on the page (top light, contact line).
  Column(modifier.fillMaxWidth().clip(InstoCarbon.card).carbonPlate(InstoCarbon.card, interactive = true)) {
    Row(
      Modifier.fillMaxWidth()
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { stateDescription = if (expanded) "Expandido" else "Contraído" }
        .heightIn(min = 64.dp).padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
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
        tint = Ash,
        modifier = Modifier.graphicsLayer { rotationZ = turn },
      )
    }
    AnimatedVisibility(
      visible = expanded,
      enter = if (moving) expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized),
        expandFrom = Alignment.Top) + fadeIn(tween(InstoMotion.Medium, delayMillis = InstoMotion.Stagger,
        easing = InstoMotion.Emphasized))
        else EnterTransition.None,
      // What is inside leaves before the card closes on it, as the pill's content leaves before its slab.
      exit = if (moving) shrinkVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit),
        shrinkTowards = Alignment.Top) + fadeOut(tween((InstoMotion.Short * 0.6f).toInt(), easing = InstoMotion.Exit))
        else ExitTransition.None,
    ) {
      Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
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
    Column(
      // 1.78.0: a group, not a button: the informational plate, only a faint light along its top.
      Modifier.fillMaxWidth().clip(InstoCarbon.card).carbonPlate(InstoCarbon.card).padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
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
      Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
      description?.let { SettingsDescription(it) }
    }
    Switch(checked = checked, onCheckedChange = null, enabled = enabled)
  }
}

/**
 * A list of options, one chosen (1.40.0). 1.77.0 (Insto Carbon): the chosen one rises a step in grey. 1.78.0 (Carbon
 * Interaction): that raised step is one indicator that slides from the old choice to the new one on the profile's spring,
 * interruptible, with a selector's tick; the choice itself is made at once. With reduced motion it jumps.
 */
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
  val reduced = rememberReducedMotion()
  val view = androidx.compose.ui.platform.LocalView.current
  // Each option's top and height in the column, as laid out; the indicator goes from one to the other.
  val bounds = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateMapOf<Int, Pair<Float, Float>>() }
  val top = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
  val height = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
  val index = options.indexOf(selected)
  val target = bounds[index]
  androidx.compose.runtime.LaunchedEffect(index, target, reduced) {
    val (y, h) = target ?: return@LaunchedEffect
    // The first placement (or reduced motion) sets it where it is; afterwards it travels.
    if (reduced || height.value == 0f) {
      top.snapTo(y); height.snapTo(h)
      return@LaunchedEffect
    }
    kotlinx.coroutines.coroutineScope {
      launch { top.animateTo(y, InstoMotion.settle(stiffness = 700f)) }
      launch { height.animateTo(h, InstoMotion.settle(stiffness = 700f)) }
    }
  }
  Column(
    Modifier.fillMaxWidth().selectableGroup().drawBehind {
      if (index < 0 || height.value <= 0f) return@drawBehind
      drawRoundRect(InstoCarbon.raised, androidx.compose.ui.geometry.Offset(0f, top.value),
        androidx.compose.ui.geometry.Size(size.width, height.value),
        androidx.compose.ui.geometry.CornerRadius(InstoCarbon.CHOICE_RADIUS.dp.toPx()))
    },
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    options.forEachIndexed { i, option ->
      val isSelected = option == selected
      val isEnabled = enabled(option)
      Surface(
        shape = InstoCarbon.choice,
        color = androidx.compose.ui.graphics.Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.onPlaced { bounds[i] = it.positionInParent().y to it.size.height.toFloat() },
      ) {
        Row(
          Modifier.fillMaxWidth().then(itemModifier(option))
            .selectable(isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = {
              if (!isSelected) view.playHapticNow(com.example.ui.PhaseHaptic.SEGMENT)
              onSelect(option)
            })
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
