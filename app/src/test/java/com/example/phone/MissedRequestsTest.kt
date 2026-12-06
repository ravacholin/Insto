package com.example.phone

import com.example.phone.MissedRequests.Ending
import com.example.phone.MissedRequests.Origin
import com.example.phone.MissedRequests.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Lo que no entendí»: what is kept, for how long, and what never is. */
class MissedRequestsTest {
  private val day = 86_400_000L
  private val on = State(enabled = true)

  private fun State.add(text: String, at: Long = 1_000L, reason: RejectionReason? = RejectionReason.NOT_UNDERSTOOD,
    ending: Ending = Ending.REJECTED, origin: Origin = Origin()) =
    MissedRequests.record(this, text, ending, reason, at, origin = origin)

  @Test fun `an unresolved request is kept with its reason`() {
    val state = on.add("poneme la musiquita de la mañana")
    val entry = state.entries.single()
    assertEquals("poneme la musiquita de la mañana", entry.text)
    assertEquals(RejectionReason.NOT_UNDERSTOOD, entry.reason)
    assertEquals(Ending.REJECTED, entry.ending)
    assertEquals(1, on.add("tirame la luz del living", ending = Ending.UNSUPPORTED, reason = RejectionReason.UNAVAILABLE).entries.size)
    assertEquals(1, on.add("prendeme el coso", ending = Ending.CLARIFICATION_CANCELLED, reason = null).entries.size)
  }

  @Test fun `off by default, nothing is kept`() {
    assertTrue(State().add("poneme la musiquita").entries.isEmpty())
  }

  @Test fun `what is never kept`() {
    assertFalse("a negation", MissedRequests.admits("no prendas la luz del living", RejectionReason.NOT_UNDERSTOOD))
    assertFalse("a condition", MissedRequests.admits("prendé la luz cuando llegue", RejectionReason.NOT_UNDERSTOOD))
    assertFalse("a hypothesis", MissedRequests.admits("suponete que prendo la luz", RejectionReason.NOT_UNDERSTOOD))
    assertFalse("a safety refusal", MissedRequests.admits("poneme la musiquita", RejectionReason.UNSAFE_OR_HYPOTHETICAL))
    assertFalse("a blocking condition", MissedRequests.admits("poneme la musiquita", RejectionReason.BLOCKING_CONDITION))
    assertFalse("a shared text", MissedRequests.admits("poneme la musiquita", RejectionReason.NOT_UNDERSTOOD, Origin(shared = true)))
    assertFalse("a dictation", MissedRequests.admits("poneme la musiquita", RejectionReason.NOT_UNDERSTOOD, Origin(dictation = true)))
    assertFalse("a message", MissedRequests.admits("mandale a Ana que llego tarde", RejectionReason.NOT_UNDERSTOOD))
    assertFalse("a quote", MissedRequests.admits("poné «la musiquita»", RejectionReason.NOT_UNDERSTOOD))
    assertFalse("blank", MissedRequests.admits("  ", RejectionReason.NOT_UNDERSTOOD))
    assertFalse("too long", MissedRequests.admits("a".repeat(MissedRequests.MAX_TEXT + 1), RejectionReason.NOT_UNDERSTOOD))
    assertTrue(on.add("no prendas la luz del living").entries.isEmpty())
  }

  @Test fun `the same words in another form are one entry`() {
    val state = on.add("Che, prendeme el coso porfa", at = 1_000).add("prendé el coso", at = 2_000)
    val entry = state.entries.single()
    assertEquals(2, entry.count)
    assertEquals("the latest wording", "prendé el coso", entry.text)
    assertEquals(2_000L, entry.at)
  }

  @Test fun `retention by days and by count`() {
    val old = on.add("poneme la musiquita", at = 0)
    assertTrue("7 days later it is gone", MissedRequests.prune(old, MissedRequests.RETENTION_MILLIS).entries.isEmpty())
    assertEquals(1, MissedRequests.prune(old, MissedRequests.RETENTION_MILLIS - 1).entries.size)
    var many = on
    repeat(MissedRequests.MAX_ENTRIES + 5) { many = many.add("pedido raro número $it", at = 1_000L + it) }
    assertEquals(MissedRequests.MAX_ENTRIES, many.entries.size)
    assertEquals("the newest stay", "pedido raro número ${MissedRequests.MAX_ENTRIES + 4}", many.entries.first().text)
    val later = many.add("otro pedido raro", at = 1_000L + 8 * day)
    assertEquals("the old ones go when a new one comes", 1, later.entries.size)
  }

  @Test fun `ignoring blocks the canonical form`() {
    val state = on.add("prendeme el coso")
    val ignored = MissedRequests.ignore(state, state.entries.single().canonical)
    assertTrue(ignored.entries.isEmpty())
    assertTrue("never kept again, in any form", ignored.add("che, prendé el coso porfa").entries.isEmpty())
    assertEquals(1, ignored.add("otra cosa rara").entries.size)
    val taught = MissedRequests.remove(state, state.entries.single().canonical)
    assertEquals("removing is not blocking", 1, taught.add("prendeme el coso").entries.size)
  }

  @Test fun `turning it off deletes everything`() {
    val state = MissedRequests.ignore(on.add("prendeme el coso").add("otra cosa rara"), "x")
    assertEquals(State(), MissedRequests.enable(state, false))
  }

  @Test fun `turning it off keeps what the AI resolved and the rules on trial`() {
    val ai = AiResolved.record(on.copy(aiEnabled = true), "pará lo que estoy escuchando",
      PhoneCommand.Media(MediaOp.PAUSE), AiStage.DECISIONS, 900, 1_000)
      .let { AiResolved.shadow(it, "media.pause_what_plays", ShadowComparison.Verdict.MATCH, "pará lo que estoy escuchando", 1_000) }
      .add("prendeme el coso")
    val off = MissedRequests.enable(ai, false)
    assertTrue(off.entries.isEmpty())
    assertEquals(ai.aiEntries, off.aiEntries)
    assertEquals(ai.shadow, off.shadow)
    assertEquals(off, MissedRequests.decode(MissedRequests.encode(off)))
  }

  @Test fun `it survives a round trip and the week counts only numbers`() {
    val state = on.add("prendeme el coso", at = 5_000).add("otra cosa rara", at = 6_000, ending = Ending.CLARIFICATION_CANCELLED, reason = null)
      .let { MissedRequests.ignore(it, "algo") }.copy(seenAt = 5_500)
    assertEquals(state, MissedRequests.decode(MissedRequests.encode(state)))
    assertEquals(1, state.fresh())
    assertEquals(mapOf("no entendido" to 1, "aclaración cancelada" to 1), MissedRequests.weekly(state, 7_000))
  }
}
