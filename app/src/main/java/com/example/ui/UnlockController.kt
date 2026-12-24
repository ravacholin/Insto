package com.example.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * «Desbloquear y seguir» ([com.example.phone.UnlockThenResume]), extracted from [MainViewModel] without changing
 * behaviour: a request of the panel stopped only by the lock screen waits, in memory, while the panel asks the system
 * to unlock. It writes the view model's own [floatingState], launches in its [viewModelScope] and reads the current
 * request from [floatingSession].
 */
internal class UnlockController(
  private val viewModelScope: CoroutineScope,
  monotonicClock: () -> Long,
  private val floatingSession: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
) {
  private val sessions get() = floatingSession.lifecycle
  private val floatingGeneration: Long get() = floatingSession.generation

  /**
   * «Desbloquear y seguir» ([com.example.phone.UnlockThenResume]): a request of the panel stopped only by the lock
   * screen waits, in memory, while the panel asks the system to unlock. It keeps its retained text or audio and its
   * [message] as before; only the panel's words change to «Desbloqueá para seguir…», with «Cancelar» visible.
   */
  private val unlock = com.example.phone.UnlockThenResume<UnlockResume>(monotonicClock)
  private class UnlockResume(val resume: () -> Unit, val cancelled: () -> Unit, val prompt: String)

  /** [prompt]: what the panel says while it waits; [message], if the unlock does not happen. */
  fun holdForUnlock(message: String, cancelled: () -> Unit = {}, prompt: String = com.example.phone.UnlockThenResume.PROMPT,
    resume: () -> Unit) {
    val operation = unlock.hold(floatingGeneration, message, UnlockResume(resume, cancelled, prompt))
    floatingState.value = floatingState.value.copy(unlockRequest = operation, status = prompt, error = null)
    viewModelScope.launch {
      kotlinx.coroutines.delay(unlock.ttlMillis + 1)
      if (unlock.current() == null) endUnlock(operation, cancelledByPerson = false)
    }
  }

  /** Called by the panel before it asks the system: true once per attempt, even across a recreation. */
  fun claimUnlockRequest(operation: Long): Boolean = unlock.claim(operation)

  /**
   * The system's answer. Unlocked: exactly the held request resumes, as a new request of the panel (no transcription,
   * no model), only if it is the same request, the same attempt and within a minute. Otherwise nothing runs and the
   * request stays as it was, with its message.
   */
  fun onUnlockResult(operation: Long, unlocked: Boolean) {
    if (!unlocked) { endUnlock(operation, cancelledByPerson = true); return }
    if (floatingState.value.unlockRequest == operation) floatingState.value = floatingState.value.copy(unlockRequest = null)
    val held = unlock.take(operation, floatingGeneration) ?: return
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.UNLOCK_RESUMED)
    sessions.begin(com.example.session.SessionState.INTERPRETING)
    floatingState.value = floatingState.value.copy(status = null, error = null)
    held.resume()
  }

  /** «Cancelar» while the panel waits for the unlock. */
  fun cancelUnlock() {
    floatingState.value.unlockRequest?.let { endUnlock(it, cancelledByPerson = true) }
  }

  private fun endUnlock(operation: Long, cancelledByPerson: Boolean) {
    val held = unlock.cancel(operation)
    // Another request took the panel meanwhile: only the prompt goes, its own words stay.
    val state = floatingState.value
    if (held != null && held.generation != floatingGeneration) {
      if (state.unlockRequest == operation) floatingState.value = state.copy(unlockRequest = null,
        status = state.status.takeIf { it != held.request.prompt })
    } else if (state.unlockRequest == operation) floatingState.value = floatingState.value.copy(unlockRequest = null,
      status = null, error = held?.message ?: floatingState.value.error)
    if (held == null) return
    if (cancelledByPerson) com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.UNLOCK_CANCELLED)
    held.request.cancelled()
  }

  /** Another request or a closed panel: nothing held runs later. */
  fun dropUnlock() {
    val prompt = unlock.current()?.request?.prompt
    unlock.drop()
    val state = floatingState.value
    if (state.unlockRequest != null) floatingState.value = state.copy(unlockRequest = null,
      status = state.status.takeIf { it != prompt })
  }
}
