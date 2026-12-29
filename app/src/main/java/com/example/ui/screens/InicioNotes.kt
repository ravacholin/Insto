package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.NoteItem
import com.example.phone.NoteList
import com.example.phone.NotePosition
import com.example.phone.NotesBook
import com.example.phone.NotesSpeech
import com.example.phone.NotesStore
import com.example.ui.components.FOLDED_NOTE_LINES
import com.example.ui.components.NoteFold
import com.example.ui.components.StrikeText
import com.example.ui.components.TracedTextField
import com.example.ui.components.foldsNote
import androidx.compose.ui.text.style.TextOverflow
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun noteKey(id: Long) = "note:$id"
internal fun noteListKey(key: String) = "note_list:$key"
internal fun noteItemKey(key: String, id: Long) = "note_item:$key:$id"

internal class InicioNotes(private val store: NotesStore, private val scope: CoroutineScope) {
  var book by mutableStateOf<NotesBook?>(null)
  var error by mutableStateOf<String?>(null)
  var revision by mutableIntStateOf(0)
    private set

  fun refresh() { revision++ }
  var undo by mutableStateOf<Undo?>(null)
    private set
  private val writes = Mutex()

  /** 1.63.0: an inverse is captured under the same lock as the edit. */
  data class Undo(val label: String, val apply: (NotesBook) -> NotesBook)

  /** [onKept]: the note is in the book, now or from before. Without room, or if it could not be written, [error] says so. */
  fun addNote(text: String, onKept: () -> Unit = {}) {
    var refusal: String? = null
    change({ refusal ?: run { onKept(); null } }) { book ->
      val change = book.addNote(text, System.currentTimeMillis())
      refusal = change.refusal
      val note = change.book.notes.firstOrNull { it.id == book.nextId } ?: return@change book to null
      change.book to Undo("Guardé la nota.") { current ->
        if (current.notes.firstOrNull { it.id == note.id } != note) current else current.deleteNote(note.id)
      }
    }
  }

  fun addItem(key: String, name: String, text: String) = change { book ->
    val previous = book.list(key) ?: return@change book to null
    val updated = book.add(key, name, listOf(text), System.currentTimeMillis())
    if (updated.done.isEmpty()) return@change book to null
    val changed = updated.book.list(key)?.items?.firstOrNull { item -> item !in previous.items } ?: return@change book to null
    val old = previous.items.firstOrNull { it.id == changed.id }
    updated.book to Undo("Agregué «${changed.text}».") { current ->
      val list = current.list(key)
      if (list == null || list.items.firstOrNull { it.id == changed.id } != changed) current
      else if (old == null) current.deleteItem(key, changed.id)
      else current.copy(lists = current.lists.map {
        if (it.key == key) it.copy(items = it.items.map { item -> if (item.id == old.id) old else item }) else it
      })
    }
  }

  /** [onKept]: the new text is in the book. When it does not fit, [error] says so and the note stays as it was. */
  fun editNote(id: Long, text: String, onKept: () -> Unit = {}) {
   var refusal: String? = null
   change({ refusal ?: run { onKept(); null } }) { book ->
    val old = book.notes.firstOrNull { it.id == id } ?: return@change book to null
    refusal = book.noteRefusal(text, replacing = id)
    val updated = book.editNote(id, text)
    val saved = updated.notes.firstOrNull { it.id == id } ?: return@change book to null
    if (saved == old) return@change book to null
    updated to Undo("Edité la nota.") { current ->
      if (current.notes.firstOrNull { it.id == id } == saved) current.copy(notes = current.notes.map { if (it.id == id) old else it })
      else current
    }
   }
  }

  fun editItem(key: String, id: Long, text: String) = change { book ->
    val old = book.list(key)?.items?.firstOrNull { it.id == id } ?: return@change book to null
    val updated = book.editItem(key, id, text)
    val saved = updated.list(key)?.items?.firstOrNull { it.id == id } ?: return@change book to null
    if (saved == old) return@change book to null
    updated to Undo("Edité el ítem.") { current ->
      if (current.list(key)?.items?.firstOrNull { it.id == id }?.text == saved.text) current.editItem(key, id, old.text) else current
    }
  }

  /** [saved]: once written, what there is to say about it. */
  private fun change(saved: () -> String? = { null }, transform: (NotesBook) -> Pair<NotesBook, Undo?>) {
    scope.launch {
      writes.withLock {
        val written = withContext(Dispatchers.IO) { runCatching { store.update(transform) }.getOrNull() }
        error = if (written == null) "No se pudo guardar el cambio." else saved()
        written?.second?.let { undo = it }
      }
    }
  }

  fun undo(pending: Undo) {
    scope.launch {
      writes.withLock {
        if (undo !== pending) return@withLock
        val result = withContext(Dispatchers.IO) {
          runCatching {
            store.update { current ->
              val restored = pending.apply(current).prune(System.currentTimeMillis())
              restored to (restored != current)
            }.second
          }
        }
        if (result.isSuccess) undo = null
        error = when (result.getOrNull()) {
          true -> null
          false -> "La nota o la lista cambió y ya no se puede deshacer."
          null -> "No se pudo deshacer el cambio."
        }
      }
    }
  }

  fun deleteNote(id: Long) = change { book ->
    val index = book.notes.indexOfFirst { it.id == id }
    val note = book.notes.getOrNull(index) ?: return@change book to null
    val place = NotePosition.of(book.notes, index, NoteItem::id)
    book.deleteNote(id) to Undo("Borré la nota.") { it.restoreNote(note, place) }
  }

  fun deleteList(key: String) = change { book ->
    val index = book.lists.indexOfFirst { it.key == key }
    val list = book.lists.getOrNull(index) ?: return@change book to null
    val place = NotePosition.of(book.lists, index, NoteList::key)
    val wasCurrent = book.lastList == key
    book.deleteList(key) to Undo("Borré la lista ${list.name}.") { it.restoreList(list, place, wasCurrent) }
  }

  fun deleteItem(key: String, id: Long) = change { book ->
    val items = book.list(key)?.items.orEmpty()
    val index = items.indexOfFirst { it.id == id }
    val item = items.getOrNull(index) ?: return@change book to null
    val place = NotePosition.of(items, index, NoteItem::id)
    book.deleteItem(key, id) to Undo("Borré «${item.text}».") { it.restoreItem(key, item, place) }
  }

  fun toggle(key: String, id: Long, expected: Long?) = change { book ->
    val item = book.list(key)?.items?.firstOrNull { it.id == id && it.checkedAt == expected } ?: return@change book to null
    val now = System.currentTimeMillis()
    val checkedAt = now.takeIf { item.checkedAt == null }
    val label = if (checkedAt != null) "Taché «${item.text}»." else "Destaché «${item.text}»."
    book.toggle(key, id, now) to Undo(label) { it.restoreCheck(key, item, checkedAt) }
  }
}

@Composable
internal fun rememberInicioNotes(active: Boolean, resumed: Int): InicioNotes {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  val store = remember(context) { NotesStore.of(context) }
  val notes = remember(store, scope) { InicioNotes(store, scope) }
  LaunchedEffect(active, resumed, notes, notes.revision) {
    if (!active) return@LaunchedEffect
    val initial = withContext(Dispatchers.IO) { runCatching { store.read() } }
    initial.onSuccess { notes.book = it }
    notes.error = if (initial.isFailure) "No se pudieron leer las notas." else null
    NotesStore.updates.collectLatest { saved ->
      saved?.let { notes.book = it.prune(System.currentTimeMillis()) }
    }
  }
  return notes
}

@Composable
@NonRestartableComposable
internal fun NotesSection(rows: InicioRows, notes: InicioNotes) {
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  var draft by rememberSaveable { mutableStateOf("") }
  var newItem by rememberSaveable { mutableStateOf("") }
  // 1.66.0: the secondary actions (edit, delete) live in Inicio's sheet, one «···» per line, not two words per line.
  var options by remember { mutableStateOf<Pair<String, List<com.example.ui.components.MenuOption>>?>(null) }
  options?.let { (title, list) -> InicioOptionsSheet(title, list) { options = null } }
  rows.onRefresh(notes::refresh)
  val total = notes.book?.let { it.lists.size + it.notes.size }
  rows.section("notes_header") { number ->
    Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.compact)) {
      SectionLabel("NOTAS Y LISTAS", InicioText.count(total) { "$it en total" }, number = number)
      notes.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
  }
  val current = notes.book ?: run {
    if (notes.error == null) rows.row("notes_loading") {
      InicioPlaceholder(5, listOf(0.4f, 0.8f, 0.65f, 0.75f, 0.5f), MaterialTheme.typography.bodyLarge)
    }
    return
  }
  notes.undo?.let { undo ->
    rows.row("notes_undo") {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(undo.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onClick = { notes.undo(undo) }, modifier = Modifier.testTag("inicio_notes_undo")) { Text("Deshacer") }
      }
    }
  }
  // 1.65.0: nothing yet reads as Inicio's other empty sections; the field for a new note stays under it.
  if (current.lists.isEmpty() && current.notes.isEmpty()) rows.row("notes_empty") {
    InicioEmpty("Todavía no hay notas ni listas.")
  }
  val listKey = current.currentListKey()
  current.lists.forEach { list ->
    rows.row(noteListKey(list.key), gap = false) {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          InicioSubLabel("LISTA ${list.name.uppercase()}", Modifier.weight(1f))
          NoteMore("Opciones de la lista ${list.name}") {
            options = "Lista ${list.name}" to listOf(
              com.example.ui.components.MenuOption("Borrar la lista", danger = true, tag = "inicio_note_list_delete") {
                notes.deleteList(list.key)
              })
          }
        }
        if (list.items.isEmpty()) InicioDescription("Vacía.")
      }
    }
    list.items.forEach { item ->
      val key = noteItemKey(list.key, item.id)
      rows.row(key, gap = false) {
        NoteLine(item.text, struck = item.checkedAt != null, editing = editing == key,
          onToggle = { notes.toggle(list.key, item.id, item.checkedAt) }, onEdit = { editing = key },
          onSave = { text ->
            editing = null
            if (text.isNotBlank()) notes.editItem(list.key, item.id, text)
          },
          onDelete = { notes.deleteItem(list.key, item.id) },
          onOptions = { title, list -> options = title to list })
      }
    }
    rows.row("note_list_end:${list.key}") {
      if (list.key == listKey) Row(verticalAlignment = Alignment.CenterVertically) {
        TracedTextField(newItem, { newItem = it }, Modifier.weight(1f).testTag("inicio_notes_add_item"), maxLines = 1,
          placeholder = { Text("Agregar a ${list.name}") })
        TextButton(onClick = {
          val text = newItem.trim()
          newItem = ""
          if (text.isNotEmpty()) notes.addItem(list.key, list.name, text)
        }) { Text("Agregar") }
      }
    }
  }
  rows.row("loose_notes") { InicioSubLabel("NOTAS SUELTAS", Modifier.padding(top = InicioSpacing.compact)) }
  current.notes.forEach { note ->
    val key = noteKey(note.id)
    rows.row(key) {
      NoteLine(note.text, struck = false, editing = editing == key, onToggle = null, onEdit = { editing = key },
        onSave = { text ->
          // A text that does not fit stays in the field, with the reason above.
          if (text.isBlank()) editing = null else notes.editNote(note.id, text) { if (editing == key) editing = null }
        },
        onDelete = { notes.deleteNote(note.id) },
        onOptions = { title, list -> options = title to list })
    }
  }
  rows.row("new_note") {
    Row(verticalAlignment = Alignment.CenterVertically) {
      TracedTextField(draft, { draft = it }, Modifier.weight(1f).testTag("inicio_notes_new"), maxLines = 3,
        placeholder = { Text("Nota nueva") })
      TextButton(onClick = {
        val text = draft.trim()
        // What was written goes only once it is kept, and only if it is still what the field shows.
        if (text.isEmpty()) draft = "" else notes.addNote(text) { if (draft.trim() == text) draft = "" }
      }) { Text("Guardar") }
    }
  }
}

/**
 * One line of the notebook (1.66.0): a list item is crossed out with a touch; a loose note is edited in place with a
 * touch. Editing and deleting are in its «···» sheet (and TalkBack's actions), so the notebook reads as text, not as
 * repeated buttons.
 */
@Composable
private fun NoteLine(
  text: String, struck: Boolean, editing: Boolean, onToggle: (() -> Unit)?, onEdit: () -> Unit,
  onSave: (String) -> Unit, onDelete: () -> Unit,
  onOptions: (String, List<com.example.ui.components.MenuOption>) -> Unit,
) {
  if (editing) {
    var value by rememberSaveable(text) { mutableStateOf(text) }
    Row(verticalAlignment = Alignment.CenterVertically) {
      TracedTextField(value, { value = it }, Modifier.weight(1f).testTag("inicio_note_edit"), maxLines = if (onToggle == null) 10 else 3,
        shape = InicioShape.hair)
      TextButton(onClick = { onSave(value) }) { Text("Listo") }
    }
    return
  }
  val title = text.take(60)
  val menu = {
    onOptions(title, listOf(
      com.example.ui.components.MenuOption("Editar", tag = "inicio_note_edit_option", onClick = onEdit),
      com.example.ui.components.MenuOption("Borrar", danger = true, tag = "inicio_note_delete", onClick = onDelete),
    ))
  }
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).inicioHairline()
    .semantics {
      customActions = listOf(
        androidx.compose.ui.semantics.CustomAccessibilityAction("Editar") { onEdit(); true },
        androidx.compose.ui.semantics.CustomAccessibilityAction("Borrar") { onDelete(); true },
      )
    }, verticalAlignment = Alignment.CenterVertically) {
    if (onToggle != null) Text(if (struck) "■" else "□", style = MaterialTheme.typography.labelMedium,
      color = InicioInk.meta, modifier = Modifier.padding(end = InicioSpacing.compact).clearAndSetSemantics {})
    val folds = onToggle == null && foldsNote(text)
    var open by rememberSaveable(text) { mutableStateOf(false) }
    Column(Modifier.weight(1f)) {
    StrikeText(text, struck = struck, style = MaterialTheme.typography.bodyLarge,
      maxLines = if (folds && !open) FOLDED_NOTE_LINES else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
      modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .clickable(onClickLabel = if (onToggle != null) (if (struck) "Destachar" else "Tachar") else "Editar",
          onClick = onToggle ?: onEdit)
        .wrapContentHeight(Alignment.CenterVertically))
    if (folds) NoteFold(open) { open = !open }
    }
    NoteMore("Opciones de $title", menu)
  }
}

/** «···» in Fog, 48 dp: a line's secondary actions. */
@Composable
internal fun NoteMore(description: String, onClick: () -> Unit) {
  Box(Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick)
    .semantics { contentDescription = description }.testTag("inicio_note_more"), contentAlignment = Alignment.Center) {
    Text("···", style = MaterialTheme.typography.labelMedium, color = InicioInk.secondary,
      modifier = Modifier.clearAndSetSemantics {})
  }
}
