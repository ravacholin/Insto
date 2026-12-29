package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import com.example.ui.theme.CarbonDialog
import androidx.compose.material3.MaterialTheme
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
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
import androidx.compose.ui.unit.dp
import com.example.phone.AndroidContactMemoryAccess
import com.example.phone.ContactMemory
import com.example.phone.NotesBook
import com.example.phone.NotesStore
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is being edited in the notes' dialog: an item of [listKey], or a loose note when [listKey] is null. */
private data class NoteEdit(val listKey: String?, val id: Long, val text: String)

/** «Notas y listas» in Ajustes (1.40.0): see, edit and delete the lists, their items and the loose notes. */
@Composable
internal fun NotesSettingsSection() {
  val context = LocalContext.current
  val store = remember(context) { NotesStore.of(context) }
  val scope = rememberCoroutineScope()
  var book by remember { mutableStateOf<NotesBook?>(null) }
  var editing by remember { mutableStateOf<NoteEdit?>(null) }
  LaunchedEffect(Unit) { book = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrNull() } }
  fun change(transform: (NotesBook) -> NotesBook) = scope.launch {
    book = withContext(Dispatchers.IO) {
      runCatching { store.update { current -> transform(current).let { it to Unit } }.first }.getOrNull()
    } ?: book
  }
  val current = book ?: return
  SettingsDescription("Se guardan solo en este teléfono. Decí «anotá leche en la lista del súper» o «anotá: llamar al contador».")
  if (current.lists.isEmpty() && current.notes.isEmpty()) {
    SettingsDescription("Todavía no hay notas ni listas.")
    return
  }
  current.lists.forEach { list ->
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text("Lista ${list.name}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
      TextButton(onClick = { change { it.deleteList(list.key) } }) { Text("Borrar lista", color = MaterialTheme.colorScheme.error) }
    }
    if (list.items.isEmpty()) SettingsDescription("Vacía.")
    list.items.forEach { item ->
      NoteRow(item.text, crossed = item.checkedAt != null,
        onEdit = { editing = NoteEdit(list.key, item.id, item.text) },
        onDelete = { change { b -> b.copy(lists = b.lists.map { l -> if (l.key == list.key) l.copy(items = l.items.filterNot { it.id == item.id }) else l }) } })
    }
  }
  if (current.notes.isNotEmpty()) {
    SettingsGroupHeader("Notas sueltas")
    current.notes.forEach { note ->
      NoteRow(note.text, crossed = false, onEdit = { editing = NoteEdit(null, note.id, note.text) },
        onDelete = { change { it.deleteNote(note.id) } })
    }
  }
  editing?.let { edit ->
    var text by remember(edit) { mutableStateOf(edit.text) }
    val refusal = if (edit.listKey == null) remember(text, current) { current.noteRefusal(text, replacing = edit.id) } else null
    CarbonDialog(
      onDismissRequest = { editing = null },
      title = { Text("Editar") },
      text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CarbonTextField(value = text, onValueChange = { text = it }, singleLine = edit.listKey != null,
          modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp))
        refusal?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
      } },
      dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } },
      confirmButton = {
        TextButton(enabled = text.isNotBlank() && refusal == null, onClick = {
          editing = null
          change { b -> if (edit.listKey == null) b.editNote(edit.id, text) else b.editItem(edit.listKey, edit.id, text) }
        }) { Text("Guardar") }
      },
    )
  }
}

@Composable
private fun NoteRow(text: String, crossed: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    // The same drawn strike as the panel's card (1.42.0); nothing toggles here, so it is always drawn still.
    if (!crossed) com.example.ui.components.FoldedNote(text, MaterialTheme.typography.bodyMedium, Modifier.weight(1f))
    else com.example.ui.components.StrikeText(text, struck = crossed, style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f))
    TextButton(onClick = onEdit) { Text("Editar") }
    TextButton(onClick = onDelete) { Text("Borrar") }
  }
}

/** «Contactos» in Ajustes (1.40.0): the nicknames and the contacts remembered for a name, to see and forget. */
@Composable
internal fun ContactMemorySettingsSection() {
  val context = LocalContext.current
  val access = remember(context) { AndroidContactMemoryAccess(context) }
  val scope = rememberCoroutineScope()
  var book by remember { mutableStateOf<ContactMemory.Book?>(null) }
  LaunchedEffect(Unit) { book = withContext(Dispatchers.IO) { runCatching { access.read() }.getOrNull() } }
  val current = book ?: return
  SettingsDescription("Decí «guardá a Juan Pérez como el contador» o «mamá es María López». Una llamada o un mensaje " +
    "siempre muestran el nombre completo y el número antes de seguir.")
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    listOf(ContactMemory.Kind.NICKNAME to "Apodos", ContactMemory.Kind.CHOICE to "Contactos elegidos").forEach { (kind, title) ->
      val entries = current.entries.filter { it.kind == kind }
      SettingsGroupHeader(title)
      if (entries.isEmpty()) SettingsDescription(if (kind == ContactMemory.Kind.NICKNAME) "Todavía no hay apodos." else "Todavía no elegiste ninguno.")
      entries.forEach { entry ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text("«${entry.label}» → ${entry.name}", style = MaterialTheme.typography.bodyMedium)
            SettingsDescription(entry.local)
          }
          TextButton(onClick = {
            scope.launch {
              book = withContext(Dispatchers.IO) {
                runCatching { access.update { it.forget(entry.key, entry.kind) }; access.read() }.getOrNull()
              } ?: book
            }
          }) { Text("Olvidar") }
        }
      }
    }
  }
}
