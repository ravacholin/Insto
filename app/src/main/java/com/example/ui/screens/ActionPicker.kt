package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.PhraseTeaching
import com.example.phone.OmniremoteDeviceDirectory
import com.example.phone.PhoneCommand
import com.example.phone.TeachableActions
import com.example.ui.components.CarbonSegmented
import com.example.ui.components.CarbonTextField
import com.example.ui.components.SettingsDescription
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The action picker of «Enseñar a Insto», «Corregir interpretación» and «Frases aprendidas» (docs/APRENDIZAJE.md):
 * one dialog over [TeachableActions], with search, collapsible categories, Omniremote devices and a form for each
 * action's parameters, with a preview of the whole action. Opened with [current], it edits that action's parameters.
 *
 * Picking never runs anything: [onPick] only returns the command (and, for a written request, its text). Omniremote
 * devices are read off the main thread from the provider's cache, only once its category or an action of it is open.
 */
@Composable
internal fun ActionPickerDialog(current: PhoneCommand?, onDismiss: () -> Unit, onPick: (PhoneCommand, String?) -> Unit) {
  val context = LocalContext.current
  val engine = remember(context) { com.example.phone.AndroidShortcutEngine.of(context) }
  val shortcuts by engine.state.collectAsStateWithLifecycle()
  val parser = remember(engine) { engine.parser() }
  val initial = remember(current) { current?.let(TeachableActions::match) }
  var action by remember { mutableStateOf(initial?.first?.takeIf { !it.fixed }) }
  var values by remember { mutableStateOf(initial?.second.orEmpty()) }
  var writing by remember { mutableStateOf(false) }
  var written by remember { mutableStateOf("") }
  var query by rememberSaveable { mutableStateOf("") }
  var expanded by rememberSaveable { mutableStateOf(initial?.first?.category?.let { setOf(it.name) } ?: emptySet()) }
  var openDevice by remember { mutableStateOf(initial?.second?.get("device")) }
  val needs = rememberMissingNeeds()
  val wantsDevices = action?.control != null || TeachableActions.Category.OMNIREMOTE.name in expanded ||
    (query.isNotBlank() && TeachableActions.search(query).any { it.control != null })
  val devices = rememberOmniremoteDevices(wantsDevices)

  fun choose(picked: TeachableActions.Action, start: Map<String, String> = emptyMap()) {
    val seeded = if (picked == initial?.first) initial.second + start else start
    if (picked.params.all { it.kind == TeachableActions.Kind.DEVICE && it.key in seeded }) (picked.build(seeded) as? TeachableActions.Built.Ok)?.let { onPick(it.command, null); return }
    action = picked
    values = seeded
  }

  val writtenTarget = remember(written, writing, shortcuts) {
    if (!writing || written.isBlank()) null else when (val result = PhraseTeaching.resolveTarget(written, parser)) {
      is PhraseTeaching.Target.Valid -> result.copy(summary = engine.summary(result.command))
      else -> result
    }
  }
  val chosen = action
  val built = chosen?.build(values)

  CarbonDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("action_picker"),
    title = { Text(when { writing -> "Escribir un pedido"; chosen != null -> chosen.label; else -> "Elegir acción" }) },
    text = {
      Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
          writing -> WrittenRequest(written, { written = it }, writtenTarget)
          chosen != null -> ActionForm(chosen, values, { values = it }, built, devices, needs)
          else -> {
            CarbonTextField(query, { query = it }, label = { Text("Buscar acción") }, singleLine = true,
              modifier = Modifier.fillMaxWidth().testTag("action_picker_search"))
            if (query.isNotBlank()) {
              val found = TeachableActions.search(query)
              if (found.isEmpty()) SettingsDescription("Ninguna acción coincide. Probá con otra palabra o escribí el pedido.")
              found.take(40).forEach { item ->
                ActionRow(item, current, needs, showCategory = true) { choose(item) }
              }
            } else TeachableActions.categories.forEach { (category, items) ->
              val open = category.name in expanded
              CategoryHeader(category, items.size.takeIf { category != TeachableActions.Category.OMNIREMOTE }, open) {
                expanded = if (open) expanded - category.name else expanded + category.name
              }
              if (!open) return@forEach
              if (category == TeachableActions.Category.OMNIREMOTE) DeviceBrowser(devices, openDevice, current,
                onDevice = { openDevice = it.takeIf { id -> id != openDevice } },
                onAction = { item, device -> choose(item, mapOf("device" to device)) })
              else items.forEach { item -> ActionRow(item, current, needs) { choose(item) } }
            }
            HorizontalDivider()
            Text("Escribir un pedido (avanzado)", style = MaterialTheme.typography.bodyLarge,
              modifier = Modifier.fillMaxWidth().clickable { written = ""; writing = true }.padding(vertical = 10.dp))
          }
        }
      }
    },
    confirmButton = {
      when {
        writing -> TextButton(enabled = writtenTarget is PhraseTeaching.Target.Valid,
          onClick = { (writtenTarget as? PhraseTeaching.Target.Valid)?.let { onPick(it.command, written.trim()) } }) { Text("Listo") }
        chosen != null -> TextButton(enabled = built is TeachableActions.Built.Ok,
          onClick = { (built as? TeachableActions.Built.Ok)?.let { onPick(it.command, null) } },
          modifier = Modifier.testTag("action_picker_done")) { Text("Listo") }
      }
    },
    dismissButton = {
      if (writing || chosen != null) TextButton(onClick = { writing = false; action = null }) { Text("Volver") }
      else TextButton(onClick = onDismiss) { Text("Cancelar") }
    },
  )
}

@Composable
private fun CategoryHeader(category: TeachableActions.Category, count: Int?, open: Boolean, onToggle: () -> Unit) {
  Text(
    (if (open) "▾ " else "▸ ") + category.label + (count?.let { " ($it)" } ?: ""),
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = if (open) "Cerrar" else "Abrir", onClick = onToggle)
      .padding(top = 14.dp).testTag("action_category_${category.name.lowercase()}"),
  )
}

@Composable
private fun ActionRow(item: TeachableActions.Action, current: PhoneCommand?, needs: Set<TeachableActions.Needs>,
  showCategory: Boolean = false, onClick: () -> Unit) {
  val selected = current != null && item.values(current) != null
  Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp).testTag("action_${item.id}")) {
    Text((if (selected) "✓ " else "") + item.label, style = MaterialTheme.typography.bodyLarge)
    val detail = listOfNotNull(
      item.category.label.takeIf { showCategory },
      item.needs.takeIf { it in needs }?.let { "Falta ${it.label}" },
    )
    if (detail.isNotEmpty()) Text(detail.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Omniremote: the registered devices, and for the one opened, the controls it announced. */
@Composable
private fun DeviceBrowser(state: OmniremoteDeviceDirectory.State?, open: String?, current: PhoneCommand?,
  onDevice: (String) -> Unit, onAction: (TeachableActions.Action, String) -> Unit) {
  when (state) {
    null -> SettingsDescription("Buscando dispositivos en OmniRemote…")
    is OmniremoteDeviceDirectory.State.Unavailable -> SettingsDescription("OmniRemote no está disponible: ${state.reason}")
    is OmniremoteDeviceDirectory.State.Ready -> {
      if (state.devices.isEmpty()) SettingsDescription("No hay dispositivos registrados en OmniRemote.")
      state.devices.forEach { device ->
        val isOpen = device.id == open
        Column(Modifier.fillMaxWidth().clickable { onDevice(device.id) }.padding(vertical = 8.dp).testTag("action_device_${device.id}")) {
          Text((if (isOpen) "▾ " else "▸ ") + device.name, style = MaterialTheme.typography.bodyLarge)
          Text(listOf(device.kind, "${TeachableActions.forDevice(device).size} controles").joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (isOpen) {
          val controls = TeachableActions.forDevice(device)
          if (controls.isEmpty()) SettingsDescription("Este dispositivo no anuncia controles que Insto pueda usar.")
          controls.forEach { item ->
            ActionRow(item, current?.takeIf { TeachableActions.deviceOf(it) == device.id }, emptySet()) { onAction(item, device.id) }
          }
        }
      }
    }
  }
}

/** The parameters of [action], each with the input its kind needs, and the preview of the whole action. */
@Composable
private fun ActionForm(
  action: TeachableActions.Action,
  values: Map<String, String>,
  onValues: (Map<String, String>) -> Unit,
  built: TeachableActions.Built?,
  devices: OmniremoteDeviceDirectory.State?,
  needs: Set<TeachableActions.Needs>,
) {
  val names = (devices as? OmniremoteDeviceDirectory.State.Ready)?.devices?.associate { it.id to it.name }.orEmpty()
  action.params.forEach { param ->
    val value = values[param.key].orEmpty()
    fun set(next: String) = onValues(values + (param.key to next))
    when (param.kind) {
      TeachableActions.Kind.CHOICE -> ChoiceInput(param, value, ::set)
      TeachableActions.Kind.APP -> {
        if (value.isNotEmpty()) Text("App: ${value.substringBefore('\n')}", style = MaterialTheme.typography.bodyLarge)
        AppChooser { label, pkg -> set("$label\n$pkg") }
      }
      TeachableActions.Kind.ROUTINE -> RoutineChooser(value, ::set) { set(it) }
      TeachableActions.Kind.SCENE -> SceneChooser(value, ::set)
      TeachableActions.Kind.SHORTCUT -> ShortcutChooser(value, ::set)
      TeachableActions.Kind.DEVICE -> DeviceChooser(action, value, devices, ::set)
      else -> {
        val numeric = param.kind == TeachableActions.Kind.NUMBER
        CarbonTextField(value, ::set, label = { Text(param.label) },
          placeholder = { Text(if (param.kind == TeachableActions.Kind.TIME) "07:30" else param.example) },
          singleLine = true,
          keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number)
            else if (param.kind == TeachableActions.Kind.URL) KeyboardOptions(keyboardType = KeyboardType.Uri) else KeyboardOptions.Default,
          modifier = Modifier.fillMaxWidth().testTag("action_param_${param.key}"))
      }
    }
  }
  HorizontalDivider()
  when (built) {
    is TeachableActions.Built.Ok -> {
      Text("Va a hacer: " + TeachableActions.describe(built.command) { names[it] }, style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.testTag("action_picker_preview"))
      TeachableActions.deviceProblem(built.command, (devices as? OmniremoteDeviceDirectory.State.Ready)?.devices)
        ?.takeIf { devices != null }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
    is TeachableActions.Built.Invalid -> if (values.values.any(String::isNotBlank))
      Text(built.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
      else SettingsDescription("Completá los datos para ver la acción completa.")
    null -> Unit
  }
  action.note?.let { SettingsDescription(it) }
  if (action.needs in needs) SettingsDescription("Falta ${action.needs.label}. La podés guardar igual: al usarla, Insto te avisa qué activar.")
  SettingsDescription("Elegirla no la ejecuta: se usa solo cuando digas la frase.")
}

@Composable
private fun ChoiceInput(param: TeachableActions.Param, value: String, onValue: (String) -> Unit) {
  Text(param.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
  val options = (if (param.required) emptyList() else listOf(TeachableActions.Choice("", "Sin especificar"))) + param.choices
  if (options.size <= 3) {
    CarbonSegmented(options, options.firstOrNull { it.value == value } ?: options.first(), { onValue(it.value) }, { it.label },
      tag = { "action_choice_${param.key}_${it.value.ifEmpty { "none" }}" })
    // A required choice shows its first option selected: it is chosen until another one is.
    if (param.required && value.isEmpty()) LaunchedEffect(param.key) { onValue(options.first().value) }
  } else options.forEach { option ->
    Text((if (option.value == value) "✓ " else "") + option.label, style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.fillMaxWidth().clickable { onValue(option.value) }.padding(vertical = 8.dp)
        .testTag("action_choice_${param.key}_${option.value.ifEmpty { "none" }}"))
  }
}

@Composable
private fun DeviceChooser(action: TeachableActions.Action, value: String, state: OmniremoteDeviceDirectory.State?, onValue: (String) -> Unit) {
  val ready = state as? OmniremoteDeviceDirectory.State.Ready
  val compatible = ready?.devices?.filter { action in TeachableActions.forDevice(it) }
  val current = ready?.devices?.firstOrNull { it.id == value }
  Text("Dispositivo", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
  when {
    state == null -> SettingsDescription("Buscando dispositivos en OmniRemote…")
    state is OmniremoteDeviceDirectory.State.Unavailable -> SettingsDescription(
      "OmniRemote no está disponible: ${state.reason}" + if (value.isNotEmpty()) " Se conserva el dispositivo elegido." else "")
    compatible.isNullOrEmpty() -> SettingsDescription("Ningún dispositivo registrado anuncia este control.")
    else -> compatible.forEach { device ->
      Text((if (device.id == value) "✓ " else "") + device.name + " · " + device.kind, style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable { onValue(device.id) }.padding(vertical = 8.dp))
    }
  }
  if (value.isNotEmpty() && current == null && ready != null)
    Text("El dispositivo guardado ya no está en OmniRemote. Elegí otro.", color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium)
  current?.aliases?.takeIf { it.isNotEmpty() }?.let { SettingsDescription("También le decís: ${it.joinToString()}") }
}

@Composable
private fun SceneChooser(value: String, onValue: (String) -> Unit) {
  val context = LocalContext.current
  var scenes by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(Unit) {
    scenes = withContext(Dispatchers.IO) { runCatching { com.example.phone.SceneStore(context).read().map { it.name } }.getOrDefault(emptyList()) }
  }
  scenes?.forEach { name ->
    val same = com.example.phone.PhoneCommandParser.normalize(name) == com.example.phone.PhoneCommandParser.normalize(value)
    Text((if (same) "✓ " else "") + name, style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.fillMaxWidth().clickable { onValue(name) }.padding(vertical = 8.dp))
  }
  if (scenes?.isEmpty() == true) SettingsDescription("Todavía no hay escenas en Ajustes › Escenas. Podés escribir el nombre de una que vas a crear.")
  CarbonTextField(value, onValue, label = { Text("Nombre de la escena") }, singleLine = true,
    modifier = Modifier.fillMaxWidth().testTag("action_param_scene"))
}

@Composable
private fun ShortcutChooser(value: String, onValue: (String) -> Unit) {
  val context = LocalContext.current
  val engine = remember(context) { com.example.phone.AndroidShortcutEngine.of(context) }
  val catalog by engine.state.collectAsStateWithLifecycle()
  val usable = catalog.entries.filter { it.usable }
  when {
    catalog.access == com.example.phone.ShortcutAccess.CHECKING -> SettingsDescription("Buscando accesos directos…")
    catalog.access != com.example.phone.ShortcutAccess.GRANTED -> SettingsDescription(
      "Android no le da a Insto acceso a los accesos directos. Revisalo en Configuración › Accesos directos.")
    usable.isEmpty() -> SettingsDescription("No hay accesos directos habilitados.")
    else -> usable.sortedBy { it.localLabel.lowercase() }.take(80).forEach { shortcut ->
      Text((if (shortcut.key.token == value) "✓ " else "") + shortcut.localLabel, style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable { onValue(shortcut.key.token) }.padding(vertical = 8.dp))
    }
  }
}

@Composable
internal fun WrittenRequest(value: String, onValue: (String) -> Unit, resolved: PhraseTeaching.Target?) {
  CarbonTextField(value, onValue, label = { Text("Pedido") }, placeholder = { Text("prendé la linterna") },
    singleLine = true, modifier = Modifier.fillMaxWidth())
  when (resolved) {
    null -> SettingsDescription("Escribilo como se lo pedirías a Insto.")
    is PhraseTeaching.Target.Invalid -> Text(resolved.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    is PhraseTeaching.Target.Valid -> SettingsDescription("Va a hacer: ${resolved.summary}")
  }
}

@Composable
private fun AppChooser(onPick: (String, String) -> Unit) {
  val context = LocalContext.current
  var apps by remember { mutableStateOf<List<com.example.phone.AppOption>?>(null) }
  var query by remember { mutableStateOf("") }
  LaunchedEffect(Unit) {
    apps = withContext(Dispatchers.IO) {
      runCatching { com.example.phone.launcherApps(context).filter { it.packageName != context.packageName }.sortedBy { it.label.lowercase() } }
        .getOrDefault(emptyList())
    }
  }
  CarbonTextField(query, { query = it }, label = { Text("Buscar app") }, singleLine = true, modifier = Modifier.fillMaxWidth())
  val list = apps
  when {
    list == null -> SettingsDescription("Cargando apps…")
    list.isEmpty() -> SettingsDescription("No encontré apps para abrir.")
    else -> {
      val needle = com.example.phone.PhoneCommandParser.normalize(query)
      val visible = list.filter { needle.isEmpty() || needle in com.example.phone.PhoneCommandParser.normalize(it.label) }
      if (visible.isEmpty()) SettingsDescription("Ninguna app coincide.")
      for (app in visible.take(80)) {
        Text(app.label, style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.fillMaxWidth().clickable { onPick(app.label, app.packageName) }.padding(vertical = 10.dp))
      }
    }
  }
}

@Composable
private fun RoutineChooser(value: String, onValue: (String) -> Unit, onPick: (String) -> Unit) {
  val context = LocalContext.current
  var routines by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(Unit) {
    routines = withContext(Dispatchers.IO) {
      runCatching {
        com.example.phone.ConfiguredRoutineStore(java.io.File(context.noBackupFilesDir, "configured-routines.json")).read().map { it.name }
      }.getOrDefault(emptyList())
    }
  }
  val list = routines
  when {
    list == null -> SettingsDescription("Cargando rutinas…")
    list.isEmpty() -> {
      SettingsDescription("Todavía no hay rutinas configuradas. Podés importarlas pidiéndole a Insto «importá rutinas», o escribir el nombre de una que vas a importar.")
      CarbonTextField(value, onValue, label = { Text("Nombre de la rutina") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    else -> for (name in list) {
      Text((if (com.example.phone.PhoneCommandParser.normalize(name) == com.example.phone.PhoneCommandParser.normalize(value)) "✓ " else "") + name,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable { onPick(name) }.padding(vertical = 10.dp))
    }
  }
}

/**
 * The registered Omniremote devices, read once off the main thread when [active] (the provider's cache answers a
 * repeated read). Null while reading or when not [active].
 */
@Composable
internal fun rememberOmniremoteDevices(active: Boolean): OmniremoteDeviceDirectory.State? {
  val context = LocalContext.current
  var state by remember { mutableStateOf<OmniremoteDeviceDirectory.State?>(null) }
  LaunchedEffect(active) {
    if (!active || state != null) return@LaunchedEffect
    state = withContext(Dispatchers.IO) { OmniremoteDeviceDirectory.of(context).read() }
  }
  return state
}

/** What this phone lacks among [TeachableActions.Needs], read once off the main thread. */
@Composable
private fun rememberMissingNeeds(): Set<TeachableActions.Needs> {
  val context = LocalContext.current
  var missing by remember { mutableStateOf(emptySet<TeachableActions.Needs>()) }
  LaunchedEffect(Unit) {
    missing = withContext(Dispatchers.IO) {
      fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
      buildSet {
        if (!com.example.phone.InstinctReadiness.granted(context, com.example.phone.InstinctReadiness.Capability.NOTIFICATION_LISTENER))
          add(TeachableActions.Needs.NOTIFICATION_ACCESS)
        if (!granted(Manifest.permission.READ_CALENDAR)) add(TeachableActions.Needs.CALENDAR)
        if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION) && !granted(Manifest.permission.ACCESS_FINE_LOCATION))
          add(TeachableActions.Needs.LOCATION)
        if (runCatching { com.example.phone.SceneStore(context).read().isEmpty() }.getOrDefault(true)) add(TeachableActions.Needs.SCENES)
        if (runCatching {
            com.example.phone.ConfiguredRoutineStore(java.io.File(context.noBackupFilesDir, "configured-routines.json")).read().isEmpty()
          }.getOrDefault(true)) add(TeachableActions.Needs.ROUTINES)
      }
    }
  }
  return missing
}
