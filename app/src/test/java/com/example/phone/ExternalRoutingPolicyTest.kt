package com.example.phone

import org.junit.Assert.*
import org.junit.Test

class ExternalRoutingPolicyTest {
  private val policy = ExternalRoutingPolicy()
  private fun verdict(choice: String, p: Double, unconditional: Double = .99, safety: Double = .99, runnerUp: Double = 0.0) =
    policy.decide(SemanticDecision(choice, p, p, unconditional, safety, runnerUp))

  @Test fun aChosenDestinationIsDeliveredWithoutConfirmation() {
    val auto = ExternalRoutingPolicy.Verdict(DeliveryMode.AUTO, ExternalReason.CLASSIFIED)
    assertEquals(auto, verdict("general_query", .99))
    assertEquals(auto, verdict("delegated_task", .9))
    assertEquals(auto, verdict("general_query", .6, runnerUp = .4))
    assertEquals(auto, verdict("general_query", .99, unconditional = .5, safety = .5))
  }

  @Test fun categoriesWithoutADestinationAlwaysAsk() {
    for (choice in listOf("ambiguous", "unsupported", "torch_on"))
      assertEquals(choice, ExternalRoutingPolicy.Verdict(DeliveryMode.CHOOSE, ExternalReason.AMBIGUOUS), verdict(choice, .99))
  }

  @Test fun aTypedExternalResultCannotDeliverAFailureOrAGuess() {
    val failure = InterpretationResult.Failure(GeminiFailureKind.TIMEOUT, "tardó")
    assertThrows(IllegalArgumentException::class.java) {
      InterpretationResult.External(Destination.DOT, DeliveryMode.AUTO, DestinationBasis.DECISIONS, failure = failure)
    }
    assertThrows(IllegalArgumentException::class.java) {
      InterpretationResult.External(Destination.CHATGPT, DeliveryMode.AUTO, DestinationBasis.FALLBACK)
    }
    assertThrows(IllegalArgumentException::class.java) { InterpretationResult.External(null, DeliveryMode.CONFIRM) }
    assertTrue(InterpretationResult.External.undecided(ExternalReason.TECHNICAL_FAILURE, failure).needsConfirmation)
    assertFalse(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.EXPLICIT).needsConfirmation)
  }
}
