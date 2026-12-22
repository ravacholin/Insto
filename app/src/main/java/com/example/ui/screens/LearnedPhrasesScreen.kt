package com.example.ui.screens

import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.CarbonDialog
import com.example.ui.components.CarbonTextField
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import com.example.ui.theme.Button
import com.example.ui.theme.TextButton
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.Switch
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.LearnedPhraseStore
import com.example.data.PhraseTeaching
import com.example.phone.PhoneCommand
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSection
import com.example.ui.components.SettingsSwitch
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** IA → Frases aprendidas: what Insto learned, what you taught it, and how to change both. */
@Composable
fun LearnedPhrasesContent(
  store: LearnedPhraseStore,
  onMessage: (String) -> Unit,
  /**
   * «Enseñar» from Inicio's Aprender (1.63.0) or «Corregir interpretación» (1.85.0): the learning editor opens with
   * this request, what Insto did with it and where it went.
   */
  teach: LearningRequest? = null,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val settings by store.uiSettings.collectAsStateWithLifecycle(initialValue = null)
  var editing by remember { mutableStateOf<PhraseEditor?>(null) }
  // 1.85.0 (docs/APRENDIZAJE.md): the unified editor — Insto, ChatGPT or the agent — over the existing stores.
  var learning by remember { mutableStateOf(teach) }
  var learnedRevision by remember { mutableStateOf(0) }
  val agent = remember(context) { com.example.phone.AgentIdentity.name(context) }
  val learningCoordinator = remember(store, context) { com.example.ui.RoutingLearningAccess.coordinator(context, store) }
  var confirmDeleteAll by remember { mutableStateOf(false) }
  var rewriting by remember { mutableStateOf<RewriteEditor?>(null) }
  var query by rememberSaveable { mutableStateOf("") }

  val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      try {
        val json = store.export()
        withContext(Dispatchers.IO) {
          context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }
        onMessage("Copia guardada.")
      } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { onMessage("No pude guardar la copia.") }
    }
  }
  val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      onMessage(try {
        val text = withContext(Dispatchers.IO) {
          context.contentResolver.openInputStream(uri)!!.bufferedReader().use { reader ->
            // One character over the limit is enough for the store to reject the file.
            val out = StringBuilder()
            val chars = CharArray(8192)
            while (out.length <= 262_144) {
              val read = reader.read(chars)
              if (read < 0) break
              out.append(chars, 0, read)
            }
            out.toString()
          }
        }
        val count = store.import(text)
        if (count == 1) "Importé una frase." else "Importé $count frases."
      } catch (cancelled: CancellationException) { throw cancelled }
      catch (error: IllegalArgumentException) {
        (error.message ?: "El archivo no es válido.") + " Se conservaron tus frases."
      } catch (_: Exception) { "No pude leer el archivo. Se conservaron tus frases." })
    }
  }

  SettingsSection("Uso de frases") {
    SettingsSwitch(
      "Aprender y usar frases",
      checked = settings?.enabled == true,
      enabled = settings != null,
      description = "Guarda en este teléfono las frases que Insto aprende y las que le enseñás.",
      onCheckedChange = { enabled ->
        scope.launch {
          try { store.setEnabled(enabled) } catch (_: IOException) { onMessage("No pude cambiar el aprendizaje.") }
        }
      },
    )
    if (settings?.enabled == false) SettingsDescription("Apagado: las frases se conservan, pero no se usan ni se aprenden nuevas.")
  }

  SettingsSection("Cómo funciona") {
    HowItWorks("Aprende solo", "Cuando Insto necesita el modelo para entender un pedido simple, lo confirmás y sale bien, guarda esa frase. La próxima vez la resuelve en el teléfono, sin red.")
    HowItWorks("Le enseñás vos", "Tocá «Agregar frase», escribí lo que vas a decir y elegí la acción de la lista: linterna, volumen, una app, una rutina, un temporizador y más.")
    HowItWorks("Para editar", "Tocá cualquier frase de la lista para cambiar el texto o la acción. Las que aprendió sola también se pueden editar.")
    HowItWorks("Estructuras", "Si confirmás o usás varias veces la misma forma con valores distintos, como «tirame una alarma para las 8», «… las 9» y «… las 7:30», Insto aprende la estructura y resuelve un valor nuevo sin red. Solo para alarmas, temporizadores y volumen.")
    HowItWorks("También con la voz", "«Cuando diga luz, prendé la linterna» · «Corregí esta frase: abrí YouTube» · «Olvidá esta frase»")
    SettingsDescription("Los comandos que Insto ya reconoce tienen prioridad. Las llamadas, los mensajes, los archivos y los cambios de calendario no se asocian a frases. Cada acción pasa por los permisos y confirmaciones de siempre.")
  }

  SettingsSection("Tus frases") {
    val entries = settings?.entries.orEmpty()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Button(onClick = { editing = PhraseEditor() }, enabled = settings != null) { Text("Agregar frase") }
      if (entries.isNotEmpty()) {
        Text(
          "${entries.size} de ${LearnedPhraseStore.LIMIT}",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    if (settings != null && entries.isEmpty()) SettingsDescription("Todavía no hay frases. Agregá una o usá Insto y va a aprender las que confirmes.")
    val devices = rememberOmniremoteDevices(entries.any { com.example.phone.TeachableActions.deviceOf(it.command) != null })
    if (entries.size > 6) {
      CarbonTextField(query, { query = it }, label = { Text("Buscar") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    val needle = com.example.phone.PhoneCommandParser.normalize(query)
    val visible = entries.filter { entry ->
      needle.isEmpty() || needle in entry.phrase ||
        needle in com.example.phone.PhoneCommandParser.normalize(describe(entry.command, devices))
    }
    if (entries.isNotEmpty() && visible.isEmpty()) SettingsDescription("Ninguna frase coincide con la búsqueda.")
    for (entry in visible) {
      HorizontalDivider()
      PhraseRow(
        entry,
        template = remember(entry) { store.template(entry) },
        devices = devices,
        onEdit = { editing = PhraseEditor(entry.phrase, entry) },
        onDelete = {
          scope.launch {
            try { store.delete(entry.phrase); onMessage("Borré «${entry.phrase}».") }
            catch (_: IOException) { onMessage("No pude borrar la frase.") }
          }
        },
      )
    }
  }

  MissedRequestsSection(onTeach = { entry ->
    learning = LearningRequest(entry.text, entry.canonical, entry.interpretation, entry.target)
  }, onMessage = onMessage)
  LearnedRulesSection(learningCoordinator, agent, learnedRevision + (settings?.entries?.size ?: 0), onEdit = { rule ->
    if (rule.key.startsWith("rewrite:")) {
      val from = rule.key.removePrefix("rewrite:")
      rewriting = RewriteEditor(from = from, to = rule.detail.removePrefix("se toma como «").removeSuffix("»"), original = from)
    } else learning = LearningRequest(rule.text, com.example.phone.MissedRequests.canonical(rule.text), "${rule.target.label(agent)}: ${rule.detail}",
      rule.target, editing = true)
  }, onMessage = { onMessage(it); learnedRevision++ })
  PhraseRewritesSection(onMessage = onMessage)
  AiResolvedSection(onMessage = onMessage)

  PatternsSection(settings, store, scope, onMessage)

  SettingsSection("Copia de seguridad") {
    SettingsDescription("Las frases no se incluyen en la copia de Android. Guardalas en un archivo para pasarlas a otro teléfono. Al importar, las frases del archivo reemplazan a las iguales.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { exporter.launch("insto-frases.json") }, enabled = !settings?.entries.isNullOrEmpty()) { Text("Exportar") }
      OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "text/plain")) }, enabled = settings != null) { Text("Importar") }
    }
    if (!settings?.entries.isNullOrEmpty() || !settings?.patterns.isNullOrEmpty()) {
      TextButton(onClick = { confirmDeleteAll = true }) { Text("Borrar todas", color = MaterialTheme.colorScheme.error) }
    }
  }

  rewriting?.let { editor -> PhraseRewriteDialog(editor, onDismiss = { rewriting = null }, onMessage = onMessage) }

  learning?.let { request ->
    RoutingLearningEditor(request, learningCoordinator, agent,
      onDismiss = {
        learning = null
        // «Corregir interpretación» cancelled: kept for later, only under «Aprendizaje»'s option and privacy filter.
        if (request.review) scope.launch(Dispatchers.IO) {
          com.example.ui.RoutingLearningAccess.keepForReview(context, request.text, request.interpretation, request.target)
        }
      },
      onSaved = { message -> learning = null; learnedRevision++; onMessage(message) },
      onRewrite = { said -> learning = null; rewriting = RewriteEditor(from = said, missed = request.canonical) })
  }

  if (confirmDeleteAll) CarbonDialog(
    onDismissRequest = { confirmDeleteAll = false },
    title = { Text("¿Borrar todas las frases?") },
    text = { Text("Se borran las aprendidas, las que agregaste y las estructuras aprendidas. No se puede deshacer.") },
    confirmButton = {
      TextButton(onClick = {
        confirmDeleteAll = false
        scope.launch { try { store.clear() } catch (_: IOException) { onMessage("No pude borrar las frases.") } }
      }) { Text("Borrar todas", color = MaterialTheme.colorScheme.error) }
    },
    dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text("Cancelar") } },
  )

  editing?.let { editor ->
    PhraseEditorDialog(
      editor = editor,
      existing = settings?.entries.orEmpty().map { it.phrase },
      onDismiss = { editing = null },
      // «Enseñar» a request Insto did not understand: instead of an action, the text it stands for.
      onRewrite = if (editor.original != null) null else { said ->
        editing = null
        rewriting = RewriteEditor(from = said, missed = editor.missed)
      },
      onSave = { key, command, target, written, generalize ->
        scope.launch {
          val saved = try {
            store.teach(key, command, target, replacing = editor.original?.phrase, display = written, generalize = generalize)
          } catch (_: IOException) { false }
          if (saved) {
            editor.missed?.let { canonical ->
              withContext(Dispatchers.IO) {
                runCatching {
                  com.example.phone.MissedRequestStore.of(context).update { com.example.phone.MissedRequests.remove(it, canonical) }
                }
              }
            }
            editing = null
            onMessage(if (editor.original == null) "Frase agregada." else "Frase actualizada.")
          } else onMessage("No pude guardar la frase.")
        }
      },
    )
  }
}

/** Learned structures: shown, switched off or deleted. They are never edited as text. */
@Composable
private fun PatternsSection(
  settings: LearnedPhraseStore.Settings?,
  store: LearnedPhraseStore,
  scope: kotlinx.coroutines.CoroutineScope,
  onMessage: (String) -> Unit,
) {
  val all = settings?.patterns.orEmpty()
  val active = all.filter { it.active }
  SettingsSection("Estructuras aprendidas") {
    if (active.isEmpty()) SettingsDescription("Todavía no hay estructuras. Se aprenden con al menos ${com.example.phone.PhrasePatterns.MIN_EXAMPLES} valores distintos de la misma forma.")
    for (pattern in active) {
      HorizontalDivider()
      Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("«${pattern.template}»", style = MaterialTheme.typography.bodyLarge)
          Text(pattern.action.label, style = MaterialTheme.typography.bodyMedium)
          val uses = when (pattern.uses) { 0L -> "sin usar"; 1L -> "1 uso"; else -> "${pattern.uses} usos" }
          Text("Ejemplos: ${pattern.examples.joinToString(", ")} · $uses", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = pattern.enabled, onCheckedChange = { value ->
          scope.launch {
            try { store.setPatternEnabled(pattern.template, value) } catch (_: IOException) { onMessage("No pude cambiar la estructura.") }
          }
        })
        TextButton(onClick = {
          scope.launch {
            try { store.deletePattern(pattern.template); onMessage("Borré «${pattern.template}».") }
            catch (_: IOException) { onMessage("No pude borrar la estructura.") }
          }
        }) { Text("Borrar", color = MaterialTheme.colorScheme.error) }
      }
    }
    val learning = all.size - active.size
    if (learning > 0) SettingsDescription(if (learning == 1) "1 estructura más está reuniendo ejemplos." else "$learning estructuras más están reuniendo ejemplos.")
  }
}

private data class PhraseEditor(
  val phrase: String = "",
  val original: LearnedPhraseStore.Entry? = null,
  /** The canonical form of the «Lo que no entendí» entry being taught: it leaves the list once saved. */
  val missed: String? = null,
)

@Composable
private fun HowItWorks(title: String, body: String) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
    SettingsDescription(body)
  }
}

@Composable
private fun PhraseRow(entry: LearnedPhraseStore.Entry, template: String?, devices: com.example.phone.OmniremoteDeviceDirectory.State?,
  onEdit: () -> Unit, onDelete: () -> Unit) {
  Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Editar", onClick = onEdit).padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      val written = entry.display ?: entry.phrase
      if (template != null) {
        Text("«$template»", style = MaterialTheme.typography.bodyLarge)
        Text("Ejemplo: «$written» · también funciona con otros valores", style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else Text("«$written»", style = MaterialTheme.typography.bodyLarge)
      Text(describe(entry.command, devices), style = MaterialTheme.typography.bodyMedium)
      deviceProblem(entry.command, devices)?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
      }
      val origin = if (entry.source == LearnedPhraseStore.Source.MANUAL) "La agregaste vos" else "Aprendida sola"
      val uses = when (entry.uses) { 0L -> "sin usar"; 1L -> "1 uso"; else -> "${entry.uses} usos" }
      val date = if (entry.date > 0) " · " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(entry.date)) else ""
      Text("$origin · $uses$date", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    TextButton(onClick = onEdit) { Text("Editar") }
    TextButton(onClick = onDelete) { Text("Borrar", color = MaterialTheme.colorScheme.error) }
  }
}

/**
 * Phrase and action are edited by tapping: the action comes from [com.example.phone.TeachableActions] through
 * [ActionPickerDialog], with installed apps, routines, scenes, shortcuts and Omniremote devices to choose from. Writing a request stays available as an advanced option. The preview runs
 * the same checks as the voice order, so what you see is what Insto will do.
 */
@Composable
private fun PhraseEditorDialog(
  editor: PhraseEditor,
  existing: List<String>,
  onDismiss: () -> Unit,
  onSave: (key: String, command: PhoneCommand, target: String?, written: String, generalize: Boolean) -> Unit,
  /** «Reemplazar por un texto» with the phrase written so far; null while editing a saved phrase. */
  onRewrite: ((String) -> Unit)? = null,
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val engine = remember(context) { com.example.phone.AndroidShortcutEngine.of(context) }
  val shortcuts by engine.state.collectAsStateWithLifecycle()
  val parser = remember(engine) { engine.parser() }
  var phrase by rememberSaveable { mutableStateOf(editor.original?.display ?: editor.phrase) }
  var generalize by rememberSaveable { mutableStateOf(editor.original?.generalize ?: true) }
  var command by remember { mutableStateOf(editor.original?.command) }
  var target by remember { mutableStateOf(editor.original?.target) }
  var picking by remember { mutableStateOf(false) }
  var check by remember { mutableStateOf<PhraseTeaching.Phrase?>(null) }

  LaunchedEffect(phrase, command, shortcuts) {
    check = null
    val chosen = command ?: return@LaunchedEffect
    if (phrase.isBlank()) return@LaunchedEffect
    delay(250)
    check = PhraseTeaching.checkPhrase(phrase, chosen, existing, editor.original?.phrase, parser)
  }

  if (picking) {
    ActionPickerDialog(
      current = command,
      onDismiss = { picking = false },
      onPick = { picked, written -> command = picked; target = written; picking = false },
    )
    return
  }

  CarbonDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (editor.original == null) "Agregar frase" else "Editar frase") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CarbonTextField(phrase, { phrase = it }, label = { Text("Cuando diga") }, placeholder = { Text("luz") },
          singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Insto hace", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val devices = rememberOmniremoteDevices(command?.let(com.example.phone.TeachableActions::deviceOf) != null)
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
          Text(command?.let { describe(it, devices) } ?: "Elegir acción")
        }
        command?.let { deviceProblem(it, devices) }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        if (command != null) TextButton(onClick = { picking = true }) { Text("Cambiar acción") }
        if (onRewrite != null) {
          OutlinedButton(onClick = { onRewrite(phrase) }, modifier = Modifier.fillMaxWidth()) { Text("Reemplazar por un texto") }
          SettingsDescription("Escribís el texto que quisiste decir e Insto lo toma tal cual, sin elegir una acción.")
        }
        when (val state = check) {
          is PhraseTeaching.Phrase.Invalid -> Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
          is PhraseTeaching.Phrase.Valid -> {
            if (state.replaces) SettingsDescription("Ya existe esa frase. Se reemplaza su acción por la elegida.")
            // How Insto reads the words without the association: informative, never a refusal.
            state.notes.forEach { SettingsDescription(it) }
          }
          null -> if (phrase.isNotBlank() && command != null) SettingsDescription("Revisando…")
        }
        val valid = check as? PhraseTeaching.Phrase.Valid
        val chosen = command
        // Generalizing to other values keeps its own, stricter rule (LearnedPhraseStore.generalizable).
        val template = if (valid != null && chosen != null) remember(valid.key, chosen) {
          com.example.phone.LearnedPhraseIndex.Item(valid.key, chosen, true)
            .takeIf { LearnedPhraseStore.key(com.example.phone.InterpretationRequest(valid.key)) == valid.key }
            ?.let(com.example.phone.LearnedPhraseIndex::templateOf)
        } else null
        if (template != null) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
              Text("Usar también con otros valores", style = MaterialTheme.typography.bodyMedium)
              SettingsDescription("«${com.example.phone.LearnedPhraseIndex.describe(template, phrase)}»")
            }
            com.example.ui.theme.Switch(checked = generalize, onCheckedChange = { generalize = it })
          }
        }
      }
    },
    confirmButton = {
      val valid = check as? PhraseTeaching.Phrase.Valid
      TextButton(enabled = valid != null && command != null, onClick = { onSave(valid!!.key, command!!, target, phrase, generalize) }) { Text("Guardar") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

/** What [command] does, with the current name of its Omniremote device when [devices] was read. */
internal fun describe(command: PhoneCommand, devices: com.example.phone.OmniremoteDeviceDirectory.State?): String {
  val names = (devices as? com.example.phone.OmniremoteDeviceDirectory.State.Ready)?.devices?.associate { it.id to it.name }.orEmpty()
  return com.example.phone.TeachableActions.describe(command) { names[it] }
}

/** Why a saved Omniremote action cannot run now (device removed or control gone); null otherwise or while unknown. */
internal fun deviceProblem(command: PhoneCommand, devices: com.example.phone.OmniremoteDeviceDirectory.State?): String? = when (devices) {
  null -> null
  is com.example.phone.OmniremoteDeviceDirectory.State.Unavailable ->
    if (com.example.phone.TeachableActions.deviceOf(command) != null) "OmniRemote no está disponible: ${devices.reason}" else null
  is com.example.phone.OmniremoteDeviceDirectory.State.Ready -> com.example.phone.TeachableActions.deviceProblem(command, devices.devices)
}
