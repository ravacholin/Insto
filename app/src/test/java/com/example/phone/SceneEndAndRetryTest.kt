package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.95.0: the music after a scene, and what calling the same scene again runs. JVM only. */
class SceneEndAndRetryTest {
  @Test fun `the music the scene paused comes back only when the person ends it`() {
    assertTrue(SceneRestore.resumesMusic("com.musica", "com.musica", byPerson = true))
    assertFalse("its time or its condition", SceneRestore.resumesMusic("com.musica", "com.musica", byPerson = false))
    assertFalse("nothing was paused", SceneRestore.resumesMusic("com.musica", null, byPerson = true))
  }

  @Test fun `the rest is put back the same way however it ends`() {
    assertEquals(80, SceneRestore.back(previous = 80, applied = 20, current = 20))
    assertEquals(null, SceneRestore.back(previous = 80, applied = 20, current = 50))
  }

  private fun lease(vararg steps: SceneStepResult) = SceneLease("Clase", 0, 0, SceneState(), steps = steps.toList())

  @Test fun `calling it again runs what failed and never the timer that already started`() {
    val lease = lease(SceneStepResult(0, "Brillo", false), SceneStepResult(1, "Temporizador", true), SceneStepResult(2, "Abrir", false))
    assertEquals(setOf(0, 2), SceneLeases.pending(lease, 3))
  }

  @Test fun `after a process that died in the middle, the timer it had started is not repeated`() {
    assertEquals(setOf(1, 2), SceneLeases.pending(lease(SceneStepResult(0, "Temporizador", true)), 3))
    assertEquals("a new scene runs whole", setOf(0, 1, 2), SceneLeases.pending(lease(), 3))
  }
}
