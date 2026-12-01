package com.example.phone

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

  private class Recorder : SpeculationGate {
    val reported = mutableListOf<SpeculationSample>()
    override fun allow(op: SpeculativeOp) = true
    override fun report(op: SpeculativeOp, sample: SpeculationSample) { synchronized(reported) { reported += sample } }
  }

  /** An interpretation that reaches Decisions (a provider stage), as [GeminiCoordinator.interpret] does. */
  private suspend fun viaDecisions(millis: Long, result: InterpretationResult): InterpretationResult =
    timedStage(InterpretationStage.DECISIONS) { delay(millis); result }

  @Test fun `an interpretation thrown away by a touch is measured as a discarded call`() = runTest {
    val gate = Recorder()
    val race = EarlyInstinctChoice(this, gate)
    race.start(1, { viaDecisions(3_000, InterpretationResult.Query()) }, { true }, {})
    runCurrent()
    race.chosen(sent = true)
    advanceUntilIdle()
    assertEquals(listOf(SpeculationSample.Cancel.AFTER_CALL), gate.reported.map { it.cancelled })
    // Cancelled before any provider was reached (still local): no call counted.
    race.start(2, { delay(3_000); InterpretationResult.Query() }, { true }, {})
    runCurrent()
    race.cancel()
    advanceUntilIdle()
    assertEquals(SpeculationSample.Cancel.BEFORE_CALL, gate.reported.last().cancelled)
    assertFalse(gate.reported.last().call)
    LocalCounters.drain()
  }

  @Test fun `an offered phone action counts as used only when chosen`() = runTest {
    val gate = Recorder()
    val race = EarlyInstinctChoice(this, gate)
    race.start(1, { viaDecisions(100, InterpretationResult.Direct(PhoneCommand.Torch(true))) }, { true }, {})
    advanceUntilIdle()
    assertTrue("found and offered: nothing reported yet", gate.reported.isEmpty())
    assertNotNull(race.takeOffer(1))
    assertEquals(1, gate.reported.size)
    assertTrue(gate.reported.single().used)
    assertTrue(gate.reported.single().offered)
    // Offered and left for Instinct: offered, not used, not a cancellation of a call.
    race.start(2, { viaDecisions(100, InterpretationResult.Direct(PhoneCommand.Torch(false))) }, { true }, {})
    advanceUntilIdle()
    race.chosen(sent = true)
    advanceUntilIdle()
    assertEquals(2, gate.reported.size)
    with(gate.reported.last()) { assertFalse(used); assertTrue(offered); assertEquals(SpeculationSample.Cancel.NONE, cancelled) }
    val summary = SpeculationPolicy.summary(SpeculationState(samples = gate.reported))
    assertEquals(1, summary.used)
    assertEquals(2, summary.offered)
    assertEquals(1, summary.unused)
    LocalCounters.drain()
  }

  @Test fun `every early interpretation ends with exactly one result, also a quota refusal or one never started`() = runTest {
    val gate = Recorder()
    val race = EarlyInstinctChoice(this, gate)
    race.start(1, { viaDecisions(10, InterpretationResult.Failure(GeminiFailureKind.QUOTA, "cuota")) }, { true }, {})
    advanceUntilIdle()
    assertTrue(gate.reported.single().quota)
    // Cancelled before its body could run (another card at once): one «discarded», before the call.
    race.start(2, { viaDecisions(10, InterpretationResult.Query()) }, { true }, {})
    race.start(3, { error("boom") }, { true }, {})
    advanceUntilIdle()
    assertEquals(3, gate.reported.size)
    assertEquals(SpeculationSample.Cancel.BEFORE_CALL, gate.reported[1].cancelled)
    assertTrue("an exception is a failure, reported once", gate.reported[2].error)
    race.cancel()
    advanceUntilIdle()
    assertEquals(3, gate.reported.size)
    LocalCounters.drain()
  }

  @Test fun `the early interpretation is measured but never reduced, whatever the evidence or an old file says`() {
    val op = SpeculativeOp.EARLY_INTERPRETATION
    assertFalse(op.adaptive)
    // Thirty interpretations that found nothing, plus quota refusals: an adaptive op would be reduced.
    var state = SpeculationState()
    repeat(30) { state = SpeculationPolicy.record(op, state, SpeculationSample(used = false, call = true, at = 1_000L + it)) }
    state = SpeculationPolicy.record(op, state, SpeculationSample(used = false, call = true, error = true, quota = true, at = 2_000))
    state = SpeculationPolicy.record(op, state, SpeculationSample(used = false, call = true, error = true, quota = true, at = 2_001))
    assertTrue(state.active)
    assertTrue(SpeculationPolicy.decide(op, state.copy(active = false), 2_002))
    assertTrue(SpeculationPolicy.describe(op, state).contains("siempre activa"))
    // The others keep their policy: reducing them only changes when the same work is done.
    assertTrue(SpeculativeOp.entries.filter { it != op }.all { it.adaptive })
  }

  @Test fun `old files without the offered mark still read`() {
    val legacy = """{"version":1,"early_interpretation":{"active":true,"sinceChange":1,"opportunities":0,"samples":[{"u":true,"c":true,"x":"NONE","w":0,"s":300,"e":false,"q":false,"t":5}]}}"""
    val state = SpeculationPolicy.decode(legacy).getValue(SpeculativeOp.EARLY_INTERPRETATION)
    assertFalse(state.samples.single().offered)
    assertNull(SpeculationPolicy.decodeOrNull("{\"early_interpretation\": {\"active\": 3}}"))
    assertNull(SpeculationPolicy.decodeOrNull("no es json"))
  }
}
