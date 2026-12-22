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
}
