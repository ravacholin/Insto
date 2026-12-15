package com.example.ui.components

import androidx.compose.ui.draw.clip
import com.example.ui.theme.carbonPlate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.WbSunny
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.DropdownMenu
import com.example.ui.theme.DropdownMenuItem
import com.example.ui.theme.FilledTonalButton
import com.example.ui.theme.HorizontalDivider
import androidx.compose.material3.Icon
import com.example.ui.theme.IconButton
import androidx.compose.material3.MaterialTheme
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Surface
import com.example.ui.theme.Switch
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.round
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.CommandEditor
import com.example.ui.ActionIcon
import com.example.ui.RecentActions
import com.example.ui.screens.InicioInk
import com.example.ui.screens.InicioSpacing
import com.example.ui.screens.InicioText
import com.example.ui.screens.InicioTimedRow
import com.example.ui.screens.inicioHairline
import com.example.ui.screens.rememberHoursWidth
import com.example.ui.theme.InstoGlyphs
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.launch

/** What the list of recent actions can do; each one goes to the view model, which checks it again. */
class RecentActionsCallbacks(
  val onClose: () -> Unit = {},
  /** «Repetir» and «Reintentar» (run again, with the usual checks and confirmations). */
  val onRepeat: (String) -> Unit = {},
  /** «Revisar»: reads the state for an unknown result; never runs by itself. */
  val onCheck: (String) -> Unit = {},
  val onEdit: (String, Map<String, String>) -> Unit = { _, _ -> },
  val onPin: (String) -> Unit = {},
  val onRunQuick: (String) -> Unit = {},
  val onUnpinQuick: (String) -> Unit = {},
  val onDelete: (List<String>) -> Unit = {},
  val onClear: () -> Unit = {},
  /** 1.85.0: «Corregir interpretación» in Inicio's log: the learning editor with the words that asked for it. */
  val onCorrect: ((String) -> Unit)? = null,
)

/**
 * The panel's recent actions: the quick actions in a compact grid, the frequent ones offered to pin, then the history
 * by day, with repeats grouped (how many, when last; each run listed on demand). Each line has its kind's icon, what
 * was observed (mark and words, never colour alone), one clear button and a menu (edit, pin, unpin, delete). The same
 * quiet card as the answers; no animation stands between a tap and its action. Buttons follow [RecentActions.blocked].
 *
 * Rearranging (1.41.0): what leaves (deleted, unpinned, the history cleared) closes, what arrives opens and the rest
 * slides to its place; the callback has already run, the motion is only its consequence, and a leaving row's buttons
 * are off so it takes no second tap. Each gap travels with the item above it, so nothing jumps when an item goes.
 * Whatever is there when the list opens is simply there; with reduced motion everything changes at once.
 */
@Composable
fun RecentActionsList(
  recent: RecentActions, callbacks: RecentActionsCallbacks, modifier: Modifier = Modifier,
) {
  val enabled = recent.blocked == null
  val reduced = rememberReducedMotion()
  val colors = MaterialTheme.colorScheme
  var editing by remember { mutableStateOf<RecentActions.Group?>(null) }
  Surface(shape = com.example.ui.theme.InstoCarbon.choice, color = androidx.compose.ui.graphics.Color.Transparent, contentColor = colors.onSurface,
    border = null, modifier = modifier.fillMaxWidth().clip(com.example.ui.theme.InstoCarbon.choice).carbonPlate(com.example.ui.theme.InstoCarbon.choice).testTag("overlay_recent")) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      RecentActionsHeading(recent, callbacks)
      Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
        val gap = Modifier.padding(bottom = LIST_GAP)
        RecentActionsQuickRows(recent, callbacks)
        rememberKept(recent.days, { it.label }, reduced).forEach { day ->
          key(day.key) {
            day.Show {
              Column {
                RecentActionsDay(day.value.label)
                rememberKept(day.value.groups, { it.id }, reduced).forEach { group ->
                  key(group.key) {
                    group.Show {
                      Box(gap) {
                        RecentActionsRow(group.value, enabled, callbacks, leaving = !group.present || !day.present,
                          onEdit = { editing = group.value })
                      }
                    }
                  }
                }
              }
            }
          }
        }
        RecentActionsClear(recent, callbacks)
      }
    }
  }
  RecentActionsEdit(editing, enabled, callbacks, onDismiss = { editing = null })
}

/** 1.63.0: the pill and the lazy Bitácora share their history controls. */
@Composable
internal fun RecentActionsHeading(recent: RecentActions, callbacks: RecentActionsCallbacks, log: Boolean = false) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(if (log) "BITÁCORA" else "ACCIONES RECIENTES", style = type.labelMedium, color = colors.onSurfaceVariant,
      modifier = Modifier.weight(1f).then(if (log) Modifier.padding(vertical = 12.dp) else Modifier))
    if (!log) TextButton(onClick = callbacks.onClose, modifier = Modifier.testTag("overlay_recent_close")) { Text("Cerrar") }
  }
  recent.message?.let { Text(it, style = type.bodySmall, color = colors.onSurface, modifier = Modifier.testTag("overlay_recent_message")) }
  recent.blocked?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.testTag("overlay_recent_blocked")) }
}

@Composable
internal fun RecentActionsQuickRows(
  recent: RecentActions, callbacks: RecentActionsCallbacks, showTitle: Boolean = true, showEmpty: Boolean = true,
  /** 1.65.0: Inicio's flat variant (words in mono, no grey cells, no icons); false is the pill, as it was. */
  inicio: Boolean = false,
  /** With [inicio]: a quick action's options open in Inicio's sheet. */
  onOptions: ((String, List<MenuOption>) -> Unit)? = null,
) {
  if (inicio) {
    InicioQuickRows(recent, callbacks, onOptions)
    return
  }
  val enabled = recent.blocked == null
  val reduced = rememberReducedMotion()
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  val gap = Modifier.padding(bottom = LIST_GAP)
  Appear(showTitle && recent.quick.isNotEmpty(), reduced) {
    Text("Accesos rápidos", style = type.labelSmall, color = colors.onSurfaceVariant, modifier = gap)
  }
  QuickGrid(recent.quick, enabled, reduced, callbacks)
  rememberKept(recent.suggestions, { it.id }, reduced).forEach { kept ->
    val suggestion = kept.value
    key(kept.key) {
      kept.Show {
        Row(verticalAlignment = Alignment.CenterVertically,
          modifier = gap.fillMaxWidth().testTag("overlay_recent_suggestion")) {
          Icon(Icons.Filled.PushPin, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("La usás seguido: ${suggestion.title}", style = type.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
          TextButton(onClick = { callbacks.onPin(suggestion.id) }, enabled = kept.present,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Fijar") }
        }
      }
    }
  }
  Appear(recent.quick.isNotEmpty() || recent.suggestions.isNotEmpty(), reduced) {
    HorizontalDivider(gap, color = colors.outlineVariant)
  }
  Appear(showEmpty && recent.empty && !recent.readFailed, reduced) {
    Text("Todavía no hay acciones del panel.", style = type.bodyMedium, color = colors.onSurfaceVariant, modifier = gap)
  }
}

@Composable
internal fun RecentActionsDay(label: String, inicio: Boolean = false) {
  if (inicio) {
    // 1.65.0: the day in Inicio's mono, Ash, with the air of a row; TalkBack hears it as a heading.
    Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = InicioInk.meta,
      modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() })
    return
  }
  Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 4.dp, bottom = LIST_GAP))
}

/**
 * Inicio's quick actions (1.65.0): a line of words in mono with a 1 dp underline in Steel, each a 48 dp touch; a touch
 * runs it, a long press opens its options (unpin) in Inicio's sheet. The «you use it often» offers follow as flat rows.
 * No grey cells and no icons. A word that leaves closes in place, like the pill's cells.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun InicioQuickRows(
  recent: RecentActions, callbacks: RecentActionsCallbacks, onOptions: ((String, List<MenuOption>) -> Unit)?,
) {
  val enabled = recent.blocked == null
  val reduced = rememberReducedMotion()
  val type = MaterialTheme.typography
  var menu by remember { mutableStateOf<String?>(null) }
  FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
    rememberKept(recent.quick, { it.id }, reduced).forEach { cell ->
      val item = cell.value
      key(cell.key) {
        cell.Show {
          val active = enabled && cell.present
          val unpin = listOf(MenuOption("Desfijar", tag = "overlay_quick_remove") { callbacks.onUnpinQuick(item.id) })
          Box {
            Text(item.name.uppercase(), style = type.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
              color = if (enabled) InicioInk.primary else InicioInk.meta,
              modifier = Modifier.heightIn(min = 48.dp)
                .combinedClickable(enabled = active, role = Role.Button, onClickLabel = "Ejecutar",
                  onLongClickLabel = "Opciones",
                  onLongClick = { if (onOptions != null) onOptions(item.name, unpin) else menu = item.id },
                  onClick = { callbacks.onRunQuick(item.id) })
                .wrapContentHeight(Alignment.CenterVertically)
                .drawBehind {
                  val line = 1.dp.toPx()
                  // Under the word's own box (the 48 dp touch is outside it), like a rule under a link.
                  drawRect(InicioInk.rule, Offset(0f, size.height), Size(size.width, line))
                }
                .testTag("overlay_quick_run"))
            if (onOptions == null) DropdownMenu(expanded = menu == item.id && cell.present, onDismissRequest = { menu = null }) {
              DropdownMenuItem(text = { Text("Desfijar") }, onClick = { menu = null; callbacks.onUnpinQuick(item.id) },
                modifier = Modifier.testTag("overlay_quick_remove"))
            }
          }
        }
      }
    }
  }
  rememberKept(recent.suggestions, { it.id }, reduced).forEach { kept ->
    val suggestion = kept.value
    key(kept.key) {
      kept.Show {
        Row(verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth().inicioHairline().testTag("overlay_recent_suggestion")) {
          Text("La usás seguido: ${suggestion.title}", style = type.bodySmall, color = InicioInk.secondary, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          TextButton(onClick = { callbacks.onPin(suggestion.id) }, enabled = kept.present,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Fijar") }
        }
      }
    }
  }
}

@Composable
internal fun RecentActionsClear(recent: RecentActions, callbacks: RecentActionsCallbacks) {
  val reduced = rememberReducedMotion()
  Appear(!recent.empty, reduced) {
    val leaving = transition.targetState != EnterExitState.Visible
    TextButton(onClick = callbacks.onClear, enabled = !leaving, modifier = Modifier.testTag("overlay_recent_clear")) {
      Text("Borrar historial")
    }
  }
}

@Composable
internal fun RecentActionsEdit(
  editing: RecentActions.Group?, enabled: Boolean, callbacks: RecentActionsCallbacks, onDismiss: () -> Unit,
) {
  editing?.let { group ->
    EditDialog(group, enabled, onDismiss = onDismiss, onRun = { values -> onDismiss(); callbacks.onEdit(group.id, values) })
  }
}

/**
 * Quick actions, three per row: tap runs, long press (or the accessibility action) offers to unpin. One layout for
 * all the cells, so a cell that changes row after an unpin slides there instead of jumping (1.41.0).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickGrid(quick: List<RecentActions.Quick>, enabled: Boolean, reduced: Boolean, callbacks: RecentActionsCallbacks) {
  val colors = MaterialTheme.colorScheme
  val kept = rememberKept(quick, { it.id }, reduced)
  Layout(content = {
    kept.forEach { cell ->
      val item = cell.value
      key(cell.key) {
        var menu by remember { mutableStateOf(false) }
        val active = enabled && cell.present
        Box(Modifier.glideToPlace(!reduced)) {
          cell.Show {
            // The row's gap is inside the cell, so a row that empties closes whole.
            Box(Modifier.padding(bottom = LIST_GAP)) {
              Surface(shape = MaterialTheme.shapes.small, color = colors.surfaceVariant, contentColor = colors.onSurface,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("overlay_quick_run")
                  .combinedClickable(enabled = active, onClickLabel = "Ejecutar", onLongClickLabel = "Opciones",
                    onLongClick = { menu = true }, onClick = { callbacks.onRunQuick(item.id) })) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Icon(icon(item.icon), contentDescription = null, modifier = Modifier.size(18.dp),
                    tint = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                  Text(item.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                }
              }
              DropdownMenu(expanded = menu && cell.present, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Desfijar") }, onClick = { menu = false; callbacks.onUnpinQuick(item.id) },
                  modifier = Modifier.testTag("overlay_quick_remove"))
              }
            }
          }
        }
      }
    }
  }) { measurables, constraints ->
    val spacing = QUICK_SPACING.roundToPx()
    val cellWidth = ((constraints.maxWidth - spacing * (QUICK_COLUMNS - 1)) / QUICK_COLUMNS).coerceAtLeast(0)
    val rows = measurables.map { it.measure(Constraints.fixedWidth(cellWidth)) }.chunked(QUICK_COLUMNS)
    val heights = rows.map { row -> row.maxOf { it.height } }
    layout(constraints.maxWidth, heights.sum()) {
      var y = 0
      rows.forEachIndexed { r, row ->
        row.forEachIndexed { c, cell -> cell.place(c * (cellWidth + spacing), y) }
        y += heights[r]
      }
    }
  }
}

@Composable
internal fun RecentActionsRow(
  group: RecentActions.Group, enabled: Boolean, callbacks: RecentActionsCallbacks, leaving: Boolean,
  compact: Boolean = false, onDetail: (() -> Unit)? = null,
  /** 1.64.0: Inicio opens the options in its own sheet; null keeps the panel's menu. */
  onOptions: ((String, List<MenuOption>) -> Unit)? = null,
  /** 1.65.0: Inicio's flat variant (hanging time, states in mono, «···»); false is the pill, as it was. */
  inicio: Boolean = false,
  onEdit: () -> Unit,
) {
  if (inicio) {
    InicioRecentRow(group, enabled, callbacks, leaving, onDetail, onOptions, onEdit)
    return
  }
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  var menu by remember { mutableStateOf(false) }
  var expanded by rememberSaveable(group.id) { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().testTag("overlay_recent_item")) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(icon(group.icon), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
      Spacer(Modifier.width(10.dp))
      Column(Modifier.weight(1f)) {
        Text(group.title, style = type.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
          StatusMark(group.status)
          Text(buildString {
            append(" ${group.status.label} · ${group.time}")
            if (group.count > 1) append(" · ×${group.count}")
            if (group.stale) append(" · su fecha ya pasó")
          }, style = type.bodySmall, color = statusColor(group.status))
        }
      }
      val primary = group.primary
      val canRun = enabled && !leaving && (primary != RecentActions.Primary.EDIT || group.fields.isNotEmpty())
      val onPrimary = {
        when (primary) {
          RecentActions.Primary.REPEAT, RecentActions.Primary.RETRY -> callbacks.onRepeat(group.id)
          RecentActions.Primary.CHECK -> callbacks.onCheck(group.id)
          RecentActions.Primary.EDIT -> onEdit()
        }
      }
      val primaryModifier = Modifier.heightIn(min = 48.dp).testTag("overlay_recent_${primary.name.lowercase()}")
      if (compact) TextButton(onClick = onPrimary, enabled = canRun, modifier = primaryModifier) { Text(primary.label) }
      else FilledTonalButton(onClick = onPrimary, enabled = canRun, modifier = primaryModifier) { Text(primary.label) }
      Box {
        val options = buildList {
          if (onDetail != null) add(MenuOption("¿Por qué?", tag = "inicio_why") { onDetail() })
          if (group.fields.isNotEmpty()) add(MenuOption("Editar y ejecutar", enabled = enabled, tag = "overlay_recent_edit") { onEdit() })
          if (group.primary != RecentActions.Primary.REPEAT && !group.stale) add(MenuOption("Repetir igual", enabled = enabled) {
            if (group.primary == RecentActions.Primary.CHECK) callbacks.onCheck(group.id) else callbacks.onRepeat(group.id)
          })
          if (group.canPin) add(MenuOption("Fijar como acceso rápido", tag = "overlay_recent_pin") { callbacks.onPin(group.id) })
          group.pinnedRoutineId?.let { id -> add(MenuOption("Desfijar") { callbacks.onUnpinQuick(id) }) }
          if (group.count > 1) add(MenuOption(if (expanded) "Ocultar ejecuciones" else "Ver las ${group.count} ejecuciones") {
            expanded = !expanded
          })
          add(MenuOption(if (group.count > 1) "Eliminar las ${group.count}" else "Eliminar", danger = true,
            tag = "overlay_recent_delete") { callbacks.onDelete(group.ids) })
        }
        IconButton(onClick = { if (onOptions != null) onOptions(group.title, options) else menu = true }, enabled = !leaving,
          modifier = Modifier.testTag("overlay_recent_menu")) {
          Icon(Icons.Filled.MoreVert, contentDescription = "Más opciones de ${group.title}")
        }
        if (onOptions == null) DropdownMenu(expanded = menu && !leaving, onDismissRequest = { menu = false }) {
          options.forEach { option ->
            DropdownMenuItem(text = { Text(option.label) }, enabled = option.enabled,
              onClick = { menu = false; option.onClick() },
              modifier = if (option.tag != null) Modifier.testTag(option.tag) else Modifier)
          }
        }
      }
    }
    if (group.count > 1 && !compact) TextButton(onClick = { expanded = !expanded }, enabled = !leaving, modifier = Modifier.heightIn(min = 40.dp)
      .semantics { contentDescription = if (expanded) "Ocultar ejecuciones" else "Ver ejecuciones" }) {
      Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
      Text(if (expanded) "Ocultar" else "${group.count} ejecuciones", style = type.labelSmall)
    }
    if (expanded) group.runs.forEach { run ->
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 30.dp, bottom = 2.dp)) {
        StatusMark(run.status)
        Text(" ${run.time} · ${run.status.label}", style = type.bodySmall, color = statusColor(run.status))
      }
    }
  }
}

/** A group's options, the same in the pill's menu and in Inicio's sheet. */
private fun groupOptions(
  group: RecentActions.Group, enabled: Boolean, callbacks: RecentActionsCallbacks, expanded: Boolean,
  onDetail: (() -> Unit)?, onToggle: () -> Unit, onEdit: () -> Unit,
): List<MenuOption> = buildList {
  if (onDetail != null) add(MenuOption("¿Por qué?", tag = "inicio_why") { onDetail() })
  if (group.fields.isNotEmpty()) add(MenuOption("Editar y ejecutar", enabled = enabled, tag = "overlay_recent_edit") { onEdit() })
  if (group.primary != RecentActions.Primary.REPEAT && !group.stale) add(MenuOption("Repetir igual", enabled = enabled) {
    if (group.primary == RecentActions.Primary.CHECK) callbacks.onCheck(group.id) else callbacks.onRepeat(group.id)
  })
  if (group.canPin) add(MenuOption("Fijar como acceso rápido", tag = "overlay_recent_pin") { callbacks.onPin(group.id) })
  group.pinnedRoutineId?.let { id -> add(MenuOption("Desfijar") { callbacks.onUnpinQuick(id) }) }
  if (group.count > 1) add(MenuOption(if (expanded) "Ocultar ejecuciones" else "Ver las ${group.count} ejecuciones") {
    onToggle()
  })
  callbacks.onCorrect?.let { correct -> add(MenuOption("Corregir interpretación", tag = "inicio_correct") { correct(group.id) }) }
  add(MenuOption(if (group.count > 1) "Eliminar las ${group.count}" else "Eliminar", danger = true,
    tag = "overlay_recent_delete") { callbacks.onDelete(group.ids) })
}

/**
 * A log row in Inicio (1.65.0; simplified): flat between 1 dp hairlines, its time hanging in mono and Ash, the title
 * in bodyLarge and Paper, under it one line in Fog with where the action went («Música», «Reloj»), the count and
 * «FIJADA», and on the right its state as one mark («✓», «↗», «✕» in Signal, «◌»).
 * Touching the row opens its options in Inicio's sheet, the main action («Repetir», «Reintentar») first. A repeated
 * row opens its runs with «+ 3 ejecuciones» / «− ocultar». TalkBack reads the row as title, time, state.
 */
@Composable
private fun InicioRecentRow(
  group: RecentActions.Group, enabled: Boolean, callbacks: RecentActionsCallbacks, leaving: Boolean,
  onDetail: (() -> Unit)?, onOptions: ((String, List<MenuOption>) -> Unit)?, onEdit: () -> Unit,
) {
  val type = MaterialTheme.typography
  var menu by remember { mutableStateOf(false) }
  var expanded by rememberSaveable(group.id) { mutableStateOf(false) }
  val pinned = group.pinnedRoutineId != null
  val primary = group.primary
  val canRun = enabled && !leaving && (primary != RecentActions.Primary.EDIT || group.fields.isNotEmpty())
  val options = buildList {
    add(MenuOption(primary.label, enabled = canRun, tag = "overlay_recent_${primary.name.lowercase()}") {
      when (primary) {
        RecentActions.Primary.REPEAT, RecentActions.Primary.RETRY -> callbacks.onRepeat(group.id)
        RecentActions.Primary.CHECK -> callbacks.onCheck(group.id)
        RecentActions.Primary.EDIT -> onEdit()
      }
    })
    addAll(groupOptions(group, enabled, callbacks, expanded, onDetail, { expanded = !expanded }, onEdit)
      .filterNot { primary == RecentActions.Primary.EDIT && it.tag == "overlay_recent_edit" })
  }
  val source = InicioText.logSource(group.icon)
  val extras = buildList {
    if (group.count > 1) add("×${group.count}")
    if (group.stale) add("SU FECHA YA PASÓ")
    if (pinned) add("FIJADA")
  }
  Column(Modifier.fillMaxWidth().testTag("overlay_recent_item")) {
    Box {
      InicioTimedRow(
        time = group.time,
        description = InicioText.logRow(group.title, group.time, group.status.label, group.count, group.stale, pinned),
        modifier = Modifier.heightIn(min = 56.dp)
          .clickable(enabled = !leaving, role = Role.Button, onClickLabel = "Opciones de ${group.title}") {
            if (onOptions != null) onOptions(group.title, options) else menu = true
          }
          .padding(vertical = InicioSpacing.compact)
          .testTag("overlay_recent_menu"),
        trailing = { InicioStatusMark(group.status, Modifier.padding(start = InicioSpacing.row)) },
      ) {
        Text(group.title, style = type.bodyLarge, color = InicioInk.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        // One quiet line under it: where it went and its marks, «Música · ×3 · FIJADA».
        val meta = listOfNotNull(source) + extras
        if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = type.bodySmall, color = InicioInk.secondary,
          maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      if (onOptions == null) DropdownMenu(expanded = menu && !leaving, onDismissRequest = { menu = false }) {
        options.forEach { option ->
          DropdownMenuItem(text = { Text(option.label) }, enabled = option.enabled,
            onClick = { menu = false; option.onClick() },
            modifier = if (option.tag != null) Modifier.testTag(option.tag) else Modifier)
        }
      }
    }
    if (group.count > 1) Text(InicioText.runsToggle(group.count, expanded), style = type.labelSmall, color = InicioInk.meta,
      modifier = Modifier.padding(start = rememberHoursWidth()).heightIn(min = 48.dp)
        .clickable(enabled = !leaving, role = Role.Button) { expanded = !expanded }
        .wrapContentHeight(Alignment.CenterVertically)
        .semantics { contentDescription = if (expanded) "Ocultar ejecuciones" else "Ver ejecuciones" })
    if (expanded) group.runs.forEach { run ->
      InicioTimedRow(time = run.time, description = "${run.time}, ${run.status.label}",
        modifier = Modifier.padding(bottom = 2.dp)) {
        InicioStatusLine(run.status, emptyList())
      }
    }
  }
}

/**
 * A log row's state on its right edge, one mark: «✓», the drawn «↗», «✕» (Signal), «◌». Each state has its own
 * shape, never colour alone; the word («OK», «FALLÓ») is read with the row by TalkBack.
 */
@Composable
private fun InicioStatusMark(status: RecentActions.Status, modifier: Modifier = Modifier) {
  val style = MaterialTheme.typography.labelMedium
  val color = when (status) {
    RecentActions.Status.FAILED -> MaterialTheme.colorScheme.error
    RecentActions.Status.DONE -> InicioInk.secondary
    else -> InicioInk.meta
  }
  Box(modifier.clearAndSetSemantics {}.testTag("inicio_log_status"), contentAlignment = Alignment.Center) {
    if (status == RecentActions.Status.HANDED_OFF) {
      val size = with(androidx.compose.ui.platform.LocalDensity.current) { style.fontSize.toDp() }
      InstoGlyphs.ArrowUpRight(null, tint = color, size = size)
    } else InicioText.statusGlyph(status)?.let { Text(it, style = style, color = color) }
  }
}

/** «OK · ×3 · FIJADA» in labelSmall mono: the state in its own words and colour (FALLÓ in Signal), the rest in Ash. */
@Composable
private fun InicioStatusLine(status: RecentActions.Status, extras: List<String>) {
  val style = MaterialTheme.typography.labelSmall
  val color = if (status == RecentActions.Status.FAILED) MaterialTheme.colorScheme.error else InicioInk.meta
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (status == RecentActions.Status.HANDED_OFF) {
      val size = with(androidx.compose.ui.platform.LocalDensity.current) { style.fontSize.toDp() }
      InstoGlyphs.ArrowUpRight(null, tint = color, size = size, modifier = Modifier.padding(end = 4.dp))
    }
    // 1.66.0: each state has its own mark, never colour alone: ● done here, ✕ failed, ◌ not verified (↗ above).
    InicioText.statusGlyph(status)?.let { glyph ->
      Text(glyph, style = style, color = color, modifier = Modifier.padding(end = 4.dp).clearAndSetSemantics {})
    }
    Text((listOf(InicioText.statusMark(status)) + extras).joinToString(" · "), style = style, color = color)
  }
}

@Composable
private fun StatusMark(status: RecentActions.Status) {
  val image = when (status) {
    RecentActions.Status.DONE -> Icons.Filled.CheckCircle
    RecentActions.Status.HANDED_OFF -> Icons.AutoMirrored.Filled.OpenInNew
    RecentActions.Status.FAILED -> Icons.Filled.ErrorOutline
    RecentActions.Status.UNKNOWN -> Icons.AutoMirrored.Filled.Help
    RecentActions.Status.RUNNING -> Icons.Filled.Schedule
  }
  Icon(image, contentDescription = null, tint = statusColor(status), modifier = Modifier.size(14.dp))
}

@Composable
private fun statusColor(status: RecentActions.Status) = when (status) {
  RecentActions.Status.DONE -> MaterialTheme.colorScheme.onSurface
  RecentActions.Status.FAILED -> MaterialTheme.colorScheme.error
  else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** The command's own parameters, each with a fitting keyboard; nothing goes through words or a model. */
@Composable
private fun EditDialog(group: RecentActions.Group, enabled: Boolean, onDismiss: () -> Unit, onRun: (Map<String, String>) -> Unit) {
  val values = remember(group.id) { mutableStateMapOf<String, String>().apply { group.fields.forEach { put(it.key, it.value) } } }
  CarbonDialog(
    onDismissRequest = onDismiss,
    title = { Text("Editar y ejecutar") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
        Text(group.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        group.fields.forEach { field ->
          if (field.kind == CommandEditor.Kind.SWITCH) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, modifier = Modifier.weight(1f))
            Switch(checked = values[field.key] == "true", onCheckedChange = { values[field.key] = it.toString() })
          } else CarbonTextField(
            value = values[field.key].orEmpty(), onValueChange = { values[field.key] = it },
            label = { Text(field.label) }, singleLine = true,
            supportingText = when (field.kind) {
              CommandEditor.Kind.DATE -> ({ Text("AAAA-MM-DD") })
              CommandEditor.Kind.TIME -> ({ Text("HH:MM") })
              CommandEditor.Kind.NUMBER -> field.min?.let { min -> { Text("Entre $min y ${field.max}") } }
              else -> null
            },
            keyboardOptions = KeyboardOptions(keyboardType = when (field.kind) {
              CommandEditor.Kind.NUMBER -> KeyboardType.Number
              CommandEditor.Kind.DATE, CommandEditor.Kind.TIME -> KeyboardType.Number
              else -> KeyboardType.Text
            }),
            modifier = Modifier.fillMaxWidth().testTag("overlay_edit_${field.key}"))
        }
        Text("Se ejecuta como una acción nueva; la anterior queda como estaba.", style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    },
    confirmButton = {
      TextButton(onClick = { onRun(group.fields.mapNotNull { field -> values[field.key]?.takeUnless { it == field.value }?.let { field.key to it } }.toMap()) }, enabled = enabled, modifier = Modifier.testTag("overlay_edit_run")) { Text("Ejecutar") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

private fun icon(kind: ActionIcon): ImageVector = when (kind) {
  ActionIcon.TIMER -> Icons.Filled.Timer
  ActionIcon.ALARM -> Icons.Filled.Alarm
  ActionIcon.VOLUME -> Icons.AutoMirrored.Filled.VolumeUp
  ActionIcon.BRIGHTNESS -> Icons.Filled.BrightnessMedium
  ActionIcon.TORCH -> Icons.Filled.FlashlightOn
  ActionIcon.MEDIA -> Icons.Filled.MusicNote
  ActionIcon.MODE -> Icons.Filled.DoNotDisturbOn
  ActionIcon.EVENT -> Icons.Filled.Event
  ActionIcon.WEATHER -> Icons.Filled.WbSunny
  ActionIcon.CALENDAR -> Icons.Filled.CalendarMonth
  ActionIcon.APP -> Icons.Filled.Apps
  ActionIcon.MAP -> Icons.Filled.Map
  ActionIcon.REMOTE -> Icons.Filled.SettingsRemote
  ActionIcon.ROUTINE -> Icons.AutoMirrored.Filled.PlaylistPlay
  ActionIcon.OTHER -> Icons.Filled.Bolt
}


/** The space under each item of the list; it closes with the item (1.41.0). */
private val LIST_GAP = 6.dp
private val QUICK_SPACING = 6.dp
private const val QUICK_COLUMNS = 3

private val ListEnter = expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized), expandFrom = Alignment.Top) +
  fadeIn(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
private val ListExit = shrinkVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit), shrinkTowards = Alignment.Top) +
  fadeOut(tween(InstoMotion.Short, easing = InstoMotion.Exit))

/** Something of the list that comes and goes by itself (the divider, «Borrar historial»); there from the start if so. */
@Composable
private fun Appear(visible: Boolean, reduced: Boolean, content: @Composable androidx.compose.animation.AnimatedVisibilityScope.() -> Unit) =
  AnimatedVisibility(visible, enter = if (reduced) EnterTransition.None else ListEnter,
    exit = if (reduced) ExitTransition.None else ListExit, content = content)

/**
 * An item of the list as shown: [present] while the data still has it, [value] its last value (so a leaving item can
 * still be drawn while it closes), and its own transition, null with reduced motion.
 */
private class Kept<T>(val key: Any, val value: T, val present: Boolean, val state: MutableTransitionState<Boolean>?) {
  @Composable
  fun Show(content: @Composable () -> Unit) {
    val transition = state ?: return content()
    AnimatedVisibility(visibleState = transition, enter = ListEnter, exit = ListExit) { content() }
  }
}

private class KeptMemory<T> {
  var started = false
  var order: List<Any> = emptyList()
  val last = HashMap<Any, T>()
  val states = HashMap<Any, MutableTransitionState<Boolean>>()
}

/**
 * [items] with the ones that just left kept in their place until they have closed. Items there the first time are
 * shown at once; later ones open. Keys are the model's stable ids.
 */
@Composable
private fun <T> rememberKept(items: List<T>, key: (T) -> Any, reduced: Boolean): List<Kept<T>> {
  val memory = remember { KeptMemory<T>() }
  val byKey = LinkedHashMap<Any, T>().apply { items.forEach { put(key(it), it) } }
  if (reduced) {
    memory.order = byKey.keys.toList()
    memory.states.clear()
    memory.last.clear()
    memory.last.putAll(byKey)
    memory.started = true
    return byKey.map { (k, v) -> Kept(k, v, present = true, state = null) }
  }
  // A leaving item stays until its transition has finished closing; reading it here recomposes when it does.
  val alive = memory.order.filter { k ->
    k in byKey || memory.states[k]?.let { !(it.isIdle && !it.currentState) } == true
  }.filter { it in byKey || it in memory.last }
  val order = keepLeaving(alive, byKey.keys.toList())
  val shown = order.map { k ->
    val state = memory.states.getOrPut(k) { MutableTransitionState(!memory.started).apply { targetState = true } }
    Kept(k, byKey[k] ?: memory.last.getValue(k), present = k in byKey, state = state)
  }
  memory.order = order
  memory.last.putAll(byKey)
  memory.last.keys.retainAll(order.toSet())
  memory.states.keys.retainAll(order.toSet())
  SideEffect {
    memory.started = true
    shown.forEach { it.state?.targetState = it.present }
  }
  return shown
}

/**
 * The keys of [now] in order, with each key of [before] that is gone put back right after the key that preceded it
 * (or first), so a leaving item closes where it was (1.41.0). Pure, for the tests.
 */
internal fun <K> keepLeaving(before: List<K>, now: List<K>): List<K> {
  val result = now.toMutableList()
  before.forEachIndexed { i, k ->
    if (k in result) return@forEachIndexed
    val anchor = (i - 1 downTo 0).asSequence().map { before[it] }.firstOrNull { it in result }
    result.add(if (anchor == null) 0 else result.indexOf(anchor) + 1, k)
  }
  return result
}

/** Slides to a new place in its parent instead of jumping there; the first place is taken as is (1.41.0). */
private fun Modifier.glideToPlace(enabled: Boolean): Modifier = if (!enabled) this else composed {
  val scope = rememberCoroutineScope()
  val glide = remember { arrayOfNulls<Animatable<IntOffset, AnimationVector2D>>(1) }
  var target by remember { mutableStateOf<IntOffset?>(null) }
  onPlaced { target = it.positionInParent().round() }.offset {
    val to = target ?: return@offset IntOffset.Zero
    val anim = glide[0] ?: Animatable(to, IntOffset.VectorConverter).also { glide[0] = it }
    if (anim.targetValue != to) scope.launch { anim.animateTo(to, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) }
    anim.value - to
  }
}
