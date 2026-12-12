package com.example.speech

import com.example.audio.TextEndpointHint
import com.example.audio.VoiceSessionPolicy
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproducible benchmark of 1.72.0 (docs/TRANSCRIPCION-GEMINI-LIVE.md, «Benchmark»): the same inputs give the same
 * numbers on every run, printed as `LIVE_BENCH` lines.
 *
 * - The end of the recording on the recorded VAD decisions of `vad-traces-es.json` (real Spanish speech, LibriVox,
 *   WebRTC VAD; 160 speech sessions), with and without Live's text, under scripted Live timings.
 * - The end of Live's turn (the 350 ms settle and the quiet window) on scripted server timelines, through the real
 *   [LiveTranscriptionSession] with a scripted socket and virtual time.
 * - Syntactic completeness and the local pre-interpretation on the texts and turns of `gemini-es-corpus.json` and every
 *   word prefix of them (what a provisional text looks like while the person is still speaking).
 *
 * Simulated, not measured on a phone: the VAD decisions and the texts are real, Live's timings are scripted (they
 * are not recordings of Gemini's answers). Real latencies are pending on a device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveVoiceBenchmarkTest {
  private data class Trace(val kind: String, val speech: List<IntRange>, val expectSend: Boolean, val decisions: String)

  private val traces: List<Trace> by lazy {
    val items = JSONObject(resource("/vad-traces-es.json")).getJSONArray("sessions")
    (0 until items.length()).map { index ->
      val item = items.getJSONObject(index)
      val spans = item.getJSONArray("speech")
      Trace(item.getString("kind"), (0 until spans.length()).map { spans.getJSONArray(it).let { s -> s.getInt(0)..s.getInt(1) } },
        item.getBoolean("expectSend"), item.getString("mode2"))
    }
  }

  private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream(name)).bufferedReader().use { it.readText() }

  private fun List<Long>.p(fraction: Double) = if (isEmpty()) -1 else sorted()[((size - 1) * fraction).toInt()]

  // ---- 1. End of the recording on the VAD traces ----

  /** What Live's text says at the end of each speech segment in a scenario. */
  private enum class Scenario {
    /** No Live text (today without Live, and the baseline). */
    NONE,
    /** Only the last segment is a whole recognized order; earlier segments are final but not an order. */
    ORDER_AT_END,
    /**
     * Every segment, internal pauses included, already reads as a whole order («poné música» before «de Coldplay»),
     * but only the last one closes the sentence.
     */
    ORDER_EVERY_SEGMENT,
    /** Worst case: as [ORDER_EVERY_SEGMENT], and Live also closes every segment with a period. */
    ORDER_AND_PERIOD_EVERY_SEGMENT,
    /** Every segment before an internal pause ends where a sentence cannot end («poné una alarma para»). */
    UNFINISHED_BEFORE_PAUSES,
  }

  private data class EndOutcome(val send: Long?, val effect: VoiceSessionPolicy.TextEffect?)

  /**
   * Replays [trace] frame by frame. Live's final for a segment arrives [liveFinalMs] after its last frame; once the
   * voice resumes, Live has provisional text again 200 ms later.
   */
  private fun end(trace: Trace, scenario: Scenario, liveFinalMs: Long): EndOutcome {
    val policy = VoiceSessionPolicy()
    val frame = VoiceSessionPolicy.FRAME_MS
    val segments = trace.speech.map { (it.first * frame)..(it.last * frame) }
    fun hint(time: Long): TextEndpointHint? {
      if (scenario == Scenario.NONE) return null
      val done = segments.lastOrNull { it.last + liveFinalMs <= time } ?: return null
      val index = segments.indexOf(done)
      val next = segments.getOrNull(index + 1)
      if (next != null && time >= next.first + 200) return TextEndpointHint("…", final = false, recognized = false)
      val last = index == segments.lastIndex
      return when (scenario) {
        Scenario.ORDER_AT_END ->
          if (last) TextEndpointHint("segmento $index.", final = true, recognized = true)
          else TextEndpointHint("segmento $index", final = true, recognized = false)
        Scenario.ORDER_EVERY_SEGMENT -> TextEndpointHint(if (last) "segmento $index." else "segmento $index", final = true, recognized = true)
        Scenario.ORDER_AND_PERIOD_EVERY_SEGMENT -> TextEndpointHint("segmento $index.", final = true, recognized = true)
        Scenario.UNFINISHED_BEFORE_PAUSES ->
          if (last) TextEndpointHint("segmento $index.", final = true, recognized = true)
          else TextEndpointHint("segmento $index para", final = true, recognized = false)
        Scenario.NONE -> null
      }
    }
    trace.decisions.forEachIndexed { index, c ->
      val time = index * frame
      policy.textHint(hint(time), time)
      when (policy.update(time, c == '1')) {
        VoiceSessionPolicy.State.SEND -> return EndOutcome(time, policy.endedBy)
        VoiceSessionPolicy.State.IDLE -> return EndOutcome(null, null)
        else -> Unit
      }
    }
    return EndOutcome(null, null)
  }

  private data class EndReport(val cuts: Map<String, Int>, val dropped: Int, val latency: Map<String, List<Long>>,
    val effects: Map<VoiceSessionPolicy.TextEffect, Int>)

  private fun evaluate(scenario: Scenario, liveFinalMs: Long): EndReport {
    val cuts = sortedMapOf<String, Int>(); val latency = sortedMapOf<String, MutableList<Long>>()
    val effects = mutableMapOf<VoiceSessionPolicy.TextEffect, Int>()
    var dropped = 0
    for (trace in traces.filter { it.expectSend }) {
      val outcome = end(trace, scenario, liveFinalMs)
      outcome.effect?.let { effects.merge(it, 1, Int::plus) }
      val last = trace.speech.last().last * VoiceSessionPolicy.FRAME_MS
      when {
        outcome.send == null -> dropped++
        outcome.send <= last -> cuts.merge(trace.kind, 1, Int::plus)
        else -> latency.getOrPut(trace.kind) { mutableListOf() } += outcome.send - last
      }
    }
    return EndReport(cuts, dropped, latency, effects)
  }

  private fun print(name: String, liveFinalMs: Long, report: EndReport) {
    println("LIVE_BENCH endpoint scenario=%s live_final_ms=%d premature_cuts=%d cuts_by_kind=%s dropped=%d early=%d longer=%d %s".format(
      name, liveFinalMs, report.cuts.values.sum(), report.cuts, report.dropped,
      report.effects[VoiceSessionPolicy.TextEffect.EARLY] ?: 0, report.effects[VoiceSessionPolicy.TextEffect.LONGER] ?: 0,
      report.latency.entries.joinToString(" ") { (kind, values) -> "${kind}_p50=${values.p(.5)} ${kind}_p95=${values.p(.95)}" }))
  }

  @Test fun endpointingWithLiveTextOnTheRecordedTraces() {
    val baseline = evaluate(Scenario.NONE, 0)
    print("none", 0, baseline)
    for (liveFinalMs in listOf(300L, 500L, 700L)) {
      val atEnd = evaluate(Scenario.ORDER_AT_END, liveFinalMs)
      val every = evaluate(Scenario.ORDER_EVERY_SEGMENT, liveFinalMs)
      val worst = evaluate(Scenario.ORDER_AND_PERIOD_EVERY_SEGMENT, liveFinalMs)
      val unfinished = evaluate(Scenario.UNFINISHED_BEFORE_PAUSES, liveFinalMs)
      print("order_at_end", liveFinalMs, atEnd)
      print("order_every_segment", liveFinalMs, every)
      print("order_and_period_every_segment", liveFinalMs, worst)
      print("unfinished_before_pauses", liveFinalMs, unfinished)
      // A whole order heard at the end never cuts what the baseline keeps, and never drops a recording.
      assertEquals(baseline.cuts, atEnd.cuts)
      assertEquals(baseline.dropped, atEnd.dropped)
      // An order of its own before a pause, without a closed sentence, adds no cut either.
      assertEquals(baseline.cuts, every.cuts)
      // An unfinished sentence before a pause never adds cuts either.
      assertTrue(unfinished.cuts.values.sum() <= baseline.cuts.values.sum())
      // Single-segment orders cannot be cut even in the worst case: the text comes after the only segment.
      assertEquals(null, worst.cuts["short"])
      assertEquals(null, worst.cuts["long"])
      // The measured effect on short orders, reported, not assumed: never slower than the baseline.
      assertTrue(atEnd.latency.getValue("short").p(.5) <= baseline.latency.getValue("short").p(.5))
    }
  }

  // ---- 2. End of Live's turn: the settle and the quiet window ----

  private class ScriptedSockets : LiveSocketFactory {
    lateinit var listener: LiveSocketListener
    override fun open(url: String, listener: LiveSocketListener): LiveSocket {
      this.listener = listener
      return object : LiveSocket {
        override fun send(text: String) = true
        override fun queueSize() = 0L
        override fun close(code: Int, reason: String?) = Unit
        override fun cancel() = Unit
      }
    }
    fun final(text: String) = listener.onMessage("""{"serverContent":{"inputTranscription":{"text":${JSONObject.quote(text)}}}}""")
  }

  private data class Turn(val text: String?, val finalMillis: Long?)

  /**
   * One utterance: «Poné una alarma» is final [headBeforeEndMs] before `activityEnd`; the tail «a las siete» arrives
   * [tailAfterEndMs] after it (null: no tail, the text was whole). No `turnComplete`.
   */
  private suspend fun TestScope.turn(quietMillis: Long, headBeforeEndMs: Long, tailAfterEndMs: Long?): Turn {
    val sockets = ScriptedSockets()
    val session = LiveTranscriptionSession(backgroundScope, sockets, { "clave" }, { "{}" }, { true }, { true },
      { testScheduler.currentTime }, StandardTestDispatcher(testScheduler), quietMillis = quietMillis).also { it.start() }
    runCurrent(); sockets.listener.onOpen(); sockets.listener.onMessage("""{"setupComplete":{}}""")
    repeat(10) { session.onFrame(ShortArray(320) { 1 }) }
    runCurrent()
    advanceTimeBy(1_000)
    sockets.final("Poné una alarma")
    advanceTimeBy(headBeforeEndMs)
    session.onEnd(true)
    runCurrent()
    if (tailAfterEndMs != null) {
      advanceTimeBy(tailAfterEndMs)
      if (!session.done) sockets.final("a las siete")
    }
    val outcome = session.await(TranscriptionFallbackPolicy.LIVE_FINAL_MAX_MILLIS)
    return Turn((outcome as? LiveOutcome.Text)?.text, outcome.timings.finalMillis)
  }

  @Test fun theEndOfLivesTurnOnScriptedTimelines() = runTest {
    for ((name, quiet) in listOf("settle_only" to 0L, "settle_and_quiet" to TranscriptionFallbackPolicy.LIVE_SETTLE_QUIET_MILLIS)) {
      // End by silence: the text was final during the trailing silence (≥ 600 ms before activityEnd), nothing after.
      val silence = listOf(600L, 800L, 1_000L, 1_400L).map { turn(quiet, it, null) }
      // Manual cut mid-sentence: the head is final as the button is pressed; the tail arrives 100–800 ms later.
      val tails = listOf(100L, 200L, 300L, 400L, 500L, 600L, 700L, 800L)
      val manual = tails.map { turn(quiet, 0, it) }
      val truncated = manual.count { it.text != "Poné una alarma a las siete" }
      println("LIVE_BENCH settle rule=%s silence_final_ms=%s silence_p50=%d manual_truncated=%d/%d manual_final_ms=%s".format(
        name, silence.map { it.finalMillis }, silence.mapNotNull { it.finalMillis }.p(.5), truncated, manual.size,
        manual.map { it.finalMillis }))
      if (quiet == 0L) {
        // The 350 ms alone cuts every tail later than 350 ms after a manual cut.
        assertEquals(tails.count { it >= TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS }, truncated)
      } else {
        // The quiet window keeps every tail up to 800 ms; the end by silence still waits only the 350 ms.
        assertEquals(0, truncated)
        assertTrue(silence.all { it.finalMillis == TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS })
      }
    }
  }

  // ---- 3. The corpus: completeness and the pre-interpretation ----

  @Test fun completenessAndPreinterpretationOnTheCorpus() {
    val corpus = JSONArray(resource("/gemini-es-corpus.json"))
    // Each text and each turn of a conversation is something said in one utterance.
    val texts = (0 until corpus.length()).flatMap { index ->
      val item = corpus.getJSONObject(index)
      if (item.has("text")) listOf(item.getString("text"))
      else item.optJSONArray("turns")?.let { turns -> (0 until turns.length()).map { turns.getString(it) } }.orEmpty()
    }
    val parser = PhoneCommandParser()
    val wholeUnfinished = texts.count { TextEndpointHint.unfinished(it) }
    var prefixes = 0; var prefixesUnfinished = 0; var prefixOrders = 0; var prefixOrdersDiffer = 0; var riskyEarly = 0
    for (text in texts) {
      val words = text.trim().split(Regex("\\s+"))
      val whole = parser.parse(text)
      for (n in 1 until words.size) {
        val prefix = words.take(n).joinToString(" ")
        prefixes++
        if (TextEndpointHint.unfinished(prefix)) { prefixesUnfinished++; continue }
        val route = parser.parse(prefix)
        if (route is PhoneRoute.Local) {
          prefixOrders++
          if (route != whole) {
            prefixOrdersDiffer++
            // What could end the recording early (a final, stable, recognized prefix that is not the whole order).
            riskyEarly++
          }
        }
      }
    }
    // Parse time on this JVM (not a phone): median of 20 passes per text.
    val nanos = texts.map { text ->
      parser.parse(text)
      List(20) { val start = System.nanoTime(); parser.parse(text); System.nanoTime() - start }.sorted()[10]
    }
    println("LIVE_BENCH corpus texts=%d whole_marked_unfinished=%d prefixes=%d prefixes_unfinished=%d prefix_orders=%d prefix_orders_differ_from_whole=%d risky_early_prefixes=%d parse_us_p50=%d parse_us_p95=%d".format(
      texts.size, wholeUnfinished, prefixes, prefixesUnfinished, prefixOrders, prefixOrdersDiffer, riskyEarly,
      nanos.map { it / 1_000 }.p(.5), nanos.map { it / 1_000 }.p(.95)))
    // No whole order of the corpus is taken for an unfinished sentence (it would only wait longer, never cut).
    assertEquals(0, wholeUnfinished)
    // Provisional text is never executed: a prefix can be an order of its own, different from the whole one.
    assertTrue(prefixOrdersDiffer > 0)
  }
}
