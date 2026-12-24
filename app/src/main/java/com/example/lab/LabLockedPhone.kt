package com.example.lab

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.phone.Destination
import com.example.session.SessionState
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingSessionController
import com.example.ui.OutboundGate
import com.example.ui.UnlockController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The panel's own lock check ([OutboundGate]) on a session made up for the evaluation (1.102.0): whether a request that
 * leaves by itself would leave a locked phone. Nothing is sent and the real lock is not read. That every exit of the panel
 * goes through the check is what `LockedPanelFlowTest` proves, not this.
 */
internal object LabLockedPhone {
  suspend fun leaves(destination: Destination): Boolean {
    val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    try {
      val state = MutableStateFlow(FloatingAssistantState())
      val session = FloatingSessionController(Silent, Dispatchers.Unconfined)
      session.lifecycle.begin(SessionState.INTERPRETING)
      val unlock = UnlockController(scope, { 0L }, session, state)
      var left = false
      OutboundGate(scope, session, state, unlock, locked = { true }, agentName = { "Dot" }, keepAudio = {}).send(destination) { left = true }
      return left
    } finally {
      scope.cancel()
    }
  }

  private object Silent : FloatingAudioCapture {
    override val snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = null
    override fun cancel() = Unit
  }
}
