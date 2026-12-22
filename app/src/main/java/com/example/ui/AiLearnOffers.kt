package com.example.ui

import android.app.Application
import com.example.data.LearnedPhraseStore
import com.example.phone.AiLearnPolicy
import com.example.phone.AiOutcomeTracker
import com.example.phone.InterpretationRequest
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import com.example.runCatchingCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «¿La próxima vez lo hago sin IA?» (1.40.0): after a request the model resolved ran well ([AiOutcomeTracker.Event.Resolved]),
 * the result card offers to keep the phrase as a learned one ([LearnedPhraseStore.teach]), generalized when the store can
 * generalize its value. The chip is not offered again for a phrase ignored twice or marked «No preguntar por esto».
 * Eligibility is [AiLearnPolicy]; this controller only ties it to the panel's state.
 */
internal class AiLearnOffers(
  app: Application,
  private val scope: CoroutineScope,
  private val phrases: LearnedPhraseStore,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val excluded: () -> Boolean,
) {


  private data class Candidate(val text: String, val key: String, val command: PhoneCommand)

  private val declines by lazy { AiLearnPolicy.store(app) }
  private var candidate: Candidate? = null
  /** The card the chip was shown on, until the person taps it or the card goes. */
  private var shown: Pair<Long, Candidate>? = null

  /** Events of one execution; a [AiOutcomeTracker.Event.Resolved] may become an offer. */
  fun consider(events: List<AiOutcomeTracker.Event>) {
    val resolved = events.filterIsInstance<AiOutcomeTracker.Event.Resolved>().lastOrNull() ?: return
    if (excluded()) return
    if (!AiLearnPolicy.eligible(resolved.command, resolved.origin, chain = false, correction = false)) return
    val key = LearnedPhraseStore.key(InterpretationRequest(resolved.text)) ?: return
    scope.launch {
      val offers = withContext(Dispatchers.IO) {
        runCatchingCancellable {
          val known = phrases.lookup(InterpretationRequest(resolved.text))
          declines.read().offers(key) && !AiLearnPolicy.ambiguous(resolved.command, listOfNotNull(known)) &&
            known == null
        }.getOrDefault(false)
      }
      if (offers) { candidate = Candidate(resolved.text, key, resolved.command); observe(floatingState.value) }
    }
  }

  /** Called with every new panel state: shows the chip on the card that follows the offer, counts it ignored when the card goes. */
  fun observe(state: FloatingAssistantState) {
    val card = state.resultCard
    val current = shown
    if (current != null && card?.id != current.first) {
      shown = null
      val key = current.second.key
      scope.launch(Dispatchers.IO) { runCatching { declines.update { it.ignore(key) } } }
    }
    val next = candidate ?: return
    if (card == null || excluded()) return
    candidate = null
    shown = card.id to next
    if (floatingState.value.resultCard?.id == card.id) floatingState.value = floatingState.value.copy(learnOffer = LearnOffer(card.id, next.text))
  }

  /** The chip was tapped: the phrase resolves on the phone from now on. */
  fun accept(): Boolean {
    val (_, offer) = shown ?: return false
    shown = null
    floatingState.value = floatingState.value.copy(learnOffer = null)
    scope.launch {
      val saved = withContext(Dispatchers.IO) {
        runCatchingCancellable {
          val generalize = phrases.canGeneralize(LearnedPhraseStore.Entry(offer.key, offer.command, 0, 0, LearnedPhraseStore.Source.MANUAL))
          phrases.teach(offer.key, offer.command, target = offer.text, display = offer.text, generalize = generalize).also {
            if (it) declines.update { d -> d.accepted(offer.key) }
          }
        }.getOrDefault(false)
      }
      if (saved) LocalCounters.add(LocalCounters.Key.AI_PHRASE_LEARNED)
    }
    return true
  }

  /** Long press: «No preguntar por esto». */
  fun never(): Boolean {
    val (_, offer) = shown ?: return false
    shown = null
    floatingState.value = floatingState.value.copy(learnOffer = null)
    scope.launch(Dispatchers.IO) { runCatching { declines.update { it.neverAsk(offer.key) } } }
    return true
  }

  fun forget() { candidate = null }
}
