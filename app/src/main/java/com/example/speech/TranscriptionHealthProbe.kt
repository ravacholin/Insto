package com.example.speech

import com.example.phone.HealthCode
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * The active tests of the Centro de salud for Gemini Transcribe 1 and Gemini Transcribe Live 1: a short bundled phrase
 * (synthetic voice, «avisame en diez minutos», 16 kHz mono PCM in [SAMPLE_ASSET]) goes to the real model the way a
 * request does, with the person's key. The key check alone cannot tell whether the model answers, and it cannot
 * disprove a failure seen while using the app ([com.example.phone.CapabilityHealthEngine] keeps that failure).
 *
 * What counts is that the provider answered, not what it heard: a text or an empty answer (silence for the model) is
 * [HealthCode.VERIFIED]; only the provider's own failures (key, quota, model, network, timeout) fail the test. No
 * circuit, counter or diagnostic is touched, and neither the audio nor the text is kept.
 */
internal object TranscriptionHealthProbe {
  const val SAMPLE_ASSET = "health/transcription-sample.pcm"
  /** The test waits for Live's final longer than a request does: it checks that the model answers, not its latency. */
  const val LIVE_FINAL_MILLIS = 10_000L
  /** The whole test: the encoding, the connection and the answer. */
  const val TIMEOUT_MILLIS = 30_000L

  /** 16-bit little-endian PCM as samples (an odd last byte is dropped). */
  fun samples(bytes: ByteArray): ShortArray = ShortArray(bytes.size / 2) { i ->
    ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
  }

  /** The capture's frames (320 samples, 20 ms), as Live receives them. */
  fun frames(samples: ShortArray): List<ShortArray> =
    (samples.indices step FRAME_SAMPLES).map { samples.copyOfRange(it, minOf(it + FRAME_SAMPLES, samples.size)) }

  /** Gemini Transcribe 1 on [file]: an answer (text or empty) is verified; a provider failure keeps its own code. */
  suspend fun transcribe(transcriber: AudioTranscriber, file: File): HealthCode = try {
    transcriber.transcribe(file)
    HealthCode.VERIFIED
  } catch (error: TimeoutCancellationException) {
    // The transcriber's own time limit; the engine's limit (or «Cancelar») cancels this coroutine instead.
    if (!currentCoroutineContext().isActive) throw error
    HealthCode.TIMEOUT
  } catch (error: CancellationException) {
    throw error
  } catch (error: TranscriptionException) {
    if (error.doubtful) HealthCode.VERIFIED else error.healthCode
  } catch (_: Exception) {
    HealthCode.RESPONSE
  }

  /**
   * Gemini Transcribe Live 1: one session that receives [samples] as a whole utterance and gives its final within
   * [limitMillis]. [session] builds it on the scope it is given (cancelled when the test ends).
   */
  suspend fun live(
    samples: ShortArray,
    limitMillis: Long = LIVE_FINAL_MILLIS,
    session: (CoroutineScope) -> LiveTranscriptionSession,
  ): HealthCode {
    val scope = CoroutineScope(currentCoroutineContext() + SupervisorJob(currentCoroutineContext()[kotlinx.coroutines.Job]))
    return try {
      val live = session(scope)
      live.start()
      frames(samples).forEach(live::onFrame)
      live.onEnd(true)
      code(live.await(limitMillis))
    } finally {
      scope.cancel()
    }
  }

  /** The session with the production setup (languages, manual activity), without vocabulary, circuits or counters. */
  fun liveSession(
    scope: CoroutineScope,
    key: () -> String?,
    settings: GeminiTranscriptionSettings = GeminiTranscriptionSettings(),
    sockets: LiveSocketFactory = OkHttpLiveSockets,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
  ) = LiveTranscriptionSession(scope, sockets, key,
    setupMessage = { GeminiLiveProtocol.setup(settings.languageCodes, emptyList()) },
    configured = { true }, online = { true }, clock = { System.nanoTime() / 1_000_000 }, dispatcher = dispatcher)

  /** How a Live test ended, for the Centro de salud. */
  fun code(outcome: LiveOutcome): HealthCode = when (outcome) {
    is LiveOutcome.Text, is LiveOutcome.Empty -> HealthCode.VERIFIED
    is LiveOutcome.Failed -> when (outcome.failure) {
      LiveFailure.NO_KEY -> HealthCode.CREDENTIAL_MISSING
      LiveFailure.OFFLINE -> HealthCode.OFFLINE
      else -> GeminiLiveTranscriber.exception(outcome.failure).healthCode
    }
    // Only the test itself cancels a session (its limit or «Cancelar»): nothing is known about Live.
    is LiveOutcome.Cancelled -> HealthCode.UNKNOWN
  }

  private const val FRAME_SAMPLES = 320
}
