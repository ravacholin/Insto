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
    // The band where a phone action is verified (.85–.95) is still delivered: no confirmation the owner did not want.
    assertEquals(auto, verdict("general_query", .85, runnerUp = .15))
    // A condition only holds phone actions: «si llueve mañana, ¿conviene llevar paraguas?» is still a question.
    assertEquals(auto, verdict("general_query", .99, unconditional = .5, safety = .5))
  }

  @Test fun aDestinationDecisionsIsUnsureOfIsSuggestedNotSent() {
    val confirm = ExternalRoutingPolicy.Verdict(DeliveryMode.CONFIRM, ExternalReason.LOW_CONFIDENCE)
    // A near tie between ChatGPT and the agent.
    assertEquals(confirm, verdict("general_query", .6, runnerUp = .4))
    assertEquals(confirm, verdict("delegated_task", .84, runnerUp = .16))
    // The declared confidence counts as much as the probability.
    assertEquals(confirm, policy.decide(SemanticDecision("delegated_task", .97, .7, .99, .99, .03)))
  }

  @Test fun theLineIsTheOneLocalActionsAlreadyUse() {
    // Same threshold as DecisionsPolicy, not a second number: a stricter router policy moves both.
    val strict = ExternalRoutingPolicy(DecisionsPolicy(simpleThreshold = .94, verificationThreshold = .9))
    assertEquals(DeliveryMode.CONFIRM, strict.decide(SemanticDecision("general_query", .88, .88, .99, .99)).mode)
    assertEquals(DeliveryMode.AUTO, policy.decide(SemanticDecision("general_query", .88, .88, .99, .99)).mode)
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
