package com.example.ui

import com.example.data.AssistantRoutingSettings
import com.example.phone.AgentIdentity
import com.example.phone.AssistantRouting
import com.example.phone.InterpretationTimings
import com.example.phone.LocalCounters
import com.example.session.SessionState
import com.example.ui.RequestRoutingCoordinator.Outcome
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Turns composed text or a final transcription into a single decision about delivery. */
internal class PanelDeliveryInput(
  private val session: FloatingSessionController,
  private val state: MutableStateFlow<FloatingAssistantState>,
  private val settings: AssistantRoutingSettings,
  private val latencies: PanelLatencies,
  private val clock: () -> Long,
) {
  sealed interface Source {
    val text: String
    data class Text(override val text: String) : Source
    data class Voice(override val text: String, val outcome: VoiceRequestProcessor.Outcome.Text,
      val ready: VoiceRequestProcessor.Finished.Ready) : Source {
      val record: Boolean get() = !ready.reusedAudio && !outcome.reusedTranscript
    }
  }

  sealed interface Next {
    data class Send(val request: InstinctChatPanel.Request) : Next
    /** Not a phone action: ChatGPT, the agent or the destination card ([ExternalDelivery]). */
    data class External(val text: String, val result: com.example.phone.InterpretationResult.External) : Next
    data object Handled : Next
    data object Stale : Next
    data object Prohibited : Next
  }

  suspend fun route(source: Source, id: Long, interpret: suspend (String, Boolean) -> Outcome): Next {
    val voice = source as? Source.Voice
    val caller = currentCoroutineContext()
    val current = { session.lifecycle.isCurrent(id) && caller.isActive && !session.paused }
    if (!current()) return Next.Stale
    if (voice != null) {
      session.lifecycle.transition(id, SessionState.INTERPRETING)
      session.pendingTranscript = source.text
      state.value = state.value.copy(transcript = source.text)
    }
    val address = settings.address(source.text)
    val timings = InterpretationTimings()
    if (address == AssistantRouting.Address.Agent) {
      if (voice == null) state.value = state.value.copy(mode = FloatingMode.SENDING, error = null,
        status = AgentSendStatus.of(AgentIdentity.current))
      else if (voice.record) recordVoice(voice, timings)
      return Next.Send(InstinctChatPanel.Request.Text(source.text, voice?.ready?.audio))
    }
    check(address is AssistantRouting.Address.Panel)
    val began = clock()
    val outcome = try {
      withContext(timings) { interpret(address.text, voice != null) }
    } finally {
      if (voice != null && current()) {
        state.value.voiceLatency?.let { latency -> latencies.updateVoiceLatency(latency.copy(interpretationMs = clock() - began)) }
        if (voice.record) recordVoice(voice, timings)
      }
    }
    if (voice == null) latencies.recordTextInterpretation(clock() - began, timings)
    if (outcome == Outcome.Handled) {
      if (voice?.outcome?.local != null) LocalCounters.add(LocalCounters.Key.LOCAL_RESOLVED)
      return Next.Handled
    }
    if (!current()) return Next.Stale
    if (address.constrained) return Next.Prohibited
    // 1.83.0: typed or spoken, the same typed destination decides; nothing goes to the agent by default.
    val external = outcome as Outcome.External
    return Next.External(external.text, external.result)
  }

  private fun recordVoice(voice: Source.Voice, timings: InterpretationTimings) {
    val latency = state.value.voiceLatency ?: return
    latencies.recordVoiceLatency(latency, timings, voice.outcome.local, voice.outcome.remoteSource)
  }
}
