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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.LearnedPhraseStore
import com.example.data.PhraseActions
import com.example.data.PhraseTeaching
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSection
import com.example.ui.components.SettingsSwitch
import java.io.IOException
import java.text.DateFormat
import java.util.Date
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
      } catch (_: Exception) { onMessage("No pude guardar la copia.") }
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
      } catch (error: IllegalArgumentException) {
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
    if (entries.size > 6) {
      CarbonTextField(query, { query = it }, label = { Text("Buscar") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    val needle = com.example.phone.PhoneCommandParser.normalize(query)
    val visible = entries.filter { entry ->
      needle.isEmpty() || needle in entry.phrase ||
        needle in com.example.phone.PhoneCommandParser.normalize(PhoneCommandCodec.summary(entry.command))
    }
    if (entries.isNotEmpty() && visible.isEmpty()) SettingsDescription("Ninguna frase coincide con la búsqueda.")
    for (entry in visible) {
      HorizontalDivider()
      PhraseRow(
        entry,
        template = remember(entry) { store.template(entry) },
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
private fun PhraseRow(entry: LearnedPhraseStore.Entry, template: String?, onEdit: () -> Unit, onDelete: () -> Unit) {
  Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Editar", onClick = onEdit).padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      val written = entry.display ?: entry.phrase
      if (template != null) {
        Text("«$template»", style = MaterialTheme.typography.bodyLarge)
        Text("Ejemplo: «$written» · también funciona con otros valores", style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else Text("«$written»", style = MaterialTheme.typography.bodyLarge)
      Text(PhoneCommandCodec.summary(entry.command), style = MaterialTheme.typography.bodyMedium)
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
 * Phrase and action are edited by tapping: the action comes from [PhraseActions], with installed apps and
 * configured routines to choose from. Writing a request stays available as an advanced option. The preview runs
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
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
          Text(command?.let(PhoneCommandCodec::summary) ?: "Elegir acción")
        }
        if (command != null) TextButton(onClick = { picking = true }) { Text("Cambiar acción") }
        if (onRewrite != null) {
          OutlinedButton(onClick = { onRewrite(phrase) }, modifier = Modifier.fillMaxWidth()) { Text("Reemplazar por un texto") }
          SettingsDescription("Escribís el texto que quisiste decir e Insto lo toma tal cual, sin elegir una acción.")
        }
        when (val state = check) {
          is PhraseTeaching.Phrase.Invalid -> Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
          is PhraseTeaching.Phrase.Valid -> if (state.replaces) SettingsDescription("Ya existe esa frase. Se reemplaza su acción.")
          null -> if (phrase.isNotBlank() && command != null) SettingsDescription("Revisando…")
        }
        val valid = check as? PhraseTeaching.Phrase.Valid
        val chosen = command
        val template = if (valid != null && chosen != null) remember(valid.key, chosen) {
          com.example.phone.LearnedPhraseIndex.templateOf(com.example.phone.LearnedPhraseIndex.Item(valid.key, chosen, true))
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

/** Step one lists the actions by group. Step two asks for the value an action needs. */
@Composable
internal fun ActionPickerDialog(current: PhoneCommand?, onDismiss: () -> Unit, onPick: (PhoneCommand, String?) -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val engine = remember(context) { com.example.phone.AndroidShortcutEngine.of(context) }
  val shortcuts by engine.state.collectAsStateWithLifecycle()
  val parser = remember(engine) { engine.parser() }
  var selected by remember { mutableStateOf(current?.let(PhraseActions::optionFor)?.takeIf { it.input != PhraseActions.Input.NONE }) }
  var writing by remember { mutableStateOf(false) }
  var value by remember {
    mutableStateOf(when (current) {
      is PhoneCommand.Volume -> current.percent.takeIf { current.operation == com.example.phone.VolumeOp.SET }?.toString().orEmpty()
      is PhoneCommand.Timer -> (current.seconds / 60).toString()
      is PhoneCommand.SpotifySearch -> current.query
      is PhoneCommand.YouTubeSearch -> current.query
      is PhoneCommand.Navigate -> current.destination
      is PhoneCommand.Platform -> current.argument.orEmpty()
      else -> ""
    })
  }
  val option = selected
  val title = when {
    writing -> "Escribir un pedido"
    option != null -> option.label
    else -> "Elegir acción"
  }
  val written = remember(value, writing, shortcuts) {
    if (!writing || value.isBlank()) null else when (val result = PhraseTeaching.resolveTarget(value, parser)) {
      is PhraseTeaching.Target.Valid -> result.copy(summary = engine.summary(result.command))
      else -> result
    }
  }
  val ready: Pair<PhoneCommand, String?>? = when {
    writing -> (written as? PhraseTeaching.Target.Valid)?.let { it.command to value.trim() }
    option != null && option.input != PhraseActions.Input.APP && option.input != PhraseActions.Input.ROUTINE ->
      option.build(value)?.let { it to null }
    else -> null
  }

  CarbonDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
          writing -> WrittenRequest(value, { value = it }, written)
          option == null -> {
            for ((group, options) in PhraseActions.groups) {
              Text(group, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp))
              for (item in options) {
                val chosen = current != null && item.input == PhraseActions.Input.NONE && item.build() == current
                Text(
                  (if (chosen) "✓ " else "") + item.label,
                  style = MaterialTheme.typography.bodyLarge,
                  modifier = Modifier.fillMaxWidth().clickable {
                    if (item.input == PhraseActions.Input.NONE) item.build()?.let { onPick(it, null) }
                    else { value = ""; selected = item }
                  }.padding(vertical = 10.dp),
                )
              }
            }
            HorizontalDivider()
            Text("Escribir un pedido (avanzado)", style = MaterialTheme.typography.bodyLarge,
              modifier = Modifier.fillMaxWidth().clickable { value = ""; writing = true }.padding(vertical = 10.dp))
          }
          option.input == PhraseActions.Input.APP -> AppChooser { label, pkg -> onPick(PhraseActions.openApp(label, pkg), null) }
          option.input == PhraseActions.Input.ROUTINE -> RoutineChooser(value, { value = it }) { name ->
            option.build(name)?.let { onPick(it, null) }
          }
          else -> {
            val numeric = option.input == PhraseActions.Input.PERCENT || option.input == PhraseActions.Input.MINUTES ||
              option.input == PhraseActions.Input.SECONDS
            CarbonTextField(
              value, { value = it },
              label = { Text(when (option.input) {
                PhraseActions.Input.PERCENT -> "Porcentaje (0 a 100)"
                PhraseActions.Input.MINUTES -> "Minutos"
                PhraseActions.Input.PLACE -> "Lugar o dirección"
                PhraseActions.Input.SECONDS -> "Segundos"
                PhraseActions.Input.SCENE -> "Nombre de la escena (como en Ajustes › Escenas)"
                PhraseActions.Input.CONTACT -> "Contacto (como lo decís, por ejemplo Laura)"
                else -> "Qué buscar"
              }) },
              singleLine = true,
              keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
              modifier = Modifier.fillMaxWidth(),
            )
            ready?.let { SettingsDescription("Va a hacer: ${PhoneCommandCodec.summary(it.first)}") }
          }
        }
      }
    },
    confirmButton = {
      val needsConfirm = writing || option != null && option.input !in setOf(PhraseActions.Input.APP, PhraseActions.Input.ROUTINE)
      if (needsConfirm) TextButton(enabled = ready != null, onClick = { ready?.let { onPick(it.first, it.second) } }) { Text("Listo") }
    },
    dismissButton = {
      if (writing || option != null) TextButton(onClick = { writing = false; selected = null }) { Text("Volver") }
      else TextButton(onClick = onDismiss) { Text("Cancelar") }
    },
  )
}

@Composable
private fun WrittenRequest(value: String, onValue: (String) -> Unit, resolved: PhraseTeaching.Target?) {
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
      TextButton(enabled = value.isNotBlank(), onClick = { onPick(value) }) { Text("Usar este nombre") }
    }
    else -> for (name in list) {
      Text((if (com.example.phone.PhoneCommandParser.normalize(name) == com.example.phone.PhoneCommandParser.normalize(value)) "✓ " else "") + name,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable { onPick(name) }.padding(vertical = 10.dp))
    }
  }
}
