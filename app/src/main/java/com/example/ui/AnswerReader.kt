package com.example.ui

import com.example.phone.ActionResultCard
import com.example.phone.InfoAnswer
import com.example.speech.AnswerSpeech
import com.example.speech.AnswerSpeechContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Reads the panel's answers aloud (1.39.0) as they appear: an info card (weather, agenda, reminders, battery, the
 * day's briefing) or a final result card, once each. What may be read is decided by [AnswerSpeechContent]; whether
 * now, by the setting and the phone ([com.example.speech.AnswerSpeechPolicy] inside [AnswerSpeech]).
 */
internal class AnswerReader(
  scope: CoroutineScope,
  state: StateFlow<FloatingAssistantState>,
  private val speech: AnswerSpeech,
  private val speakableCard: (ActionResultCard) -> Boolean,
  private val briefing: (InfoAnswer) -> Boolean,
  /** The reading ended whole (1.40.0): the follow-up listening may start. */
  private val onSpoken: () -> Unit = {},
  private val onInfoAnswer: (InfoAnswer) -> Unit = {},
) {
  private var lastAnswer: InfoAnswer? = null
  private var lastCard: Long? = null

  init {
    scope.launch { state.collect(::observe) }
  }

  private fun observe(s: FloatingAssistantState) {
    // The briefing completed with its late weather is the same card, and so is a rain completed with the radar (1.126.0): read once.
    val previous = lastAnswer
    val answer = s.answer?.takeIf { it !== previous && !(previous != null && briefing(previous) && it.label == previous.label) &&
      !it.completes(previous) }
    lastAnswer = s.answer
    s.answer?.takeIf {
      it !== previous && it.draft == null && it.draftAction == null && s.sourceContext == null &&
        !s.contextImage && !s.screenshotSelected && s.attachment == null
    }
      ?.let(onInfoAnswer)
    val card = s.resultCard?.takeIf { !it.verifying && it.id != lastCard && speakableCard(it) }
    if (card != null) lastCard = card.id
    if (answer == null && card == null) return
    val cardText = card?.let { listOfNotNull(it.title, it.line, it.reason, it.note).joinToString(". ") }
    val (text, kind) = AnswerSpeechContent.pick(answer?.label, answer?.spoken, answer?.let(briefing) == true, cardText,
      shared = s.sourceContext != null) ?: return
    speech.answer(text, kind, onDone = onSpoken)
  }
}
