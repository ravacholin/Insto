package com.example.speech

import com.example.phone.HealthCode
import com.example.phone.NetworkAccess
import com.example.phone.ProviderHttp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Which Groq failures justify transcribing the same recording on the phone. Pure: the table lives only here.
 *
 * Yes: no network, timeout, network/DNS/transport, 429, a missing or rejected key, 5xx, an invalid or empty answer,
 * 404/405/501. No: a cancellation (other than a timeout), a doubtful but valid answer (Groq worked; the audio is kept
 * as before), an empty, unreadable or oversized recording, and a request Groq rejected as malformed (400/413/422…),
 * which the local recognizer would not fix.
 */
object TranscriptionFallbackPolicy {
  fun eligible(error: Throwable): Boolean = usable(error) &&
    com.example.ai.AiRecoveryPolicy.allowsNext(error, com.example.ai.AiProvider.GROQ, com.example.ai.AiProvider.PHONE)

  /** The recognizer's own particularities, before the shared table: a doubtful answer or a rejected recording stays. */
  private fun usable(error: Throwable): Boolean = error !is TranscriptionException || !error.doubtful && !error.audioRejected

  /** The [ProviderHttp.FailureKind] a Groq failure counts as, for the circuit and the metrics. */
  internal fun kindOf(error: Throwable): ProviderHttp.FailureKind = when (error) {
    is TimeoutCancellationException -> ProviderHttp.FailureKind.TIMEOUT
    is TranscriptionException -> error.failureKind ?: ProviderHttp.FailureKind.INVALID_RESPONSE
    else -> ProviderHttp.FailureKind.INVALID_RESPONSE
  }

  /**
   * How long Groq may take when the local recognizer is ready to take over: [FLOOR_MILLIS] plus
   * [MILLIS_PER_AUDIO_SECOND] per second of audio (estimated from the size of the 64 kbit/s AAC recording), never more
   * than the upload's own limit. Without a ready local recognizer nothing changes: the usual limit applies.
   */
  fun remoteBudgetMillis(fileBytes: Long): Long {
    val seconds = (fileBytes / AAC_BYTES_PER_SECOND).coerceAtLeast(0)
    return (FLOOR_MILLIS + seconds * MILLIS_PER_AUDIO_SECOND).coerceAtMost(USUAL_LIMIT_MILLIS)
  }

  const val FLOOR_MILLIS = 8_000L
  const val MILLIS_PER_AUDIO_SECOND = 500L
  /** 64 kbit/s, the bit rate of the panel's AAC writer. */
  const val AAC_BYTES_PER_SECOND = 8_000L
  val USUAL_LIMIT_MILLIS: Long = ProviderHttp.Limits.UPLOAD.callMillis - ProviderHttp.Limits.GRACE_MILLIS

  /**
   * Whether a failure of a provider that is not the last remote one lets the next remote provider try the same
   * recording: everything [eligible] accepts, plus a request this provider rejected as such (400, or the audio over its
   * own inline limit), which another API may accept. Never a doubtful answer, a rejected recording or a cancellation.
   */
  fun eligibleForNextRemote(error: Throwable): Boolean = usable(error) &&
    com.example.ai.AiRecoveryPolicy.allowsNext(error, com.example.ai.AiProvider.GEMINI, com.example.ai.AiProvider.GROQ)

  /**
   * How long the first provider of a longer chain (Gemini Transcribe 1) may take: [PRIMARY_FLOOR_MILLIS] plus
   * [PRIMARY_MILLIS_PER_AUDIO_SECOND] per second of audio, so that a slow answer leaves time to the next provider.
   */
  fun primaryBudgetMillis(fileBytes: Long): Long {
    val seconds = (fileBytes / AAC_BYTES_PER_SECOND).coerceAtLeast(0)
    return (PRIMARY_FLOOR_MILLIS + seconds * PRIMARY_MILLIS_PER_AUDIO_SECOND).coerceAtMost(USUAL_LIMIT_MILLIS / 2)
  }

  /**
   * The global latency budget of every remote attempt of one recording together: waits never add up provider after
   * provider. With the local recognizer ready, one provider keeps [remoteBudgetMillis] (Groq alone: as before) and
   * a chain of two gets half as much again, so Gemini failing late still leaves Groq its time; without it, the
   * usual limit of a single upload covers the whole chain.
   */
  fun chainBudgetMillis(fileBytes: Long, providers: Int, localReady: Boolean): Long = when {
    !localReady -> USUAL_LIMIT_MILLIS
    providers <= 1 -> remoteBudgetMillis(fileBytes)
    else -> (remoteBudgetMillis(fileBytes) * 3 / 2).coerceAtMost(USUAL_LIMIT_MILLIS)
  }

  const val PRIMARY_FLOOR_MILLIS = 5_000L
  const val PRIMARY_MILLIS_PER_AUDIO_SECOND = 300L
  /** Less than this left of the global budget: the next remote provider is not even called. */
  const val MIN_ATTEMPT_MILLIS = 2_000L

  /**
   * Every remote attempt together on a network Android has not validated ([NetworkAccess.UNVALIDATED]) when the local
   * recognizer is ready: long enough for a network that works, short enough for one that does not. The providers share
   * it equally, and none starts with less than [UNVALIDATED_MIN_ATTEMPT_MILLIS].
   */
  const val UNVALIDATED_MILLIS = 4_000L
  const val UNVALIDATED_MIN_ATTEMPT_MILLIS = 1_000L

  // ---- Gemini Transcribe Live 1 (docs/TRANSCRIPCION-GEMINI-LIVE.md): its own limits, inside the global budget. ----

  /** From the microphone opening to `setupComplete`: past it, Live is abandoned and the recording takes the chain. */
  const val LIVE_CONNECT_MILLIS = 4_000L
  /**
   * Frames (20 ms) the session buffers before `setupComplete` or while the socket is slow: 10 s of speech. A full
   * buffer abandons Live; the recording is intact.
   */
  const val LIVE_BUFFER_FRAMES = 500
  /** Bytes queued on the socket and not yet written (≈6 s of base64 PCM): the transmission is saturated past it. */
  const val LIVE_MAX_QUEUE_BYTES = 256L * 1024
  /**
   * Live without `turnComplete`: after `activityEnd`, the final text with nothing provisional pending for this long is
   * the end of the turn (the transcription model does not promise `turnComplete`).
   */
  const val LIVE_SETTLE_MILLIS = 350L
  /**
   * Live without `turnComplete` and no text after `activityEnd` (1.72.0): the last text came before the end, so the
   * server may not have heard the last chunk yet. The turn then also needs this long without text since that last
   * text, so a final still in flight (a manual cut mid-word) is not cut off. When the text came during the trailing
   * silence (the usual end by silence) this window has already passed and the wait stays [LIVE_SETTLE_MILLIS].
   */
  const val LIVE_SETTLE_QUIET_MILLIS = 900L
  /**
   * A manual cut (the person pressed the button while Live still heard something): Live gets this long to make its text
   * final; then the text on screen is used, instead of sending the recording to Transcribe 1.
   */
  const val LIVE_MANUAL_CUT_MILLIS = 1_000L
  const val LIVE_FINAL_FLOOR_MILLIS = 1_500L
  const val LIVE_FINAL_MILLIS_PER_AUDIO_SECOND = 100L
  const val LIVE_FINAL_MAX_MILLIS = 4_000L

  /**
   * How long the final transcription may take after the end of the utterance: [LIVE_FINAL_FLOOR_MILLIS] plus
   * [LIVE_FINAL_MILLIS_PER_AUDIO_SECOND] per second of audio, at most [LIVE_FINAL_MAX_MILLIS] and never more than
   * [primaryBudgetMillis] of the same recording, so a silent Live always leaves the chain its time. The wait is then
   * taken out of the chain's global budget ([FallbackAudioTranscriber.transcribeDetailed] `spentMillis`).
   */
  fun liveFinalizationMillis(audioMillis: Long, fileBytes: Long): Long {
    val seconds = (audioMillis / 1000).coerceAtLeast(0)
    return minOf(LIVE_FINAL_FLOOR_MILLIS + seconds * LIVE_FINAL_MILLIS_PER_AUDIO_SECOND, LIVE_FINAL_MAX_MILLIS,
      primaryBudgetMillis(fileBytes))
  }
}

/**
 * One remote recognizer of the chain: its [transcriber], its own [breaker] and the fingerprint of its key. [configured]
 * is read for each request without any call (a key present, the service switched on); false skips the provider
 * without counting a failure.
 */
class RemoteTranscriptionProvider(
  val source: TranscriptionSource,
  val transcriber: AudioTranscriber,
  val breaker: TranscriptionCircuitBreaker,
  val keyFingerprint: () -> Int = { 0 },
  val configured: () -> Boolean = { true },
)

/**
 * The transcription chain of the panel (docs/TRANSCRIPCION-GEMINI.md and docs/TRANSCRIPCION-RESPALDO.md): the remote
 * providers of [chain] in order (by default Gemini Transcribe 1, then Groq Whisper), then the Vosk model when the
 * fallback is on and the model is ready. With a single provider and no ready local model it is exactly that
 * provider: same call, same limits, same errors (Groq as before Gemini). Otherwise:
 *
 * 1. no network and a ready local model → straight to [local], no upload. With a network Android has not validated, the
 *    remote providers are tried within [TranscriptionFallbackPolicy.UNVALIDATED_MILLIS] altogether, then [local];
 * 2. each remote provider in turn: skipped without a call when it has no key ([RemoteTranscriptionProvider.configured])
 *    or its own circuit is open; else called within its share of one global budget
 *    ([TranscriptionFallbackPolicy.chainBudgetMillis]), so waits never add up;
 * 3. a failure that [TranscriptionFallbackPolicy.eligibleForNextRemote] accepts → the next remote provider with the
 *    same file; after the last one, one that [TranscriptionFallbackPolicy.eligible] accepts → [local].
 *
 * Never two providers in parallel, never a new recording, never a second local pass, never a provider twice. A
 * doubtful answer stops the chain: the provider worked, the audio is kept and nothing runs on its own. Each provider's
 * successes and failures feed only its own circuit; a local result feeds none.
 */
class FallbackAudioTranscriber(
  private val chain: () -> List<RemoteTranscriptionProvider>,
  private val local: LocalTranscriber,
  private val enabled: () -> Boolean,
  private val network: () -> NetworkAccess,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  /** Called once when this request switches to the local recognizer (the pill shows «Reconocimiento local»). */
  private val onLocal: (FallbackReason) -> Unit = {},
  /** Called when a provider's failure opened its circuit. Counts only. */
  private val onCircuitOpened: (TranscriptionSource) -> Unit = {},
  /** Called when the next remote provider takes the recording after [FallbackReason]. Status line and counts only. */
  private val onNextRemote: (TranscriptionSource, FallbackReason) -> Unit = { _, _ -> },
  /** Ajustes → Transcripción → Local: only the phone transcribes; nothing is uploaded. */
  private val localOnly: () -> Boolean = { false },
) : AudioTranscriber {
  /** Groq alone, as before Gemini Transcribe 1 (tests and callers that know a single remote recognizer). */
  constructor(
    remote: AudioTranscriber,
    local: LocalTranscriber,
    enabled: () -> Boolean,
    network: () -> NetworkAccess,
    /** Hash of the current Groq key (0 when there is none), to reopen a circuit closed by a rejected key. */
    keyFingerprint: () -> Int = { 0 },
    breaker: TranscriptionCircuitBreaker = TranscriptionCircuitBreaker(),
    clock: () -> Long = { System.nanoTime() / 1_000_000 },
    onLocal: (FallbackReason) -> Unit = {},
    onCircuitOpened: () -> Unit = {},
  ) : this({ listOf(RemoteTranscriptionProvider(TranscriptionSource.GROQ, remote, breaker, keyFingerprint)) },
    local, enabled, network, clock, onLocal, { onCircuitOpened() })

  override suspend fun transcribe(file: File): String = transcribeDetailed(file).text

  /** The local fallback can act on this request: switched on (or chosen) and the model installed. */
  fun active(): Boolean = (enabled() || localOnly()) && local.isReady()

  /**
   * [spentMillis]: time this request already spent on a streaming attempt (Gemini Transcribe Live 1), taken out of the
   * global budget so waits never add up. [skip]: providers not called for this request and why (Live saw the Gemini
   * key rejected or out of quota: straight to Groq). [prior]: the streaming attempt itself, first in the attempts.
   */
  suspend fun transcribeDetailed(
    file: File, spentMillis: Long = 0, skip: Map<TranscriptionSource, FallbackReason> = emptyMap(),
    prior: List<RemoteAttempt> = emptyList(),
  ): Transcription {
    if (localOnly()) {
      if (!local.isReady()) throw TranscriptionException.localUnavailable(LocalTranscriptionException.notInstalled())
      return localAfter(file, FallbackReason.SELECTED, null, null, emptyList())
    }
    val providers = chain()
    if (providers.isEmpty()) throw TranscriptionException.localUnavailable(LocalTranscriptionException.notInstalled())
    val fallback = active()
    if (!fallback && providers.size == 1 && prior.isEmpty()) {
      // Exactly the single provider, as before: no circuit, no budget of its own.
      val only = providers.single()
      return try {
        Transcription(only.transcriber.transcribe(file), only.source)
      } catch (error: TranscriptionException) {
        error.provider = only.source
        throw error
      }
    }
    val access = network()
    if (fallback && access == NetworkAccess.NONE) return localAfter(file, FallbackReason.OFFLINE, prior.lastOrNull()?.failure, null, prior)
    val offline = !fallback && access == NetworkAccess.NONE
    // Without the phone's recognizer there is nothing to hurry for: the usual limits apply.
    val brief = fallback && access == NetworkAccess.UNVALIDATED
    val floor = if (brief) TranscriptionFallbackPolicy.UNVALIDATED_MIN_ATTEMPT_MILLIS else TranscriptionFallbackPolicy.MIN_ATTEMPT_MILLIS
    val started = clock() - spentMillis.coerceAtLeast(0)
    val budget = TranscriptionFallbackPolicy.chainBudgetMillis(file.length(), providers.size, fallback)
      .let { if (brief) minOf(it, TranscriptionFallbackPolicy.UNVALIDATED_MILLIS) else it }
    val attempts = prior.toMutableList()
    var lastFailure: TranscriptionException? = prior.lastOrNull()?.failure
    var remoteMillis: Long? = null
    for ((index, provider) in providers.withIndex()) {
      val last = index == providers.lastIndex
      // Without the phone, the last provider is always called, as Groq always was: there is nothing after it.
      val unconditional = last && !fallback
      val skip = when {
        unconditional -> null
        // No network and no local model: only the last provider is called, to fail once with its usual message.
        offline -> FallbackReason.OFFLINE
        provider.source in skip -> skip.getValue(provider.source)
        !provider.configured() -> FallbackReason.NO_KEY
        budget - (clock() - started) < floor -> FallbackReason.TIMEOUT
        else -> null
      }
      if (skip != null) { attempts += RemoteAttempt(provider.source, skipped = skip); continue }
      val fingerprint = provider.keyFingerprint()
      val attempt = if (unconditional) null else provider.breaker.acquire(fingerprint)
      if (!unconditional && attempt == null) {
        attempts += RemoteAttempt(provider.source, skipped = FallbackReason.CIRCUIT_OPEN)
        continue
      }
      val left = budget - (clock() - started)
      val share = when {
        unconditional -> left.coerceAtLeast(TranscriptionFallbackPolicy.MIN_ATTEMPT_MILLIS)
        last -> left
        brief -> (left / (providers.size - index)).coerceAtLeast(floor)
        else -> minOf(TranscriptionFallbackPolicy.primaryBudgetMillis(file.length()), left - TranscriptionFallbackPolicy.MIN_ATTEMPT_MILLIS)
          .coerceAtLeast(TranscriptionFallbackPolicy.MIN_ATTEMPT_MILLIS)
      }
      attempts.lastOrNull()?.let { onNextRemote(provider.source, it.reason) }
      val attemptStarted = clock()
      val exchange = ProviderHttp.Exchange()
      val text = try {
        withTimeout(share) { withContext(exchange) { provider.transcriber.transcribe(file) } }
      } catch (error: Exception) {
        if (error is CancellationException && (error !is TimeoutCancellationException || !currentCoroutineContext().isActive)) {
          attempt?.let(provider.breaker::abandon)
          throw error
        }
        val millis = clock() - attemptStarted
        remoteMillis = (remoteMillis ?: 0L) + millis
        val eligible = if (last) TranscriptionFallbackPolicy.eligible(error) else TranscriptionFallbackPolicy.eligibleForNextRemote(error)
        val kind = TranscriptionFallbackPolicy.kindOf(error)
        val failure = error as? TranscriptionException ?: when (kind) {
          ProviderHttp.FailureKind.TIMEOUT -> TranscriptionException(
            "${provider.source.label} tardó demasiado. El audio se conserva para reintentar.", false, exchange.timeoutHealth, kind)
          else -> TranscriptionException(error.message ?: "No se pudo transcribir. El audio se conserva.", false,
            HealthCode.INTERPRETATION, kind)
        }
        failure.provider = provider.source
        if (!eligible || unconditional) {
          // A doubtful answer is still the provider working; a rejected recording says nothing about it.
          if (attempt != null) {
            if (eligible) {
              if (provider.breaker.complete(attempt, kind, failure.retryAfterMillis, fingerprint, failure)) onCircuitOpened(provider.source)
            } else provider.breaker.complete(attempt, if (failure.doubtful) null else ProviderHttp.FailureKind.INVALID_REQUEST)
          }
          failure.attempts = attempts.toList()
          throw if (error is TranscriptionException) error else failure
        }
        // 1.43.0: the failure is not shown when another recognizer transcribes instead; it is counted (class only).
        com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.VOZ, error)
        if (attempt != null && brief && (kind == ProviderHttp.FailureKind.TIMEOUT || kind == ProviderHttp.FailureKind.NETWORK)) {
          // A short limit on a doubtful network says nothing about the provider: it is not suspended for when it works.
          provider.breaker.abandon(attempt)
        } else if (attempt != null && provider.breaker.complete(attempt, kind, failure.retryAfterMillis, fingerprint, failure)) {
          onCircuitOpened(provider.source)
        }
        attempts += RemoteAttempt(provider.source, millis, failure)
        lastFailure = failure
        continue
      }
      attempt?.let { provider.breaker.complete(it, null) }
      return Transcription(text, provider.source, fallbackReason = attempts.lastOrNull()?.reason,
        remoteFailure = lastFailure, remoteMillis = clock() - started, attempts = attempts.toList())
    }
    // Every remote provider failed or was skipped: only reached with a ready local model.
    val reason = attempts.lastOrNull()?.reason ?: FallbackReason.CIRCUIT_OPEN
    return localAfter(file, reason, lastFailure, remoteMillis, attempts, providers.last().breaker.lastFailure)
  }

  /**
   * A transcription of a pause («Transcripción anticipada»): the first remote provider that would be called now
   * (configured, circuit closed), never the local recognizer, and not counted by any circuit. When the chain would
   * skip every remote provider anyway it is not even uploaded: the final audio takes the normal path.
   */
  suspend fun transcribeSpeculation(file: File): String {
    if (localOnly()) throw TranscriptionException.skipped(FallbackReason.SELECTED)
    val providers = chain()
    val fallback = active()
    // On a network not validated yet, only the final recording is uploaded, once and with its short limit.
    if (fallback && network() != NetworkAccess.VALIDATED) throw TranscriptionException.skipped(FallbackReason.OFFLINE)
    val provider = providers.withIndex().firstOrNull { (index, provider) ->
      val unconditional = index == providers.lastIndex && !fallback
      unconditional || provider.configured() && !provider.breaker.isOpen()
    }?.value ?: throw TranscriptionException.skipped(if (network() == NetworkAccess.NONE) FallbackReason.OFFLINE else FallbackReason.CIRCUIT_OPEN)
    return provider.transcriber.transcribe(file)
  }

  private suspend fun localAfter(
    file: File, reason: FallbackReason, remoteFailure: TranscriptionException?, remoteMillis: Long?,
    attempts: List<RemoteAttempt>, lastKnown: TranscriptionException? = null,
  ): Transcription {
    onLocal(reason)
    val started = clock()
    val result = try {
      local.transcribe(file).also { if (it.text.isBlank()) throw LocalTranscriptionException.noSpeech() }
    } catch (error: CancellationException) {
      throw error
    } catch (error: Exception) {
      if (error !is LocalTranscriptionException) com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.VOZ, error)
      val localError = error as? LocalTranscriptionException
        ?: LocalTranscriptionException(LocalTranscriptionException.Kind.UNSUPPORTED_AUDIO,
          "El reconocimiento local no pudo leer el audio. Se conserva para reintentar.")
      val thrown = remoteFailure ?: when (reason) {
        FallbackReason.SELECTED -> TranscriptionException.localUnavailable(localError)
        else -> TranscriptionException.skipped(reason, lastKnown)
      }
      throw thrown.also {
        it.localFailure = localError
        it.attempts = attempts.filter { attempt -> attempt.failure !== thrown }
      }
    }
    return Transcription(result.text.trim(), TranscriptionSource.LOCAL, result.confidence, reason, remoteFailure,
      remoteMillis, clock() - started, result.modelLoadMillis, attempts)
  }
}
