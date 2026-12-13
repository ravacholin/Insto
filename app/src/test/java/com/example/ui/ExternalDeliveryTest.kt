package com.example.ui

import com.example.phone.DeliveryMode
import com.example.phone.Destination
import com.example.phone.DestinationBasis
import com.example.phone.ExternalReason
import com.example.phone.GeminiFailureKind
import com.example.phone.InterpretationResult
import org.junit.Assert.*
import org.junit.Test

class ExternalDeliveryTest {
  private fun context(auto: Boolean = true, chatGpt: Boolean = true, local: Boolean = false, dictation: Boolean = false) =
    ExternalDelivery.Context({ auto }, { chatGpt }, local, dictation)
  private val classified = InterpretationResult.External(Destination.CHATGPT, DeliveryMode.AUTO, DestinationBasis.DECISIONS, .99)
  private val explicit = InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.EXPLICIT)

  @Test fun onlyAnAutomaticClassificationWithEverythingInPlaceDelivers() {
    assertEquals(ExternalDelivery.Decision.Deliver(Destination.CHATGPT), ExternalDelivery.decide(classified, context()))
    assertEquals(ExternalDelivery.Decision.Deliver(Destination.DOT),
      ExternalDelivery.decide(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.LOCAL_RULE), context()))
  }

  @Test fun suggestionsUndeterminedDestinationsAndFailuresAlwaysAsk() {
    for (result in listOf(
      classified.copy(mode = DeliveryMode.CONFIRM),
      InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS),
      InterpretationResult.External.undecided(ExternalReason.TECHNICAL_FAILURE,
        InterpretationResult.Failure(GeminiFailureKind.TIMEOUT, "tardó")),
      InterpretationResult.External(Destination.DOT, DeliveryMode.CONFIRM, DestinationBasis.FALLBACK, reason = ExternalReason.FALLBACK),
    )) assertTrue(result.toString(), ExternalDelivery.decide(result, context()) is ExternalDelivery.Decision.Ask)
  }

  @Test fun settingsDictationAndLocalTranscriptionAskUnlessThePersonNamedTheDestination() {
    for (ctx in listOf(context(auto = false), context(dictation = true), context(local = true))) {
      assertTrue(ExternalDelivery.decide(classified, ctx) is ExternalDelivery.Decision.Ask)
      assertEquals(ExternalDelivery.Decision.Deliver(Destination.CHATGPT), ExternalDelivery.decide(explicit, ctx))
    }
  }

  @Test fun anUnavailableDestinationIsSaidAndNeverReplaced() {
    for (result in listOf(classified, explicit)) {
      val decision = ExternalDelivery.decide(result, context(chatGpt = false))
      assertTrue(decision is ExternalDelivery.Decision.Ask)
      assertTrue((decision as ExternalDelivery.Decision.Ask).reason!!.contains("ChatGPT"))
    }
  }
}
