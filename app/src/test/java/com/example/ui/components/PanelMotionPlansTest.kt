package com.example.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure plans behind the 1.41.0 motion: the heard phrase word by word and the list keeping what leaves. */
class PanelMotionPlansTest {
  @Test
  fun `the quotes come first, then one word after the other`() {
    val plan = wordRevealPlan("poné una alarma")
    // «poné una alarma»: both quotes at 0, then the words 30 ms apart.
    assertEquals(RevealSpan(0, 1, 0), plan[0])
    assertEquals(RevealSpan(16, 17, 0), plan[1])
    assertEquals(listOf(RevealSpan(1, 5, 30), RevealSpan(6, 9, 60), RevealSpan(10, 16, 90)), plan.drop(2))
  }

  @Test
  fun `a long phrase never takes much more than 600 ms`() {
    val plan = wordRevealPlan((1..40).joinToString(" ") { "palabra$it" })
    // Quotes + 19 words one by one + the rest together.
    assertEquals(2 + REVEAL_MAX_WORDS, plan.size)
    assertTrue(plan.maxOf { it.delayMs } <= REVEAL_LAST_START_MS)
    // The last piece runs to the closing quote.
    assertEquals(plan[1].start, plan.last().end)
  }

  @Test
  fun `an empty phrase only has its quotes`() {
    assertEquals(2, wordRevealPlan("").size)
  }

  @Test
  fun `a leaving item stays where it was`() {
    assertEquals(listOf("a", "b", "c"), keepLeaving(listOf("a", "b", "c"), listOf("a", "c")))
    assertEquals(listOf("a", "b", "c"), keepLeaving(listOf("a", "b", "c"), listOf("b", "c")))
    assertEquals(listOf("a", "b", "x"), keepLeaving(listOf("a", "b"), listOf("x")))
    assertEquals(listOf("n", "a", "b"), keepLeaving(listOf("a", "b"), listOf("n", "a", "b")))
  }
}
