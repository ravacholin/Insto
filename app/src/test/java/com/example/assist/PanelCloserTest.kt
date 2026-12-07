package com.example.assist

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel's way out (1.42.0): one finish whatever happens, a hard limit, and sends never animate. */
@OptIn(ExperimentalCoroutinesApi::class)
class PanelCloserTest {
  private val scope = TestScope()
  private val finishes = mutableListOf<Boolean>()
  private val closer = PanelCloser(scope, { finishes += it })

  @Test fun `repeated closes finish once`() {
    var released = 0
    assertEquals(PanelCloser.Route.ANIMATED, closer.close(resumed = true, reducedMotion = false) { released++ })
    assertTrue(closer.closing)
    assertNull("a second close is ignored", closer.close(resumed = true, reducedMotion = false) { released++ })
    closer.animationEnded()
    closer.animationEnded()
    closer.finishNow()
    scope.advanceTimeBy(1_000)
    scope.runCurrent()
    assertEquals("released once, at the first close", 1, released)
    assertEquals("finished once, after the panel's own exit", listOf(true), finishes)
  }

  @Test fun `the exit finishes after 400 ms even if no frame ends it`() {
    closer.close(resumed = true, reducedMotion = false)
    scope.advanceTimeBy(399)
    scope.runCurrent()
    assertEquals(emptyList<Boolean>(), finishes)
    scope.advanceTimeBy(2)
    scope.runCurrent()
    assertEquals(listOf(true), finishes)
    closer.animationEnded()
    assertEquals("the late end of the animation changes nothing", listOf(true), finishes)
  }

  @Test fun `the end of the animation cancels the limit`() {
    closer.close(resumed = true, reducedMotion = false)
    scope.advanceTimeBy(240)
    closer.animationEnded()
    scope.advanceTimeBy(1_000)
    scope.runCurrent()
    assertEquals(listOf(true), finishes)
  }

  @Test fun `not resumed or with reduced motion it finishes at once, without the own exit`() {
    var released = false
    assertEquals(PanelCloser.Route.DIRECT, closer.close(resumed = false, reducedMotion = false) { released = true })
    assertTrue(released)
    assertEquals(listOf(false), finishes)

    val reduced = mutableListOf<Boolean>()
    val other = PanelCloser(scope, { reduced += it })
    assertEquals(PanelCloser.Route.DIRECT, other.close(resumed = true, reducedMotion = true))
    assertEquals(listOf(false), reduced)
  }

  @Test fun `sends and handoffs finish now, never through the animated exit`() {
    closer.finishNow()
    assertEquals("the theme's transition, at once", listOf(false), finishes)
    assertTrue(closer.closing)
    assertNull("a close after a send does nothing", closer.close(resumed = true, reducedMotion = false))
    scope.advanceTimeBy(1_000)
    scope.runCurrent()
    assertEquals(listOf(false), finishes)
  }

  @Test fun `releasing comes before finishing`() {
    val order = mutableListOf<String>()
    val ordered = PanelCloser(scope, { order += "finish" })
    ordered.close(resumed = false, reducedMotion = false) { order += "release" }
    assertEquals(listOf("release", "finish"), order)
  }
}
