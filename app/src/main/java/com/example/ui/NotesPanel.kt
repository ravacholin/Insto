package com.example.ui

import android.app.Application
import android.os.SystemClock
import com.example.phone.ActionRepeatMemory
import com.example.phone.CompoundChainPolicy
import com.example.phone.CompoundRequestParser
import com.example.phone.LocalCounters
import com.example.phone.NoteItem
import com.example.phone.NotesBook
import com.example.phone.NotesCommand
import com.example.phone.NotesCommandParser
import com.example.phone.NotesLists
import com.example.phone.NotesSpeech
import com.example.phone.NotesStore
import com.example.phone.PhoneCommand
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import com.example.phone.RequestSafetyPolicy
import com.example.phone.ResultUndoPolicy
import com.example.runCatchingCancellable
import com.example.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The panel's card for a list or the notes (1.40.0): boxes to cross out, «Compartir» and «Deshacer». */
data class NotesCard(
  val id: Long,
  /** The list shown; null for the loose notes. */
  val listKey: String?,
  val title: String,
  val items: List<NoteItem>,
  /** The sentence the panel's status keeps while the card is on screen (and what is read aloud). */
  val spoken: String,
  /** Elapsed realtime until which «Deshacer» is offered; null without a change to undo. */
  val undoUntil: Long? = null,
)

/**
 * Notas y listas on the panel (1.40.0), kept out of [MainViewModel]: it reads the request ([NotesCommandParser]),
 * changes the store ([NotesStore]) off the main thread, shows the card, undoes the last change, asks before emptying a
 * list, shares a list through the usual WhatsApp flow (always confirmed) and joins a chain («anotá pan y poné un timer
 * de diez minutos»). Nothing goes to a model, Instinct, the log nor the mailbox; «otra vez» never repeats a note.
 */
internal class NotesPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val speak: (String) -> Unit,
  private val runCommand: (PhoneCommand) -> Unit,
  private val runChain: suspend (String) -> Boolean,
  private val parsePart: suspend (String) -> Pair<PhoneRoute, Boolean>,
  private val shownList: (String) -> Unit,
  private val clock: () -> Long = System::currentTimeMillis,
) {


  private val store by lazy { NotesStore.of(app) }
  private var nextCard = 0L
  /** The book before the last change, for «Deshacer». */
  private var undo: Pair<Long, NotesBook>? = null
  private var pendingClear: Pair<String, Long>? = null
  private var pendingShare: Pair<String, Long>? = null
  /** «También anoté pan»: a line for the next result card of a chain that carried notes. */
  private var chainNote: String? = null
  /** When the last list was shown, to read «agregá también…» without a list name (2 minutes). */
  private var listShownAt = 0L

  val waiting: Boolean get() = pendingClear != null || pendingShare != null

  /** What [text] asks about the notes, or null: with a list on screen in the last minutes, «agregá también…» is about it. */
  fun read(text: String): NotesCommand? = NotesCommandParser.parse(text, listContext = clock() - listShownAt < CONTEXT_MILLIS)

  /**
   * A chain with notes («anotá pan y poné un timer»): every note part must be an addition or a removal and every other
   * part a local order a chain admits. Anything else leaves the request on today's path.
   */
  suspend fun tryChain(text: String): Boolean {
    if (RequestSafetyPolicy.isGeneralRequest(text) || RequestSafetyPolicy.refusal(text) != null) return false
    val parts = CompoundRequestParser.split(text) ?: return false
    val notes = parts.map { NotesCommandParser.parse(it) }
    if (notes.all { it == null }) return false
    if (notes.any { it != null && !it.chainable }) {
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, error = "Vaciar o compartir una lista va solo, no en una cadena. No hice nada.",
        status = null)
      return true
    }
    val others = parts.filterIndexed { i, _ -> notes[i] == null }
    val commands = ArrayList<PhoneCommand>()
    for (part in others) {
      val command = (parsePart(part).first as? PhoneRoute.Local)?.command ?: return false
      if (!CompoundChainPolicy.allowed(command)) return false
      commands += command
    }
    if (others.size >= 2 && !runChain(others.joinToString(" y "))) return false
    val lines = ArrayList<String>()
    for (command in notes.filterNotNull()) lines += apply(command, show = others.isEmpty()).line
    if (others.size == 1) {
      chainNote = lines.joinToString(" ")
      runCommand(commands.single())
    } else if (others.size >= 2) floatingState.value = floatingState.value.copy(resultCard = floatingState.value.resultCard?.let { decorate(it, lines.joinToString(" ")) })
    return true
  }

  /**
   * Saves the note of a request that goes on with a reminder; its line, or null when it could not (already said) or the
   * request changed. Without room for the note the reminder does not go on either: both, or nothing.
   */
  suspend fun addQuietly(command: NotesCommand): String? {
    val generation = session.generation
    val applied = saved { apply(command, show = false) }?.takeIf { generation == session.generation } ?: return null
    if (applied.saved) return applied.line
    notSaved("${applied.line} Tampoco guardé el recordatorio.")
    return null
  }

  /** There was no room: the reason instead of the card. What the person wrote or dictated stays where it was. */
  private fun notSaved(reason: String) {
    session.lifecycle.transition(session.generation, SessionState.FAILED)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, error = reason, status = null)
  }

  /** «Anotá pan y recordame en 10 minutos sacarlo»: the note, and Insto's own timer with it on its card. */
  suspend fun addThenRun(command: NotesCommand, next: PhoneCommand) {
    chainNote = addQuietly(command) ?: return
    runCommand(next)
  }

  /** The chain's note on its result card («También: anoté pan en la lista del súper»). */
  fun decorate(card: com.example.phone.ActionResultCard?): com.example.phone.ActionResultCard? {
    val note = chainNote ?: return card
    if (card == null) return null
    chainNote = null
    return decorate(card, note)
  }

  private fun decorate(card: com.example.phone.ActionResultCard, note: String) =
    card.copy(note = listOfNotNull(card.note, "También: ${note.replaceFirstChar { it.lowercase() }}").joinToString(" "))

  /** «Sí» / «No» to «¿Vacío la lista?», or the name for «Compartir». True when it was an answer. */
  fun answer(text: String, normalized: String): Boolean {
    pendingClear?.let { (_, generation) ->
      if (generation != session.generation) { pendingClear = null; return false }
      if (normalized in YES) { resolveClear(true); return true }
      if (normalized in NO) { resolveClear(false); return true }
      dropClear()
      return false
    }
    pendingShare?.let { (key, generation) ->
      pendingShare = null
      if (generation != session.generation) return false
      if (normalized in NO) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = "No compartí la lista.", error = null)
        return true
      }
      if (RequestSafetyPolicy.refusal(text) != null || text.isBlank() || text.length > 60) return false
      share(key, text.trim())
      return true
    }
    return false
  }

  /** «Confirmar» / «Cancelar» while «¿Vacío la lista?» waits. False when nothing waits. */
  fun resolveClear(accept: Boolean): Boolean {
    val (key, generation) = pendingClear ?: return false
    dropClear()
    if (!accept || generation != session.generation) {
      session.lifecycle.transition(session.generation, SessionState.CANCELLED)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = "No vacié la lista.", error = null)
      return true
    }
    scope.launch {
      val before = withContext(Dispatchers.IO) { store.read() }
      val (book, change) = saved { withContext(Dispatchers.IO) { store.update { it.clear(key, clock()).let { c -> c.book to c } } } }
        ?: return@launch
      LocalCounters.add(LocalCounters.Key.NOTES_CHANGED)
      ActionRepeatMemory.markOther()
      val name = book.list(key)?.name ?: key
      val card = listCard(book, key, undoFrom = before.takeIf { change.done.isNotEmpty() }, name = name)
      if (generation == session.generation) show(card.copy(spoken = "${NotesSpeech.change(NotesCommand.Clear(key), change, name)} ${card.spoken}"))
    }
    return true
  }

  private fun dropClear() {
    if (pendingClear == null) return
    pendingClear = null
    floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false)
  }

  /** A touch on an item's box. */
  fun toggle(card: NotesCard, item: NoteItem) {
    val key = card.listKey ?: return
    scope.launch {
      val before = withContext(Dispatchers.IO) { store.read() }
      val (book, _) = saved { withContext(Dispatchers.IO) { store.update { it.toggle(key, item.id, clock()) to Unit } } }
        ?: return@launch
      LocalCounters.add(LocalCounters.Key.NOTES_CHANGED)
      show(listCard(book, key, undoFrom = before))
    }
  }

  /** «Deshacer» on the notes card: the book as it was before the last change. */
  fun undo(card: NotesCard) {
    val (id, before) = undo ?: return
    if (id != card.id || card.undoUntil == null || SystemClock.elapsedRealtime() > card.undoUntil) return
    undo = null
    scope.launch {
      withContext(Dispatchers.IO) { store.replace(before) }
      val shown = if (card.listKey != null) listCard(before, card.listKey, undoFrom = null) else notesCard(before, undoFrom = null)
      show(shown.copy(spoken = "Lo dejé como estaba. ${shown.spoken}"))
    }
  }

  /** «Compartir»: asks to whom; the message then goes through the usual WhatsApp flow, always confirmed. */
  fun askShare(card: NotesCard) {
    val key = card.listKey ?: return
    pendingShare = key to session.generation
    session.lifecycle.transition(session.generation, SessionState.AWAITING_CLARIFICATION)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, notes = null, error = null,
      status = "¿A quién le mando ${NotesLists.phrase(card.title)}? Decí o escribí el nombre.")
  }

  private fun share(key: String, contact: String) {
    scope.launch {
      val book = withContext(Dispatchers.IO) { store.read() }
      val list = book.list(key)
      val pending = list?.items?.filter { it.checkedAt == null }.orEmpty()
      if (list == null || pending.isEmpty()) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, error = "La lista está vacía; no hay nada para compartir.", status = null)
        return@launch
      }
      val body = "Lista ${if (list.name == NotesLists.DEFAULT_NAME) "del súper" else "de ${list.name}"}:\n" +
        pending.joinToString("\n") { "• ${it.text}" }
      // The usual message flow: the contact is chosen there and the message is always confirmed before it goes.
      runCommand(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, argument = contact, content = body))
    }
  }

  /** «Nota» on a finished dictation (1.79.0): the text as a note, with the notes card and its «Deshacer». */
  fun saveNote(text: String) = run(NotesCommand.AddNote(NotesBook.clean(text, NotesBook.MAX_NOTE_CHARS)))

  /** A new request: what waited goes. */
  fun forget() {
    pendingShare = null
    dropClear()
  }

  /** Runs [command], read here or by the interpretation, with its card and its own question. */
  fun run(command: NotesCommand) {
    val generation = session.generation
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = "Anotando…")
    scope.launch {
      if (command is NotesCommand.Clear) {
        val book = withContext(Dispatchers.IO) { store.read() }
        val key = resolve(book, command.list).first
        val list = book.list(key)
        if (generation != session.generation) return@launch
        if (list == null || list.items.isEmpty()) {
          session.lifecycle.transition(session.generation, SessionState.COMPLETED)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = "${NotesLists.phrase(list?.name ?: NotesLists.displayOf(command.list ?: NotesLists.DEFAULT_NAME)).replaceFirstChar { it.uppercase() }} ya está vacía.")
          return@launch
        }
        pendingClear = key to generation
        session.lifecycle.transition(session.generation, SessionState.AWAITING_CONFIRMATION)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, notes = null, needsConfirmation = true, confirmHold = false, text = "", transcript = null,
          status = "¿Vacío ${NotesLists.phrase(list.name)}? Tiene ${list.items.size} ${if (list.items.size == 1) "ítem" else "ítems"}.")
        return@launch
      }
      val applied = withContext(Dispatchers.IO) { runCatchingCancellable { applyNow(command) }.getOrNull() }
      if (generation != session.generation) return@launch
      if (applied?.saved == false) notSaved(applied.line)
      if (applied == null) {
        session.lifecycle.transition(session.generation, SessionState.FAILED)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, error = "No pude guardar la nota. Volvé a intentarlo.", status = null)
      }
    }
  }

  /**
   * A touch's change, saved or said not saved: a list that cannot be read or written now shows the error instead of
   * closing the app (2026-12 audit). Nothing is reported as done.
   */
  private suspend fun <T> saved(write: suspend () -> T): T? = try {
    write()
  } catch (error: kotlinx.coroutines.CancellationException) {
    throw error
  } catch (error: Exception) {
    com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.GUARDADO, error)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null, error = "No pude guardar la lista. Probá de nuevo.")
    null
  }

  /** What a command answers. Not [saved]: there was no room for the note, and its card was not shown. */
  private class Applied(val line: String, val saved: Boolean = true)

  /** Applies [command] (an addition or a removal of a chain); returns its line. [show]: the card too. */
  private suspend fun apply(command: NotesCommand, show: Boolean): Applied =
    withContext(Dispatchers.IO) { if (show) applyNow(command) else applyQuiet(command) }

  private fun applyQuiet(command: NotesCommand): Applied {
    val before = store.read()
    val (key, name) = resolve(before, (command as? NotesCommand.Add)?.list ?: (command as? NotesCommand.Remove)?.list
      ?: (command as? NotesCommand.Check)?.list)
    val (_, change) = store.update { book -> book.apply(command, key, name, clock()).let { it.book to it } }
    if (change.full) return Applied(NotesSpeech.NOTES_FULL, saved = false)
    LocalCounters.add(LocalCounters.Key.NOTES_CHANGED)
    ActionRepeatMemory.markOther()
    return Applied(NotesSpeech.change(command, change, change.list?.let { k -> change.book.list(k)?.name } ?: name))
  }

  /** Runs [command] against the store and shows the result. Off the main thread. */
  private suspend fun applyNow(command: NotesCommand): Applied {
    val before = store.read()
    when (command) {
      is NotesCommand.Read -> {
        val (key, name) = resolve(before, command.list)
        LocalCounters.add(LocalCounters.Key.NOTES_READ)
        val card = listCard(before, key, undoFrom = null, name = name)
        withContext(Dispatchers.Main) { show(card); speak(card.spoken) }
        return Applied(card.spoken)
      }
      NotesCommand.ReadNotes -> {
        LocalCounters.add(LocalCounters.Key.NOTES_READ)
        val card = notesCard(before, undoFrom = null)
        withContext(Dispatchers.Main) { show(card); speak(card.spoken) }
        return Applied(card.spoken)
      }
      NotesCommand.Lists -> {
        LocalCounters.add(LocalCounters.Key.NOTES_READ)
        val spoken = NotesSpeech.lists(before)
        withContext(Dispatchers.Main) {
          session.lifecycle.transition(session.generation, SessionState.COMPLETED)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, status = spoken, error = null,
            answer = com.example.phone.InfoAnswer(com.example.phone.InfoAnswer.Kind.TEXT, "Tus listas",
              rows = before.lists.map { l -> com.example.phone.InfoAnswer.Row(l.name, "${l.items.count { it.checkedAt == null }} pendientes") },
              spoken = spoken))
          speak(spoken)
        }
        return Applied(spoken)
      }
      is NotesCommand.AddNote -> {
        val (book, change) = store.update { it.addNote(command.text, clock()).let { c -> c.book to c } }
        if (change.full) return Applied(NotesSpeech.NOTES_FULL, saved = false)
        LocalCounters.add(LocalCounters.Key.NOTES_CHANGED)
        ActionRepeatMemory.markOther()
        val card = notesCard(book, undoFrom = before.takeIf { change.done.isNotEmpty() })
        val line = NotesSpeech.change(command, change, "")
        withContext(Dispatchers.Main) { show(card.copy(spoken = "$line ${card.spoken}".trim())) }
        return Applied(line)
      }
      else -> {
        val list = (command as? NotesCommand.Add)?.list ?: (command as? NotesCommand.Remove)?.list ?: (command as? NotesCommand.Check)?.list
        val (key, name) = resolve(before, list)
        val (book, change) = store.update { b -> b.apply(command, key, name, clock()).let { it.book to it } }
        LocalCounters.add(LocalCounters.Key.NOTES_CHANGED)
        ActionRepeatMemory.markOther()
        val shownKey = change.list ?: key
        val shownName = book.list(shownKey)?.name ?: name
        val line = NotesSpeech.change(command, change, shownName)
        val card = listCard(book, shownKey, undoFrom = before.takeIf { change.done.isNotEmpty() }, name = shownName)
        withContext(Dispatchers.Main) { show(card.copy(spoken = "$line ${NotesSpeech.list(book.list(shownKey), shownName)}")) }
        return Applied(line)
      }
    }
  }

  /** The key and shown name for a said list name; none said: the last one used, else «súper». */
  private fun resolve(book: NotesBook, said: String?): Pair<String, String> {
    if (said == null) {
      val key = book.currentListKey()
      return key to (book.list(key)?.name ?: if (key == NotesLists.DEFAULT_KEY) NotesLists.DEFAULT_NAME else key)
    }
    val key = NotesLists.keyOf(said)
    return key to (book.list(key)?.name ?: NotesLists.displayOf(said))
  }

  private fun listCard(book: NotesBook, key: String, undoFrom: NotesBook?, name: String? = null): NotesCard {
    val list = book.list(key)
    val title = list?.name ?: name ?: NotesLists.DEFAULT_NAME
    val id = ++nextCard
    if (undoFrom != null) undo = id to undoFrom
    return NotesCard(id, key, title, list?.items.orEmpty(), NotesSpeech.list(list, title),
      undoUntil = if (undoFrom != null) SystemClock.elapsedRealtime() + ResultUndoPolicy.WINDOW_MILLIS else null)
  }

  private fun notesCard(book: NotesBook, undoFrom: NotesBook?): NotesCard {
    val id = ++nextCard
    if (undoFrom != null) undo = id to undoFrom
    return NotesCard(id, null, "Notas", book.notes, NotesSpeech.notes(book.notes),
      undoUntil = if (undoFrom != null) SystemClock.elapsedRealtime() + ResultUndoPolicy.WINDOW_MILLIS else null)
  }

  private fun show(card: NotesCard) {
    if (card.listKey != null) { listShownAt = clock(); shownList(card.listKey) }
    session.lifecycle.transition(session.generation, SessionState.COMPLETED)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null, answer = null,
      notes = card, status = card.spoken)
  }

  companion object {
    /** «Agregá también café» right after a list: 2 minutes, in memory only. */
    const val CONTEXT_MILLIS = 120_000L
    private val YES = listOf("si", "dale", "confirmar", "confirmo", "ok", "vacia", "vaciala", "hacelo")
    private val NO = listOf("no", "cancelar", "cancela", "dejalo")
  }
}
