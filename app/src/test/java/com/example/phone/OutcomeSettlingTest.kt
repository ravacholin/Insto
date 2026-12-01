package com.example.phone

import com.example.ui.PanelResultGuard
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Waiting for Android's asynchronous report of an action, and the torch's «Deshacer» from an observed state. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutcomeSettlingTest {
  private val done = Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.CAUSED, "la linterna quedó encendida")
  private val unknown = Observation(OutcomeVerdict.NOT_OBSERVABLE, detail = ActionOutcomeRules.HANDED_OFF)

  /** A change signal the test fires by hand; counts listeners so a forgotten one shows. */
  private class FakeWatch : OutcomeSettling.Watch {
    var listener: (() -> Unit)? = null
    var closed = 0
    override fun start(onChange: () -> Unit): AutoCloseable { listener = onChange; return AutoCloseable { listener = null; closed++ } }
    fun fire() = listener?.invoke()
  }

  @Test fun `only asynchronous reports get a bounded wait`() {
    val ran = PhoneActionResult("ok")
    assertEquals(OutcomeSettling.TORCH_MILLIS, OutcomeSettling.timeoutMillis(PhoneCommand.Torch(true), ran))
    assertEquals(OutcomeSettling.MEDIA_MILLIS, OutcomeSettling.timeoutMillis(PhoneCommand.Media(MediaOp.PAUSE),
      PhoneActionResult("ok", outcome = PhoneActionOutcome.HANDOFF)))
    assertEquals(OutcomeSettling.PLATFORM_MILLIS, OutcomeSettling.timeoutMillis(PhoneCommand.Platform(PlatformAction.DND_ON), ran))
    assertEquals("volume is read synchronously", 0L, OutcomeSettling.timeoutMillis(PhoneCommand.Volume(VolumeOp.SET, 30), ran))
    assertEquals("a failure is final", 0L, OutcomeSettling.timeoutMillis(PhoneCommand.Torch(true),
      PhoneActionResult("no", outcome = PhoneActionOutcome.REJECTED)))
    assertEquals("checked by the action itself", 0L, OutcomeSettling.timeoutMillis(PhoneCommand.Torch(true),
      PhoneActionResult("ok", verifiedLocally = true)))
    assertEquals("a handed-off app is never waited for", 0L, OutcomeSettling.timeoutMillis(PhoneCommand.OpenApp("x"), ran))
    assertEquals(0L, OutcomeSettling.timeoutMillis(PhoneCommand.Media(MediaOp.NEXT), ran))
  }

  @Test fun `dispatched ringer and DND undos wait for a reading, rejected ones do not watch`() = runTest {
    val reversals = listOf(
      Reversal.Ringer(PhoneCommand.Platform(PlatformAction.VIBRATE_ON), previous = 2, applied = 1),
      Reversal.Interruptions(PhoneCommand.Platform(PlatformAction.DND_ON), previous = 2, applied = 1),
    )
    for (reversal in reversals) {
      val watch = FakeWatch()
      var reading = DeviceReading(ringerMode = 1, interruptionFilter = 1)
      fun judge(dispatched: Boolean) = ResultUndoPolicy.judgeUndo(reversal, dispatched, reading)
      assertEquals(0L, OutcomeSettling.undoTimeoutMillis(reversal, dispatched = false))
      val waiting = async {
        OutcomeSettling.settle(judge(true), OutcomeSettling.undoTimeoutMillis(reversal, dispatched = true), watch) { judge(true) }
      }
      runCurrent()
      assertFalse(waiting.isCompleted)
      reading = DeviceReading(ringerMode = 2, interruptionFilter = 2)
      watch.fire()
      assertEquals(OutcomeVerdict.VERIFIED, waiting.await().verdict)
      assertEquals(1, watch.closed)
      assertEquals(OutcomeVerdict.NOT_ACHIEVED, judge(false).verdict)
    }
  }

  @Test fun `a late report settles the check without reading in a loop`() = runTest {
    val watch = FakeWatch()
    var reads = 0
    var torch: Boolean? = null
    val waiting = async {
      OutcomeSettling.settle(unknown, OutcomeSettling.TORCH_MILLIS, watch) { reads++; if (torch == true) done else unknown }
    }
    runCurrent()
    assertEquals("one reading right after listening", 1, reads)
    advanceTimeBy(800)
    assertEquals("no change signal, no reading", 1, reads)
    torch = true
    watch.fire()
    runCurrent()
    assertEquals(done, waiting.await())
    assertEquals(2, reads)
    assertEquals("the listener goes away", 1, watch.closed)
  }

  @Test fun `no report within the limit leaves it unconfirmed and never reruns anything`() = runTest {
    val watch = FakeWatch()
    var reads = 0
    val waiting = async { OutcomeSettling.settle(unknown, 1_000, watch) { reads++; unknown } }
    advanceUntilIdle()
    assertEquals(unknown, waiting.await())
    assertEquals("the reading after listening and one last one at the limit", 2, reads)
    assertEquals(1, watch.closed)
  }

  @Test fun `a callback that never comes but a right final state is seen at the limit`() = runTest {
    var reads = 0
    var torch: Boolean? = null
    val waiting = async { OutcomeSettling.settle(unknown, 1_000, FakeWatch()) { reads++; if (torch == true) done else unknown } }
    runCurrent()
    torch = true // Android changed it but its signal was lost.
    advanceTimeBy(1_001)
    runCurrent()
    assertEquals(done, waiting.await())
    assertEquals(2, reads)
  }

  @Test fun `without a change signal the state is read at a bounded pace`() = runTest {
    var reads = 0
    val waiting = async { OutcomeSettling.settle(unknown, 1_000, { null }) { reads++; if (reads >= 3) done else unknown } }
    runCurrent()
    assertEquals(1, reads)
    advanceTimeBy(OutcomeSettling.POLL_MILLIS + 1)
    assertEquals(2, reads)
    advanceTimeBy(OutcomeSettling.POLL_MILLIS)
    assertEquals(done, waiting.await())
    assertEquals(3, reads)
    // Never conclusive: read every POLL_MILLIS until the limit, then once more; nothing runs again.
    var never = 0
    val bounded = async { OutcomeSettling.settle(unknown, 1_000, { null }) { never++; unknown } }
    advanceUntilIdle()
    assertEquals(unknown, bounded.await())
    assertTrue(never in 4..7)
  }

  @Test fun `cancelling the wait stops listening`() = runTest {
    val watch = FakeWatch()
    val waiting = async { OutcomeSettling.settle(unknown, 5_000, watch) { unknown } }
    runCurrent()
    waiting.cancel()
    advanceUntilIdle()
    assertNull(watch.listener)
  }

  @Test fun `a change between the first reading and the listener is not lost`() = runTest {
    // The torch already reported before the listener started: the reading right after listening catches it.
    val settled = OutcomeSettling.settle(unknown, 1_000, FakeWatch()) { done }
    assertEquals(done, settled)
  }

  @Test fun `the blocking wait for worker threads uses the same signal`() {
    val watch = FakeWatch()
    var reads = 0
    // A signal already fired before the first reading counts: the reading after it is conclusive.
    val settled = OutcomeSettling.settleBlocking(unknown, 2_000, { onChange -> watch.start(onChange).also { onChange() } }) {
      reads++; if (reads >= 2) done else unknown
    }
    assertEquals(done, settled)
    assertEquals(1, watch.closed)
    // Nothing to wait for: returns the first reading at once.
    assertEquals(done, OutcomeSettling.settleBlocking(done, 2_000, { error("not listened") }) { error("not read") })
    assertEquals(unknown, OutcomeSettling.settleBlocking(unknown, 0, { error("not listened") }) { error("not read") })
    // Nothing reports it: read at a bounded pace instead, and done as soon as it is right.
    var polled = 0
    assertEquals(done, OutcomeSettling.settleBlocking(unknown, 2_000, { null }) { polled++; if (polled >= 2) done else unknown })
    // The limit passes without a signal: one last reading decides.
    var last = 0
    val clock = longArrayOf(0)
    assertEquals(done, OutcomeSettling.settleBlocking(unknown, 1, { onChange -> AutoCloseable { } }, nanoTime = { clock[0] += 2_000_000; clock[0] }) {
      last++; if (last >= 2) done else unknown
    })
  }

  @Test fun `the torch is undone to the state read before, never to the inverse of the order`() {
    val on = PhoneCommand.Torch(true)
    assertNull("unknown before: no «Deshacer»", UndoPolicy.torch(on, before = null, after = true))
    assertNull("not as asked after: no «Deshacer»", UndoPolicy.torch(on, before = false, after = null))
    val reversal = UndoPolicy.torch(on, before = false, after = true)!!
    assertEquals(false, reversal.restore)
    assertTrue(UndoPolicy.changed(reversal))
    // Already on before the order: nothing changed, nothing to put back.
    assertFalse(UndoPolicy.changed(UndoPolicy.torch(on, before = true, after = true)!!))
    assertFalse(UndoPolicy.changed(Reversal.Volume(PhoneCommand.Volume(VolumeOp.SET, 50), previous = 7, applied = 7)))
    assertTrue(UndoPolicy.changed(Reversal.Ringer(PhoneCommand.Platform(PlatformAction.SILENT_ON), previous = 2, applied = 0)))
  }

  @Test fun `a late check or undo only replaces its own card in the same request`() {
    val card = ActionResultCard(OutcomeVerdict.INDETERMINATE, ResultCardText.CHECKING, "x", verifying = true, id = 4)
    assertTrue(PanelResultGuard.applies(request = 7, current = 7, cardId = 4, shown = card))
    assertFalse("a new request started", PanelResultGuard.applies(7, 8, 4, card))
    assertFalse("another action's card", PanelResultGuard.applies(7, 7, 4, card.copy(id = 5)))
    assertFalse("the card was cleared", PanelResultGuard.applies(7, 7, 4, null))
  }
}
