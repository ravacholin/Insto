package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The voice wave's history (1.42.0): oldest first, a fixed size, and a flat start. */
class LevelHistoryTest {
  @Test fun `it starts full of the floor, never empty`() {
    val history = LevelHistory()
    assertEquals(48, history.capacity)
    assertEquals(List(48) { 0f }, history.toList())
    assertEquals(List(4) { 0.1f }, LevelHistory(4, floor = 0.1f).toList())
  }

  @Test fun `the newest level is last and the oldest leaves first`() {
    val history = LevelHistory(3)
    history.push(0.2f)
    assertEquals(listOf(0f, 0f, 0.2f), history.toList())
    history.push(0.5f)
    history.push(0.9f)
    assertEquals(listOf(0.2f, 0.5f, 0.9f), history.toList())
    history.push(0.4f)
    assertEquals("past the capacity the oldest goes", listOf(0.5f, 0.9f, 0.4f), history.toList())
    assertEquals(0.5f, history[0])
    assertEquals(0.4f, history[2])
  }

  @Test fun `a reset starts flat again`() {
    val history = LevelHistory(3)
    repeat(5) { history.push(it / 10f) }
    history.reset()
    assertEquals(listOf(0f, 0f, 0f), history.toList())
    history.push(0.7f)
    assertEquals(listOf(0f, 0f, 0.7f), history.toList())
  }
}
