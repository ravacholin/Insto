package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.ui.theme.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.PhoneCommandParser
import com.example.phone.RingerChoice
import com.example.phone.RouteSettings
import com.example.phone.RouteText
import com.example.phone.SceneDefinition
import com.example.phone.SceneStep
import com.example.phone.SceneStore
import com.example.phone.SceneText
import com.example.phone.TravelMode
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.theme.FilterChip
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ajustes › Escenas (1.45.0): create, edit, reorder and delete scenes. Each one has a name, the aliases it also answers
 * to (like the weather's aliases) and an ordered list of steps. Saving refreshes the voice grammar and Instinct's
 * catalog ([SceneStore.save]).
 */
@Composable
internal fun ScenesSettingsSection() {
  val context = LocalContext.current.applicationContext
  val store = remember { SceneStore(context) }
  val scope = rememberCoroutineScope()
  var scenes by remember { mutableStateOf(store.read()) }
  var editing by remember { mutableStateOf<SceneDefinition?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  fun save(list: List<SceneDefinition>) {
    scenes = list
    scope.launch {
      message = withContext(Dispatchers.IO) { runCatching { store.save(list) }.exceptionOrNull()?.let { "No se pudo guardar." } }
      // «Sugerirla cuando…» (1.46.0): the places and events to watch may have changed.
      com.example.phone.ProactiveScheduler.signal(context)
    }
  }
  SettingsDescription("Decí «modo clase», «activá modo rodaje» o «modo clase por dos horas». Con duración, al terminar " +
    "vuelve solo a como estaba; «terminá modo clase» y «Deshacer» también. WhatsApp e ${com.example.phone.AgentIdentity.current} piden confirmación.")
  val current = editing
  if (current != null) {
    SceneEditor(current, onCancel = { editing = null }, onSave = { edited ->
      val list = if (scenes.any { it.id == edited.id }) scenes.map { if (it.id == edited.id) edited else it } else scenes + edited
      save(list)
      editing = null
    })
    return
  }
  scenes.forEachIndexed { index, scene ->
    HorizontalDivider()
    SettingsGroupHeader(SceneText.title(scene.name))
    if (scene.aliases.isNotEmpty()) SettingsDescription("También: " + scene.aliases.joinToString(", "))
    SettingsDescription(SceneText.steps(scene.steps))
    suggestionSummary(scene)?.let { SettingsDescription(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      TextButton(onClick = { editing = scene }) { Text("Editar") }
      if (index > 0) TextButton(onClick = { save(scenes.toMutableList().apply { add(index - 1, removeAt(index)) }) }) { Text("Subir") }
      if (index < scenes.lastIndex) TextButton(onClick = { save(scenes.toMutableList().apply { add(index + 1, removeAt(index)) }) }) { Text("Bajar") }
      TextButton(onClick = { save(scenes.filterNot { it.id == scene.id }) }) { Text("Borrar") }
    }
  }
  HorizontalDivider()
  if (scenes.size < com.example.phone.SceneCodec.MAX_SCENES)
    OutlinedButton(onClick = { editing = SceneDefinition("scene-" + java.util.UUID.randomUUID().toString().take(8), "") },
      modifier = Modifier.testTag("scene_new")) { Text("Nueva escena") }
  message?.let { SettingsDescription(it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneEditor(scene: SceneDefinition, onCancel: () -> Unit, onSave: (SceneDefinition) -> Unit) {
  val context = LocalContext.current
  var name by remember { mutableStateOf(scene.name) }
  var aliases by remember { mutableStateOf(scene.aliases.joinToString(", ")) }
  var steps by remember { mutableStateOf(scene.steps) }
  var adding by remember { mutableStateOf<String?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var places by remember { mutableStateOf(scene.suggest.places) }
  var keywords by remember { mutableStateOf(scene.suggest.keywords.joinToString(", ")) }
  var minutes by remember { mutableStateOf(scene.defaultMinutes.takeIf { it > 0 }?.toString().orEmpty()) }
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    CarbonTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth().testTag("scene_name"), singleLine = true,
      label = { Text("Nombre (por ejemplo, clase)") })
    CarbonTextField(aliases, { aliases = it.take(200) }, Modifier.fillMaxWidth(), singleLine = true,
      label = { Text("Alias, separados por coma") })
    SettingsGroupHeader("Pasos, en orden")
    if (steps.isEmpty()) SettingsDescription("Todavía no tiene pasos.")
    steps.forEachIndexed { index, step ->
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${index + 1}. ${SceneText.step(step)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (index > 0) TextButton(onClick = { steps = steps.toMutableList().apply { add(index - 1, removeAt(index)) } }) { Text("↑") }
        TextButton(onClick = { steps = steps.filterIndexed { i, _ -> i != index } }) { Text("Quitar") }
      }
    }
    if (steps.size < com.example.phone.SceneCodec.MAX_STEPS) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("No molestar", "Timbre", "Brillo", "Pausar música", "Temporizador", "Abrir app", "WhatsApp", "${com.example.phone.AgentIdentity.current}").forEach { kind ->
          FilterChip(selected = adding == kind, onClick = { adding = if (adding == kind) null else kind }, label = { Text(kind) })
        }
      }
      adding?.let { kind -> StepForm(kind, onAdd = { step ->
        if (step == null) error = "Revisá los datos del paso." else { steps = steps + step; adding = null; error = null }
      }, resolveApp = { label ->
        val wanted = PhoneCommandParser.normalize(label)
        val apps = com.example.phone.AppCatalog.of(context).await()
        apps.firstOrNull { PhoneCommandParser.normalize(it.label) == wanted }
          ?: apps.firstOrNull { PhoneCommandParser.normalize(it.label).contains(wanted) }
      }) }
    }
    // 1.46.0: optional; only proposed, never run by itself (Ajustes › Sugerencias proactivas).
    SettingsGroupHeader("Sugerirla cuando…")
    SettingsDescription("Llegás a un lugar (5 minutos ahí) o empieza un evento tuyo con ciertas palabras en el título. " +
      "Te llega un aviso con «Activar» y «Ahora no». Se enciende en Ajustes › Sugerencias proactivas.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      com.example.phone.SceneSuggestion.PLACES.forEach { place ->
        FilterChip(selected = place in places, onClick = { places = if (place in places) places - place else places + place },
          label = { Text("Llego a " + place) })
      }
    }
    CarbonTextField(keywords, { keywords = it.take(200) }, Modifier.fillMaxWidth().testTag("scene_keywords"), singleLine = true,
      label = { Text("Palabras del evento, separadas por coma (por ejemplo, clase)") })
    CarbonTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(), singleLine = true,
      label = { Text("Duración por defecto, en minutos (opcional)") })
    SettingsDescription("Si el evento tiene hora de fin, dura hasta esa hora; si no, esta duración.")
    error?.let { SettingsDescription(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = {
        val clean = name.trim()
        val duration = minutes.toIntOrNull() ?: 0
        when {
          clean.isEmpty() -> error = "Poné un nombre."
          steps.isEmpty() -> error = "Agregá al menos un paso."
          duration > MAX_DEFAULT_MINUTES -> error = "La duración puede ser de hasta $MAX_DEFAULT_MINUTES minutos."
          else -> onSave(scene.copy(name = clean, steps = steps, defaultMinutes = duration,
            suggest = com.example.phone.SceneSuggestion(places, com.example.phone.SceneSuggestion.keywords(keywords)),
            aliases = aliases.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(com.example.phone.SceneCodec.MAX_ALIASES)))
        }
      }, modifier = Modifier.testTag("scene_save")) { Text("Guardar") }
      TextButton(onClick = onCancel) { Text("Cancelar") }
    }
  }
}

/** Up to 24 hours, like a scene said with a duration. */
private const val MAX_DEFAULT_MINUTES = 24 * 60

/** «Se sugiere al llegar a casa · eventos con «clase»», or null without triggers. */
private fun suggestionSummary(scene: SceneDefinition): String? {
  val parts = listOfNotNull(
    scene.suggest.places.takeIf { it.isNotEmpty() }?.let { "al llegar a " + it.joinToString(" o ") },
    scene.suggest.keywords.takeIf { it.isNotEmpty() }?.let { "eventos con " + it.joinToString(", ") { k -> "«$k»" } })
  return if (parts.isEmpty()) null else "Se sugiere " + parts.joinToString(" · ")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepForm(kind: String, onAdd: (SceneStep?) -> Unit, resolveApp: suspend (String) -> com.example.phone.AppOption?) {
  var first by remember(kind) { mutableStateOf("") }
  var second by remember(kind) { mutableStateOf("") }
  var third by remember(kind) { mutableStateOf("") }
  var choice by remember(kind) { mutableIntStateOf(0) }
  val scope = rememberCoroutineScope()
  @Composable fun chips(options: List<String>) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    options.forEachIndexed { i, option -> FilterChip(selected = choice == i, onClick = { choice = i }, label = { Text(option) }) }
  }
  @Composable fun field(value: String, label: String, onChange: (String) -> Unit) =
    CarbonTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) })
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    when (kind) {
      "No molestar" -> chips(listOf("Con excepciones", "Sin excepciones", "Apagado"))
      "Timbre" -> chips(RingerChoice.entries.map { it.label.replaceFirstChar(Char::uppercase) })
      "Brillo" -> field(first, "Brillo en %") { first = it.filter(Char::isDigit).take(3) }
      "Temporizador" -> { field(first, "Minutos") { first = it.filter(Char::isDigit).take(4) }; field(second, "Etiqueta (opcional)") { second = it.take(60) } }
      "Abrir app" -> field(first, "Nombre de la app") { first = it.take(60) }
      "WhatsApp" -> {
        field(first, "Contacto") { first = it.take(60) }
        field(second, "Número con código de país") { second = it.take(20) }
        field(third, "Texto fijo") { third = it.take(1000) }
      }
      "${com.example.phone.AgentIdentity.current}" -> field(first, "Orden para ${com.example.phone.AgentIdentity.current}") { first = it.take(500) }
    }
    OutlinedButton(onClick = {
      if (kind == "Abrir app") scope.launch { onAdd(resolveApp(first.trim())?.let { SceneStep.OpenApp(it.label, it.packageName) }) }
      else onAdd(when (kind) {
        "No molestar" -> SceneStep.Dnd(on = choice != 2, exceptions = choice == 0)
        "Timbre" -> SceneStep.Ringer(RingerChoice.entries[choice])
        "Brillo" -> first.toIntOrNull()?.takeIf { it in 0..100 }?.let(SceneStep::Brightness)
        "Pausar música" -> SceneStep.PauseMedia
        "Temporizador" -> first.toIntOrNull()?.takeIf { it in 1..1440 }?.let { SceneStep.Timer(it * 60, second.trim()) }
        "WhatsApp" -> com.example.phone.PhoneNumbers.canonical(second)?.takeIf { first.isNotBlank() && third.isNotBlank() }
          ?.let { SceneStep.WhatsApp(first.trim(), it, third.trim()) }
        "${com.example.phone.AgentIdentity.current}" -> first.trim().takeIf { it.isNotEmpty() }?.let(SceneStep::Instinct)
        else -> null
      })
    }) { Text("Agregar paso") }
  }
}

/**
 * Ajustes › Cómo llegar (1.45.0): the Google Routes API key (without it the card offers «Abrir en Maps») and the mode
 * used when none is said.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RouteSettingsSection() {
  val context = LocalContext.current
  val settings = remember { RouteSettings(context.applicationContext) }
  val scope = rememberCoroutineScope()
  var hasKey by remember { mutableStateOf<Boolean?>(null) }
  var mode by remember { mutableStateOf(settings.mode()) }
  var key by remember { mutableStateOf("") }
  var message by remember { mutableStateOf<String?>(null) }
  androidx.compose.runtime.LaunchedEffect(Unit) { hasKey = withContext(Dispatchers.IO) { settings.key() != null } }
  SettingsDescription("«¿Cuánto tardo a casa?», «¿cuánto tardo en colectivo a lo de Juan?», «llevame a Expanish». " +
    "Con una clave de Google Routes muestra el tiempo con tránsito real; sin clave, ofrece abrir Maps.")
  SettingsGroupHeader("Modo por defecto")
  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    TravelMode.entries.forEach { option ->
      FilterChip(selected = mode == option, onClick = { mode = option; settings.saveMode(option) },
        label = { Text(RouteText.modeLabel(option)) })
    }
  }
  SettingsGroupHeader("Clave de Google Routes")
  SettingsDescription(when (hasKey) { true -> "Guardada, cifrada en el teléfono."; false -> "Sin clave."; null -> "…" })
  CarbonTextField(key, { key = it.trim().take(200) }, Modifier.fillMaxWidth().testTag("routes_key"), singleLine = true,
    label = { Text("Pegá la clave") })
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = {
      val value = key
      scope.launch {
        message = withContext(Dispatchers.IO) { runCatching { settings.saveKey(value) }.fold({ "Clave guardada." }, { "No se pudo guardar." }) }
        hasKey = withContext(Dispatchers.IO) { settings.key() != null }
        key = ""
      }
    }, enabled = key.length >= 20) { Text("Guardar") }
    if (hasKey == true) TextButton(onClick = {
      scope.launch { withContext(Dispatchers.IO) { runCatching { settings.clearKey() } }; hasKey = false; message = "Clave borrada." }
    }) { Text("Borrar") }
  }
  message?.let { SettingsDescription(it) }
}
