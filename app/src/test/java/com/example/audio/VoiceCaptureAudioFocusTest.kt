package com.example.audio

import com.example.audio.VoiceCaptureAudioFocus.Owner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptureAudioFocusTest {
  private class FakeFocus(var grant: Boolean = true) : VoiceCaptureAudioFocus.Focus {
    var requests = 0
    var abandons = 0
    override fun request(): Boolean { synchronized(this) { requests++ }; return grant }
    override fun abandon() { synchronized(this) { abandons++ } }
  }

  /** Manual clock: [advance] runs what is due. */
  private class FakeTimer : VoiceCaptureAudioFocus.Timer {
    private class Task(val at: Long, val run: () -> Unit)
    var now = 0L
    private val tasks = mutableListOf<Task>()
    override fun schedule(delayMillis: Long, task: () -> Unit): Any =
      synchronized(this) { Task(now + delayMillis, task).also { tasks += it } }
    override fun cancel(token: Any) { synchronized(this) { tasks.remove(token) } }
    fun advance(millis: Long) {
      now += millis
      while (true) {
        val due = synchronized(this) { tasks.filter { it.at <= now }.minByOrNull { it.at }?.also { tasks.remove(it) } } ?: return
        due.run()
      }
    }
  }

  private var enabled = true
  private var rescued = 0
  private val focus = FakeFocus()
  private val timer = FakeTimer()
  private val controller = VoiceCaptureAudioFocus.Controller(focus, timer, { enabled }, { rescued++ })

  @Test fun captureTakesTheFocusOnceAndGivesItBackAfterTheGrace() {
    assertTrue(controller.acquire(Owner.CAPTURE))
    assertTrue(controller.acquire(Owner.CAPTURE))
    assertEquals(1, focus.requests)
    controller.release(Owner.CAPTURE)
    controller.release(Owner.CAPTURE)
    assertTrue(controller.holding())
    timer.advance(VoiceCaptureAudioFocus.LINGER_MILLIS)
    assertFalse(controller.holding())
    assertEquals(1, focus.abandons)
    assertEquals(0, rescued)
  }

  @Test fun captureAnswerAndFollowUpKeepOneFocus() {
    controller.acquire(Owner.CAPTURE)
    assertTrue(controller.extend(Owner.INTERACTION))
    controller.release(Owner.CAPTURE)
    timer.advance(5_000)
    assertTrue(controller.extend(Owner.ANSWER))
    controller.release(Owner.INTERACTION)
    controller.release(Owner.ANSWER)
    timer.advance(200)
    controller.acquire(Owner.CAPTURE) // the follow-up listening, within the grace
    timer.advance(VoiceCaptureAudioFocus.LINGER_MILLIS * 2)
    assertTrue(controller.holding())
    assertEquals(1, focus.requests)
    assertEquals(0, focus.abandons)
    controller.release(Owner.CAPTURE, lingerMillis = 0)
    assertEquals(1, focus.abandons)
  }

  @Test fun extendWithoutASessionAsksForNothing() {
    assertFalse(controller.extend(Owner.ANSWER))
    controller.release(Owner.ANSWER)
    assertEquals(0, focus.requests)
    assertEquals(0, focus.abandons)
  }

  @Test fun offTakesNoFocusAndTheAnswerUsesItsOwn() {
    enabled = false
    assertFalse(controller.acquire(Owner.CAPTURE))
    assertFalse(controller.active())
    assertFalse(controller.extend(Owner.ANSWER))
    assertEquals(0, focus.requests)
  }

  @Test fun deniedFocusStillRecordsAndIsNeverAbandoned() {
    focus.grant = false
    assertTrue(controller.acquire(Owner.CAPTURE))
    assertTrue(controller.active())
    assertFalse(controller.holding())
    assertFalse(controller.extend(Owner.ANSWER))
    controller.release(Owner.CAPTURE, lingerMillis = 0)
    assertFalse(controller.active())
    assertEquals(0, focus.abandons)
  }

  @Test fun releaseAllEndsTheSessionNow() {
    controller.acquire(Owner.CAPTURE)
    controller.extend(Owner.INTERACTION)
    controller.releaseAll()
    controller.releaseAll()
    assertFalse(controller.active())
    assertEquals(1, focus.abandons)
    timer.advance(VoiceCaptureAudioFocus.CAPTURE_LIMIT_MILLIS)
    assertEquals(0, rescued)
  }

  @Test fun safetyNetGivesBackAForgottenFocusAndCountsIt() {
    controller.acquire(Owner.CAPTURE)
    controller.extend(Owner.INTERACTION)
    controller.release(Owner.CAPTURE)
    timer.advance(VoiceCaptureAudioFocus.IDLE_LIMIT_MILLIS - 1)
    assertTrue(controller.holding())
    timer.advance(1)
    assertFalse(controller.active())
    assertEquals(1, focus.abandons)
    assertEquals(1, rescued)
  }

  @Test fun anOpenMicrophoneGetsTheLongerLimit() {
    controller.acquire(Owner.CAPTURE)
    timer.advance(VoiceCaptureAudioFocus.IDLE_LIMIT_MILLIS)
    assertTrue(controller.holding())
    timer.advance(VoiceCaptureAudioFocus.CAPTURE_LIMIT_MILLIS - VoiceCaptureAudioFocus.IDLE_LIMIT_MILLIS)
    assertFalse(controller.holding())
    assertEquals(1, rescued)
  }

  @Test fun concurrentAcquireAndReleaseNeverLeaveTheFocusHeld() {
    val pool = Executors.newFixedThreadPool(8)
    val done = CountDownLatch(400)
    repeat(400) { i ->
      pool.execute {
        val owner = Owner.entries[i % Owner.entries.size]
        if (owner == Owner.CAPTURE) controller.acquire(owner) else controller.extend(owner)
        controller.release(owner, lingerMillis = 0)
        done.countDown()
      }
    }
    assertTrue(done.await(10, TimeUnit.SECONDS))
    pool.shutdown()
    controller.releaseAll()
    assertFalse(controller.active())
    assertEquals(focus.requests, focus.abandons)
  }
}
