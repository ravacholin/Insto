package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.PhraseRewriteStore
import com.example.data.PhraseRewrites
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSection
import com.example.ui.theme.Button
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A replacement being written: [original] is the phrase of the rule being edited; [missed] the «Lo que no entendí» entry. */
internal data class RewriteEditor(
  val from: String = "",
  val to: String = "",
  val original: String? = null,
  val missed: String? = null,
)

/**
 * «Reemplazar por un texto»: what the person says and the text Insto takes instead, written by hand. Nothing is looked
 * up: the text is routed as it is, as if the person had said it. Saving a taught «Lo que no entendí» takes it off the list.
 */
@Composable
internal fun PhraseRewriteDialog(editor: RewriteEditor, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember(context) { PhraseRewriteStore(context) }
  val revision by PhraseRewriteStore.updates.collectAsStateWithLifecycle()
  val rules = remember(revision) { store.read() }
  var from by rememberSaveable { mutableStateOf(editor.from) }
  var to by rememberSaveable { mutableStateOf(editor.to) }
  var saving by remember { mutableStateOf(false) }
  val check = remember(from, to, rules) {
    if (from.isBlank() || to.isBlank()) null
    else PhraseRewrites.check(from, to, rules, editor.original, System.currentTimeMillis())
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (editor.original == null) "Reemplazar por un texto" else "Editar reemplazo") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(from, { from = it.take(PhraseRewrites.MAX_LENGTH) }, label = { Text("Cuando diga") },
          singleLine = true, modifier = Modifier.fillMaxWidth().testTag("rewrite_from"))
        OutlinedTextField(to, { to = it.take(PhraseRewrites.MAX_LENGTH) }, label = { Text("Entender") },
          placeholder = { Text("prendé la linterna") }, modifier = Modifier.fillMaxWidth().testTag("rewrite_to"))
        when (check) {
          null -> SettingsDescription("Insto toma el texto tal cual, como si lo hubieras dicho vos, y lo resuelve como cualquier pedido.")
          is PhraseRewrites.Check.Invalid -> Text(check.message, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium)
          is PhraseRewrites.Check.Valid -> SettingsDescription(
            (if (check.replaces) "Ya había un reemplazo para esa frase: se cambia. " else "") +
              "Cuando digas «${check.rule.from}», Insto va a entender «${check.rule.to}».")
        }
      }
    },
    confirmButton = {
      val valid = check as? PhraseRewrites.Check.Valid
      TextButton(enabled = valid != null && !saving, onClick = {
        val rule = valid?.rule ?: return@TextButton
        saving = true
        scope.launch {
          val saved = withContext(Dispatchers.IO) {
            runCatching {
              store.save(rule, editor.original).also { ok ->
                if (ok) editor.missed?.let { canonical ->
                  com.example.phone.MissedRequestStore.of(context).update { com.example.phone.MissedRequests.remove(it, canonical) }
                }
              }
            }.getOrDefault(false)
          }
          saving = false
          if (saved) {
            onMessage("Cuando digas «${rule.from}», Insto va a entender «${rule.to}».")
            onDismiss()
          } else onMessage("No pude guardar el reemplazo.")
        }
      }, modifier = Modifier.testTag("rewrite_save")) { Text("Guardar") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

/** Frases aprendidas › Reemplazos: the replacements saved, to add, edit or delete. */
@Composable
internal fun PhraseRewritesSection(onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember(context) { PhraseRewriteStore(context) }
  val revision by PhraseRewriteStore.updates.collectAsStateWithLifecycle()
  val rules = remember(revision) { store.read() }
  var editing by remember { mutableStateOf<RewriteEditor?>(null) }
  SettingsSection("Reemplazos") {
    SettingsDescription("Cuando decís una frase, Insto la cambia por el texto que escribiste y lo resuelve como si lo hubieras " +
      "dicho. Solo la frase completa; sin buscar acciones.")
    Button(onClick = { editing = RewriteEditor() }, modifier = Modifier.testTag("rewrite_add")) { Text("Agregar reemplazo") }
    if (rules.isEmpty()) SettingsDescription("Todavía no hay reemplazos. También se crean desde «Lo que no entendí».")
    rules.forEach { rule ->
      HorizontalDivider()
      Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Editar") {
        editing = RewriteEditor(rule.from, rule.to, original = rule.from)
      }.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("«${rule.from}»", style = MaterialTheme.typography.bodyLarge)
          Text("→ «${rule.to}»", style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = {
          scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { store.remove(rule.from) }.getOrDefault(false) }
            onMessage(if (ok) "Borré el reemplazo de «${rule.from}»." else "No pude borrar el reemplazo.")
          }
        }) { Text("Borrar", color = MaterialTheme.colorScheme.error) }
      }
    }
  }
  editing?.let { editor -> PhraseRewriteDialog(editor, onDismiss = { editing = null }, onMessage = onMessage) }
}
