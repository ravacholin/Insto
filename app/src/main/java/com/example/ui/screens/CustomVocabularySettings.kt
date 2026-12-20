package com.example.ui.screens

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speech.CustomVocabularyStore
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.components.TracedTextField
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Diccionario personal» (1.44.0 «Vocabulario propio», extended): the words taught with «Recordar cómo se escribe»,
 * to add, edit, pause and delete, plus the switch of the whole dictionary. Suggestions appear apart, only after «Ver
 * sugerencias» (or paused by the recovery of a #177 file), and are sent only once checked. Shown in Ajustes →
 * Reconocimiento e interpretación and in Voz e IA → Transcripción. Read and written off the main thread.
 */
@Composable
internal fun CustomVocabularySection() {
  val context = LocalContext.current
  val store = remember { CustomVocabularyStore.of(context) }
  val scope = rememberCoroutineScope()
  val updated by CustomVocabularyStore.updates.collectAsStateWithLifecycle()
  var dictionary by remember { mutableStateOf<CustomVocabularyStore.Dictionary?>(null) }
  suspend fun reload() { dictionary = withContext(Dispatchers.IO) { runCatching { store.load() }.getOrNull() } }
  LaunchedEffect(updated) { reload() }
  // The word being edited: "" adds a new one.
  var editing by remember { mutableStateOf<String?>(null) }
  fun change(block: () -> Unit) = scope.launch {
    withContext(Dispatchers.IO) { runCatching(block) }
    reload()
  }
  SettingsGroupHeader("Diccionario personal")
  SettingsDescription("Nombres y palabras que Groq tiene que escribir bien. Van primero en la lista de vocabulario " +
    "que acompaña cada audio; solo palabras, nunca contactos ni mensajes. Los pausados no se envían.")
  val current = dictionary
  SettingsSwitch("Usar el diccionario personal", checked = current?.enabled == true, enabled = current != null,
    onCheckedChange = { enabled -> change { store.setEnabled(enabled) } })
  val own = current?.terms.orEmpty().filterNot { it.suggested }
  val suggestions = current?.terms.orEmpty().filter { it.suggested }
  @Composable fun TermRow(term: CustomVocabularyStore.Term) {
    val word = term.text
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("vocabulary_word"), verticalAlignment = Alignment.CenterVertically) {
      Checkbox(checked = term.enabled, enabled = current?.enabled == true,
        onCheckedChange = { enabled -> change { store.setTermEnabled(word, enabled) } })
      Text(word, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = if (term.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f))
      TextButton(onClick = { editing = word }) { Text("Editar") }
      TextButton(onClick = { change { store.remove(word) } }) { Text("Borrar") }
    }
  }
  if (current != null && own.isEmpty()) Text("Todavía no agregaste palabras.", style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { own.forEach { TermRow(it) } }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    OutlinedButton(onClick = { editing = "" }, modifier = Modifier.testTag("vocabulary_add")) { Text("Agregar palabra") }
    TextButton(onClick = { change { store.addSuggestions() } }) { Text("Ver sugerencias") }
  }
  if (suggestions.isNotEmpty()) {
    SettingsGroupHeader("Sugerencias")
    SettingsDescription("Opcionales: no se envían a Groq hasta que las marques. Si alguna la habías enseñado vos, " +
      "marcala o tocala en la frase escuchada para que vuelva a tus palabras.")
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { suggestions.forEach { TermRow(it) } }
  }
  editing?.let { original ->
    var value by remember(original) { mutableStateOf(original) }
    CarbonDialog(
      onDismissRequest = { editing = null },
      title = { Text(if (original.isEmpty()) "Agregar palabra" else "Editar palabra") },
      text = {
        TracedTextField(value = value, onValueChange = { value = it.take(CustomVocabularyStore.MAX_WORD) }, maxLines = 1,
          modifier = Modifier.fillMaxWidth().testTag("vocabulary_field"))
      },
      dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } },
      confirmButton = {
        TextButton(enabled = CustomVocabularyStore.clean(value) != null, onClick = {
          editing = null
          change {
            if (original.isEmpty()) {
              if (store.add(value)) com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.VOCABULARY_ADDED)
            } else store.rename(original, value)
          }
        }) { Text("Guardar") }
      },
    )
  }
}
