package com.example.speech

import com.example.phone.CircuitAttempt
import com.example.phone.ProviderCircuit
import com.example.phone.ProviderHttp

/**
 * Circuit of one transcription provider ([shared] is Groq's, [gemini] Gemini Transcribe 1's). Each provider has its
 * own: a Gemini failure never skips Groq, and the reverse. Originally the circuit of Groq's transcription endpoint only (chat, Decisions, extraction keep their own state). In memory, on
 * the shared [ProviderCircuit]: while it is open the audio goes straight to the local recognizer, and the next real
 * request after the window is the single probe. A Groq success closes it.
 *
 * - [ProviderHttp.FailureKind.AUTH] (a rejected or missing key) stays open until the key changes;
 * - [ProviderHttp.FailureKind.QUOTA] opens for the `Retry-After` the provider sent, else [quotaMillis];
 * - [ProviderHttp.FailureKind.UNAVAILABLE] opens for [unavailableMillis] (by default [recoveryMillis]) at once;
 * - network, timeout, server and invalid answers open after [failureLimit] in a row (or a failed probe);
 * - anything else (a rejected request, a doubtful but valid answer) says nothing about the provider's health.
 */
class TranscriptionCircuitBreaker(
  failureLimit: Int = 2,
  private val recoveryMillis: Long = 30_000,
  private val quotaMillis: Long = 60_000,
  clock: () -> Long = { System.nanoTime() / 1_000_000 },
  /** How long a model the key cannot reach (404/405/501, a region or plan without it) is skipped. */
  private val unavailableMillis: Long = recoveryMillis,
) {
  private val circuit = ProviderCircuit(failureLimit, recoveryMillis, clock)
  /** Fingerprint of the key Groq rejected; another key closes the circuit. Never the key itself. */
  private var rejectedKey: Int? = null
  /** What Groq said last time it failed, repeated when the circuit skips it and the local recognizer fails too. */
  @Volatile internal var lastFailure: TranscriptionException? = null
    private set

  val openings: Long get() = circuit.openings

  @Synchronized internal fun acquire(keyFingerprint: Int?): CircuitAttempt? {
    if (rejectedKey != null && rejectedKey != keyFingerprint) {
      rejectedKey = null
      lastFailure = null
      circuit.reset()
    }
    return circuit.acquire()
  }

  /** Returns true when this outcome opened the circuit. [failure] null is a successful answer. */
  @Synchronized internal fun complete(
    attempt: CircuitAttempt, failure: ProviderHttp.FailureKind?, retryAfterMillis: Long? = null,
    keyFingerprint: Int? = null, error: TranscriptionException? = null,
  ): Boolean {
    val outcome = when (failure) {
      null -> ProviderCircuit.Outcome.Success
      ProviderHttp.FailureKind.AUTH -> ProviderCircuit.Outcome.Open(ProviderCircuit.UNTIL_RESET)
      ProviderHttp.FailureKind.QUOTA -> ProviderCircuit.Outcome.Open(retryAfterMillis?.takeIf { it > 0 } ?: quotaMillis)
      ProviderHttp.FailureKind.UNAVAILABLE -> ProviderCircuit.Outcome.Open(unavailableMillis)
      ProviderHttp.FailureKind.NETWORK, ProviderHttp.FailureKind.TIMEOUT, ProviderHttp.FailureKind.SERVER,
      ProviderHttp.FailureKind.INVALID_RESPONSE, ProviderHttp.FailureKind.TOO_LARGE -> ProviderCircuit.Outcome.Failure
      ProviderHttp.FailureKind.INVALID_REQUEST, ProviderHttp.FailureKind.CANCELLED -> ProviderCircuit.Outcome.Neutral
    }
    val opened = circuit.complete(attempt, outcome)
    when (failure) {
      null -> { lastFailure = null; rejectedKey = null }
      ProviderHttp.FailureKind.AUTH -> { if (opened) rejectedKey = keyFingerprint; lastFailure = error }
      else -> if (outcome != ProviderCircuit.Outcome.Neutral) lastFailure = error
    }
    return opened
  }

  internal fun abandon(attempt: CircuitAttempt) = circuit.abandon(attempt)

  /** Open and still inside its window: the next request would skip Groq. */
  fun isOpen(): Boolean = circuit.openRecently()

  companion object {
    /** The process's circuit: the panel is recreated on each opening, Groq's state is not. */
    val shared = TranscriptionCircuitBreaker()

    /**
     * Gemini Transcribe 1's circuit. A model this key cannot use is skipped for 10 minutes (Groq answers meanwhile)
     * instead of 30 s, so a key without access does not add a failed call to every dictation.
     */
    val gemini = TranscriptionCircuitBreaker(unavailableMillis = 10 * 60_000L)
  }
}
