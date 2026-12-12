package com.example.speech

import com.example.phone.ProviderHttp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gemini Transcribe Live 1 on the JVM: the wire protocol, one session (pre-roll, chunks, pauses, finals, cancellations,
 * late answers, lost connections, limits) and the panel's controller (generations, fallbacks, circuits, a single
 * final per utterance). A scripted socket stands for the WebSocket; time is virtual.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GeminiLiveTranscriberTest {
  /** A WebSocket that records what the client sends; the test plays the server through [listener]. */
  private class FakeSockets : LiveSocketFactory {
    var opens = 0
    var url: String? = null
    lateinit var listener: LiveSocketListener
    val sent = mutableListOf<String>()
    var accept = true
    var queue = 0L
    var cancelled = false
    var closedWith: Int? = null
    override fun open(url: String, listener: LiveSocketListener): LiveSocket {
      opens++
      this.url = url
      this.listener = listener
      return object : LiveSocket {
        override fun send(text: String): Boolean { if (!accept) return false; sent += text; return true }
        override fun queueSize() = queue
        override fun close(code: Int, reason: String?) { closedWith = code }
        override fun cancel() { cancelled = true }
      }
    }
    fun server(json: String) = listener.onMessage(json)
    fun ready() { listener.onOpen(); server("""{"setupComplete":{}}""") }
    fun final(text: String) = server("""{"serverContent":{"inputTranscription":{"text":${JSONObject.quote(text)}}}}""")
    fun interim(text: String) = server("""{"serverContent":{"interimInputTranscription":{"text":${JSONObject.quote(text)}}}}""")
    fun turnComplete() = server("""{"serverContent":{"turnComplete":true}}""")
    /** The PCM samples of every audio chunk sent, in order. */
    fun samples(): List<Int> = sent.filter { "\"audio\"" in it }.flatMap { message ->
      val data = JSONObject(message).getJSONObject("realtimeInput").getJSONObject("audio").getString("data")
      val bytes = java.util.Base64.getDecoder().decode(data)
      (0 until bytes.size / 2).map { i -> ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort().toInt() }
    }
  }

  private fun frame(index: Int) = ShortArray(320) { (index * 1000 + it % 7 - 3).toShort() }

  private fun TestScope.session(
    sockets: FakeSockets, key: String? = "clave", configured: Boolean = true, online: Boolean = true,
    vocabulary: List<String> = emptyList(), bufferFrames: Int = TranscriptionFallbackPolicy.LIVE_BUFFER_FRAMES,
  ) = LiveTranscriptionSession(backgroundScope, sockets, { key },
    { GeminiLiveProtocol.setup(listOf("es", "en"), vocabulary) }, { configured }, { online },
    { testScheduler.currentTime }, StandardTestDispatcher(testScheduler), bufferFrames = bufferFrames).also { it.start() }

  // ---- Protocol ----

  @Test fun setupAsksForTheLiveModelVerbatimManualActivityLanguagesAndVocabulary() {
    val setup = JSONObject(GeminiLiveProtocol.setup(listOf("es", "en"), listOf("Ciro y los Persas", "Spinetta"))).getJSONObject("setup")
    assertEquals("models/gemini-transcribe-live-1", setup.getString("model"))
    assertEquals("TEXT", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
    val transcription = setup.getJSONObject("inputAudioTranscription")
    assertEquals("VERBATIM", transcription.getString("mode"))
    assertEquals(listOf("es", "en"), (0 until 2).map { transcription.getJSONArray("languageCodes").getString(it) })
    assertEquals("Ciro y los Persas", transcription.getJSONArray("customVocabulary").getString(0))
    assertTrue(setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getBoolean("disabled"))
    // Automatic language: an empty list; no vocabulary: no field.
    val auto = JSONObject(GeminiLiveProtocol.setup(emptyList(), emptyList())).getJSONObject("setup").getJSONObject("inputAudioTranscription")
    assertEquals(0, auto.getJSONArray("languageCodes").length())
    assertFalse(auto.has("customVocabulary"))
  }

  @Test fun audioIsMono16BitLittleEndianPcmInBase64() {
    val message = JSONObject(GeminiLiveProtocol.audio(shortArrayOf(1, -2, 0x1234)))
    val audio = message.getJSONObject("realtimeInput").getJSONObject("audio")
    assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
    val bytes = java.util.Base64.getDecoder().decode(audio.getString("data")).map { it.toInt() and 0xFF }
    assertEquals(listOf(0x01, 0x00, 0xFE, 0xFF, 0x34, 0x12), bytes)
    assertEquals("""{"realtimeInput":{"activityEnd":{}}}""", GeminiLiveProtocol.activityEnd())
  }

  @Test fun serverMessagesAreParsedAndUnknownOnesAreHarmless() {
    assertEquals(listOf(GeminiLiveProtocol.Event.SetupComplete), GeminiLiveProtocol.parse("""{"setupComplete":{}}"""))
    assertEquals(listOf(GeminiLiveProtocol.Event.Interim("pon"), GeminiLiveProtocol.Event.Final("poné")),
      GeminiLiveProtocol.parse("""{"serverContent":{"interimInputTranscription":{"text":"pon"},"inputTranscription":{"text":"poné"}}}"""))
    assertEquals(listOf(GeminiLiveProtocol.Event.TurnComplete), GeminiLiveProtocol.parse("""{"serverContent":{"turnComplete":true}}"""))
    assertEquals(listOf(GeminiLiveProtocol.Event.GoAway(1500)), GeminiLiveProtocol.parse("""{"goAway":{"timeLeft":"1.5s"}}"""))
    assertEquals(listOf(GeminiLiveProtocol.Event.Unknown), GeminiLiveProtocol.parse("no es json"))
    assertEquals(listOf(GeminiLiveProtocol.Event.Unknown), GeminiLiveProtocol.parse("""{"usageMetadata":{}}"""))
  }

  @Test fun finalSegmentsAreJoinedWithoutDoublingACumulativeAnswer() {
    assertEquals("poné música de Coldplay", GeminiLiveProtocol.append("poné música", "de Coldplay"))
    assertEquals("poné música de Coldplay", GeminiLiveProtocol.append("poné música", "poné música de Coldplay"))
    assertEquals("poné", GeminiLiveProtocol.append("", " poné "))
    assertEquals("poné", GeminiLiveProtocol.append("poné", "  "))
  }

  @Test fun closesAndRefusedUpgradesMapToTheirKind() {
    assertEquals(ProviderHttp.FailureKind.AUTH, GeminiLiveProtocol.closeKind(1008, "API key not valid. Please pass a valid API key."))
    assertEquals(ProviderHttp.FailureKind.QUOTA, GeminiLiveProtocol.closeKind(1011, "RESOURCE_EXHAUSTED: quota"))
    assertEquals(ProviderHttp.FailureKind.UNAVAILABLE, GeminiLiveProtocol.closeKind(1008, "models/gemini-transcribe-live-1 is not found"))
    // An unexplained policy close is Live's only, never the whole key.
    assertEquals(ProviderHttp.FailureKind.UNAVAILABLE, GeminiLiveProtocol.closeKind(1008, ""))
    assertEquals(ProviderHttp.FailureKind.TIMEOUT, GeminiLiveProtocol.closeKind(1008, "Session closed due to client inactivity."))
    assertEquals(ProviderHttp.FailureKind.INVALID_REQUEST, GeminiLiveProtocol.closeKind(1007, "Invalid argument"))
    assertEquals(ProviderHttp.FailureKind.SERVER, GeminiLiveProtocol.closeKind(1011, "Internal error"))
    assertEquals(ProviderHttp.FailureKind.NETWORK, GeminiLiveProtocol.closeKind(1006, null))
    assertEquals(ProviderHttp.FailureKind.AUTH, GeminiLiveProtocol.handshakeKind(401, null))
    assertEquals(ProviderHttp.FailureKind.UNAVAILABLE, GeminiLiveProtocol.handshakeKind(403, """{"error":{"status":"PERMISSION_DENIED"}}"""))
    assertEquals(ProviderHttp.FailureKind.AUTH, GeminiLiveProtocol.handshakeKind(400,
      """{"error":{"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}"""))
    assertEquals(ProviderHttp.FailureKind.QUOTA, GeminiLiveProtocol.handshakeKind(429, null))
    assertEquals(ProviderHttp.FailureKind.NETWORK, GeminiLiveProtocol.handshakeKind(null, null))
  }

  // ---- One session ----

  @Test fun framesBeforeSetupCompleteWaitInTheBufferAndGoFirstWithTheSetupFirst() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent()
    assertEquals(1, sockets.opens)
    assertTrue(sockets.url!!.startsWith(GeminiLiveProtocol.URL + "?key="))
    // The person starts talking before the connection is ready: the pre-roll and first words are kept.
    repeat(7) { session.onFrame(frame(it)) }
    runCurrent()
    assertTrue(sockets.sent.isEmpty())
    sockets.ready()
    runCurrent()
    assertTrue(JSONObject(sockets.sent[0]).has("setup"))
    assertEquals(GeminiLiveProtocol.activityStart(), sockets.sent[1])
    // 7 frames = 2240 samples: one 100 ms chunk sent, the rest waits for more audio or the end.
    assertEquals((0 until 5).flatMap { frame(it).toList().map(Short::toInt) }, sockets.samples())
    session.onEnd(complete = true)
    runCurrent()
    assertEquals((0 until 7).flatMap { frame(it).toList().map(Short::toInt) }, sockets.samples())
    assertEquals(GeminiLiveProtocol.activityEnd(), sockets.sent.last())
  }

  @Test fun aShortCommandGivesOneFinalTextAndPartialsAreOnlyShown() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(10) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.interim("pau")
    assertEquals(LivePartial("", "pau"), session.partial.value)
    assertTrue(session.partial.value!!.provisional)
    // A turnComplete before the end of the utterance is not the final.
    sockets.turnComplete()
    assertFalse(session.done)
    sockets.final("Pausá.")
    assertEquals(LivePartial("Pausá.", ""), session.partial.value)
    session.onEnd(true)
    runCurrent()
    advanceTimeBy(300)
    sockets.turnComplete()
    val outcome = session.await(2_000)
    assertEquals("Pausá.", (outcome as LiveOutcome.Text).text)
    assertEquals(300L, outcome.timings.finalMillis)
    assertEquals(1000, sockets.closedWith)
  }

  @Test fun withoutTurnCompleteTheSettledFinalEndsTheTurnAndTranscribeOneIsNotAsked() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(10) { session.onFrame(frame(it)) }
    runCurrent()
    // The server makes the text final in the trailing silence, before activityEnd, and never sends turnComplete.
    sockets.final("Iniciá el cronómetro.")
    advanceTimeBy(600)
    session.onEnd(true)
    runCurrent()
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS - 1)
    assertFalse(session.done)
    advanceTimeBy(2); runCurrent()
    val outcome = session.await(1_500)
    assertEquals("Iniciá el cronómetro.", (outcome as LiveOutcome.Text).text)
    assertEquals(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS, outcome.timings.finalMillis)
  }

  @Test fun aFinalRightBeforeTheEndWaitsForTheQuietWindowSoATailInFlightIsNotCut() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(10) { session.onFrame(frame(it)) }
    runCurrent()
    // A manual cut mid-sentence: the last final arrives as the capture ends, nothing comes after activityEnd.
    sockets.final("Poné una alarma")
    session.onEnd(true)
    runCurrent()
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS + 1); runCurrent()
    assertFalse(session.done)
    // The tail arrives inside the quiet window: it is part of the order.
    advanceTimeBy(400)
    sockets.final("a las siete")
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS - 1); runCurrent()
    assertFalse(session.done)
    advanceTimeBy(2); runCurrent()
    val outcome = session.await(1_500) as LiveOutcome.Text
    assertEquals("Poné una alarma a las siete", outcome.text)
    assertEquals(751L + TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS, outcome.timings.finalMillis)
  }

  @Test fun withNothingAfterTheEndTheQuietWindowIsTheWholeWait() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(10) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.final("Pausá.")
    session.onEnd(true)
    runCurrent()
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_QUIET_MILLIS - 1); runCurrent()
    assertFalse(session.done)
    advanceTimeBy(2); runCurrent()
    val outcome = session.await(1_500) as LiveOutcome.Text
    assertEquals("Pausá.", outcome.text)
    assertEquals(TranscriptionFallbackPolicy.LIVE_SETTLE_QUIET_MILLIS, outcome.timings.finalMillis)
  }

  @Test fun aProvisionalTextAfterTheEndWaitsForItsFinalBeforeSettling() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(20) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.final("No")
    sockets.interim("apagues")
    session.onEnd(true)
    runCurrent()
    // «No» alone is never the order: the provisional rest is still pending.
    advanceTimeBy(1_000); runCurrent()
    assertFalse(session.done)
    sockets.final("apagues la luz")
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS + 1); runCurrent()
    assertEquals("No apagues la luz", (session.await(1_500) as LiveOutcome.Text).text)
  }

  @Test fun pausesNegationsAndMusicNamesKeepEverySegmentVerbatim() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets, vocabulary = listOf("Ciro y los Persas", "Babasónicos"))
    runCurrent(); sockets.ready(); runCurrent()
    val vocabulary = JSONObject(sockets.sent[0]).getJSONObject("setup").getJSONObject("inputAudioTranscription")
      .getJSONArray("customVocabulary")
    assertEquals("Ciro y los Persas", vocabulary.getString(0))
    repeat(40) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.final("No, no pongas")
    sockets.interim("Ciro y")
    assertEquals("No, no pongas Ciro y", session.partial.value!!.text)
    sockets.final("Ciro y los Persas, poné Babasónicos")
    session.onEnd(true)
    runCurrent()
    sockets.turnComplete()
    assertEquals("No, no pongas Ciro y los Persas, poné Babasónicos", (session.await(1_000) as LiveOutcome.Text).text)
  }

  @Test fun anEmptyFinalIsDoubtfulNotAFailure() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(5) { session.onFrame(frame(it)) }
    session.onEnd(true)
    runCurrent()
    sockets.turnComplete()
    assertTrue(session.await(1_000) is LiveOutcome.Empty)
  }

  @Test fun aManualCutWithBackgroundNoiseUsesTheTextOnScreenInsteadOfTranscribeOne() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(20) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.final("Poné")
    // Background noise: Live keeps a provisional text and never closes it.
    sockets.interim("Ciro y los Persas")
    session.onEnd(true)
    runCurrent()
    val before = testScheduler.currentTime
    val outcome = session.await(4_000, manualCut = true)
    assertEquals("Poné Ciro y los Persas", (outcome as LiveOutcome.Text).text)
    assertTrue(outcome.visible)
    // Live got its time to close the text, not the whole finalization limit.
    assertEquals(TranscriptionFallbackPolicy.LIVE_MANUAL_CUT_MILLIS, testScheduler.currentTime - before)
    assertEquals(1000, sockets.closedWith)
    // A late final changes nothing.
    sockets.final("otra cosa")
    assertEquals(outcome, session.await(4_000, manualCut = true))
  }

  @Test fun aManualCutKeepsLivesOwnFinalWhenItArrivesInTimeAndWaitsWhenNothingWasHeard() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(20) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.interim("pausá la mú")
    session.onEnd(true)
    runCurrent()
    sockets.final("Pausá la música.")
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS + 1); runCurrent()
    val outcome = session.await(4_000, manualCut = true) as LiveOutcome.Text
    assertEquals("Pausá la música.", outcome.text)
    assertFalse(outcome.visible)
    // Nothing on screen: the usual wait and, without an answer, the usual fallback.
    val silent = FakeSockets()
    val other = session(silent)
    runCurrent(); silent.ready()
    repeat(5) { other.onFrame(frame(it)) }
    other.onEnd(true)
    runCurrent()
    assertEquals(LiveFailure.FINAL_TIMEOUT, (other.await(2_000, manualCut = true) as LiveOutcome.Failed).failure)
  }

  @Test fun aLostConnectionEndsTheSessionAtOnceAndLateMessagesAreIgnored() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(5) { session.onFrame(frame(it)) }
    runCurrent()
    sockets.listener.onFailure(java.io.IOException("reset"), null, null)
    assertEquals(LiveFailure.DISCONNECTED, session.failedEarly?.failure)
    assertNull(session.partial.value)
    // The capture keeps handing frames and the server answers late: nothing changes, nothing is sent.
    val sentBefore = sockets.sent.size
    session.onFrame(frame(9))
    sockets.final("tarde")
    sockets.turnComplete()
    session.onEnd(true)
    runCurrent()
    assertEquals(sentBefore, sockets.sent.size)
    assertEquals(LiveFailure.DISCONNECTED, (session.await(1_000) as LiveOutcome.Failed).failure)
  }

  @Test fun aCloseBeforeTheFinalOrAQuotaCloseFailsWithItsKind() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    sockets.listener.onClosed(1011, "RESOURCE_EXHAUSTED")
    assertEquals(LiveFailure.QUOTA, session.failedEarly?.failure)
    val refused = FakeSockets()
    val other = session(refused)
    runCurrent()
    refused.listener.onFailure(java.net.ProtocolException("upgrade"), 401, null)
    assertEquals(LiveFailure.AUTH, other.failedEarly?.failure)
  }

  @Test fun theConnectionLimitAbandonsLiveWithoutWaitingForTheEnd() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent()
    session.onFrame(frame(0))
    advanceTimeBy(TranscriptionFallbackPolicy.LIVE_CONNECT_MILLIS + 1)
    runCurrent()
    assertEquals(LiveFailure.CONNECT_TIMEOUT, session.failedEarly?.failure)
    assertTrue(sockets.cancelled)
  }

  @Test fun aLateFinalPastTheFinalizationLimitIsATimeoutAndIsNeverUsed() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(5) { session.onFrame(frame(it)) }
    session.onEnd(true)
    runCurrent()
    val outcome = session.await(1_500)
    assertEquals(LiveFailure.FINAL_TIMEOUT, (outcome as LiveOutcome.Failed).failure)
    sockets.final("demasiado tarde")
    sockets.turnComplete()
    assertEquals(outcome, session.await(1_500))
  }

  @Test fun aFullBufferOrASaturatedSocketAbandonsLive() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets, bufferFrames = 3)
    runCurrent()
    repeat(4) { session.onFrame(frame(it)) }
    assertEquals(LiveFailure.OVERFLOW, session.failedEarly?.failure)

    val slow = FakeSockets()
    val saturated = session(slow)
    runCurrent(); slow.ready()
    slow.queue = TranscriptionFallbackPolicy.LIVE_MAX_QUEUE_BYTES + 1
    repeat(5) { saturated.onFrame(frame(it)) }
    runCurrent()
    assertEquals(LiveFailure.OVERFLOW, saturated.failedEarly?.failure)
  }

  @Test fun anIncompleteCaptureOrNoKeyNeverWaits() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    session.onEnd(complete = false)
    assertEquals(LiveFailure.INCOMPLETE, session.failedEarly?.failure)

    val none = FakeSockets()
    val noKey = session(none, key = null)
    runCurrent()
    assertEquals(LiveFailure.NO_KEY, noKey.failedEarly?.failure)
    assertEquals(0, none.opens)
    val offline = session(FakeSockets(), online = false)
    runCurrent()
    assertEquals(LiveFailure.OFFLINE, offline.failedEarly?.failure)
    assertTrue(LiveFailure.OFFLINE.skipped && LiveFailure.NO_KEY.skipped && !LiveFailure.DISCONNECTED.skipped)
  }

  @Test fun cancellingClosesTheSocketAndNothingAppliesAfterwards() = runTest {
    val sockets = FakeSockets()
    val session = session(sockets)
    runCurrent(); sockets.ready()
    repeat(5) { session.onFrame(frame(it)) }
    runCurrent()
    session.cancel()
    sockets.final("pausá")
    sockets.turnComplete()
    assertTrue(session.await(1_000) is LiveOutcome.Cancelled)
    assertEquals(1000, sockets.closedWith)
    assertNull(session.partial.value)
  }

  // ---- The panel's controller ----

  private class Engine(scope: TestScope, val sockets: FakeSockets = FakeSockets()) {
    val live = TranscriptionCircuitBreaker(clock = { scope.testScheduler.currentTime }, unavailableMillis = 600_000)
    val gemini = TranscriptionCircuitBreaker(clock = { scope.testScheduler.currentTime }, unavailableMillis = 600_000)
    val transcriber = GeminiLiveTranscriber(key = { "clave" }, breaker = live, shared = gemini, sockets = sockets,
      clock = { scope.testScheduler.currentTime }, dispatcher = StandardTestDispatcher(scope.testScheduler))
    var enabled = true
    val controller = LiveTranscriptionController({ transcriber.takeIf { enabled } }, { scope.testScheduler.currentTime })
  }

  @Test fun oneFinalPerUtteranceAndOnlyForItsOwnGeneration() = runTest {
    val engine = Engine(this)
    val tap = checkNotNull(engine.controller.begin(backgroundScope, generation = 7)) as LiveTranscriptionSession
    runCurrent(); engine.sockets.ready()
    repeat(5) { tap.onFrame(frame(it)) }
    tap.onEnd(true)
    runCurrent()
    assertTrue(engine.controller.active(7))
    // Another generation (a new capture, another session) never gets it, and cancels it.
    assertNull(engine.controller.take(8))
    assertTrue(tap.done)

    val second = engine.controller.begin(backgroundScope, generation = 9) as LiveTranscriptionSession
    runCurrent()
    engine.sockets.ready()
    repeat(5) { second.onFrame(frame(it)) }
    runCurrent()
    engine.sockets.interim("subí")
    runCurrent()
    assertEquals("subí", engine.controller.partial.value?.text)
    second.onEnd(true)
    runCurrent()
    val taken = checkNotNull(engine.controller.take(9))
    assertNull(engine.controller.take(9))
    engine.sockets.final("Subí el volumen")
    engine.sockets.turnComplete()
    val result = engine.controller.finish(taken, 2_000) { 900L }
    assertEquals("Subí el volumen", (result as LiveResult.Text).text)
    engine.controller.clearPartial()
    assertNull(engine.controller.partial.value)
  }

  @Test fun aRejectedKeyGoesStraightToGroqAndPausesTranscribeOneToo() = runTest {
    val engine = Engine(this)
    val tap = engine.controller.begin(backgroundScope, 1) as LiveTranscriptionSession
    runCurrent()
    engine.sockets.listener.onClosed(1008, "API key not valid")
    tap.onEnd(true)
    val result = engine.controller.finish(engine.controller.take(1)!!, 2_000) { null } as LiveResult.Fallback
    assertEquals(mapOf(TranscriptionSource.GEMINI to FallbackReason.AUTH), result.skip)
    assertEquals(TranscriptionSource.GEMINI_LIVE, result.attempt.source)
    assertNotNull(result.attempt.failure)
    assertEquals(ProviderHttp.FailureKind.AUTH, engine.gemini.sharedRestriction())
    // While the key is restricted, Live does not even connect.
    assertNull(engine.controller.begin(backgroundScope, 2))
  }

  @Test fun aQuotaSkipsTranscribeOneForThisRequestAndOnlyPausesLive() = runTest {
    val engine = Engine(this)
    val tap = engine.controller.begin(backgroundScope, 1) as LiveTranscriptionSession
    runCurrent()
    engine.sockets.listener.onFailure(java.net.ProtocolException("upgrade"), 429, null)
    tap.onEnd(true)
    val result = engine.controller.finish(engine.controller.take(1)!!, 2_000) { null } as LiveResult.Fallback
    assertEquals(mapOf(TranscriptionSource.GEMINI to FallbackReason.QUOTA), result.skip)
    assertTrue(engine.live.isOpen())
    assertFalse(engine.gemini.isOpen())
  }

  @Test fun disconnectionsFallBackWithTheSameRecordingAndOpenOnlyLivesCircuit() = runTest {
    val engine = Engine(this)
    repeat(2) { round ->
      val tap = engine.controller.begin(backgroundScope, round.toLong()) as LiveTranscriptionSession
      runCurrent(); engine.sockets.ready()
      repeat(5) { tap.onFrame(frame(it)) }
      runCurrent()
      engine.sockets.listener.onClosed(1006, "")
      tap.onEnd(true)
      val result = engine.controller.finish(engine.controller.take(round.toLong())!!, 2_000) { null } as LiveResult.Fallback
      assertTrue(result.skip.isEmpty())
      assertEquals(FallbackReason.NETWORK, result.attempt.reason)
    }
    assertTrue(engine.live.isOpen())
    assertFalse(engine.gemini.isOpen())
    assertNull(engine.controller.begin(backgroundScope, 3))
  }

  @Test fun anotherEngineOrACancellationLeavesNothingBehind() = runTest {
    val engine = Engine(this)
    engine.enabled = false
    assertNull(engine.controller.begin(backgroundScope, 1))
    engine.enabled = true
    val tap = engine.controller.begin(backgroundScope, 2) as LiveTranscriptionSession
    runCurrent(); engine.sockets.ready()
    engine.sockets.interim("ho")
    runCurrent()
    engine.controller.cancel()
    assertTrue(tap.done)
    assertNull(engine.controller.partial.value)
    assertFalse(engine.controller.active(2))
    assertNull(engine.controller.take(2))
    // The circuit was not charged: the next capture connects.
    assertNotNull(engine.controller.begin(backgroundScope, 3))
  }

  @Test fun theFinalizationLimitStaysInsideTheChainsBudget() {
    assertEquals(1_500L, TranscriptionFallbackPolicy.liveFinalizationMillis(0, 0))
    assertEquals(2_000L, TranscriptionFallbackPolicy.liveFinalizationMillis(5_000, 40_000))
    // Never more than Transcribe 1's own share of the same recording, nor than the cap.
    assertTrue(TranscriptionFallbackPolicy.liveFinalizationMillis(120_000, 960_000) <= TranscriptionFallbackPolicy.LIVE_FINAL_MAX_MILLIS)
    assertTrue(TranscriptionFallbackPolicy.liveFinalizationMillis(5_000, 40_000) <= TranscriptionFallbackPolicy.primaryBudgetMillis(40_000))
  }
}
