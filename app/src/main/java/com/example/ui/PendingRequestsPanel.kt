package com.example.ui

import android.app.Application
import com.example.audio.RecordedAudio
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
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
  private val session: FloatingSessionController,
  private val stateFlow: MutableStateFlow<FloatingAssistantState>,
  private val store: () -> com.example.phone.PendingRequestStore,
  private val online: () -> Boolean,
  private val busy: () -> Boolean,
  private val refreshNow: () -> Unit,
  private val sendAudio: (() -> Unit) -> Unit,
  private val sendText: (() -> Unit) -> Unit,
  private val gate: OutboundGate,
) {
  /** The stored copy of the request on screen, once kept; [PERSISTING] while its copy is being written. */
  var persistedId: String? = null
  private var persistence: Any? = null
  private var preparingRun = false

  fun persist(reason: String) {
    if (persistedId != null) return
    val audio = session.pendingAudio
    val text = stateFlow.value.text.takeIf { audio == null && it.isNotBlank() }
    if (audio == null && text == null) return
    persistedId = PERSISTING
    val ticket = Any().also { persistence = it }
    scope.launch {
      val saved = withContext(io) {
        runCatching { store().add(audio?.file, audio?.mimeType, text, reason) }.getOrNull()
      }
      if (persistence === ticket && persistedId == PERSISTING) {
        persistedId = saved?.id
        persistence = null
      }
      if (saved != null) withContext(io) { runCatching { com.example.phone.PendingRequestNotice.watch(app) } }
    }
  }

  /** The kept request is being done again with Internet in the panel: its stored copy goes. */
  fun resolvePersisted() {
    val id = persistedId ?: return
    // Without Internet it stays stored (a new retention will not store it twice); a copy still being written stays too.
    if (id == PERSISTING || !online()) return
    persistedId = null
    scope.launch { withContext(io) { runCatching { store().remove(id) } } }
  }

  /** The row in the panel, without the request already on screen. Also makes sure the network is watched. */
  fun refresh() {
    val shown = persistedId
    scope.launch {
      val notice = withContext(io) {
        runCatching {
          val now = System.currentTimeMillis()
          val list = store().list().filterNot { it.id == shown }
          com.example.phone.PendingRequestNotice.watch(app)
          com.example.phone.PendingRequests.notice(list, now)
        }.getOrNull()
      }
      refreshNow()
      stateFlow.value = stateFlow.value.copy(pendingRequest = notice?.let {
        PendingRequestRow(it.firstId, com.example.phone.PendingRequests.sentence(it, com.example.phone.PendingRequestNotice::clock),
          sendAll = it.sendAll)
      })
    }
  }

  /** «Hacer ahora»: a tap of the person. The request runs again as if said now: transcription, then the router. */
  fun run(id: String, onDispatched: () -> Unit) {
    if (preparingRun) return
    val state = stateFlow.value
    if (state.mode == FloatingMode.SENDING || state.mode == FloatingMode.RECORDING || state.mode == FloatingMode.LISTENING ||
      session.pendingAudio != null || busy()) {
      stateFlow.value = state.copy(error = "Terminá el pedido en curso antes de hacer el que quedó en espera.")
      return
    }
    preparingRun = true
    val generation = session.generation
    scope.launch {
      // A send to the agent kept after it failed goes out from here (1.102.0); any other request is routed again below.
      val leaves = try {
        withContext(io) { runCatching { store().list().any { it.id == id && it.send != null } }.getOrDefault(false) }
      } catch (error: Throwable) { preparingRun = false; throw error }
      if (leaves && session.lifecycle.isCurrent(generation) &&
        gate.held(com.example.phone.Destination.DOT) { runNow(id, onDispatched) }) {
        preparingRun = false
        return@launch
      }
      preparingRun = false
      runNow(id, onDispatched)
    }
  }

  private fun runNow(id: String, onDispatched: () -> Unit) {
    if (preparingRun) return
    preparingRun = true
    val generation = session.generation
    scope.launch {
      // 1.76.0: a send to the agent kept after it failed goes back to the queue with its id: never sent twice.
      val resent = try {
        withContext(io) {
          if (session.lifecycle.isCurrent(generation)) runCatching { resendToAgent(id) }.getOrNull() else null
        }
      } catch (error: Throwable) { preparingRun = false; throw error }
      if (resent != null) {
        preparingRun = false
        refresh()
        if (session.lifecycle.isCurrent(generation)) stateFlow.value = stateFlow.value.copy(error = null, status = resent)
        return@launch
      }
      // Keep the original row if the panel stops waiting while its audio is staged.
      var claimed: Pair<com.example.phone.PendingRequests.Request, java.io.File?>? = null
      val current = { session.lifecycle.isCurrent(generation) }
      val prepared = try {
        withContext(io) {
          if (current()) runCatching {
            store().takeForRun(id, java.io.File(app.cacheDir, "voice_notes"), current).also { claimed = it }
          }.getOrNull() else null
        }
      } finally {
        preparingRun = false
        if (!isActive || !current()) {
          claimed?.let { (request, copied) ->
            withContext(NonCancellable + io) {
              if (runCatching { store().restoreForRun(request, copied) }.getOrDefault(false)) copied?.delete()
            }
          }
        }
        refresh()
      }
      if (!current() || !isActive) return@launch
      if (prepared == null) {
        stateFlow.value = stateFlow.value.copy(error = "Ese pedido ya no está disponible.")
        return@launch
      }
      val (request, audio) = prepared
      scope.launch(io) {
        runCatching { com.example.phone.PendingRequestNotice.settled(app) }
      }
      persistedId = null
      if (audio != null) {
        session.pendingTranscript = null
        session.pendingAudio = RecordedAudio(audio, request.mimeType ?: "audio/mp4")
        stateFlow.value = stateFlow.value.copy(mode = FloatingMode.AUDIO_READY, error = null, status = null)
        sendAudio(onDispatched)
      } else {
        stateFlow.value = stateFlow.value.copy(mode = FloatingMode.TYPING, text = request.text.orEmpty(), error = null, status = null)
        sendText(onDispatched)
      }
    }
  }

  /** The panel's line when [id] was a kept send to the agent and went back to the queue; null when it is not one. */
  private fun resendToAgent(id: String): String? {
    val request = store().list().firstOrNull { it.id == id }?.takeIf { it.send != null } ?: return null
    val name = com.example.phone.AgentIdentity.name(app)
    val queued = com.example.phone.DotOutbox.resend(app, request.id)
    runCatching { com.example.phone.PendingRequestNotice.settled(app) }
    return if (queued == null) "No se pudo volver a poner en cola para $name: sigue en «Pedidos en espera»."
      else if (queued.uncertain) "En cola para $name: antes de mandarlo, Insto revisa en Slack si ya había llegado."
      else "En cola para $name: sale apenas Slack responda."
  }

  /**
   * 1.87.0, «Mandar todos»: the sends to the agent go back to the queue; the panel's own requests stay. A second tap
   * while this runs does nothing.
   */
  fun sendAll() {
    if (preparingRun) return
    val mode = stateFlow.value.mode
    val inProgress = mode == FloatingMode.SENDING || mode == FloatingMode.RECORDING || mode == FloatingMode.LISTENING
    // Locked with a request in progress: nothing is held over it.
    if (inProgress && gate.locked()) {
      stateFlow.value = stateFlow.value.copy(error = "Terminá el pedido en curso antes de mandar los que quedaron en espera.")
      return
    }
    if (!gate.held(com.example.phone.Destination.DOT) { sendAllNow() }) sendAllNow()
  }

  private fun sendAllNow() {
    if (preparingRun) return
    preparingRun = true
    val generation = session.generation
    scope.launch {
      val line = try {
        withContext(io) {
          runCatching {
            val result = com.example.phone.DotOutbox.resendAll(app)
            com.example.phone.DotOutboxRecovery.resentAll(result, com.example.phone.AgentIdentity.name(app)).also { said ->
              com.example.phone.PendingRequestNotice.settled(app, said.takeIf { result.left > 0 })
            }
          }.getOrNull()
        }
      } finally { preparingRun = false }
      refresh()
      if (session.lifecycle.isCurrent(generation)) stateFlow.value =
        if (line != null) stateFlow.value.copy(error = null, status = line)
        else stateFlow.value.copy(error = "No se pudieron mandar los pedidos en espera.")
    }
  }

  /** «Descartar»: the request and its audio are deleted; nothing runs. */
  fun discard(id: String) {
    scope.launch {
      val removed = withContext(io) {
        val removed = runCatching { store().remove(id) }.isSuccess
        runCatching { com.example.phone.PendingRequestNotice.settled(app) }
        removed
      }
      if (!removed) stateFlow.value = stateFlow.value.copy(error = "No se pudo descartar el pedido.")
      refresh()
    }
  }

  private companion object {
    const val PERSISTING = "…"
  }
}
