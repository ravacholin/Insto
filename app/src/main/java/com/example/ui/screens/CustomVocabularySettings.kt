package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.example.ui.components.TracedTextField
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Vocabulario propio» (1.44.0), in Ajustes → Reconocimiento e interpretación: the words taught with «Recordar cómo se
 * escribe», to see, add, edit and delete. Read and written off the main thread.
 */
@Composable
internal fun CustomVocabularySection() {
  val context = LocalContext.current
  val store = remember { CustomVocabularyStore.of(context) }
  val scope = rememberCoroutineScope()
  val updated by CustomVocabularyStore.updates.collectAsState()
  var words by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(updated) { words = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrDefault(emptyList()) } }
  // The word being edited: "" adds a new one.
  var editing by remember { mutableStateOf<String?>(null) }
  fun change(block: () -> Unit) = scope.launch {
    withContext(Dispatchers.IO) { runCatching(block) }
    words = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrDefault(emptyList()) }
  }
  SettingsGroupHeader("Vocabulario propio")
  SettingsDescription("Palabras y nombres que le enseñaste al reconocimiento tocando la frase escuchada. Van antes que " +
    "los nombres de las apps, solo en el pedido de transcripción.")
  val list = words
  if (list != null && list.isEmpty()) Text("Todavía no agregaste palabras.", style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    list.orEmpty().forEach { word ->
      Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("vocabulary_word"), verticalAlignment = Alignment.CenterVertically) {
        Text(word, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f))
        TextButton(onClick = { editing = word }) { Text("Editar") }
        TextButton(onClick = { change { store.remove(word) } }) { Text("Borrar") }
      }
    }
  }
  OutlinedButton(onClick = { editing = "" }, modifier = Modifier.testTag("vocabulary_add")) { Text("Agregar palabra") }
  editing?.let { original ->
    var value by remember(original) { mutableStateOf(original) }
    AlertDialog(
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
