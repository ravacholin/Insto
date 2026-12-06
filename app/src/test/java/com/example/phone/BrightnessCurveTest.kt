package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessCurveTest {
  @Test fun `ends stay the minimum and the maximum`() {
    assertEquals(0, BrightnessCurve.setting(0))
    assertEquals(255, BrightnessCurve.setting(100))
    assertEquals(0, BrightnessCurve.setting(-5))
    assertEquals(255, BrightnessCurve.setting(140))
  }

  @Test fun `half of the bar is the perceptual half, not 128`() {
    // AOSP: the bar's middle is HLG 1 of 12, a twelfth of the linear range.
    assertEquals(21, BrightnessCurve.setting(50))
    assertTrue(BrightnessCurve.setting(50) < 255 * 50 / 100)
  }

  @Test fun `the curve never goes down`() {
    val values = (0..100).map { BrightnessCurve.setting(it) }
    values.zipWithNext().forEach { (a, b) -> assertTrue("$a > $b", a <= b) }
  }

  @Test fun `before Android 9 the bar was linear`() {
    assertEquals(127, BrightnessCurve.setting(50, perceptual = false))
    assertEquals(255, BrightnessCurve.setting(100, perceptual = false))
  }
}
