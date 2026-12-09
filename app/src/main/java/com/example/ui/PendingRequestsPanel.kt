package com.example.ui

import android.app.Application
import com.example.audio.RecordedAudio
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pedidos en espera on the panel (1.43.0), moved out of [MainViewModel] (1.58.0) unchanged: keeping the request on
 * screen when it needs Internet, the row that offers the stored ones, «Hacer ahora» and «Descartar».
 */
internal class PendingRequestsPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val io: CoroutineDispatcher,
  private val host: Host,
) {
  interface Host {
    var state: FloatingAssistantState
    var pendingAudio: RecordedAudio?
    var pendingTranscript: String?
    fun store(): com.example.phone.PendingRequestStore
    fun online(): Boolean
    /** A request of the panel is in progress (transcribing, deciding, confirming or a workflow). */
    fun busy(): Boolean
    fun refreshNow()
    fun sendAudio(onDispatched: () -> Unit)
    fun sendText(onDispatched: () -> Unit)
  }

  /** The stored copy of the request on screen, once kept; [PERSISTING] while its copy is being written. */
  var persistedId: String? = null

  fun persist(reason: String) {
    if (persistedId != null) return
    val audio = host.pendingAudio
    val text = host.state.text.takeIf { audio == null && it.isNotBlank() }
    if (audio == null && text == null) return
    persistedId = PERSISTING
    scope.launch {
      val saved = withContext(io) {
        runCatching { host.store().add(audio?.file, audio?.mimeType, text, reason) }.getOrNull()
      }
      if (persistedId == PERSISTING) persistedId = saved?.id
      if (saved != null) withContext(io) { runCatching { com.example.phone.PendingRequestNotice.watch(app) } }
    }
  }

  /** The kept request is being done again with Internet in the panel: its stored copy goes. */
  fun resolvePersisted() {
    val id = persistedId ?: return
    // Without Internet it stays stored (a new retention will not store it twice); a copy still being written stays too.
    if (id == PERSISTING || !host.online()) return
    persistedId = null
    scope.launch { withContext(io) { runCatching { host.store().remove(id) } } }
  }

  /** The row in the panel, without the request already on screen. Also makes sure the network is watched. */
  fun refresh() {
    val shown = persistedId
    scope.launch {
      val notice = withContext(io) {
        runCatching {
          val now = System.currentTimeMillis()
          val list = host.store().list().filterNot { it.id == shown }
          com.example.phone.PendingRequestNotice.watch(app)
          com.example.phone.PendingRequests.notice(list, now)
        }.getOrNull()
      }
      host.refreshNow()
      host.state = host.state.copy(pendingRequest = notice?.let {
        PendingRequestRow(it.firstId, com.example.phone.PendingRequests.sentence(it, com.example.phone.PendingRequestNotice::clock))
      })
    }
  }

  /** «Hacer ahora»: a tap of the person. The request runs again as if said now: transcription, then the router. */
  fun run(id: String, onDispatched: () -> Unit) {
    val state = host.state
    if (state.mode == FloatingMode.SENDING || state.mode == FloatingMode.RECORDING || state.mode == FloatingMode.LISTENING ||
      host.pendingAudio != null || host.busy()) {
      host.state = state.copy(error = "Terminá el pedido en curso antes de hacer el que quedó en espera.")
      return
    }
    scope.launch {
      val prepared = withContext(io) {
        runCatching {
          val store = host.store()
          val request = com.example.phone.PendingRequests.toRun(store.list(), id, System.currentTimeMillis(), confirmedByTap = true)
            ?: return@runCatching null
          // The panel deletes its audio when done: it works on a copy, and the stored request leaves now.
          val audio = store.audioOf(request)?.let { source ->
            java.io.File(java.io.File(app.cacheDir, "voice_notes").apply { mkdirs() }, "pendiente-" + source.name).also { source.copyTo(it, overwrite = true) }
          }
          if (request.audio != null && audio == null) null else request.also { store.remove(id) } to audio
        }.getOrNull().also {
          com.example.phone.PendingRequestNotice.cancel(app)
          runCatching { com.example.phone.PendingRequestNotice.watch(app) }
        }
      }
      refresh()
      if (prepared == null) {
        host.state = host.state.copy(error = "Ese pedido ya no está disponible.")
        return@launch
      }
      val (request, audio) = prepared
      persistedId = null
      if (audio != null) {
        host.pendingTranscript = null
        host.pendingAudio = RecordedAudio(audio, request.mimeType ?: "audio/mp4")
        host.state = host.state.copy(mode = FloatingMode.AUDIO_READY, error = null, status = null)
        host.sendAudio(onDispatched)
      } else {
        host.state = host.state.copy(mode = FloatingMode.TYPING, text = request.text.orEmpty(), error = null, status = null)
        host.sendText(onDispatched)
      }
    }
  }

  /** «Descartar»: the request and its audio are deleted; nothing runs. */
  fun discard(id: String) {
    scope.launch {
      withContext(io) {
        runCatching { host.store().remove(id) }
        com.example.phone.PendingRequestNotice.cancel(app)
        runCatching { com.example.phone.PendingRequestNotice.watch(app) }
      }
      refresh()
    }
  }

  private companion object {
    const val PERSISTING = "…"
  }
}
