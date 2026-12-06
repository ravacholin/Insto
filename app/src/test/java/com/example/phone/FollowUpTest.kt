package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpTest {
  private fun facts(headphones: Boolean = false, locked: Boolean = false, streak: Int = 0, excluded: Boolean = false) =
    FollowUpPolicy.Facts(headphones, locked, alarm = false, error = false, excluded = excluded, streak = streak)

  @Test fun privateModeNeedsHeadphonesOrLock() {
    val answer = FollowUpPolicy.Trigger.SPOKEN_ANSWER
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.PRIVATE, answer, facts()))
    assertTrue(FollowUpPolicy.reopen(FollowUpMode.PRIVATE, answer, facts(headphones = true)))
    assertTrue(FollowUpPolicy.reopen(FollowUpMode.PRIVATE, answer, facts(locked = true)))
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.NEVER, answer, facts(headphones = true)))
    assertEquals(FollowUpMode.PRIVATE, FollowUpMode.of(null))
  }

  @Test fun neverAfterAMessageNorMoreThanThreeInARow() {
    val answer = FollowUpPolicy.Trigger.SPOKEN_ANSWER
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.ALWAYS, answer, facts(excluded = true)))
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.ALWAYS, answer, facts(streak = FollowUpPolicy.MAX_STREAK)))
    assertTrue(FollowUpPolicy.reopen(FollowUpMode.ALWAYS, answer, facts(streak = FollowUpPolicy.MAX_STREAK - 1)))
  }

  @Test fun agendaFollowUps() {
    val agenda = FollowUpContext.agenda(0)
    assertEquals(FollowUp.Request("¿qué tengo manana?"), FollowUpResolver.resolve("¿y mañana?", agenda, 1_000))
    assertEquals(FollowUp.Request("¿qué tengo el lunes?"), FollowUpResolver.resolve("¿y el lunes?", agenda, 1_000))
  }

  @Test fun contextExpiresAndOtherPhrasesFollowTheUsualPath() {
    val agenda = FollowUpContext.agenda(0)
    assertNull(FollowUpResolver.resolve("¿y mañana?", agenda, FollowUpResolver.CONTEXT_MILLIS + 1))
    assertNull(FollowUpResolver.resolve("poné una alarma", agenda, 1_000))
    assertNull(FollowUpResolver.resolve("¿y mañana?", null, 1_000))
  }
}
