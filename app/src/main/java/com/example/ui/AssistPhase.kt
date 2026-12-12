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

/**
 * The touch feedback a change asks for; the system's touch-feedback setting still decides (always through
 * `View.performHapticFeedback`, never the vibrator). [DOUBLE] is success and [LONG] an error (1.42.0: CONFIRM and
 * REJECT where Android has them); [TOGGLE_ON]/[TOGGLE_OFF] cross out or bring back a list item; [THRESHOLD_ON]/
 * [THRESHOLD_OFF] the back gesture crossing its middle, forwards or back.
 */
enum class PhaseHaptic { TICK, DOUBLE, LONG, TOGGLE_ON, TOGGLE_OFF, THRESHOLD_ON, THRESHOLD_OFF,
  /** 1.78.0: a selector's indicator lands on another option. */
  SEGMENT,
  /** 1.78.0: a drag took hold of something (a sheet, a row that is swiped). */
  DRAG,
}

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
   * one when it ends well, a long one on an error. What each
   * plays on this Android is [feedback].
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

  /**
   * The `HapticFeedbackConstants` to play for [haptic] on Android [sdk], in order (the panel leaves 90 ms between
   * two). Empty: nothing on this version. Success and error use CONFIRM and REJECT from Android 11; before, the
   * constants of before (two ticks, a long press). Toggles use TOGGLE_ON/OFF from Android 14, a tick before. The back
   * gesture's threshold exists only from Android 14, where the gesture reports its progress at all.
   */
  fun feedback(haptic: PhaseHaptic, sdk: Int): List<Int> = when (haptic) {
    PhaseHaptic.TICK -> listOf(CLOCK_TICK)
    PhaseHaptic.DOUBLE -> if (sdk >= 30) listOf(CONFIRM) else listOf(CLOCK_TICK, CLOCK_TICK)
    PhaseHaptic.LONG -> if (sdk >= 30) listOf(REJECT) else listOf(LONG_PRESS)
    PhaseHaptic.TOGGLE_ON -> listOf(if (sdk >= 34) TOGGLE_ON else CLOCK_TICK)
    PhaseHaptic.TOGGLE_OFF -> listOf(if (sdk >= 34) TOGGLE_OFF else CLOCK_TICK)
    PhaseHaptic.THRESHOLD_ON -> if (sdk >= 34) listOf(GESTURE_THRESHOLD_ACTIVATE) else emptyList()
    PhaseHaptic.THRESHOLD_OFF -> if (sdk >= 34) listOf(GESTURE_THRESHOLD_DEACTIVATE) else emptyList()
    PhaseHaptic.SEGMENT -> listOf(if (sdk >= 34) SEGMENT_TICK else CLOCK_TICK)
    PhaseHaptic.DRAG -> when {
      sdk >= 34 -> listOf(DRAG_START)
      sdk >= 30 -> listOf(GESTURE_START)
      else -> emptyList()
    }
  }

  /**
   * 1.78.0 (Carbon Interaction): whether [haptic] plays with [profile]. What says something (a state, a success, an
   * error, a toggle, a threshold) plays in all three; the touches that only
   * accompany a movement are the profile's: a selector's step from Fluid, a drag taking hold only in Kinetic.
   */
  fun allowed(haptic: PhaseHaptic, profile: com.example.ui.theme.MotionProfile): Boolean = when (haptic) {
    PhaseHaptic.SEGMENT -> profile != com.example.ui.theme.MotionProfile.PURE
    PhaseHaptic.DRAG -> profile == com.example.ui.theme.MotionProfile.KINETIC
    else -> true
  }

  /**
   * The back gesture's touch (1.42.0): once when [progress] crosses [BACK_THRESHOLD] forwards, once when it comes back
   * under it; nothing else. [armed] is whether the last touch was the forward one.
   */
  fun backThreshold(armed: Boolean, progress: Float): PhaseHaptic? = when {
    !armed && progress >= BACK_THRESHOLD -> PhaseHaptic.THRESHOLD_ON
    armed && progress < BACK_THRESHOLD -> PhaseHaptic.THRESHOLD_OFF
    else -> null
  }

  const val BACK_THRESHOLD = 0.5f

  // android.view.HapticFeedbackConstants, as values: this file stays free of Android (and of lint's API checks,
  // since the API level is the [sdk] argument).
  private const val LONG_PRESS = 0
  private const val CLOCK_TICK = 4
  private const val CONFIRM = 16
  private const val REJECT = 17
  private const val TOGGLE_ON = 21
  private const val TOGGLE_OFF = 22
  private const val GESTURE_THRESHOLD_ACTIVATE = 23
  private const val GESTURE_THRESHOLD_DEACTIVATE = 24
  private const val GESTURE_START = 12
  private const val DRAG_START = 25
  private const val SEGMENT_TICK = 26

  /** What TalkBack hears once when the phase changes; [detail] only where it is the point (the result, the error). */
  fun announcement(phase: AssistPhase, detail: String?): String =
    if (detail.isNullOrBlank() || phase !in setOf(AssistPhase.DONE, AssistPhase.ERROR, AssistPhase.AWAITING_CONFIRMATION)) phase.label
    else phase.label + ". " + detail.trim()
}
