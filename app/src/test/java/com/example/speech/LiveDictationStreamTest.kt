package com.example.speech

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.PcmTap
import com.example.audio.RecordedAudio
import com.example.audio.SpeculationListener
import com.example.audio.VoiceSessionPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.80.0: Live in dictation. One connection for many phrases, each text in its phrase, the recording of a phrase Live
 * did not confirm transcribed by the next engine in its place. A scripted socket plays the server; time is virtual.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveDictationStreamTest {
  private class FakeSockets : LiveSocketFactory {
    var opens = 0
    lateinit var listener: LiveSocketListener
    val sent = mutableListOf<String>()
    override fun open(url: String, listener: LiveSocketListener): LiveSocket {
      opens++
      this.listener = listener
      return object : LiveSocket {
        override fun send(text: String): Boolean { sent += text; return true }
        override fun queueSize() = 0L
        override fun close(code: Int, reason: String?) {}
        override fun cancel() {}
      }
    }
    fun ready() { listener.onOpen(); listener.onMessage("""{"setupComplete":{}}""") }
    fun final(text: String, to: LiveSocketListener = listener) =
      to.onMessage("""{"serverContent":{"inputTranscription":{"text":${JSONObject.quote(text)}}}}""")
    fun interim(text: String) = listener.onMessage("""{"serverContent":{"interimInputTranscription":{"text":${JSONObject.quote(text)}}}}""")
    fun turnComplete() = listener.onMessage("""{"serverContent":{"turnComplete":true}}""")
    fun starts() = sent.count { "activityStart" in it }
    fun ends() = sent.count { "activityEnd" in it }
  }

  private val files = mutableListOf<File>()
  @After fun cleanUp() { files.forEach { it.delete() } }

  private fun TestScope.stream(sockets: FakeSockets, sessionMillis: Long = LiveDictationStream.SESSION_MILLIS,
    maxReconnects: Int = LiveDictationStream.MAX_RECONNECTS) =
    LiveDictationStream(backgroundScope, sockets, { "clave" }, { GeminiLiveProtocol.setup(listOf("es"), emptyList()) },
      { true }, { true }, { testScheduler.currentTime }, StandardTestDispatcher(testScheduler),
      sessionMillis = sessionMillis, maxReconnects = maxReconnects).also { it.start() }

  private fun PcmTap.speak(frames: Int = 10) = repeat(frames) { onFrame(ShortArray(320) { i -> (i % 5).toShort() }) }

  @Test fun oneConnectionCarriesEveryPhraseAndEachTextLandsInItsOwn() = runTest {
    val sockets = FakeSockets()
    val live = stream(sockets)
    val first = live.phrase()!!
    runCurrent()
    sockets.ready(); runCurrent()
    first.speak(); first.onEnd(true); runCurrent()
    val second = live.phrase()!!
    second.speak(); second.onEnd(true); runCurrent()
    assertEquals("the second turn waits for the first one's text", 1, sockets.starts())
    sockets.interim("hola"); runCurrent()
    assertEquals("hola", live.partial.value)
    sockets.interim("hola, ¿cómo"); runCurrent()
    assertEquals("a partial replaces the previous one", "hola, ¿cómo", live.partial.value)
    sockets.final("Hola, ¿cómo estás?"); sockets.turnComplete(); runCurrent()
    assertEquals("Hola, ¿cómo estás?", (first.outcome.await() as LiveDictationStream.Outcome.Text).text)
    assertEquals(2, sockets.starts())
    sockets.final("Bien."); testScheduler.advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS + 1); runCurrent()
    assertEquals("Bien.", (second.outcome.await() as LiveDictationStream.Outcome.Text).text)
    assertEquals("no connection per pause", 1, sockets.opens)
    assertEquals(0, live.reconnects)
  }

  @Test fun aCutFailsOnlyThePhraseInProgressAndTheNextOneReconnects() = runTest {
    val sockets = FakeSockets()
    val live = stream(sockets)
    val first = live.phrase()!!
    runCurrent(); sockets.ready(); runCurrent()
    first.speak(); runCurrent()
    sockets.listener.onFailure(java.io.IOException("cut"), null, null); runCurrent()
    assertEquals(LiveDictationStream.Outcome.Failed(LiveFailure.DISCONNECTED), first.outcome.await())
    val second = live.phrase()!!
    second.speak(); second.onEnd(true); runCurrent()
    assertEquals(2, sockets.opens)
    sockets.ready(); runCurrent()
    sockets.final("sigue"); sockets.turnComplete(); runCurrent()
    assertEquals("sigue", (second.outcome.await() as LiveDictationStream.Outcome.Text).text)
    assertEquals(1, live.reconnects)
    assertNull(live.gaveUp)
  }

  @Test fun aTurnWhereLiveHeardWordsButGaveNoFinalInTimeFailsAndItsLateTextNeverReachesTheNextPhrase() = runTest {
    val sockets = FakeSockets()
    val live = stream(sockets)
    val first = live.phrase()!!
    runCurrent(); sockets.ready(); runCurrent()
    first.speak(); sockets.interim("hola"); first.onEnd(true); runCurrent()
    val old = sockets.listener
    testScheduler.advanceTimeBy(LiveDictationStream.FINALIZE_MILLIS + 1); runCurrent()
    assertEquals(LiveDictationStream.Outcome.Failed(LiveFailure.FINAL_TIMEOUT), first.outcome.await())
    val second = live.phrase()!!
    second.speak(); second.onEnd(true); runCurrent()
    sockets.ready(); runCurrent()
    sockets.final("tarde, de la primera", to = old); runCurrent()
    sockets.final("segunda"); sockets.turnComplete(); runCurrent()
    assertEquals("segunda", (second.outcome.await() as LiveDictationStream.Outcome.Text).text)
  }

  @Test fun aTurnWhereLiveHeardNoWordIsEmptyNotFailedAndIsNotACut() = runTest {
    // Noise the VAD took for a voice: no text and no turnComplete. Recovering that audio only invented text.
    val sockets = FakeSockets()
    val live = stream(sockets, maxReconnects = 0)
    val first = live.phrase()!!
    runCurrent(); sockets.ready(); runCurrent()
    first.speak(); first.onEnd(true); runCurrent()
    val old = sockets.listener
    testScheduler.advanceTimeBy(LiveDictationStream.FINALIZE_MILLIS + 1); runCurrent()
    assertEquals(LiveDictationStream.Outcome.Empty, first.outcome.await())
    val second = live.phrase()!!
    second.speak(); second.onEnd(true); runCurrent()
    assertNull("a silent turn does not make Live give up", live.gaveUp)
    sockets.ready(); runCurrent()
    sockets.final("tarde, de la primera", to = old); runCurrent()
    sockets.final("segunda"); sockets.turnComplete(); runCurrent()
    assertEquals("segunda", (second.outcome.await() as LiveDictationStream.Outcome.Text).text)
  }

  @Test fun aRejectedKeyStopsLiveForTheRestOfTheDictation() = runTest {
    val sockets = FakeSockets()
    val live = stream(sockets)
    val first = live.phrase()!!
    runCurrent(); sockets.ready(); runCurrent()
    first.speak(); runCurrent()
    sockets.listener.onClosed(1008, "API key not valid"); runCurrent()
    assertEquals(LiveDictationStream.Outcome.Failed(LiveFailure.AUTH), first.outcome.await())
    assertEquals(LiveFailure.AUTH, live.gaveUp)
    assertNull("the next phrases go straight to the chain", live.phrase())
  }

  @Test fun anOldConnectionIsReplacedBetweenPhrases() = runTest {
    val sockets = FakeSockets()
    val live = stream(sockets, sessionMillis = 1_000)
    val first = live.phrase()!!
    runCurrent(); sockets.ready(); runCurrent()
    first.speak(); first.onEnd(true); runCurrent()
    sockets.final("uno"); sockets.turnComplete(); runCurrent()
    testScheduler.advanceTimeBy(2_000); runCurrent()
    val second = live.phrase()!!
    runCurrent()
    assertEquals("an idle phrase does not rotate it", 1, sockets.opens)
    second.speak(); runCurrent()
    assertEquals(2, sockets.opens)
    assertEquals(1, live.reconnects)
    assertFalse(second.outcome.isCompleted)
  }

  // ---- The dictation with Live ----

  /** The panel's microphone: it hands frames to the tap the dictation set, and a file per phrase with speech. */
  private inner class LiveCapture : FloatingAudioCapture {
    var state = VoiceSessionPolicy.State.LISTENING
    var tap: PcmTap? = null
    var spoke = false
    var starts = 0
    override val snapshot get() = FloatingVoiceCapture.Snapshot(state = state)
    override fun start(): Result<Unit> { starts++; spoke = false; state = VoiceSessionPolicy.State.LISTENING; return Result.success(Unit) }
    override fun finish(): RecordedAudio? {
      tap?.onEnd(spoke)
      if (!spoke) return null
      return RecordedAudio(File.createTempFile("dictation", ".m4a").also { files += it }, "audio/mp4")
    }
    override fun cancel() { tap?.onEnd(false) }
    override fun setSpeculationListener(listener: SpeculationListener?) {}
    override fun setPcmTap(tap: PcmTap?) { this.tap = tap }
    fun say() { spoke = true; tap?.speak() }
  }

  private fun TestScope.dictation(capture: LiveCapture, sockets: FakeSockets, metrics: DictationMetrics,
    transcribe: suspend (File) -> String) = DictationController(backgroundScope, capture, transcribe,
    StandardTestDispatcher(testScheduler), pollMillis = 10, live = { stream(sockets) },
    clock = { testScheduler.currentTime }, metrics = metrics)

  /** One phrase said and ended by a pause. */
  private fun TestScope.phrase(capture: LiveCapture) {
    capture.say(); runCurrent()
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
  }

  @Test fun liveTextIsTheDictationAndTheRecordingIsNeverUploaded() = runTest {
    val capture = LiveCapture()
    val sockets = FakeSockets()
    val metrics = DictationMetrics()
    var chain = 0
    val controller = dictation(capture, sockets, metrics) { chain++; "no" }
    assertTrue(controller.start())
    runCurrent(); sockets.ready(); runCurrent()
    assertEquals(DictationController.Engine.LIVE, controller.state.value.engine)
    assertEquals("Transcribiendo en vivo", controller.state.value.label)
    phrase(capture)
    sockets.interim("hola"); runCurrent()
    assertEquals("hola", controller.state.value.interim)
    assertEquals("provisional text is not the text", "", controller.state.value.text)
    sockets.final("Hola."); sockets.turnComplete(); runCurrent()
    assertEquals("Hola.", controller.state.value.text)
    controller.stop()
    testScheduler.advanceTimeBy(1_000); runCurrent()
    val state = controller.state.value
    assertEquals(DictationController.Phase.DONE, state.phase)
    assertEquals("Hola.", state.text)
    assertEquals("", state.interim)
    assertEquals("Dictado listo", state.label)
    assertEquals(0, chain)
    assertTrue("the recording is deleted once Live confirmed it", files.none { it.exists() })
    assertEquals(1, sockets.opens)
    assertEquals(1, metrics.summaries().single().sessions)
  }

  @Test fun aPhraseLiveLostIsRecoveredFromItsRecordingInItsPlace() = runTest {
    val capture = LiveCapture()
    val sockets = FakeSockets()
    val metrics = DictationMetrics()
    val recovered = mutableListOf<File>()
    val controller = dictation(capture, sockets, metrics) { file -> recovered += file; "primera" }
    controller.start()
    runCurrent(); sockets.ready(); runCurrent()
    phrase(capture)
    sockets.listener.onFailure(java.io.IOException("cut"), null, null); runCurrent()
    capture.state = VoiceSessionPolicy.State.RECORDING
    capture.say(); runCurrent()
    sockets.ready(); runCurrent()
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
    sockets.final("segunda"); sockets.turnComplete(); runCurrent()
    controller.stop()
    testScheduler.advanceTimeBy(1_000); runCurrent()
    val state = controller.state.value
    assertEquals("primera segunda", state.text)
    assertEquals("only the lost phrase went to the chain", 1, recovered.size)
    assertFalse(state.incomplete)
    val summary = metrics.summaries().single()
    assertEquals(1, summary.recovered)
    assertEquals(1, summary.reconnects)
  }

  @Test fun aPhraseNoEngineCouldTranscribeLeavesTheDictationIncomplete() = runTest {
    val capture = LiveCapture()
    val sockets = FakeSockets()
    val controller = dictation(capture, sockets, DictationMetrics()) { throw TranscriptionException("Sin conexión.") }
    controller.start()
    runCurrent(); sockets.ready(); runCurrent()
    phrase(capture)
    sockets.listener.onClosed(1008, "API key not valid"); runCurrent()
    controller.stop()
    testScheduler.advanceTimeBy(1_000); runCurrent()
    val state = controller.state.value
    assertEquals(DictationController.Phase.DONE, state.phase)
    assertTrue(state.incomplete)
    assertEquals("Dictado incompleto", state.label)
    assertEquals(DictationController.Engine.CHAIN, state.engine)
  }

  @Test fun aClosedDictationIgnoresLateLiveText() = runTest {
    val capture = LiveCapture()
    val sockets = FakeSockets()
    val controller = dictation(capture, sockets, DictationMetrics()) { "no" }
    controller.start()
    runCurrent(); sockets.ready(); runCurrent()
    phrase(capture)
    controller.close()
    sockets.final("tarde"); sockets.turnComplete(); runCurrent()
    testScheduler.advanceTimeBy(10_000); runCurrent()
    assertEquals(DictationController.Phase.OFF, controller.state.value.phase)
    assertEquals("", controller.state.value.text)
    assertTrue(controller.start())
    assertEquals("", controller.state.value.text)
  }

  @Test fun percentilesAreNearestRank() {
    assertEquals(20L, DictationMetrics.percentile(listOf(40, 10, 20, 30), 50))
    assertEquals(40L, DictationMetrics.percentile(listOf(40, 10, 20, 30), 90))
    assertNull(DictationMetrics.percentile(emptyList(), 50))
  }
}
