package com.example.ui

import com.example.phone.OutcomeVerdict

/**
 * Carbon Alive (1.78.0): what Insto is doing, as the microphone's edge, the status line, the result card's mark and the
 * rows of «Ahora» draw it. Display only and pure: every value is read from states that already exist ([AssistPhase],
 * the result card's verdict and its «Comprobando…», the status the panel publishes while it sends to the agent, the
 * strip's items). Nothing here is a new operational state, and nothing changes the routing.
 *
 * The rule that matters most: a request that left ([SENDING]) is never drawn as an action that ran ([EXECUTING]), and an
 * action that ran is never drawn as confirmed until Android said so ([CONFIRMED] only from [OutcomeVerdict.VERIFIED]
 * after «Comprobando…»). Handed over or unconfirmed is [UNCERTAIN]: neither check nor cross.
 */
enum class CarbonActivity(
  /** The status line's words; null keeps the phase's own («Escuchando» or «Grabando»). */
  private val words: String?,
  /** Something keeps moving while it lasts (and holds a still form when motion is calm). */
  val loops: Boolean,
) {
  /** Nothing in flight: the solid circle, still. */
  AVAILABLE(null, false),
  /** The microphone is open (live listening or a recording). */
  LISTENING(null, false),
  TRANSCRIBING("Transcribiendo", true),
  /** Gemini (or the local rules) deciding what the request is. */
  INTERPRETING("Interpretando", true),
  /** The phone itself is doing it. */
  EXECUTING("Ejecutando en el teléfono", true),
  /** The request is on its way to the agent: it left, nothing has run. */
  SENDING(null, true),
  /** Insto waits for the person: a confirmation, a choice, a step of a routine. */
  AWAITING("Esperando tu respuesta", true),
  /**
   * Evidence is being looked for: it ran and Android is being asked («Comprobando…»), a health check is running, or a
   * request's thread is being read for the agent's answer.
   */
  VERIFYING("Comprobando", true),
  /**
   * 1.81.0: handed over and acknowledged by the transport (Slack accepted the request), and nothing more can be seen
   * from here. Not done, not confirmed: the point left the ring and rests above it.
   */
  DELIVERED("Entregado", false),
  /**
   * 1.81.0: the other side answered (a message of the agent in the request's thread). An answer is not proof that the
   * task was done, so it is never drawn as [CONFIRMED]: a ring with a point inside, still.
   */
  REPLIED("Respuesta detectada", false),
  /** Android confirmed it. */
  CONFIRMED("Confirmado", false),
  /** Handed to an app, or the evidence was not enough: not confirmed, not failed. */
  UNCERTAIN("Sin confirmar", false),
  ERROR("Error", false);

  /** The status line: [words], the phase's own label for listening, «Enviando a [agent]» while sending. */
  fun line(phase: AssistPhase?, agent: String): String = when (this) {
    SENDING -> "Enviando a $agent"
    else -> words ?: phase?.label ?: "Listo"
  }

  /** What TalkBack hears once when it changes: like [AssistPhases.announcement], with the activity's own words. */
  fun announcement(phase: AssistPhase?, agent: String, detail: String?): String {
    val head = line(phase, agent)
    return if (detail.isNullOrBlank() || this !in setOf(CONFIRMED, UNCERTAIN, ERROR, AWAITING)) head else "$head. ${detail.trim()}"
  }

  companion object {
    /**
     * The activity of the panel. [phase] is the panel's own; [sendingToAgent] means the status it shows is the send to
     * the agent ([AgentSendStatus]); [verdict] and [verifying] are those of the result card on screen, if one is.
     * The phase leads while something is in flight; once it rests, the card's verdict says how it ended.
     */
    fun of(phase: AssistPhase?, sendingToAgent: Boolean, verdict: OutcomeVerdict?, verifying: Boolean): CarbonActivity =
      when (phase) {
        AssistPhase.ERROR -> ERROR
        AssistPhase.LISTENING, AssistPhase.RECORDING -> LISTENING
        AssistPhase.TRANSCRIBING -> if (sendingToAgent) SENDING else TRANSCRIBING
        AssistPhase.THINKING -> INTERPRETING
        AssistPhase.EXECUTING -> if (sendingToAgent) SENDING else EXECUTING
        AssistPhase.AWAITING_CONFIRMATION -> AWAITING
        AssistPhase.DONE, null -> when {
          verdict == null -> AVAILABLE
          verifying -> VERIFYING
          verdict == OutcomeVerdict.VERIFIED -> CONFIRMED
          verdict == OutcomeVerdict.NOT_ACHIEVED -> ERROR
          else -> UNCERTAIN
        }
      }

    /**
     * One touch per change of activity (1.78.0, in place of [AssistPhases.haptic] in the panel): a tick when the
     * microphone opens, the success touch only when Android confirmed (also after «Comprobando…»), a plain tick for an
     * unconfirmed end, the error touch for an error. Sending, interpreting or executing say nothing: they are on screen.
     */
    fun haptic(previous: CarbonActivity?, next: CarbonActivity): PhaseHaptic? = when {
      next == previous -> null
      next == ERROR -> PhaseHaptic.LONG
      next == CONFIRMED -> PhaseHaptic.DOUBLE
      next == UNCERTAIN || next == REPLIED -> PhaseHaptic.TICK
      next == LISTENING -> PhaseHaptic.TICK
      else -> null
    }

    /** For a caller that only knows the microphone's motion (1.74.0): rest, listening or the phone working. */
    internal fun ofMotion(motion: com.example.ui.screens.MicMotion): CarbonActivity = when (motion) {
      com.example.ui.screens.MicMotion.REST -> AVAILABLE
      com.example.ui.screens.MicMotion.LISTENING, com.example.ui.screens.MicMotion.RECORDING -> LISTENING
      com.example.ui.screens.MicMotion.PROCESSING -> EXECUTING
    }

    /** A result card's mark: «Comprobando…» first, then its verdict. */
    fun ofResult(verdict: OutcomeVerdict, verifying: Boolean): CarbonActivity = of(null, false, verdict, verifying)

    /**
     * A row of «Ahora»: a send the agent has not received yet is [SENDING]; a row kept from a reading that failed is
     * [UNCERTAIN]. Null: the row's own instrument says enough (a timer, a mode, a reminder, a request kept for later).
     */
    fun ofNow(item: NowStrip.Item): CarbonActivity? = when {
      item.stale -> UNCERTAIN
      item.kind == NowStrip.Kind.OUTBOX -> SENDING
      else -> null
    }

    /**
     * 1.81.0: a request followed to the agent ([com.example.phone.DotTrackState]), one form per state: waiting in the
     * queue or on its way is [SENDING] (as AHORA's outbox row), accepted by Slack is [DELIVERED], its thread read with
     * no answer yet is [VERIFYING], an answer of the agent is [REPLIED] (never [CONFIRMED]: an answer does not prove the
     * task), a doubtful send is [UNCERTAIN] and a refused one [ERROR].
     */
    fun ofDot(state: com.example.phone.DotTrackState): CarbonActivity = when (state) {
      com.example.phone.DotTrackState.QUEUED, com.example.phone.DotTrackState.SENDING -> SENDING
      com.example.phone.DotTrackState.DELIVERED -> DELIVERED
      com.example.phone.DotTrackState.AWAITING_REPLY -> VERIFYING
      com.example.phone.DotTrackState.REPLIED -> REPLIED
      com.example.phone.DotTrackState.UNCERTAIN -> UNCERTAIN
      com.example.phone.DotTrackState.FAILED -> ERROR
    }

    /** The indicator beside the route's own status label in recent activity. */
    fun ofRoute(state: com.example.phone.RouteState): CarbonActivity = when (state) {
      com.example.phone.RouteState.ASKING -> AWAITING
      com.example.phone.RouteState.UNCERTAIN -> UNCERTAIN
      com.example.phone.RouteState.QUEUED -> SENDING
      com.example.phone.RouteState.HANDED_OFF, com.example.phone.RouteState.DELIVERED -> DELIVERED
      com.example.phone.RouteState.ANSWERED -> REPLIED
      com.example.phone.RouteState.FAILED -> ERROR
      com.example.phone.RouteState.CANCELLED -> AVAILABLE
    }

    /**
     * 1.81.0: a function in the Centro de salud. Only a check that passed is [CONFIRMED]; available but unchecked,
     * limited or without a current check is [UNCERTAIN]; a problem is [ERROR]; what the person turned off or the phone
     * cannot do draws nothing ([AVAILABLE]). [checking]: a check of it is running now ([VERIFYING]).
     */
    internal fun ofHealth(state: com.example.phone.HealthState, checking: Boolean = false): CarbonActivity = when {
      checking -> VERIFYING
      state == com.example.phone.HealthState.VERIFIED -> CONFIRMED
      state == com.example.phone.HealthState.OFF || state == com.example.phone.HealthState.UNSUPPORTED -> AVAILABLE
      state.isProblem -> ERROR
      else -> UNCERTAIN
    }

    /** 1.103.0: the conclusion of the Centro de salud, with the same meanings as [ofHealth]. */
    internal fun ofVerdict(verdict: com.example.phone.HealthVerdict): CarbonActivity = when (verdict) {
      com.example.phone.HealthVerdict.VERIFIED -> CONFIRMED
      com.example.phone.HealthVerdict.DISABLED, com.example.phone.HealthVerdict.UNSUPPORTED -> AVAILABLE
      com.example.phone.HealthVerdict.FAILING, com.example.phone.HealthVerdict.DEGRADED, com.example.phone.HealthVerdict.BLOCKED -> ERROR
      else -> UNCERTAIN
    }

    /**
     * 1.81.0: the dictation card. The microphone open is [LISTENING]; phrases still being written, recovered or the last
     * ones while it finishes are [TRANSCRIBING]; «IA» reworking the text is [INTERPRETING]. Once done, a dictation with
     * phrases that could not be recovered is [UNCERTAIN] (the text is partial), an error with no text is [ERROR], and a
     * complete one draws nothing: a dictation is not an action, there is nothing to confirm.
     */
    fun ofDictation(state: com.example.speech.DictationController.State): CarbonActivity = when {
      state.rewriting -> INTERPRETING
      state.phase == com.example.speech.DictationController.Phase.LISTENING ->
        if (state.recovering > 0 || (state.pending > 0 && !state.hearing)) TRANSCRIBING else LISTENING
      state.phase == com.example.speech.DictationController.Phase.FINISHING -> TRANSCRIBING
      state.phase == com.example.speech.DictationController.Phase.OFF -> AVAILABLE
      state.incomplete || state.failed > 0 -> if (state.text.isBlank()) ERROR else UNCERTAIN
      state.error != null && state.text.isBlank() -> ERROR
      else -> AVAILABLE
    }
  }
}

/**
 * The status the panel shows while it sends a request to the agent (1.78.0). One function writes it and one reads it,
 * so Carbon Alive tells «sending» from «executing» without a new state: the text is the one the panel always showed.
 */
object AgentSendStatus {
  private const val PREFIX = "Enviando a "

  fun of(agent: String): String = "$PREFIX$agent…"

  fun matches(status: String?): Boolean = status?.startsWith(PREFIX) == true
}
