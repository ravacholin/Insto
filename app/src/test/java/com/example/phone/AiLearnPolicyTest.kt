package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiLearnPolicyTest {
  @Test fun neverMessagesChainsOrSharedText() {
    val message = PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola")
    val origin = MissedRequests.Origin()
    assertFalse(AiLearnPolicy.eligible(message, origin, chain = false, correction = false))
    assertFalse(AiLearnPolicy.eligible(PhoneCommand.Dial("Ana"), origin, chain = false, correction = false))
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    assertFalse(AiLearnPolicy.eligible(pause, origin, chain = true, correction = false))
    assertFalse(AiLearnPolicy.eligible(pause, MissedRequests.Origin(shared = true), chain = false, correction = false))
  }

  @Test fun theChipStopsAfterTwoIgnoresOrNever() {
    var d = AiLearnPolicy.Declines()
    assertTrue(d.offers("pausa"))
    d = d.ignore("pausa").ignore("pausa")
    assertFalse(d.offers("pausa"))
    assertFalse(AiLearnPolicy.Declines().neverAsk("x").offers("x"))
    assertEquals(d, AiLearnPolicy.decode(AiLearnPolicy.encode(d)))
  }

  @Test fun activationOnlyWhenReady() {
    val rule = LocalRules.registry.first()
    val ready = AiResolved.RuleStats(matches = 5, matchDays = listOf(1, 2, 3))
    assertTrue(ActivatedRules.canActivate(rule, ready, emptySet()))
    assertFalse(ActivatedRules.canActivate(rule, ready.copy(differences = 1), emptySet()))
    assertFalse(ActivatedRules.canActivate(rule, AiResolved.RuleStats(matches = 4, matchDays = listOf(1, 2, 3)), emptySet()))
    val effective = ActivatedRules.effective(setOf(rule.id))
    assertEquals(LocalRules.State.ACTIVE, effective.first { it.id == rule.id }.state)
    assertEquals(setOf(rule.id), ActivatedRules.decode(ActivatedRules.encode(setOf(rule.id, "no.existe"))))
  }
}
