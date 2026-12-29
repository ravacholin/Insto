package com.example.speech

import com.example.phone.HealthCode
import com.example.phone.NetworkAccess
import com.example.phone.ProviderHttp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * The chain Gemini Transcribe 1 → Groq Whisper → local, with fake recognizers and the test clock: no Android, no
 * network. Each request must give one transcription (or one error), each provider at most one call, same file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptionChainTest {
  private val audio = File.createTempFile("chain-audio", ".m4a").apply { writeBytes(ByteArray(40_000)) } // ~5 s
  @After fun deleteAudio() { audio.delete() }

  private class Fake(val name: String, var answer: suspend (File) -> String) : AudioTranscriber {
    val files = mutableListOf<File>()
    val calls get() = files.size
    override suspend fun transcribe(file: File): String { files += file; return answer(file) }
  }

  private class Local(var ready: Boolean = true, var answer: suspend (File) -> LocalTranscription = {
    LocalTranscription("prendé la linterna", WordConfidence.of(listOf(0.9)))
  }) : LocalTranscriber {
    val files = mutableListOf<File>()
    override fun isReady() = ready
    override suspend fun transcribe(file: File): LocalTranscription { files += file; return answer(file) }
  }

  private inner class Chain(scope: TestScope) {
    val gemini = Fake("gemini") { "hola Gemini" }
    val groq = Fake("groq") { "hola Groq" }
    val local = Local()
    var provider = TranscriptionProvider.GEMINI
    var geminiConfigured = true
    var fallback = true
    var network = NetworkAccess.VALIDATED
    val geminiBreaker = TranscriptionCircuitBreaker(clock = { scope.testScheduler.currentTime }, unavailableMillis = 600_000)
    val groqBreaker = TranscriptionCircuitBreaker(clock = { scope.testScheduler.currentTime })
    val next = mutableListOf<Pair<TranscriptionSource, FallbackReason>>()
    val localReasons = mutableListOf<FallbackReason>()
    val opened = mutableListOf<TranscriptionSource>()
    private val providers = mapOf(
      TranscriptionSource.GEMINI to RemoteTranscriptionProvider(TranscriptionSource.GEMINI, gemini, geminiBreaker,
        configured = { geminiConfigured }),
      TranscriptionSource.GROQ to RemoteTranscriptionProvider(TranscriptionSource.GROQ, groq, groqBreaker),
    )
    val transcriber = FallbackAudioTranscriber(
      chain = { provider.remoteChain.map(providers::getValue) },
      local = local, enabled = { fallback }, network = { network }, clock = { scope.testScheduler.currentTime },
      onLocal = { localReasons += it }, onCircuitOpened = { opened += it },
      onNextRemote = { source, reason -> next += source to reason },
      localOnly = { provider == TranscriptionProvider.LOCAL },
    )
    suspend fun run(file: File = audio) = transcriber.transcribeDetailed(file)
    suspend fun error(): TranscriptionException = runCatching { run() }.exceptionOrNull() as TranscriptionException
  }

  private fun failure(kind: ProviderHttp.FailureKind, retryAfter: Long? = null) =
    TranscriptionException("falló ($kind)", false, HealthCode.RESPONSE, kind, retryAfter)

  @Test fun geminiIsTheDefaultAndAnsweringNeverTouchesGroqOrThePhone() = runTest {
    // Gemini Live + Transcribe is the default: its files take Gemini Transcribe 1's chain. An explicit choice stays.
    assertEquals(TranscriptionProvider.GEMINI_LIVE, TranscriptionProvider.DEFAULT)
    assertEquals(TranscriptionProvider.GEMINI_LIVE, TranscriptionProvider.of(null))
    assertEquals(TranscriptionProvider.GEMINI, TranscriptionProvider.of("GEMINI"))
    assertEquals(TranscriptionProvider.GROQ, TranscriptionProvider.of("GROQ"))
    assertEquals(TranscriptionProvider.GEMINI.remoteChain, TranscriptionProvider.GEMINI_LIVE.remoteChain)
    val chain = Chain(this)
    val result = chain.run()
    assertEquals("hola Gemini", result.text)
    assertEquals(TranscriptionSource.GEMINI, result.source)
    assertNull(result.fallbackReason)
    assertTrue(result.attempts.isEmpty())
    assertEquals(0, chain.groq.calls)
    assertTrue(chain.local.files.isEmpty())
  }

  @Test fun afterLiveTheRecordingTakesTheChainWithLiveFirstAndTheKeyRestrictionsRespected() = runTest {
    val liveFailure = RemoteAttempt(TranscriptionSource.GEMINI_LIVE, 1_200,
      GeminiLiveTranscriber.exception(LiveFailure.DISCONNECTED))
    // A technical failure of Live: Gemini Transcribe 1 takes the same recording.
    val chain = Chain(this)
    val technical = chain.transcriber.transcribeDetailed(audio, spentMillis = 1_200, prior = listOf(liveFailure))
    assertEquals(TranscriptionSource.GEMINI, technical.source)
    assertEquals(listOf(TranscriptionSource.GEMINI_LIVE), technical.attempts.map { it.source })
    assertEquals(FallbackReason.NETWORK, technical.fallbackReason)
    assertEquals(0, chain.groq.calls)
    // The key rejected (or out of quota) on Live: Transcribe 1 is not called, Groq answers.
    val restricted = Chain(this)
    val viaGroq = restricted.transcriber.transcribeDetailed(audio, 0,
      mapOf(TranscriptionSource.GEMINI to FallbackReason.AUTH),
      listOf(RemoteAttempt(TranscriptionSource.GEMINI_LIVE, 300, GeminiLiveTranscriber.exception(LiveFailure.AUTH))))
    assertEquals(TranscriptionSource.GROQ, viaGroq.source)
    assertEquals(0, restricted.gemini.calls)
    assertEquals(listOf(TranscriptionSource.GEMINI_LIVE to null, TranscriptionSource.GEMINI to FallbackReason.AUTH),
      viaGroq.attempts.map { it.source to it.skipped })
    // Without Internet and with the phone's model, Vosk: nothing remote is tried after Live.
    val offline = Chain(this).apply { network = NetworkAccess.NONE }
    assertEquals(TranscriptionSource.LOCAL, offline.transcriber.transcribeDetailed(audio, prior = listOf(liveFailure)).source)
  }

  @Test fun timeSpentOnLiveComesOutOfTheGlobalBudget() = runTest {
    val chain = Chain(this)
    chain.gemini.answer = { delay(60_000); "tarde" }
    val budget = TranscriptionFallbackPolicy.chainBudgetMillis(audio.length(), 2, localReady = true)
    val started = testScheduler.currentTime
    chain.transcriber.transcribeDetailed(audio, spentMillis = 3_000,
      prior = listOf(RemoteAttempt(TranscriptionSource.GEMINI_LIVE, 3_000, GeminiLiveTranscriber.exception(LiveFailure.FINAL_TIMEOUT))))
    assertTrue(testScheduler.currentTime - started <= budget - 3_000)
  }

  @Test fun everyTechnicalFailureOfGeminiGoesToGroqWithTheSameRecording() = runTest {
    val cases = mapOf(
      ProviderHttp.FailureKind.SERVER to FallbackReason.SERVER, ProviderHttp.FailureKind.NETWORK to FallbackReason.NETWORK,
      ProviderHttp.FailureKind.QUOTA to FallbackReason.QUOTA, ProviderHttp.FailureKind.AUTH to FallbackReason.AUTH,
      ProviderHttp.FailureKind.UNAVAILABLE to FallbackReason.UNAVAILABLE,
      ProviderHttp.FailureKind.INVALID_RESPONSE to FallbackReason.INVALID_RESPONSE,
      ProviderHttp.FailureKind.INVALID_REQUEST to FallbackReason.REJECTED,
    )
    for ((kind, reason) in cases) {
      val chain = Chain(this)
      val error = failure(kind)
      chain.gemini.answer = { throw error }
      val result = chain.run()
      assertEquals(kind.name, TranscriptionSource.GROQ, result.source)
      assertEquals(kind.name, "hola Groq", result.text)
      assertEquals(kind.name, reason, result.fallbackReason)
      assertSame(error, result.remoteFailure)
      assertEquals(listOf(TranscriptionSource.GEMINI), result.attempts.map { it.source })
      assertEquals(TranscriptionSource.GEMINI, result.attempts.single().failure!!.provider)
      assertEquals("Same file, once each", listOf(audio), chain.gemini.files)
      assertEquals(listOf(audio), chain.groq.files)
      assertEquals(listOf(TranscriptionSource.GROQ to reason), chain.next)
      assertTrue(chain.local.files.isEmpty())
    }
  }

  @Test fun aDoubtfulGeminiAnswerStopsTheChain() = runTest {
    val chain = Chain(this)
    val doubtful = TranscriptionException.doubtful()
    chain.gemini.answer = { throw doubtful }
    val thrown = chain.error()
    assertSame(doubtful, thrown)
    assertEquals(TranscriptionSource.GEMINI, thrown.provider)
    assertEquals("Silence never goes to Whisper", 0, chain.groq.calls)
    assertTrue(chain.local.files.isEmpty())
    assertFalse(chain.geminiBreaker.isOpen())
  }

  @Test fun withoutAGeminiKeyGeminiIsSkippedWithoutACallOrAFailure() = runTest {
    val chain = Chain(this)
    chain.geminiConfigured = false
    val result = chain.run()
    assertEquals(TranscriptionSource.GROQ, result.source)
    assertEquals(FallbackReason.NO_KEY, result.fallbackReason)
    assertNull(result.remoteFailure)
    assertEquals(0, chain.gemini.calls)
    assertNull("Skipped is not failed", result.attempts.single().failure)
    assertFalse(chain.geminiBreaker.isOpen())
  }

  @Test fun eachProviderHasItsOwnCircuitAndQuota() = runTest {
    val chain = Chain(this)
    chain.gemini.answer = { throw failure(ProviderHttp.FailureKind.QUOTA, retryAfter = 120_000) }
    assertEquals(TranscriptionSource.GROQ, chain.run().source)
    assertEquals(listOf(TranscriptionSource.GEMINI), chain.opened)
    assertTrue(chain.geminiBreaker.isOpen())
    assertFalse("Gemini's quota never pauses Groq", chain.groqBreaker.isOpen())
    // While Gemini's window lasts it is not even called: Groq answers at once.
    testScheduler.advanceTimeBy(60_000)
    val second = chain.run()
    assertEquals(FallbackReason.CIRCUIT_OPEN, second.fallbackReason)
    assertEquals(1, chain.gemini.calls)
    testScheduler.advanceTimeBy(60_000)
    chain.gemini.answer = { "Gemini volvió" }
    assertEquals("Gemini volvió", chain.run().text)
    assertFalse(chain.geminiBreaker.isOpen())
    // Groq's failures, in turn, never pause Gemini.
    chain.groq.answer = { throw failure(ProviderHttp.FailureKind.UNAVAILABLE) }
    chain.gemini.answer = { throw failure(ProviderHttp.FailureKind.SERVER) }
    assertEquals(TranscriptionSource.LOCAL, chain.run().source)
    assertTrue(chain.groqBreaker.isOpen())
    assertFalse("One server error is not repeated", chain.geminiBreaker.isOpen())
  }

  @Test fun bothRemoteFailingGoLocalOnceAndWithoutThePhoneKeepGroqsError() = runTest {
    val chain = Chain(this)
    chain.gemini.answer = { throw failure(ProviderHttp.FailureKind.SERVER) }
    val groqError = failure(ProviderHttp.FailureKind.NETWORK)
    chain.groq.answer = { throw groqError }
    val result = chain.run()
    assertEquals(TranscriptionSource.LOCAL, result.source)
    assertEquals(FallbackReason.NETWORK, result.fallbackReason)
    assertEquals(listOf(TranscriptionSource.GEMINI, TranscriptionSource.GROQ), result.attempts.map { it.source })
    assertEquals(listOf(audio), chain.local.files)

    val noPhone = Chain(this)
    noPhone.fallback = false
    noPhone.gemini.answer = { throw failure(ProviderHttp.FailureKind.SERVER) }
    noPhone.groq.answer = { throw groqError }
    val thrown = noPhone.error()
    assertSame("Groq's message, as before Gemini", groqError, thrown)
    assertEquals(TranscriptionSource.GROQ, thrown.provider)
    assertEquals(listOf(TranscriptionSource.GEMINI), thrown.attempts.map { it.source })
    assertTrue(noPhone.local.files.isEmpty())
  }

  @Test fun offlineGoesStraightToThePhoneAndWithoutItCallsOnlyGroqOnce() = runTest {
    val chain = Chain(this)
    chain.network = NetworkAccess.NONE
    val result = chain.run()
    assertEquals(TranscriptionSource.LOCAL, result.source)
    assertEquals(FallbackReason.OFFLINE, result.fallbackReason)
    assertEquals(0, chain.gemini.calls + chain.groq.calls)

    val noPhone = Chain(this)
    noPhone.network = NetworkAccess.NONE
    noPhone.local.ready = false
    noPhone.groq.answer = { throw failure(ProviderHttp.FailureKind.NETWORK) }
    runCatching { noPhone.run() }
    assertEquals("No second upload attempt without network", 0, noPhone.gemini.calls)
    assertEquals(1, noPhone.groq.calls)
  }

  @Test fun aSlowGeminiIsCutAndTheWholeChainStaysWithinOneGlobalBudget() = runTest {
    val chain = Chain(this)
    chain.gemini.answer = { delay(60_000); "tarde" }
    val started = testScheduler.currentTime
    val result = chain.run()
    assertEquals(TranscriptionSource.GROQ, result.source)
    assertEquals(FallbackReason.TIMEOUT, result.fallbackReason)
    val primary = TranscriptionFallbackPolicy.primaryBudgetMillis(audio.length())
    assertEquals(primary, result.attempts.single().millis)
    assertEquals(HealthCode.TIMEOUT, result.remoteFailure!!.healthCode)

    // Both slow: Gemini's share, then only what is left for Groq, then the phone. Never 2 × the usual limit.
    val slow = Chain(this)
    slow.gemini.answer = { awaitCancellation() }
    slow.groq.answer = { awaitCancellation() }
    val begin = testScheduler.currentTime
    val local = slow.run()
    assertEquals(TranscriptionSource.LOCAL, local.source)
    val budget = TranscriptionFallbackPolicy.chainBudgetMillis(audio.length(), 2, localReady = true)
    assertEquals(budget, testScheduler.currentTime - begin)
    assertTrue("Bounded: $budget", budget < TranscriptionFallbackPolicy.USUAL_LIMIT_MILLIS)
    assertTrue(started <= begin)
  }

  @Test fun withoutTheLocalModelTheChainNeverWaitsMoreThanOneUpload() = runTest {
    val chain = Chain(this)
    chain.local.ready = false
    chain.gemini.answer = { awaitCancellation() }
    chain.groq.answer = { awaitCancellation() }
    val begin = testScheduler.currentTime
    val thrown = chain.error()
    assertEquals(TranscriptionSource.GROQ, thrown.provider)
    assertEquals(HealthCode.TIMEOUT, thrown.healthCode)
    assertEquals(TranscriptionFallbackPolicy.USUAL_LIMIT_MILLIS, testScheduler.currentTime - begin)
  }

  @Test fun cancellingDuringGeminiStartsNothingElseAndReleasesItsProbe() = runTest {
    val chain = Chain(this)
    chain.gemini.answer = { awaitCancellation() }
    var outcome: Throwable? = null
    val job = launch { outcome = runCatching { chain.run() }.exceptionOrNull() }
    testScheduler.runCurrent()
    job.cancel()
    advanceUntilIdle()
    assertTrue(outcome is CancellationException)
    assertEquals(0, chain.groq.calls)
    assertTrue(chain.local.files.isEmpty())
    chain.gemini.answer = { "otra vez" }
    assertEquals("The abandoned call does not block the next one", "otra vez", chain.run().text)
  }

  @Test fun theLocalChoiceNeverUploadsEvenWithoutTheModel() = runTest {
    val chain = Chain(this)
    chain.provider = TranscriptionProvider.LOCAL
    chain.fallback = false // «si falla» off: the choice is enough.
    val result = chain.run()
    assertEquals(TranscriptionSource.LOCAL, result.source)
    assertEquals(FallbackReason.SELECTED, result.fallbackReason)
    chain.local.ready = false
    val thrown = chain.error()
    assertTrue(thrown.remoteSkipped)
    assertEquals(LocalTranscriptionException.Kind.NOT_INSTALLED, thrown.localFailure!!.kind)
    assertEquals(0, chain.gemini.calls + chain.groq.calls)
    assertTrue(runCatching { chain.transcriber.transcribeSpeculation(audio) }.isFailure)
    assertEquals(0, chain.gemini.calls + chain.groq.calls)
  }

  @Test fun theGroqChoiceIsExactlyGroqAsBefore() = runTest {
    val chain = Chain(this)
    chain.provider = TranscriptionProvider.GROQ
    assertEquals(TranscriptionSource.GROQ, chain.run().source)
    assertEquals(0, chain.gemini.calls)
    chain.fallback = false
    val error = failure(ProviderHttp.FailureKind.SERVER)
    chain.groq.answer = { throw error }
    assertSame(error, chain.error())
  }

  @Test fun concurrentSessionsKeepTheirOwnRecordingAndTheirOwnResult() = runTest {
    val other = File.createTempFile("chain-other", ".m4a").apply { writeBytes(ByteArray(16_000)) }
    try {
      val chain = Chain(this)
      chain.gemini.answer = { file -> delay(100); if (file == other) throw failure(ProviderHttp.FailureKind.SERVER) else "primera" }
      chain.groq.answer = { file -> delay(50); if (file == other) "segunda" else error("Groq never gets the first one") }
      val results = listOf(async { chain.run(audio) }, async { chain.run(other) }).awaitAll()
      assertEquals(listOf("primera", "segunda"), results.map { it.text })
      assertEquals(listOf(TranscriptionSource.GEMINI, TranscriptionSource.GROQ), results.map { it.source })
      assertEquals(listOf(other), chain.groq.files)
      assertEquals(2, chain.gemini.calls)
    } finally { other.delete() }
  }

  @Test fun consecutiveRequestsEachGiveOneTranscriptionAndEachProviderAtMostOnce() = runTest {
    val chain = Chain(this)
    chain.gemini.answer = { throw failure(ProviderHttp.FailureKind.SERVER) }
    repeat(3) { index ->
      val geminiBefore = chain.gemini.calls
      val groqBefore = chain.groq.calls
      chain.run()
      assertTrue("$index", chain.gemini.calls - geminiBefore <= 1)
      assertEquals("$index", 1, chain.groq.calls - groqBefore)
    }
    assertTrue(chain.local.files.isEmpty())
  }

  @Test fun anEarlyTranscriptionUsesTheFirstProviderThatWouldBeCalled() = runTest {
    val chain = Chain(this)
    assertEquals("hola Gemini", chain.transcriber.transcribeSpeculation(audio))
    chain.geminiConfigured = false
    assertEquals("hola Groq", chain.transcriber.transcribeSpeculation(audio))
    chain.network = NetworkAccess.NONE
    assertTrue(runCatching { chain.transcriber.transcribeSpeculation(audio) }.exceptionOrNull() is TranscriptionException)
    assertEquals(1, chain.gemini.calls)
    assertEquals(1, chain.groq.calls)
    assertTrue("Never the phone for a pause", chain.local.files.isEmpty())
  }

  @Test fun theFallbackTablesForTheNextRemoteProvider() {
    assertTrue(TranscriptionFallbackPolicy.eligibleForNextRemote(failure(ProviderHttp.FailureKind.INVALID_REQUEST)))
    assertFalse("Not for the phone", TranscriptionFallbackPolicy.eligible(failure(ProviderHttp.FailureKind.INVALID_REQUEST)))
    assertFalse(TranscriptionFallbackPolicy.eligibleForNextRemote(TranscriptionException.doubtful()))
    assertFalse(TranscriptionFallbackPolicy.eligibleForNextRemote(TranscriptionException.audioRejected("vacío")))
    assertFalse(TranscriptionFallbackPolicy.eligibleForNextRemote(CancellationException("cerrado")))
    assertTrue(TranscriptionFallbackPolicy.primaryBudgetMillis(40_000) < TranscriptionFallbackPolicy.remoteBudgetMillis(40_000))
    assertEquals(TranscriptionFallbackPolicy.remoteBudgetMillis(40_000),
      TranscriptionFallbackPolicy.chainBudgetMillis(40_000, providers = 1, localReady = true))
    assertEquals(TranscriptionFallbackPolicy.USUAL_LIMIT_MILLIS,
      TranscriptionFallbackPolicy.chainBudgetMillis(40_000, providers = 2, localReady = false))
  }

  @Test fun onANetworkNotValidatedYetTheRemoteChainAnswersIfItCan() = runTest {
    val chain = Chain(this).apply { network = NetworkAccess.UNVALIDATED }
    assertEquals(TranscriptionSource.GEMINI, chain.run().source)
    assertTrue(chain.local.files.isEmpty())
  }

  @Test fun onANetworkNotValidatedYetEveryProviderIsTriedBrieflyAndThenThePhoneWithTheSameRecording() = runTest {
    val chain = Chain(this).apply { network = NetworkAccess.UNVALIDATED }
    chain.gemini.answer = { awaitCancellation() }
    chain.groq.answer = { awaitCancellation() }
    repeat(3) { round ->
      val started = testScheduler.currentTime
      assertEquals(TranscriptionSource.LOCAL, chain.run().source)
      assertEquals(TranscriptionFallbackPolicy.UNVALIDATED_MILLIS, testScheduler.currentTime - started)
      // Not suspended: when the network works, the providers are there.
      assertEquals(round + 1, chain.gemini.calls)
      assertEquals(round + 1, chain.groq.calls)
    }
    assertTrue(chain.opened.isEmpty())
    assertTrue(chain.local.files.all { it == audio } && audio.exists())
  }

  @Test fun withoutNetworkOrWithLocalOnlyNobodyRemoteIsCalled() = runTest {
    val offline = Chain(this).apply { network = NetworkAccess.NONE }
    assertEquals(TranscriptionSource.LOCAL, offline.run().source)
    assertEquals(0, offline.gemini.calls + offline.groq.calls)
    for (access in NetworkAccess.entries) {
      val local = Chain(this).apply { provider = TranscriptionProvider.LOCAL; network = access }
      assertEquals(TranscriptionSource.LOCAL, local.run().source)
      assertEquals("$access", 0, local.gemini.calls + local.groq.calls)
    }
  }

  @Test fun aNetworkIsUnvalidatedOnlyWhenItOffersInternet() {
    assertEquals(NetworkAccess.NONE, NetworkAccess.of(internet = false, validated = false))
    assertEquals(NetworkAccess.UNVALIDATED, NetworkAccess.of(internet = true, validated = false))
    assertEquals(NetworkAccess.VALIDATED, NetworkAccess.of(internet = true, validated = true))
  }
}
