package com.example.ui

/**
 * The panel's single phase, for display only (pure): what the floating assistant is doing, said one way. It reads
 * the state the pipeline already publishes and changes nothing in it. Null: nothing in flight (idle, typing, an
 * audio kept to retry), and the panel shows its usual line.
 */
enum class AssistPhase(val label: String) {
  LISTENING("Escuchando"),
  RECORDING("Grabando"),
  TRANSCRIBING("Transcribiendo"),
  THINKING("Pensando"),
  EXECUTING("Ejecutando"),
  AWAITING_CONFIRMATION("Esperando tu confirmación"),
  DONE("Listo"),
  ERROR("Error"),
}

/** The touch feedback a phase change asks for; the system's touch-feedback setting still decides. */
enum class PhaseHaptic { TICK, DOUBLE, LONG }

/**
 * What the phase is read from: the panel's state reduced to plain facts, so the rule stays free of Android.
 * [sending] is the busy mode; [transcriptKnown] means the audio already became text; [typedText] that the request was
 * written; [awaitingChoice] a confirmation, a list of apps or contacts or a routine step waiting; [completed] the
 * action finished (its result is on screen).
 */
data class PhaseSignals(
  val listening: Boolean = false,
  val recording: Boolean = false,
  val sending: Boolean = false,
  val deciding: Boolean = false,
  val transcriptKnown: Boolean = false,
  val typedText: Boolean = false,
  val awaitingChoice: Boolean = false,
  val completed: Boolean = false,
  val error: Boolean = false,
)

object AssistPhases {
  fun of(s: PhaseSignals): AssistPhase? = when {
    s.error -> AssistPhase.ERROR
    s.recording -> AssistPhase.RECORDING
    s.listening -> AssistPhase.LISTENING
    s.sending && s.deciding -> AssistPhase.THINKING
    // Voice: until the audio becomes text. A written request never transcribes.
    s.sending && !s.transcriptKnown && !s.typedText -> AssistPhase.TRANSCRIBING
    s.sending -> AssistPhase.EXECUTING
    s.awaitingChoice -> AssistPhase.AWAITING_CONFIRMATION
    s.completed -> AssistPhase.DONE
    else -> null
  }

  /**
   * One touch per change, never on the same phase twice: a short tick when listening (or recording) starts, a double
   * one when it ends well, a long one on an error.
   */
  fun haptic(previous: AssistPhase?, next: AssistPhase?): PhaseHaptic? {
    if (next == previous) return null
    val capturing = setOf(AssistPhase.LISTENING, AssistPhase.RECORDING)
    return when {
      next == AssistPhase.ERROR -> PhaseHaptic.LONG
      next == AssistPhase.DONE -> PhaseHaptic.DOUBLE
      next in capturing && previous !in capturing -> PhaseHaptic.TICK
      else -> null
    }
  }

  /** What TalkBack hears once when the phase changes; [detail] only where it is the point (the result, the error). */
  fun announcement(phase: AssistPhase, detail: String?): String =
    if (detail.isNullOrBlank() || phase !in setOf(AssistPhase.DONE, AssistPhase.ERROR, AssistPhase.AWAITING_CONFIRMATION)) phase.label
    else phase.label + ". " + detail.trim()
}
