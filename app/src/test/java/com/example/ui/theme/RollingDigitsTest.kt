package com.example.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class RollingDigitsTest {
  @Test
  fun `cells are keyed from the right`() {
    assertEquals(listOf(RollingCell(3, '0'), RollingCell(2, ':'), RollingCell(1, '0'), RollingCell(0, '9')),
      rollingCells("0:09"))
  }

  @Test
  fun `only the changed digit rolls`() {
    assertEquals(setOf(0), rollingChanges("0:09", "0:08"))
    assertEquals(setOf(0, 1), rollingChanges("0:09", "0:10"))
    assertEquals(setOf(0), rollingChanges("0.8", "0.7"))
  }

  @Test
  fun `a longer number keeps the units and the suffix in place`() {
    // «9 s» → «10 s»: the space and the «s» keep their keys; the units change and a tens cell appears.
    assertEquals(setOf(2, 3), rollingChanges("9 s", "10 s"))
    assertEquals(setOf(0, 1, 3, 4), rollingChanges("9:59", "10:00"))
  }

  @Test
  fun `the same text changes nothing`() {
    assertEquals(emptySet<Int>(), rollingChanges("3 s", "3 s"))
    assertEquals(setOf(0, 1), rollingChanges("", "ab"))
  }

  @Test
  fun `a datum rolls its digits up from zero and leaves the rest still (1_41_0)`() {
    // «24°»: two digits, the degree sign is not listed.
    assertEquals(listOf(Triple(0, 0, 0f), Triple(1, 0, 0f)), rollInFrames("24°", 0f))
    assertEquals(listOf(Triple(0, 1, 0f), Triple(1, 2, 0f)), rollInFrames("24°", 0.5f))
    assertEquals(listOf(Triple(0, 2, 0f), Triple(1, 4, 0f)), rollInFrames("24°", 1f))
    val half = rollInFrames("−5 %", 0.3f).single()
    assertEquals(1, half.first)
    assertEquals(1, half.second)
    assertEquals(0.5f, half.third, 0.001f)
  }
}
