package com.example.speech

import com.example.phone.DecisionsCircuitBreaker
import com.example.phone.HealthCode
import com.example.phone.NetworkAccess
import com.example.phone.ProviderHttp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The orchestrator with fake transcribers and a fake clock: no Android, no Vosk, no network. */
@OptIn(ExperimentalCoroutinesApi::class)
class FallbackAudioTranscriberTest {
  private val audio = File.createTempFile("fallback-audio", ".m4a").apply { writeBytes(ByteArray(40_000)) } // ~5 s
  @After fun deleteAudio() { audio.delete() }

  private class Remote(var answer: suspend (File) -> String) : AudioTranscriber {
    var calls = 0
    override suspend fun transcribe(file: File): String { calls++; return answer(file) }
  }

  private class Local(var ready: Boolean = true, var answer: suspend (File) -> LocalTranscription = {
    LocalTranscription("iniciá el cronómetro", WordConfidence.of(listOf(0.9, 0.95)))
  }) : LocalTranscriber {
    var calls = 0
    val files = mutableListOf<File>()
    override fun isReady() = ready
    override suspend fun transcribe(file: File): LocalTranscription { calls++; files += file; return answer(file) }
  }

  private inner class Setup(scope: TestScope, val remote: Remote = Remote { "hola Groq" }, val local: Local = Local()) {
    var enabled = true
    var network = NetworkAccess.VALIDATED
    var key = 1
    val reasons = mutableListOf<FallbackReason>()
    var openings = 0
    val breaker = TranscriptionCircuitBreaker(clock = { scope.testScheduler.currentTime })
    val transcriber = FallbackAudioTranscriber(remote, local, { enabled }, { network }, { key }, breaker,
      clock = { scope.testScheduler.currentTime }, onLocal = { reasons += it }, onCircuitOpened = { openings++ })
    suspend fun run() = transcriber.transcribeDetailed(audio)
  }

  private fun failure(kind: ProviderHttp.FailureKind, retryAfter: Long? = null, needsKey: Boolean = false) =
    TranscriptionException("Groq falló ($kind).", needsKey, HealthCode.RESPONSE, kind, retryAfter)

  @Test fun groqAnsweringNeverTouchesTheLocalRecognizer() = runTest {
    val setup = Setup(this)
    val result = setup.run()
    assertEquals("hola Groq", result.text)
    assertEquals(TranscriptionSource.GROQ, result.source)
    assertEquals(0, setup.local.calls)
    assertTrue(setup.reasons.isEmpty())
  }

  @Test fun withTheFallbackOffItIsExactlyGroq() = runTest {
    val error = failure(ProviderHttp.FailureKind.SERVER)
    val setup = Setup(this, Remote { throw error })
    setup.enabled = false
    setup.network = NetworkAccess.NONE
    val thrown = runCatching { setup.run() }.exceptionOrNull()
    assertSame("Same error, same message", error, thrown)
    assertEquals("Groq is called even offline, as before", 1, setup.remote.calls)
    assertEquals(0, setup.local.calls)
  }

  @Test fun withoutTheModelNothingChangesNotEvenTheTimeout() = runTest {
    val setup = Setup(this, Remote { delay(30_000); "lento pero llega" }, Local(ready = false))
    setup.network = NetworkAccess.NONE
    assertEquals("The usual limit, not the bounded budget", "lento pero llega", setup.run().text)
    assertEquals(0, setup.local.calls)
  }

  @Test fun withoutInternetGroqIsNotCalled() = runTest {
    val setup = Setup(this)
    setup.network = NetworkAccess.NONE
    val result = setup.run()
    assertEquals(TranscriptionSource.LOCAL, result.source)
    assertEquals(FallbackReason.OFFLINE, result.fallbackReason)
    assertNull(result.remoteFailure)
    assertEquals(0, setup.remote.calls)
    assertEquals("The same recording, once", listOf(audio), setup.local.files)
  }

  @Test fun aSlowGroqIsCutAtTheBoundedBudgetAndTheSameFileGoesLocal() = runTest {
    val setup = Setup(this, Remote { delay(59_000); "tarde" })
    val result = setup.run()
    assertEquals(TranscriptionSource.LOCAL, result.source)
    assertEquals(FallbackReason.TIMEOUT, result.fallbackReason)
    assertEquals(HealthCode.TIMEOUT, result.remoteFailure!!.healthCode)
    val budget = TranscriptionFallbackPolicy.remoteBudgetMillis(audio.length())
    assertEquals(budget, result.remoteMillis)
    assertTrue("Far below the usual ~59 s: $budget", budget in 8_000..12_000)
  }

  @Test fun quotaWithRetryAfterSkipsGroqForThatLongAndThenProbes() = runTest {
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.QUOTA, retryAfter = 120_000) })
    assertEquals(FallbackReason.QUOTA, setup.run().fallbackReason)
    assertEquals(1, setup.openings)
    setup.remote.answer = { "Groq volvió" }
    testScheduler.advanceTimeBy(119_000)
    assertEquals(FallbackReason.CIRCUIT_OPEN, setup.run().fallbackReason)
    assertEquals("Not called while open", 1, setup.remote.calls)
    testScheduler.advanceTimeBy(1_000)
    assertEquals("The next real request is the probe", TranscriptionSource.GROQ, setup.run().source)
    assertFalse(setup.breaker.isOpen())
  }

  @Test fun quotaWithoutRetryAfterUsesTheDefaultWindow() = runTest {
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.QUOTA) })
    setup.run()
    testScheduler.advanceTimeBy(59_000)
    assertEquals(FallbackReason.CIRCUIT_OPEN, setup.run().fallbackReason)
    testScheduler.advanceTimeBy(1_000)
    setup.run()
    assertEquals(2, setup.remote.calls)
  }

  @Test fun aRejectedKeyKeepsTheCircuitOpenUntilTheKeyChanges() = runTest {
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.AUTH, needsKey = true) })
    val first = setup.run()
    assertEquals(FallbackReason.AUTH, first.fallbackReason)
    assertTrue(first.remoteFailure!!.needsKey)
    testScheduler.advanceTimeBy(24 * 3_600_000L)
    assertEquals(FallbackReason.CIRCUIT_OPEN, setup.run().fallbackReason)
    assertEquals(1, setup.remote.calls)
    setup.key = 2
    setup.remote.answer = { "clave nueva" }
    assertEquals("clave nueva", setup.run().text)
  }

  @Test fun aMissingKeyGoesLocalAndBothFailingRepeatsWhatGroqSaid() = runTest {
    val missing = TranscriptionException("Configurá tu clave de Groq para interpretar el audio.", true,
      HealthCode.CREDENTIAL_MISSING, ProviderHttp.FailureKind.AUTH)
    val setup = Setup(this, Remote { throw missing }, Local(answer = { throw LocalTranscriptionException.noSpeech() }))
    val first = runCatching { setup.run() }.exceptionOrNull() as TranscriptionException
    assertSame(missing, first)
    assertEquals(LocalTranscriptionException.Kind.NO_SPEECH, first.localFailure!!.kind)
    // The circuit skips Groq now; the error still asks for the key.
    val second = runCatching { setup.run() }.exceptionOrNull() as TranscriptionException
    assertTrue(second.remoteSkipped)
    assertTrue(second.needsKey)
    assertEquals(missing.message, second.message)
  }

  @Test fun anEmptyOrInvalidGroqAnswerGoesLocal() = runTest {
    for (kind in listOf(ProviderHttp.FailureKind.INVALID_RESPONSE, ProviderHttp.FailureKind.TOO_LARGE,
      ProviderHttp.FailureKind.UNAVAILABLE, ProviderHttp.FailureKind.SERVER, ProviderHttp.FailureKind.NETWORK)) {
      val setup = Setup(this, Remote { throw failure(kind) })
      assertEquals(kind.name, TranscriptionSource.LOCAL, setup.run().source)
    }
  }

  @Test fun aDoubtfulAnswerOrARejectedRecordingNeverGoesLocal() = runTest {
    for (error in listOf(TranscriptionException.doubtful(), TranscriptionException.audioRejected("vacío"),
      failure(ProviderHttp.FailureKind.INVALID_REQUEST))) {
      val setup = Setup(this, Remote { throw error })
      assertSame(error, runCatching { setup.run() }.exceptionOrNull())
      assertEquals(0, setup.local.calls)
      assertFalse("Says nothing against Groq", setup.breaker.isOpen())
    }
  }

  @Test fun theLocalConfidenceTravelsWithTheResult() = runTest {
    val setup = Setup(this, local = Local(answer = { LocalTranscription("llamá a jua", WordConfidence.of(listOf(0.9, 0.3))) }))
    setup.network = NetworkAccess.NONE
    val result = setup.run()
    assertEquals(0.3, result.confidence!!.min!!, 1e-9)
    assertEquals(0.6, result.confidence!!.mean!!, 1e-9)
  }

  @Test fun bothFailingKeepsGroqsMessageAndSaysWhatTheLocalRecognizerCouldNotDo() = runTest {
    val error = failure(ProviderHttp.FailureKind.NETWORK)
    val setup = Setup(this, Remote { throw error }, Local(answer = { throw LocalTranscriptionException.tooLong(30) }))
    val thrown = runCatching { setup.run() }.exceptionOrNull() as TranscriptionException
    assertSame(error, thrown)
    assertEquals("Groq falló (NETWORK).", thrown.message)
    assertEquals(LocalTranscriptionException.Kind.TOO_LONG, thrown.localFailure!!.kind)
  }

  @Test fun aBlankLocalTextIsAFailureNotATranscription() = runTest {
    val setup = Setup(this, local = Local(answer = { LocalTranscription("  ", WordConfidence.NONE) }))
    setup.network = NetworkAccess.NONE
    val thrown = runCatching { setup.run() }.exceptionOrNull() as TranscriptionException
    assertTrue(thrown.remoteSkipped)
    assertEquals(HealthCode.OFFLINE, thrown.healthCode)
    assertEquals(LocalTranscriptionException.Kind.NO_SPEECH, thrown.localFailure!!.kind)
  }

  @Test fun callerTimeoutReleasesTheProbeForTheNextDictation() = runTest {
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.QUOTA, retryAfter = 60_000) })
    setup.run()
    testScheduler.advanceTimeBy(60_000)
    setup.remote.answer = { awaitCancellation() }
    assertNull(withTimeoutOrNull(100) { setup.run() })
    assertEquals(2, setup.remote.calls)
    assertEquals(1, setup.local.calls)
    assertEquals(1, setup.openings)
    setup.remote.answer = { "Groq volvió" }
    assertEquals(TranscriptionSource.GROQ, setup.run().source)
  }

  @Test fun cancellingNeverStartsTheLocalRecognizerAndReleasesTheProbe() = runTest {
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.UNAVAILABLE) })
    setup.run() // Opens the circuit for 30 s.
    testScheduler.advanceTimeBy(30_000)
    setup.remote.answer = { awaitCancellation() }
    var cancelled: Throwable? = null
    val job = launch { cancelled = runCatching { setup.run() }.exceptionOrNull() }
    testScheduler.runCurrent()
    job.cancel()
    advanceUntilIdle()
    assertTrue(cancelled is CancellationException)
    assertEquals("Only the first request went local", 1, setup.local.calls)
    setup.remote.answer = { "de nuevo" }
    assertEquals("The abandoned probe does not block the next one", "de nuevo", setup.run().text)
  }

  @Test fun repeatedNetworkFailuresOpenTheCircuitAndASuccessClosesIt() = runTest {
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.NETWORK) })
    setup.run()
    assertFalse("One failure is not repeated", setup.breaker.isOpen())
    setup.run()
    assertTrue(setup.breaker.isOpen())
    assertEquals(1, setup.openings)
    assertEquals(FallbackReason.CIRCUIT_OPEN, setup.run().fallbackReason)
    testScheduler.advanceTimeBy(30_000)
    setup.remote.answer = { throw failure(ProviderHttp.FailureKind.NETWORK) }
    setup.run()
    assertTrue("A failed probe reopens it", setup.breaker.isOpen())
    testScheduler.advanceTimeBy(30_000)
    setup.remote.answer = { "volvió" }
    assertEquals("volvió", setup.run().text)
    assertFalse(setup.breaker.isOpen())
    assertEquals("Two failures, the failed probe and the good one; never while open", 4, setup.remote.calls)
  }

  @Test fun consecutiveCommandsEachTakeOnePathOnce() = runTest {
    var groqUp = false
    val setup = Setup(this, Remote { if (groqUp) "groq" else throw failure(ProviderHttp.FailureKind.SERVER) })
    val sources = List(3) { index -> if (index == 2) groqUp = true; setup.run().source }
    assertEquals(listOf(TranscriptionSource.LOCAL, TranscriptionSource.LOCAL, TranscriptionSource.LOCAL), sources)
    testScheduler.advanceTimeBy(30_000)
    assertEquals(TranscriptionSource.GROQ, setup.run().source)
    assertEquals("Never twice on the same request", 3, setup.local.calls)
  }

  @Test fun aSpeculationNeverRunsLocallyAndIsNotUploadedWhenGroqWouldBeSkipped() = runTest {
    val setup = Setup(this)
    assertEquals("hola Groq", setup.transcriber.transcribeSpeculation(audio))
    setup.network = NetworkAccess.NONE
    assertTrue(runCatching { setup.transcriber.transcribeSpeculation(audio) }.exceptionOrNull() is TranscriptionException)
    assertEquals(1, setup.remote.calls)
    assertEquals(0, setup.local.calls)
  }

  @Test fun groqWhisperFailingDoesNotTouchTheInterpretationCircuits() = runTest {
    val decisions = DecisionsCircuitBreaker(clock = { testScheduler.currentTime })
    val setup = Setup(this, Remote { throw failure(ProviderHttp.FailureKind.UNAVAILABLE) })
    setup.run()
    assertTrue(setup.breaker.isOpen())
    assertNotNull("Decisions is not gated by the transcription circuit", decisions.acquire())
    assertFalse(decisions.degraded())
    assertNotSame(TranscriptionCircuitBreaker.shared, setup.breaker)
  }

  @Test fun decisionTable() {
    val eligible = listOf(ProviderHttp.FailureKind.AUTH, ProviderHttp.FailureKind.QUOTA, ProviderHttp.FailureKind.TIMEOUT,
      ProviderHttp.FailureKind.NETWORK, ProviderHttp.FailureKind.SERVER, ProviderHttp.FailureKind.UNAVAILABLE,
      ProviderHttp.FailureKind.INVALID_RESPONSE, ProviderHttp.FailureKind.TOO_LARGE)
    for (kind in eligible) assertTrue(kind.name, TranscriptionFallbackPolicy.eligible(failure(kind)))
    for (kind in listOf(ProviderHttp.FailureKind.INVALID_REQUEST, ProviderHttp.FailureKind.CANCELLED))
      assertFalse(kind.name, TranscriptionFallbackPolicy.eligible(failure(kind)))
    assertFalse(TranscriptionFallbackPolicy.eligible(CancellationException("cerrado")))
    assertFalse(TranscriptionFallbackPolicy.eligible(TranscriptionException.doubtful()))
    assertFalse(TranscriptionFallbackPolicy.eligible(TranscriptionException.audioRejected("vacío")))
    assertTrue("Unknown failures try the phone", TranscriptionFallbackPolicy.eligible(IllegalStateException()))
    // 401/403 → AUTH, 429 → QUOTA, 5xx → SERVER, 404/405/501 → UNAVAILABLE: all eligible.
    for (code in listOf(401, 403, 429, 500, 502, 503, 404, 405, 501))
      assertTrue("$code", ProviderHttp.classifyStatus(code)!! in eligible)
    assertEquals(ProviderHttp.FailureKind.INVALID_REQUEST, ProviderHttp.classifyStatus(400))
  }

  @Test fun theBudgetGrowsWithTheAudioAndNeverExceedsTheUsualLimit() {
    assertEquals(TranscriptionFallbackPolicy.FLOOR_MILLIS, TranscriptionFallbackPolicy.remoteBudgetMillis(0))
    assertEquals(8_000L + 10 * 500, TranscriptionFallbackPolicy.remoteBudgetMillis(80_000))
    assertEquals(TranscriptionFallbackPolicy.USUAL_LIMIT_MILLIS, TranscriptionFallbackPolicy.remoteBudgetMillis(24L * 1024 * 1024))
  }
}
