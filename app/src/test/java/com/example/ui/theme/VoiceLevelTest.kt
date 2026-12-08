package com.example.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLevelTest {
  /** Runs the follower at 60 fps for [millis] towards [target]. */
  private fun run(from: Float, target: Float, millis: Int): Float {
    var level = from
    repeat(millis / 16) { level = VoiceLevel.follow(level, target, 16) }
    return level
  }

  @Test fun risesQuicklyWithTheVoice() {
    // About one rise constant: most of the way up.
    assertTrue(run(0f, 1f, 64) > 0.6f)
    assertTrue(run(0f, 1f, 300) > 0.99f)
  }

  @Test fun fallsSlowerThanItRises() {
    val up = run(0f, 1f, 64)
    val down = 1f - run(1f, 0f, 64)
    assertTrue(up > 2 * down)
    // After the fall constant it still glows a little.
    assertTrue(run(1f, 0f, 256) in 0.2f..0.5f)
  }

  @Test fun silenceTurnsItOffForGood() {
    assertEquals(0f, run(1f, 0f, 3000), 0f)
    assertEquals(0f, VoiceLevel.follow(0.001f, 0f, 16), 0f)
  }

  @Test fun staysInRangeAndIgnoresNoTime() {
    assertEquals(1f, run(0f, 7f, 2000), 0.0001f)
    assertEquals(0.4f, VoiceLevel.follow(0.4f, 1f, 0), 0f)
    assertEquals(0f, VoiceLevel.follow(0f, -3f, 16), 0f)
  }

  @Test fun aNormalVoiceLightsItAndTheRoomDoesNot() {
    // The recorder's floor (0.08) and room noise: off.
    assertEquals(0f, VoiceLevel.voice(0.08f), 0f)
    assertEquals(0f, VoiceLevel.voice(0.1f), 0f)
    // A normal voice, 0.15 to 0.45: clearly on, near the top for a firm one.
    assertTrue(VoiceLevel.voice(0.15f) > 0.15f)
    assertTrue(VoiceLevel.voice(0.3f) > 0.6f)
    assertEquals(1f, VoiceLevel.voice(0.45f), 0f)
    assertEquals(1f, VoiceLevel.voice(1f), 0f)
  }
}
