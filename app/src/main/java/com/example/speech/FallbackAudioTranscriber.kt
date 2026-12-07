package com.example.speech

import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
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
  fun eligible(error: Throwable): Boolean = when (error) {
    is TimeoutCancellationException -> true
    is CancellationException -> false
    is TranscriptionException -> !error.doubtful && !error.audioRejected &&
      error.failureKind != ProviderHttp.FailureKind.INVALID_REQUEST && error.failureKind != ProviderHttp.FailureKind.CANCELLED
    else -> true
  }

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
}

/**
 * Groq Whisper, with the Vosk model as a fallback when Groq or the network fails. With the fallback off, or without
 * a ready local model, it is exactly [remote]: same calls, same limits, same errors. Otherwise:
 *
 * 1. no validated network, or the transcription circuit open → straight to [local], Groq is not called;
 * 2. else Groq, within [TranscriptionFallbackPolicy.remoteBudgetMillis];
 * 3. a failure that [TranscriptionFallbackPolicy.eligible] accepts → [local] with the same file.
 *
 * Never both in parallel, never a new recording, never a second local pass. Groq's own successes and failures feed
 * the circuit; a local result never does.
 */
class FallbackAudioTranscriber(
  private val remote: AudioTranscriber,
  private val local: LocalTranscriber,
  private val enabled: () -> Boolean,
  private val online: () -> Boolean,
  /** Hash of the current Groq key (0 when there is none), to reopen a circuit closed by a rejected key. */
  private val keyFingerprint: () -> Int = { 0 },
  private val breaker: TranscriptionCircuitBreaker = TranscriptionCircuitBreaker(),
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  /** Called once when this request switches to the local recognizer (the pill shows «Reconocimiento local»). */
  private val onLocal: (FallbackReason) -> Unit = {},
  /** Called when a Groq failure opened the circuit. Counts only. */
  private val onCircuitOpened: () -> Unit = {},
) : AudioTranscriber {
  override suspend fun transcribe(file: File): String = transcribeDetailed(file).text

  /** The fallback can act on this request: switched on and the model installed. */
  fun active(): Boolean = enabled() && local.isReady()

  suspend fun transcribeDetailed(file: File): Transcription {
    if (!active()) return Transcription(remote.transcribe(file))
    if (!online()) return localAfter(file, FallbackReason.OFFLINE, null, null)
    val fingerprint = keyFingerprint()
    val attempt = breaker.acquire(fingerprint) ?: return localAfter(file, FallbackReason.CIRCUIT_OPEN, null, null)
    val started = clock()
    val text = try {
      withTimeout(TranscriptionFallbackPolicy.remoteBudgetMillis(file.length())) { remote.transcribe(file) }
    } catch (error: Exception) {
      if (error is CancellationException && (error !is TimeoutCancellationException || !currentCoroutineContext().isActive)) {
        breaker.abandon(attempt)
        throw error
      }
      val remoteMillis = clock() - started
      if (!TranscriptionFallbackPolicy.eligible(error)) {
        // A doubtful answer is still Groq working; a rejected recording says nothing about Groq.
        breaker.complete(attempt, if ((error as? TranscriptionException)?.doubtful == true) null else ProviderHttp.FailureKind.INVALID_REQUEST)
        throw error
      }
      val kind = TranscriptionFallbackPolicy.kindOf(error)
      // 1.43.0: Groq's failure is not shown when the phone transcribes instead; it is counted (class only).
      com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.VOZ, error)
      val failure = error as? TranscriptionException ?: when (kind) {
        ProviderHttp.FailureKind.TIMEOUT -> TranscriptionException(
          "Groq tardó demasiado. El audio se conserva para reintentar.", false, HealthCode.TIMEOUT, kind)
        else -> TranscriptionException(error.message ?: "No se pudo transcribir. El audio se conserva.", false,
          HealthCode.INTERPRETATION, kind)
      }
      if (breaker.complete(attempt, kind, failure.retryAfterMillis, fingerprint, failure)) onCircuitOpened()
      return localAfter(file, FallbackReason.of(kind), failure, remoteMillis)
    }
    breaker.complete(attempt, null)
    return Transcription(text, remoteMillis = clock() - started)
  }

  /**
   * A transcription of a pause («Transcripción anticipada»): Groq only, never the local recognizer, and not counted
   * by the circuit. When the fallback would skip Groq anyway it is not even uploaded: the final audio takes the
   * normal path.
   */
  suspend fun transcribeSpeculation(file: File): String {
    if (active() && (!online() || breaker.isOpen()))
      throw TranscriptionException.skipped(if (online()) FallbackReason.CIRCUIT_OPEN else FallbackReason.OFFLINE)
    return remote.transcribe(file)
  }

  private suspend fun localAfter(
    file: File, reason: FallbackReason, remoteFailure: TranscriptionException?, remoteMillis: Long?,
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
      throw (remoteFailure ?: TranscriptionException.skipped(reason, breaker.lastFailure)).also { it.localFailure = localError }
    }
    return Transcription(result.text.trim(), TranscriptionSource.LOCAL, result.confidence, reason, remoteFailure,
      remoteMillis, clock() - started, result.modelLoadMillis)
  }
}
