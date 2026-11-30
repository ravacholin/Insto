package com.example.speech

import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import java.io.File

fun interface AudioTranscriber {
  suspend fun transcribe(file: File): String
}

/** Who turned the audio into text. */
enum class TranscriptionSource { GROQ, LOCAL }

/**
 * Why the local recognizer was used instead of Groq. [OFFLINE] and [CIRCUIT_OPEN] mean Groq was not called at all;
 * the others name the failure of the Groq attempt (its [ProviderHttp.FailureKind]).
 */
enum class FallbackReason(val id: String) {
  OFFLINE("offline"), CIRCUIT_OPEN("circuit"), TIMEOUT("timeout"), NETWORK("network"), QUOTA("quota"),
  AUTH("auth"), SERVER("server"), UNAVAILABLE("unavailable"), INVALID_RESPONSE("response");

  companion object {
    internal fun of(kind: ProviderHttp.FailureKind?): FallbackReason = when (kind) {
      ProviderHttp.FailureKind.TIMEOUT -> TIMEOUT
      ProviderHttp.FailureKind.NETWORK -> NETWORK
      ProviderHttp.FailureKind.QUOTA -> QUOTA
      ProviderHttp.FailureKind.AUTH -> AUTH
      ProviderHttp.FailureKind.SERVER -> SERVER
      ProviderHttp.FailureKind.UNAVAILABLE -> UNAVAILABLE
      else -> INVALID_RESPONSE
    }
  }
}

/** Per-word confidence of a local transcription (Vosk `conf`, 0..1). Null values: the recognizer gave none. */
data class WordConfidence(val words: Int, val min: Double?, val mean: Double?) {
  companion object {
    val NONE = WordConfidence(0, null, null)
    fun of(values: List<Double?>): WordConfidence {
      val known = values.filterNotNull()
      return WordConfidence(values.size, known.minOrNull(), known.takeIf { it.isNotEmpty() }?.average())
    }
  }
}

/**
 * One transcription and how it was made. [remoteFailure] is the Groq attempt that failed before the local one
 * (null when Groq answered or was not called). Durations are milliseconds of the monotonic clock.
 */
data class Transcription(
  val text: String,
  val source: TranscriptionSource = TranscriptionSource.GROQ,
  val confidence: WordConfidence? = null,
  val fallbackReason: FallbackReason? = null,
  val remoteFailure: TranscriptionException? = null,
  val remoteMillis: Long? = null,
  val localMillis: Long? = null,
  val modelLoadMillis: Long? = null,
)

class TranscriptionException(message: String, val needsKey: Boolean = false) : Exception(message) {
  internal var healthCode: HealthCode = HealthCode.INTERPRETATION
    private set

  /**
   * The transport-level kind of the Groq failure, so the fallback decides without parsing messages. Null for
   * failures that are not the provider's (an empty or oversized recording) and for exceptions built elsewhere.
   */
  internal var failureKind: ProviderHttp.FailureKind? = null
    private set

  /** The recording itself cannot be transcribed (empty, unreadable or too large): no other recognizer is tried. */
  internal var audioRejected: Boolean = false
    private set

  /** `Retry-After` of a 429 or 503, in milliseconds, when the provider sent one. */
  internal var retryAfterMillis: Long? = null
    private set

  /** Set when the local recognizer was tried after this failure and did not produce a text. */
  internal var localFailure: LocalTranscriptionException? = null

  /** Groq was not called (no network, or its circuit was open): there is no provider failure to report. */
  internal var remoteSkipped: Boolean = false
    private set

  /**
   * The provider answered correctly but every segment looked like silence, noise or a repetition
   * ([TranscriptionConfidence]). Not a provider failure: the audio is kept and never sent on its own.
   */
  var doubtful: Boolean = false
    private set

  internal constructor(message: String, needsKey: Boolean, code: HealthCode) : this(message, needsKey) {
    healthCode = code
  }

  internal constructor(
    message: String, needsKey: Boolean, code: HealthCode, kind: ProviderHttp.FailureKind?, retryAfterMillis: Long? = null,
  ) : this(message, needsKey, code) {
    failureKind = kind
    this.retryAfterMillis = retryAfterMillis
  }

  internal companion object {
    const val DOUBTFUL_MESSAGE = "No te entendí bien. Probá de nuevo o descartá el audio."
    const val OFFLINE_MESSAGE = "Sin conexión a Internet. El audio se conserva para reintentar."

    /** Health code VERIFIED: the transcription service worked; only the content was not trustworthy. */
    fun doubtful(): TranscriptionException =
      TranscriptionException(DOUBTFUL_MESSAGE, false, HealthCode.VERIFIED).apply { doubtful = true }

    fun audioRejected(message: String): TranscriptionException =
      TranscriptionException(message, false, HealthCode.INTERPRETATION).apply { audioRejected = true }

    /** Groq was skipped: no network, or its circuit is open. Only thrown when the local recognizer failed too. */
    fun skipped(reason: FallbackReason, last: TranscriptionException? = null): TranscriptionException = when {
      reason == FallbackReason.OFFLINE ->
        TranscriptionException(OFFLINE_MESSAGE, false, HealthCode.OFFLINE, ProviderHttp.FailureKind.NETWORK)
      // The open circuit repeats what Groq last said (a rejected key keeps asking for the key).
      last != null -> TranscriptionException(last.message.orEmpty(), last.needsKey, HealthCode.CIRCUIT_OPEN, last.failureKind)
      else -> TranscriptionException("Groq no está respondiendo. Podés reintentar sin volver a grabar.", false,
        HealthCode.CIRCUIT_OPEN, ProviderHttp.FailureKind.UNAVAILABLE)
    }.apply { remoteSkipped = true }
  }
}
