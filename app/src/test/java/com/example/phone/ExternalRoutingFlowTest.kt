package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * The destination policy inside the coordinator: Decisions' doubt becomes one confirmation with the suggested
 * destination; a sure choice still goes unasked; choices the person made (learned correction, authorized destination)
 * never consult Decisions nor this policy. Scripted classifiers: no provider, no clock.
 */
class ExternalRoutingFlowTest {
  private val parser = PhoneCommandParser()

  private class Classifier(val decision: SemanticDecision) {
    var calls = 0
    fun coordinator(correction: LearnedCorrection? = null, destination: Destination? = null) =
      GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { calls++; decision }),
        StructuredCommandExtractor { error("No extraction expected") },
        lookupDestination = { destination }, lookupCorrection = { correction })
  }

  private suspend fun route(classifier: Classifier, text: String, correction: LearnedCorrection? = null,
    destination: Destination? = null) =
    classifier.coordinator(correction, destination).interpret(InterpretationRequest(text), parser.parse(text))

  @Test fun anUnsureDestinationIsSuggestedWithOneConfirmation() = runTest {
    val unsure = Classifier(SemanticDecision("delegated_task", .62, .62, .99, .99, .38))
    val result = route(unsure, "fijate lo del turno con la odontóloga")
    assertEquals(InterpretationResult.External(Destination.DOT, DeliveryMode.CONFIRM, DestinationBasis.DECISIONS, .62,
      ExternalReason.LOW_CONFIDENCE), result)
    assertEquals(1, unsure.calls)
  }

  @Test fun aSureDestinationStillLeavesWithoutAsking() = runTest {
    // .88: a phone action would be verified here; a destination is not, so no extra confirmation.
    val sure = Classifier(SemanticDecision("general_query", .88, .88, .99, .99, .12))
    assertEquals(InterpretationResult.External(Destination.CHATGPT, DeliveryMode.AUTO, DestinationBasis.DECISIONS, .88,
      ExternalReason.CLASSIFIED), route(sure, "ayudame a estudiar geografía"))
    // A condition in a task does not hold it: only phone actions wait for a condition.
    val conditional = Classifier(SemanticDecision("delegated_task", .97, .97, .2, .8, .03))
    val result = route(conditional, "fijate si hay turnos libres la semana que viene") as InterpretationResult.External
    assertEquals(Destination.DOT, result.destination)
    assertEquals(DeliveryMode.AUTO, result.mode)
  }

  @Test fun whatThePersonChoseNeverAsksDecisionsNorThePolicy() = runTest {
    val unsure = Classifier(SemanticDecision("general_query", .55, .55, .99, .99, .45))
    assertEquals(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.LEARNED),
      route(unsure, "fijate lo del turno con la odontóloga", LearnedCorrection.External(Destination.DOT)))
    val authorized = route(unsure, "fijate lo del turno con la odontóloga", destination = Destination.DOT)
      as InterpretationResult.External
    assertEquals(DeliveryMode.AUTO, authorized.mode)
    assertEquals(DestinationBasis.LEARNED, authorized.basis)
    // «Preguntale a ChatGPT…» is read by the panel before the coordinator; here, the agent's legacy address.
    val explicit = route(unsure, "Instinct contame si mañana llueve") as InterpretationResult.External
    assertEquals(DestinationBasis.EXPLICIT, explicit.basis)
    assertEquals(DeliveryMode.AUTO, explicit.mode)
    assertEquals(0, unsure.calls)
  }
}
