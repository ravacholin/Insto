package com.example.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.88.0: a bar of the recording wave never throws, whatever is left of the canvas. */
class RecordingWaveTest {
  @Test fun `an empty or short canvas draws what fits and a normal one is as it was`() {
    val shares = listOf(0.18f, 0.5f, 1f)
    for (share in shares) {
      assertEquals(0f, waveBarHeight(0f, 6f, share), 0f)
      assertEquals(0f, waveBarHeight(-3f, 6f, share), 0f)
      assertEquals(4f, waveBarHeight(4f, 6f, share), 0f)
      assertEquals((42f * share).coerceIn(6f, 42f), waveBarHeight(42f, 6f, share), 0f)
    }
  }
}
