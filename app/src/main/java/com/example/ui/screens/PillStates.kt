package com.example.ui.screens

import com.example.speech.DictationController
import com.example.ui.AssistPhase

/**
 * Insto Carbon (1.74.0): what the pill's microphone shows, read from the panel's own [AssistPhase]. Display only: no
 * phase is added and nothing in the pipeline changes. Pure, for the tests.
 */
internal enum class MicMotion {
  /** A solid white circle, still. */
  REST,
  /** A ring around the circle that follows the voice's level. */
  LISTENING,
  /** A black wave inside the circle, under its icon. */
  RECORDING,
  /** An arc that runs round the circle's edge: transcribing, thinking or executing. */
  PROCESSING;

  companion object {
    fun of(phase: AssistPhase?): MicMotion = when (phase) {
      AssistPhase.LISTENING -> LISTENING
      AssistPhase.RECORDING -> RECORDING
      AssistPhase.TRANSCRIBING, AssistPhase.THINKING, AssistPhase.EXECUTING -> PROCESSING
      AssistPhase.AWAITING_CONFIRMATION, AssistPhase.DONE, AssistPhase.ERROR, null -> REST
    }

    /** 1.108.0: a dictation in progress moves the circle; otherwise the panel's [phase] does. */
    fun of(phase: AssistPhase?, dictation: DictationController.Phase): MicMotion = when (dictation) {
      DictationController.Phase.LISTENING -> LISTENING
      DictationController.Phase.FINISHING -> PROCESSING
      DictationController.Phase.OFF, DictationController.Phase.DONE -> of(phase)
    }
  }
}

/**
 * Insto Carbon (1.74.0): which part of the pill leads. [VOICE]: the 80 dp microphone. [WRITING]: the field, with a
 * smaller circle (the only send button). [RESULT]: the answer or result, with the controls stepped back. Pure.
 */
internal enum class PillFocus {
  VOICE, WRITING, RESULT;

  /** The primary circle's diameter in dp. */
  val circle: Int get() = if (this == VOICE) PillMetrics.CIRCLE else PillMetrics.CIRCLE_SMALL

  companion object {
    /**
     * [capturing] wins (the voice is what is going on), then a result or answer on screen, then the keyboard: a
     * focused field, written text or a selected capture.
     */
    fun of(capturing: Boolean, showingResult: Boolean, writing: Boolean): PillFocus = when {
      capturing -> VOICE
      showingResult -> RESULT
      writing -> WRITING
      else -> VOICE
    }
  }
}

/**
 * The key of the success flash: the result card's id only when Android confirmed the action ([verified] and no longer
 * [verifying]). «Se lo pasé a la app» or «No pude confirmarlo» never flash. Null: nothing to celebrate.
 */
internal fun confirmedSuccessKey(cardId: Long?, verified: Boolean, verifying: Boolean): Long? =
  cardId?.takeIf { verified && !verifying }

/** Insto Carbon's measures (1.74.0), in dp. */
internal object PillMetrics {
  /** The pill's outer corners; they square off as it stretches into Inicio. */
  const val CORNER = com.example.ui.theme.InstoCarbon.Radius.SURFACE
  /** The field's corners, sunk into the slab. */
  const val FIELD_CORNER = com.example.ui.theme.InstoCarbon.Radius.FIELD
  /** The microphone while the voice leads. */
  const val CIRCLE = 80
  /** The circle while the field or a result leads. */
  const val CIRCLE_SMALL = 56
  /** 1.77.0: the largest the circle gets in Inicio's docked composer. */
  const val CIRCLE_DOCKED = 64
  /** The slab's ambient shadow (a hardware shadow, no blur). */
  const val SHADOW = 18f
}
