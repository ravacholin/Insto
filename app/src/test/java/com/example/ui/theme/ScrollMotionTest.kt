package com.example.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.42.0: the scroll fade's edges and the once-per-card cascade, as plain logic. */
class ScrollMotionTest {
  @Test fun noScrollDrawsNoFadedEdge() {
    assertEquals(0f to 0f, scrollFadeTargets(canScrollBackward = false, canScrollForward = false))
  }

  @Test fun eachEdgeFadesOnlyWhereSomethingIsHidden() {
    assertEquals(0f to 1f, scrollFadeTargets(canScrollBackward = false, canScrollForward = true))
    assertEquals(1f to 0f, scrollFadeTargets(canScrollBackward = true, canScrollForward = false))
    assertEquals(1f to 1f, scrollFadeTargets(canScrollBackward = true, canScrollForward = true))
  }

  @Test fun cascadeStaggersFromItsStartAndNeverReplays() {
    val cascade = Cascade.startedAt(1_000L)
    assertEquals(0, cascade.delayFor(0, 1_000L))
    assertEquals(3 * InstoMotion.Stagger, cascade.delayFor(3, 1_000L))
    // Composed later (a lazy row scrolled back, a rotation): only what is left of its turn, then nothing.
    assertEquals(3 * InstoMotion.Stagger - 100, cascade.delayFor(3, 1_100L))
    assertNull(cascade.delayFor(3, 1_000L + 3 * InstoMotion.Stagger + InstoMotion.Long))
  }

  @Test fun onlyTheFirstEightWaitAndStillMeansNoDelay() {
    val cascade = Cascade.startedAt(0L)
    assertEquals(7 * InstoMotion.Stagger, cascade.delayFor(Cascade.MAX_DELAYED - 1, 0L))
    assertNull(cascade.delayFor(Cascade.MAX_DELAYED, 0L))
    assertNull(Cascade.Still.delayFor(0, 0L))
  }
}
