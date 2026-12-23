package com.example.ui

import android.app.Application
import com.example.phone.RejectionReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * «Lo que no entendí» and «Lo que resolvió la IA» as the panel keeps them, extracted from [MainViewModel] without
 * changing behaviour: each write runs in [viewModelScope] on [Dispatchers.IO]; the origin reads the view model's own
 * [floatingState] and its clarification ([currentClarification]).
 */
internal class MissedRequestsRecorder(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val currentClarification: () -> String?,
  /** The person moved the last request to another destination ([PanelRequestMetrics.corrected]). */
  private val misrouted: () -> Unit = {},
) {
  private val clarification: String? get() = currentClarification()

  /**
   * «Lo que no entendí»: keeps [text] on the phone when the option is on and the request may be kept
   * ([com.example.phone.MissedRequests.admits]). Never a shared text, a dictation or anything sent to Instinct.
   */
  fun noteMissed(text: String, ending: com.example.phone.MissedRequests.Ending, reason: RejectionReason?, proposal: String? = null,
    interpretation: String? = null, target: com.example.phone.LearningTarget? = null) {
    val origin = missedOrigin()
    if (!com.example.phone.MissedRequests.admits(text, reason, origin)) return
    val app = application
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        com.example.phone.MissedRequestStore.of(app).update { current ->
          com.example.phone.MissedRequests.record(current, text, ending, reason, System.currentTimeMillis(), proposal, origin,
            interpretation, target)
        }
      }
      // 1.59.0 Insto Lab: automatic capture, off by default; the same privacy filter ([admits]) already applied.
      runCatching {
        val lab = com.example.lab.LabStore.of(app)
        if (lab.read().autoCapture) {
          val now = System.currentTimeMillis()
          lab.save(com.example.lab.LabCapture.fromMissed(com.example.phone.MissedRequests.Entry(text,
            com.example.phone.MissedRequests.canonical(text), now, ending, reason, proposal),
            com.example.lab.LabStore.version(), now, com.example.lab.LabStore.newId()))
        }
      }
    }
  }

  /**
   * 1.54.0: un pedido de música que Spotify no encontró va a «Lo que no entendí» (si está activado), para enseñar el
   * nombre correcto desde ahí ([com.example.phone.MusicAliasStore]).
   */
  fun music(command: com.example.phone.PhoneCommand, text: String?): ((com.example.phone.Observation) -> Unit)? {
    if (command !is com.example.phone.PhoneCommand.MusicSearch || text.isNullOrBlank()) return null
    return { observation ->
      if (com.example.phone.SpotifyProblem.of(observation.detail) == com.example.phone.SpotifyProblem.NOT_FOUND)
        noteMissed(text, com.example.phone.MissedRequests.Ending.UNSUPPORTED, RejectionReason.UNAVAILABLE)
    }
  }

  /** Where the current request came from, for what «Lo que no entendí» and «Lo que resolvió la IA» may keep. */
  fun missedOrigin(): com.example.phone.MissedRequests.Origin {
    val state = floatingState.value
    return com.example.phone.MissedRequests.Origin(
      shared = state.sourceContext != null || state.attachment != null,
      dictation = clarification?.let { Regex("message|mensaje|whatsapp|mail|note|nota").containsMatchIn(it) } == true)
  }

  fun keepAiOutcome(resolved: com.example.phone.AiOutcomeTracker.Resolved) {
    val app = application
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        val now = System.currentTimeMillis()
        com.example.phone.MissedRequestStore.of(app).update { com.example.phone.AiOutcomeTracker.apply(it, resolved, now) }
      }
    }
  }

  /** The person sent [text] to Instinct: it was not a request Insto failed, and it is never kept. */
  fun forgetMissed(text: String) {
    val app = application
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        val canonical = com.example.phone.MissedRequests.canonical(text)
        com.example.phone.MissedRequestStore.of(app).update { com.example.phone.MissedRequests.sent(it, canonical) }
      }
    }
  }

  /**
   * 1.85.0 («Aprendizaje»): the person moved [text] away from [from] (the destination card or «eso era para…»). Kept,
   * with the same privacy filter, as a request with the wrong destination to teach later. Only when it had one.
   */
  fun noteMisrouted(text: String, from: com.example.phone.Destination?) {
    misrouted()
    val target = from?.let(com.example.phone.LearningTarget::of) ?: return
    val agent = com.example.phone.AgentIdentity.name(application)
    noteMissed(text, com.example.phone.MissedRequests.Ending.MISROUTED, null,
      interpretation = com.example.phone.InterpretedRequest(text, target, null, 0).interpretation(agent), target = target)
  }
}
