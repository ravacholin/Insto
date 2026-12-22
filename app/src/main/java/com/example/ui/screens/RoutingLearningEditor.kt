package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.RoutingLearningCoordinator
import com.example.phone.LearningTarget
import com.example.phone.PhoneCommand
import com.example.runCatchingCancellable
import com.example.ui.components.CarbonSegmented
import com.example.ui.components.CarbonTextField
import com.example.ui.components.SettingsDescription
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A request to teach (1.85.0, docs/APRENDIZAJE.md): its [text] and canonical form, what Insto did with it and where it
 * went, when known. [review]: opened from «Corregir interpretación», so cancelling keeps it in «Aprendizaje».
 */
data class LearningRequest(
  val text: String,
  val canonical: String,
  val interpretation: String? = null,
  val target: LearningTarget? = null,
  val review: Boolean = false,
  /** Editing a rule already learned: [target] is where it goes now, and is preselected. */
  val editing: Boolean = false,
)

/**
 * The unified learning editor (1.85.0): what Insto should have done with a request — resolve it on the phone with an
 * action it already knows, send it to ChatGPT, or delegate it to the agent — for these words only or for a compatible
 * structure, with a preview of the rule and of what it replaces before anything is saved. Saving never runs or sends
 * the request: [RoutingLearningCoordinator] only writes the rule.
 */
@Composable
internal fun RoutingLearningEditor(
  request: LearningRequest,
  coordinator: RoutingLearningCoordinator,
  agent: String,
  onDismiss: () -> Unit,
  onSaved: (String) -> Unit,
  /** «Reformular»: the request becomes another text, in the existing rewrite editor. */
  onRewrite: (String) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var text by rememberSaveable { mutableStateOf(request.text) }
  var target by rememberSaveable {
    mutableStateOf(when {
      request.editing && request.target != null -> request.target
      request.target == LearningTarget.INSTO -> LearningTarget.CHATGPT
      else -> LearningTarget.INSTO
    })
  }
  var structure by rememberSaveable { mutableStateOf(false) }
  var command by remember { mutableStateOf<PhoneCommand?>(null) }
  var actionText by remember { mutableStateOf<String?>(null) }
  var picking by remember { mutableStateOf(false) }
  var preview by remember { mutableStateOf<RoutingLearningCoordinator.Preview?>(null) }
  var canGeneralize by remember { mutableStateOf(false) }
  var saving by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun draft(scope: RoutingLearningCoordinator.Scope = if (structure) RoutingLearningCoordinator.Scope.STRUCTURE
    else RoutingLearningCoordinator.Scope.EXACT) = RoutingLearningCoordinator.Draft(text, target, command.takeIf { target == LearningTarget.INSTO },
      scope, actionText)

  LaunchedEffect(text, target, command, structure) {
    preview = null
    error = null
    delay(200)
    val (now, general) = withContext(Dispatchers.IO) {
      runCatchingCancellable { coordinator.preview(draft()) }.getOrElse { RoutingLearningCoordinator.Preview.Invalid("No pude revisar la regla.") } to
        runCatchingCancellable { coordinator.preview(draft(RoutingLearningCoordinator.Scope.STRUCTURE)) is RoutingLearningCoordinator.Preview.Ready }
          .getOrDefault(false)
    }
    canGeneralize = general
    if (!general && structure) structure = false else preview = now
  }

  if (picking) {
    ActionPickerDialog(current = command, onDismiss = { picking = false },
      onPick = { picked, written -> command = picked; actionText = written; picking = false })
    return
  }

  CarbonDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("learning_editor"),
    title = { Text("Enseñar a Insto") },
    text = {
      Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CarbonTextField(text, { text = it.take(300) }, label = { Text("Pedido") }, singleLine = false,
          modifier = Modifier.fillMaxWidth().testTag("learning_text"))
        request.interpretation?.let { SettingsDescription("Insto lo entendió como: $it.") }
        Text("¿Quién tenía que resolverlo?", style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
        CarbonSegmented(LearningTarget.entries, target, { target = it }, { it.label(agent) },
          tag = { "learning_target_${it.name.lowercase()}" })
        if (target == LearningTarget.INSTO) {
          val devices = rememberOmniremoteDevices(command?.let(com.example.phone.TeachableActions::deviceOf) != null)
          OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().testTag("learning_action")) {
            Text(command?.let { describe(it, devices) } ?: "Elegir acción")
          }
          command?.let { deviceProblem(it, devices) }?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
          }
          TextButton(onClick = { onRewrite(text) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reformular el pedido") }
        }
        if (canGeneralize) {
          Text("Alcance", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
          CarbonSegmented(listOf(false, true), structure, { structure = it },
            { if (it) "Pedidos parecidos" else "Solo esta frase" }, tag = { if (it) "learning_scope_structure" else "learning_scope_exact" })
        }
        HorizontalDivider()
        when (val shown = preview) {
          null -> SettingsDescription("Revisando…")
          is RoutingLearningCoordinator.Preview.Invalid -> Text(shown.message, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("learning_invalid"))
          is RoutingLearningCoordinator.Preview.Ready -> Column(verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.testTag("learning_preview")) {
            Text("Regla", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(shown.rule, style = MaterialTheme.typography.bodyLarge)
            shown.structure?.let { SettingsDescription("Estructura que aprende: «$it». Se guarda solo si tocás Guardar.") }
            shown.replaces.forEach { SettingsDescription("Reemplaza: $it") }
            shown.notes.forEach { SettingsDescription(it) }
          }
        }
        SettingsDescription("Guardar no ejecuta ni envía el pedido. Lo podés editar o borrar en «Lo aprendido».")
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
      }
    },
    confirmButton = {
      TextButton(enabled = preview is RoutingLearningCoordinator.Preview.Ready && !saving, onClick = {
        saving = true
        scope.launch {
          val outcome = withContext(Dispatchers.IO) {
            runCatchingCancellable { coordinator.save(draft()) }.getOrElse { RoutingLearningCoordinator.Outcome.Failed("No pude guardar la corrección.") }
          }
          saving = false
          when (outcome) {
            is RoutingLearningCoordinator.Outcome.Saved -> onSaved(outcome.message)
            is RoutingLearningCoordinator.Outcome.Failed -> error = outcome.message
          }
        }
      }, modifier = Modifier.testTag("learning_save")) { Text("Guardar") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

/**
 * «Lo aprendido» (1.85.0): every learned rule in one list, by kind — actions inside Insto, external destinations,
 * rewrites and generalized structures — with search, edit (the learning editor, or the rewrite editor) and delete one by
 * one. The stores stay the ones each kind already had; this only reads and revokes through the coordinator.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LearnedRulesSection(
  coordinator: RoutingLearningCoordinator,
  agent: String,
  revision: Int,
  onEdit: (RoutingLearningCoordinator.Rule) -> Unit,
  onMessage: (String) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var rules by remember { mutableStateOf<List<RoutingLearningCoordinator.Rule>?>(null) }
  var refresh by remember { mutableStateOf(0) }
  var query by rememberSaveable { mutableStateOf("") }
  LaunchedEffect(revision, refresh) {
    // Corrections and destinations; taught phrases, patterns and rewrites keep their own lists on this screen.
    rules = withContext(Dispatchers.IO) {
      runCatchingCancellable { coordinator.rules() }.getOrDefault(emptyList()).filter { it.correction || it.target != LearningTarget.INSTO }
    }
  }
  com.example.ui.components.SettingsSection("Lo aprendido") {
    val all = rules
    if (all == null) { SettingsDescription("Cargando…"); return@SettingsSection }
    SettingsDescription("Tus correcciones y a dónde van los pedidos. Las frases enseñadas, los patrones y las " +
      "reformulaciones siguen en sus listas de esta pantalla.")
    if (all.isEmpty()) { SettingsDescription("Todavía no corregiste nada. Enseñá un pedido desde «Aprendizaje»."); return@SettingsSection }
    if (all.size > 6) CarbonTextField(query, { query = it }, label = { Text("Buscar") }, singleLine = true,
      modifier = Modifier.fillMaxWidth().testTag("learned_rules_search"))
    val needle = com.example.phone.PhoneCommandParser.normalize(query)
    val shown = all.filter {
      needle.isEmpty() || needle in com.example.phone.PhoneCommandParser.normalize(it.text + " " + it.detail + " " + it.kind.label)
    }
    if (shown.isEmpty()) SettingsDescription("Nada coincide con la búsqueda.")
    val devices = rememberOmniremoteDevices(all.any { rule -> rule.command?.let(com.example.phone.TeachableActions::deviceOf) != null })
    Column(Modifier.testTag("learned_rules"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      RoutingLearningCoordinator.Kind.entries.forEach { kind ->
        val group = shown.filter { it.kind == kind }
        if (group.isEmpty()) return@forEach
        Text(kind.label.uppercase(), style = com.example.ui.theme.InstoCarbon.kicker(),
          color = MaterialTheme.colorScheme.onSurfaceVariant)
        group.forEach { rule ->
          HorizontalDivider()
          Text("«${rule.text}»", style = MaterialTheme.typography.bodyLarge)
          val origin = when {
            rule.correction -> "corrección tuya"
            rule.manual -> "la enseñaste vos"
            else -> "aprendida al usar Insto"
          }
          val what = if (rule.target == LearningTarget.INSTO) "Insto: ${rule.command?.let { describe(it, devices) } ?: rule.detail}"
            else "Va a ${rule.target.label(agent)}"
          SettingsDescription("$what · $origin")
          rule.command?.let { deviceProblem(it, devices) }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
          }
          androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Generalized structures are switched off or deleted, never rewritten as text (as before).
            if (!rule.key.startsWith("frame:") && !rule.key.startsWith("pattern:")) TextButton(onClick = { onEdit(rule) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Editar") }
            TextButton(onClick = {
              scope.launch {
                val done = withContext(Dispatchers.IO) { coordinator.revoke(rule) }
                onMessage(if (done) "Borré «${rule.text}»." else "No pude borrar la regla.")
                refresh++
              }
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("learned_rule_delete")) {
              Text("Borrar", color = MaterialTheme.colorScheme.error)
            }
          }
        }
      }
    }
  }
}
