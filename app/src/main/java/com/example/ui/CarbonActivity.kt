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
  /** It ran; Android is being asked whether it happened («Comprobando…»). */
  VERIFYING("Comprobando", true),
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
      next == UNCERTAIN -> PhaseHaptic.TICK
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
