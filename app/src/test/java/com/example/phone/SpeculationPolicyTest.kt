package com.example.phone

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Insto speculates: local evidence, a rolling window, a minimum of samples, hysteresis and gradual recovery. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeculationPolicyTest {
  private val op = SpeculativeOp.EARLY_TRANSCRIPTION
  private var now = 1_000_000L

  private fun used(saved: Long = 600) = SpeculationSample(used = true, call = true, savedMillis = saved, at = now)
  private fun wasted() = SpeculationSample(used = false, call = true, cancelled = SpeculationSample.Cancel.AFTER_CALL, at = now)
  private fun quota() = SpeculationSample(used = false, call = true, error = true, quota = true, at = now)

  private fun feed(state: SpeculationState, samples: List<SpeculationSample>) =
    samples.fold(state) { acc, sample -> SpeculationPolicy.record(op, acc, sample) }

  @Test fun `without enough evidence the current behaviour stays`() {
    val state = feed(SpeculationState(), List(SpeculationPolicy.MIN_SAMPLES - 1) { wasted() })
    assertTrue(state.active)
    assertTrue(SpeculationPolicy.allow(state, now).first)
  }

  @Test fun `little use and little time saved reduce it`() {
    val state = feed(SpeculationState(), List(SpeculationPolicy.MIN_SAMPLES) { wasted() })
    assertFalse(state.active)
    assertEquals(0, state.sinceChange)
  }

  @Test fun `a measurable saving keeps it even when it is often discarded`() {
    // 1 in 5 used, but each use saves 2 s: 400 ms expected per request is worth the calls.
    val samples = List(SpeculationPolicy.WINDOW) { if (it % 5 == 0) used(saved = 2_000) else wasted() }
    assertTrue(feed(SpeculationState(), samples).active)
  }

  @Test fun `hysteresis does not flip on every sample`() {
    var state = feed(SpeculationState(), List(SpeculationPolicy.MIN_SAMPLES) { wasted() })
    assertFalse(state.active)
    // Between the two thresholds (25 % and 40 %): it stays reduced.
    state = feed(state, List(SpeculationPolicy.WINDOW) { if (it % 3 == 0) used(100) else wasted() })
    assertFalse(state.active)
    // Clearly above the upper threshold: it comes back, once enough samples passed since the change.
    state = feed(state, List(SpeculationPolicy.WINDOW) { used() })
    assertTrue(state.active)
  }

  @Test fun `while reduced, one chance in five still runs to measure`() {
    var state = feed(SpeculationState(), List(SpeculationPolicy.MIN_SAMPLES) { wasted() })
    val taken = (1..10).count { _ -> SpeculationPolicy.allow(state, now).also { state = it.second }.first }
    assertEquals(2, taken)
  }

  @Test fun `quota refusals reduce it at once and pause the probes for a while`() {
    var state = feed(SpeculationState(), listOf(used(), quota(), quota()))
    assertFalse("two quota refusals are evidence enough", state.active)
    val probes = (1..10).count { _ -> SpeculationPolicy.allow(state, now).also { state = it.second }.first }
    assertEquals("no probes during the pause", 0, probes)
    now += SpeculationPolicy.QUOTA_PAUSE_MILLIS
    val later = (1..10).count { _ -> SpeculationPolicy.allow(state, now).also { state = it.second }.first }
    assertEquals(2, later)
  }

  @Test fun `the evidence survives a restart and anything unreadable means today's behaviour`() {
    val state = feed(SpeculationState(), List(SpeculationPolicy.MIN_SAMPLES) { wasted() })
    val decoded = SpeculationPolicy.decode(SpeculationPolicy.encode(mapOf(op to state)))
    assertEquals(state, decoded[op])
    assertTrue(SpeculationPolicy.decode("no es json").isEmpty())
    assertTrue(SpeculationPolicy.describe(op, state).contains("reducida"))
    val summary = SpeculationPolicy.summary(state)
    assertEquals(SpeculationPolicy.MIN_SAMPLES, summary.cancelledAfterCall)
    assertEquals("a cancelled call is still a call", SpeculationPolicy.MIN_SAMPLES, summary.calls)
  }

  @Test fun `a track tells a cancellation before the call from one after it, and reports once`() = runTest {
    val reported = mutableListOf<SpeculationSample>()
    val gate = object : SpeculationGate {
      override fun allow(op: SpeculativeOp) = true
      override fun report(op: SpeculativeOp, sample: SpeculationSample) { reported += sample }
    }
    var clock = 0L
    val before = SpeculationTrack(op, gate, { clock }, { 0 })
    before.discarded(); before.used()
    val after = SpeculationTrack(op, gate, { clock }, { 0 })
    after.call(); after.discarded()
    assertEquals(listOf(SpeculationSample.Cancel.BEFORE_CALL, SpeculationSample.Cancel.AFTER_CALL), reported.map { it.cancelled })
    assertFalse(reported[0].call); assertTrue(reported[1].call)
    // Used: ran 700 ms before it was needed, then the request waited 200 ms more.
    val track = SpeculationTrack(op, gate, { clock }, { 0 })
    track.call(); clock = 700; track.needed(); clock = 900; track.finished(); track.used()
    assertEquals(700L, reported.last().savedMillis)
    assertEquals(200L, reported.last().waitedMillis)
  }

  @Test fun `an interpretation thrown away by a touch is measured as a discarded call`() = runTest {
    val reported = mutableListOf<SpeculationSample>()
    val gate = object : SpeculationGate {
      override fun allow(op: SpeculativeOp) = true
      override fun report(op: SpeculativeOp, sample: SpeculationSample) { reported += sample }
    }
    val race = EarlyInstinctChoice(this, gate)
    race.start(1, { delay(3_000); InterpretationResult.Query() }, { true }, {})
    runCurrent()
    race.chosen(sent = true)
    advanceUntilIdle()
    assertEquals(listOf(SpeculationSample.Cancel.AFTER_CALL), reported.map { it.cancelled })
    race.start(2, { delay(100); InterpretationResult.Direct(PhoneCommand.Torch(true)) }, { true }, {})
    advanceUntilIdle()
    assertTrue("an offered phone action is the interpretation used", reported.last().used)
    LocalCounters.drain()
  }
}
