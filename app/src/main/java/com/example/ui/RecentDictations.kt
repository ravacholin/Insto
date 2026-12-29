package com.example.ui

import com.example.speech.DictationController
import com.example.speech.DictationRecord
import com.example.speech.DictationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * «Últimos dictados» (1.113.0): what Notas lists of the [store] and what the person does there, and the one notice after
 * a dictation was cut by the death of the process. It opens the text on the card; never the microphone, never a send.
 */
internal class RecentDictations(
  private val store: DictationStore,
  private val controller: DictationController,
  private val scope: CoroutineScope,
) {
  /** The kept dictations, newest first, without the one on screen. */
  val listed: Flow<List<DictationRecord>> = combine(store.records, controller.state) { records, state ->
    records.filter { it.id != state.id && it.status != DictationRecord.Status.OPEN && !it.empty }
  }.distinctUntilChanged()

  private val notice = MutableStateFlow<DictationRecord?>(null)
  /** A cut dictation not told about yet. */
  val recovered: StateFlow<DictationRecord?> = notice

  private val deleted = MutableStateFlow(false)
  /** «Deshacer» of the last deletion is offered. */
  val undoable: StateFlow<Boolean> = deleted

  private val problem = MutableStateFlow<String?>(null)
  val error: StateFlow<String?> = problem

  init {
    scope.launch {
      store.records.collect { records ->
        if (notice.value == null) notice.value = records.firstOrNull { it.announce && it.id != controller.state.value.id && !it.empty }
      }
    }
  }

  /** The notice is on screen: it is not given again, not even in another process. */
  fun announced(id: String) { store.update(id) { it.copy(announce = false) } }
  fun dismissNotice() { notice.value = null }

  fun open(id: String): Boolean {
    dismissNotice()
    return controller.open(id)
  }

  fun delete(id: String) = after(store.remove(id)) { deleted.value = true }
  fun restore() { deleted.value = false; after(store.restore()) {} }
  fun deleteAll() { deleted.value = false; after(store.removeAll()) {} }

  /** The list left the screen: the last deletion is final. */
  fun leave() {
    if (!deleted.value) return
    deleted.value = false
    store.forget()
  }

  private fun after(write: Deferred<Boolean>, done: () -> Unit) {
    scope.launch {
      val written = write.await()
      problem.value = if (written) null else "No se pudo guardar el cambio en los dictados."
      if (written) done()
    }
  }

  companion object {
    /** «Incompleto», «Sin terminar», both or nothing. */
    fun mark(record: DictationRecord): String? = listOfNotNull(
      "Sin terminar".takeIf { record.status == DictationRecord.Status.INTERRUPTED },
      "Incompleto".takeIf { record.incomplete },
    ).joinToString(" · ").ifEmpty { null }

    /** The first words, on one line. */
    fun words(record: DictationRecord): String =
      record.text.take(300).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(14).joinToString(" ")
        .ifEmpty { "Sin texto todavía" }
  }
}
