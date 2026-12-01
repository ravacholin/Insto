package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
)

/**
 * The panel's recent actions: the quick actions in a compact grid, the frequent ones offered to pin, then the history
 * by day, with repeats grouped (how many, when last; each run listed on demand). Each line has its kind's icon, what
 * was observed (mark and words, never colour alone), one clear button and a menu (edit, pin, unpin, delete). The same
 * quiet card as the answers; no animation stands between a tap and its action. Buttons follow [RecentActions.blocked].
 */
@Composable
fun RecentActionsList(recent: RecentActions, callbacks: RecentActionsCallbacks, modifier: Modifier = Modifier) {
  val enabled = recent.blocked == null
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  var editing by remember { mutableStateOf<RecentActions.Group?>(null) }
  Surface(shape = MaterialTheme.shapes.medium, color = colors.surface, contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outline), modifier = modifier.fillMaxWidth().testTag("overlay_recent")) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ACCIONES RECIENTES", style = type.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = callbacks.onClose, modifier = Modifier.testTag("overlay_recent_close")) { Text("Cerrar") }
      }
      recent.message?.let { Text(it, style = type.bodySmall, color = colors.onSurface, modifier = Modifier.testTag("overlay_recent_message")) }
      recent.blocked?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.testTag("overlay_recent_blocked")) }
      Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (recent.quick.isNotEmpty()) {
          Text("Accesos rápidos", style = type.labelSmall, color = colors.onSurfaceVariant)
          QuickGrid(recent.quick, enabled, callbacks)
        }
        recent.suggestions.forEach { suggestion ->
          Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("overlay_recent_suggestion")) {
            Icon(Icons.Filled.PushPin, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("La usás seguido: ${suggestion.title}", style = type.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f))
            TextButton(onClick = { callbacks.onPin(suggestion.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Fijar") }
          }
        }
        if (recent.quick.isNotEmpty() || recent.suggestions.isNotEmpty()) HorizontalDivider(color = colors.outlineVariant)
        if (recent.empty && !recent.readFailed) Text("Todavía no hay acciones del panel.", style = type.bodyMedium, color = colors.onSurfaceVariant)
        recent.days.forEach { day ->
          Text(day.label, style = type.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
          day.groups.forEach { group -> GroupRow(group, enabled, callbacks, onEdit = { editing = group }) }
        }
        if (!recent.empty) TextButton(onClick = callbacks.onClear, modifier = Modifier.testTag("overlay_recent_clear")) {
          Text("Borrar historial")
        }
      }
    }
  }
  editing?.let { group ->
    EditDialog(group, enabled, onDismiss = { editing = null }, onRun = { values -> editing = null; callbacks.onEdit(group.id, values) })
  }
}

/** Quick actions, three per row: tap runs, long press (or the accessibility action) offers to unpin. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickGrid(quick: List<RecentActions.Quick>, enabled: Boolean, callbacks: RecentActionsCallbacks) {
  val colors = MaterialTheme.colorScheme
  quick.chunked(3).forEach { row ->
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
      row.forEach { item ->
        var menu by remember { mutableStateOf(false) }
        Box(Modifier.weight(1f)) {
          Surface(shape = MaterialTheme.shapes.small, color = colors.surfaceVariant, contentColor = colors.onSurface,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("overlay_quick_run")
              .combinedClickable(enabled = enabled, onClickLabel = "Ejecutar", onLongClickLabel = "Opciones",
                onLongClick = { menu = true }, onClick = { callbacks.onRunQuick(item.id) })) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Icon(icon(item.icon), contentDescription = null, modifier = Modifier.size(18.dp),
                tint = if (enabled) colors.onSurface else colors.onSurfaceVariant)
              Text(item.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            }
          }
          DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Desfijar") }, onClick = { menu = false; callbacks.onUnpinQuick(item.id) },
              modifier = Modifier.testTag("overlay_quick_remove"))
          }
        }
      }
      repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    }
  }
}

@Composable
private fun GroupRow(group: RecentActions.Group, enabled: Boolean, callbacks: RecentActionsCallbacks, onEdit: () -> Unit) {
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
      FilledTonalButton(
        onClick = {
          when (primary) {
            RecentActions.Primary.REPEAT, RecentActions.Primary.RETRY -> callbacks.onRepeat(group.id)
            RecentActions.Primary.CHECK -> callbacks.onCheck(group.id)
            RecentActions.Primary.EDIT -> onEdit()
          }
        },
        enabled = enabled && (primary != RecentActions.Primary.EDIT || group.fields.isNotEmpty()),
        modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_recent_${primary.name.lowercase()}"),
      ) { Text(primary.label) }
      Box {
        IconButton(onClick = { menu = true }, modifier = Modifier.testTag("overlay_recent_menu")) {
          Icon(Icons.Filled.MoreVert, contentDescription = "Más opciones de ${group.title}")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          if (group.fields.isNotEmpty()) DropdownMenuItem(text = { Text("Editar y ejecutar") }, enabled = enabled,
            onClick = { menu = false; onEdit() }, modifier = Modifier.testTag("overlay_recent_edit"))
          if (group.primary != RecentActions.Primary.REPEAT && !group.stale) DropdownMenuItem(text = { Text("Repetir igual") }, enabled = enabled,
            onClick = { menu = false; if (group.primary == RecentActions.Primary.CHECK) callbacks.onCheck(group.id) else callbacks.onRepeat(group.id) })
          if (group.canPin) DropdownMenuItem(text = { Text("Fijar como acceso rápido") },
            onClick = { menu = false; callbacks.onPin(group.id) }, modifier = Modifier.testTag("overlay_recent_pin"))
          group.pinnedRoutineId?.let { id ->
            DropdownMenuItem(text = { Text("Desfijar") }, onClick = { menu = false; callbacks.onUnpinQuick(id) })
          }
          if (group.count > 1) DropdownMenuItem(text = { Text(if (expanded) "Ocultar ejecuciones" else "Ver las ${group.count} ejecuciones") },
            onClick = { menu = false; expanded = !expanded })
          DropdownMenuItem(text = { Text(if (group.count > 1) "Eliminar las ${group.count}" else "Eliminar") },
            onClick = { menu = false; callbacks.onDelete(group.ids) }, modifier = Modifier.testTag("overlay_recent_delete"))
        }
      }
    }
    if (group.count > 1) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 40.dp)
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

@Composable
private fun StatusMark(status: RecentActions.Status) {
  val image = when (status) {
    RecentActions.Status.DONE -> Icons.Filled.CheckCircle
    RecentActions.Status.HANDED_OFF -> Icons.AutoMirrored.Filled.OpenInNew
    RecentActions.Status.FAILED -> Icons.Filled.ErrorOutline
    RecentActions.Status.UNKNOWN -> Icons.AutoMirrored.Filled.Help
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
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Editar y ejecutar") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
        Text(group.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        group.fields.forEach { field ->
          if (field.kind == CommandEditor.Kind.SWITCH) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, modifier = Modifier.weight(1f))
            Switch(checked = values[field.key] == "true", onCheckedChange = { values[field.key] = it.toString() })
          } else OutlinedTextField(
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

