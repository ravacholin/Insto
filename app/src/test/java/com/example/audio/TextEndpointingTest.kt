package com.example.audio

import com.example.audio.VoiceSessionPolicy.Companion.FRAME_MS
import com.example.audio.VoiceSessionPolicy.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.72.0: Gemini Live's text as a hint for the end of the recording ([VoiceSessionPolicy.textHint]). Simulated time,
 * one VAD decision per 20 ms frame; the hint is set per frame, as the capture does.
 */
class TextEndpointingTest {
  /**
   * Speech in [0, speechEnd], then silence; [hint] gives the hint at each time (null: none). Returns the time of the
   * first SEND and the policy.
   */
  private fun run(speechEnd: Long, hint: (Long) -> TextEndpointHint?, speech: (Long) -> Boolean = { it <= speechEnd }):
    Pair<Long?, VoiceSessionPolicy> {
    val policy = VoiceSessionPolicy()
    var time = 0L
    while (time <= speechEnd + 4_000) {
      policy.textHint(hint(time), time)
      if (policy.update(time, speech(time)) == State.SEND) return time to policy
      time += FRAME_MS
    }
    return null to policy
  }

  private val order = TextEndpointHint("Prendé la linterna.", final = true, recognized = true)

  @Test fun `without a hint the end is the usual one`() {
    val (send, policy) = run(1_000, { null })
    assertEquals(1_000 + VoiceSessionPolicy.SHORT_TRAILING_MS, send)
    assertNull(policy.endedBy)
  }

  @Test fun `a final recognized order stable after the speech ends sooner`() {
    // Live makes the text final 300 ms after the voice; it stays unchanged.
    val (send, policy) = run(1_000, { if (it >= 1_300) order else null })
    assertEquals(1_000 + VoiceSessionPolicy.TEXT_TRAILING_MS, send)
    assertEquals(VoiceSessionPolicy.TextEffect.EARLY, policy.endedBy)
  }

  @Test fun `the text must stay unchanged for the stable time`() {
    // Final at 1700 ms: stable from 2000 ms, past the 800 ms of silence already; the end comes at stability.
    val (send, _) = run(1_000, { if (it >= 1_700) order else null })
    assertEquals(1_700 + VoiceSessionPolicy.TEXT_STABLE_MS, send)
  }

  @Test fun `provisional unrecognized or old text never shortens the wait`() {
    for (hint in listOf(order.copy(final = false), order.copy(recognized = false), order.copy(text = "Prendé la linterna"))) {
      val (send, policy) = run(1_000, { if (it >= 1_300) hint else null })
      assertEquals(hint.toString(), 1_000 + VoiceSessionPolicy.SHORT_TRAILING_MS, send)
      assertNull(policy.endedBy)
    }
    // A text that arrived before the last speech does not cover it.
    val (send, _) = run(1_000, { if (it >= 600) order else null })
    assertEquals(1_000 + VoiceSessionPolicy.SHORT_TRAILING_MS, send)
  }

  @Test fun `after a hesitation or in a long utterance the text does not shorten the wait`() {
    // 700 ms pause inside the utterance (a hesitation), then speech again until 2000 ms.
    val (send, _) = run(2_000, { if (it >= 2_300) order else null }, speech = { it <= 800 || it in 1_500..2_000 })
    assertTrue(send!! >= 2_000 + VoiceSessionPolicy.SHORT_TRAILING_MS)
    // Medium span (≥ 4 s): its own trailing silence, unchanged.
    val (medium, _) = run(5_000, { if (it >= 5_300) order else null })
    assertEquals(5_000 + VoiceSessionPolicy.MEDIUM_TRAILING_MS, medium)
  }

  @Test fun `a sentence that cannot end there waits longer`() {
    val unfinished = TextEndpointHint("Poné una alarma para", final = true, recognized = false)
    val (send, policy) = run(1_000, { if (it >= 1_300) unfinished else null })
    assertEquals(1_000 + VoiceSessionPolicy.MAX_ADAPTIVE_MS, send)
    assertEquals(VoiceSessionPolicy.TextEffect.LONGER, policy.endedBy)
    // The rest arrives within that wait: the recording goes on.
    val (later, _) = run(2_600, { time -> when {
      time >= 2_900 -> order
      time >= 1_300 -> unfinished
      else -> null
    } }, speech = { it <= 1_000 || it in 2_000..2_600 })
    assertTrue(later!! > 2_600)
  }

  @Test fun `unfinished endings are prepositions articles conjunctions clitics and commas`() {
    for (text in listOf("Poné una alarma para", "llamá a", "Decile que", "no me", "Poné música de,", "prendé la luz y", "Abrí el"))
      assertTrue(text, TextEndpointHint.unfinished(text))
    for (text in listOf("Prendé la linterna.", "Pausá", "llamá a Ana", "¿Qué hora es?", "Poné música de Coldplay", "", "subí el volumen"))
      assertFalse(text, TextEndpointHint.unfinished(text))
  }

  @Test fun `the same hint does not restart its stability`() {
    val policy = VoiceSessionPolicy()
    var time = 0L
    while (time <= 1_000) { policy.update(time, true); time += FRAME_MS }
    policy.textHint(order, 1_300)
    // An equal hint, set again on every frame, keeps the first time.
    policy.textHint(order.copy(), 1_500)
    assertEquals(VoiceSessionPolicy.TEXT_TRAILING_MS, policy.trailingSilenceMs(1_600))
    // A different text restarts it.
    policy.textHint(order.copy(text = "Prendé la linterna ya."), 1_700)
    assertEquals(VoiceSessionPolicy.SHORT_TRAILING_MS, policy.trailingSilenceMs(1_800))
  }
}
