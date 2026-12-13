package com.example.phone

import org.junit.Assert.*
import org.junit.Test

class ExternalRoutingPolicyTest {
  private val policy = ExternalRoutingPolicy()
  private fun verdict(choice: String, p: Double, unconditional: Double = .99, safety: Double = .99, runnerUp: Double = 0.0) =
    policy.decide(SemanticDecision(choice, p, p, unconditional, safety, runnerUp))

  @Test fun thresholdsSeparateAutomaticConfirmedAndChosenDelivery() {
    assertEquals(ExternalRoutingPolicy.Verdict(DeliveryMode.AUTO, ExternalReason.CLASSIFIED), verdict("general_query", .95))
    assertEquals(ExternalRoutingPolicy.Verdict(DeliveryMode.CONFIRM, ExternalReason.LOW_CONFIDENCE), verdict("delegated_task", .949))
    assertEquals(ExternalRoutingPolicy.Verdict(DeliveryMode.CONFIRM, ExternalReason.LOW_CONFIDENCE), verdict("delegated_task", .85))
    assertEquals(ExternalRoutingPolicy.Verdict(DeliveryMode.CHOOSE, ExternalReason.LOW_CONFIDENCE), verdict("general_query", .849))
  }

  @Test fun theLowerOfProbabilityAndConfidenceCounts() {
    assertEquals(DeliveryMode.CONFIRM, policy.decide(SemanticDecision("general_query", .99, .9, .99, .99)).mode)
  }

  @Test fun aNearTieOrAnUnverifiedNowNeverDeliversUnasked() {
    assertEquals(DeliveryMode.CONFIRM, verdict("general_query", .99, runnerUp = .5).mode)
    assertEquals(DeliveryMode.AUTO, verdict("general_query", .99, runnerUp = .49).mode)
    assertEquals(ExternalRoutingPolicy.Verdict(DeliveryMode.CONFIRM, ExternalReason.UNVERIFIED_SAFETY), verdict("general_query", .99, unconditional = .9))
    assertEquals(ExternalRoutingPolicy.Verdict(DeliveryMode.CONFIRM, ExternalReason.UNVERIFIED_SAFETY), verdict("general_query", .99, safety = .9))
  }

  @Test fun categoriesWithoutADestinationAlwaysAsk() {
    for (choice in listOf("ambiguous", "unsupported", "torch_on"))
      assertEquals(choice, ExternalRoutingPolicy.Verdict(DeliveryMode.CHOOSE, ExternalReason.AMBIGUOUS), verdict(choice, .99))
  }

  @Test fun thresholdsAreAdjustableButCoherent() {
    val strict = ExternalRoutingPolicy(autoThreshold = .99, confirmThreshold = .9)
    assertEquals(DeliveryMode.CONFIRM, strict.decide(SemanticDecision("general_query", .97, .97, .99, .99)).mode)
    assertThrows(IllegalArgumentException::class.java) { ExternalRoutingPolicy(autoThreshold = .8, confirmThreshold = .9) }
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
