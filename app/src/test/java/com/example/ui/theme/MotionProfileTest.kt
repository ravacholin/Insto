package com.example.ui.theme

import com.example.ui.AssistPhases
import com.example.ui.PhaseHaptic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Carbon Interaction (1.78.0): the three motion profiles and what reads them. */
class MotionProfileTest {
  @After fun restore() = MotionProfiles.reset()

  @Test fun `Fluid is the default and keeps the house clock`() {
    assertEquals(MotionProfile.FLUID, MotionProfile.DEFAULT)
    assertEquals(MotionProfile.FLUID, MotionProfile.of(null))
    assertEquals(MotionProfile.FLUID, MotionProfile.of("turbo"))
    assertEquals(MotionProfile.KINETIC, MotionProfile.of("kinetic"))
    MotionProfiles.use(MotionProfile.FLUID)
    assertEquals(InstoMotion.SHORT_MS, InstoMotion.Short)
    assertEquals(InstoMotion.MEDIUM_MS, InstoMotion.Medium)
    assertEquals(InstoMotion.LONG_MS, InstoMotion.Long)
    assertEquals(InstoMotion.STAGGER_MS, InstoMotion.Stagger)
  }

  @Test fun `Pure is quicker and still, Kinetic slower and deeper`() {
    MotionProfiles.use(MotionProfile.PURE)
    assertTrue(InstoMotion.Medium < InstoMotion.MEDIUM_MS)
    assertFalse(MotionProfiles.current.cascades)
    assertFalse(MotionProfiles.current.loops)
    MotionProfiles.use(MotionProfile.KINETIC)
    assertTrue(InstoMotion.Medium > InstoMotion.MEDIUM_MS)
    assertTrue(MotionProfile.KINETIC.pressScale < MotionProfile.FLUID.pressScale)
    assertTrue(MotionProfile.FLUID.pressScale < MotionProfile.PURE.pressScale)
    assertTrue(MotionProfile.KINETIC.damping < 1f)
    assertEquals(1f, MotionProfile.PURE.damping)
  }

  @Test fun `a press sinks a big block by its depth and a small one by its scale`() {
    val depth = 2.5f
    // A 400 px card: its edge moves in by the depth, not by a fixed fraction.
    assertEquals(1f - 2f * depth / 400f, InstoIndication.sinkScale(400f, 120f, 1f, MotionProfile.FLUID, depth), 1e-4f)
    // A 48 px icon: never below the profile's scale.
    assertEquals(MotionProfile.FLUID.pressScale, InstoIndication.sinkScale(48f, 48f, 1f, MotionProfile.FLUID, depth), 1e-4f)
    // Half pressed, half the way; not pressed or empty, nothing.
    val full = InstoIndication.sinkScale(48f, 48f, 1f, MotionProfile.KINETIC, 4f)
    assertEquals(1f - (1f - full) / 2f, InstoIndication.sinkScale(48f, 48f, 0.5f, MotionProfile.KINETIC, 4f), 1e-4f)
    assertEquals(1f, InstoIndication.sinkScale(48f, 48f, 0f, MotionProfile.KINETIC, 4f), 0f)
    assertEquals(1f, InstoIndication.sinkScale(0f, 0f, 1f, MotionProfile.KINETIC, 4f), 0f)
  }

  @Test fun `the touches that only accompany a movement follow the profile`() {
    assertFalse(AssistPhases.allowed(PhaseHaptic.SEGMENT, MotionProfile.PURE))
    assertTrue(AssistPhases.allowed(PhaseHaptic.SEGMENT, MotionProfile.FLUID))
    assertFalse(AssistPhases.allowed(PhaseHaptic.DRAG, MotionProfile.FLUID))
    assertTrue(AssistPhases.allowed(PhaseHaptic.DRAG, MotionProfile.KINETIC))
    // What says something plays in all three.
    MotionProfile.entries.forEach { profile ->
      listOf(PhaseHaptic.TICK, PhaseHaptic.DOUBLE, PhaseHaptic.LONG, PhaseHaptic.THRESHOLD_ON).forEach {
        assertTrue("$it in $profile", AssistPhases.allowed(it, profile))
      }
    }
  }

  @Test fun `new touches have constants on every Android Insto supports`() {
    assertEquals(listOf(26), AssistPhases.feedback(PhaseHaptic.SEGMENT, 34))
    assertEquals(listOf(4), AssistPhases.feedback(PhaseHaptic.SEGMENT, 33))
    assertEquals(listOf(25), AssistPhases.feedback(PhaseHaptic.DRAG, 34))
    assertEquals(listOf(12), AssistPhases.feedback(PhaseHaptic.DRAG, 33))
  }
}
