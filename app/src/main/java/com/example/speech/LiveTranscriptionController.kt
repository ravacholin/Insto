package com.example.speech

import com.example.audio.PcmTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the panel does with the utterance once Live is done with it. */
sealed interface LiveResult {
  /** The single final transcription of the utterance: the only Live text that reaches the router. */
  data class Text(val text: String, val millis: Long, val timings: LiveTimings) : LiveResult
  /** Live worked and heard nothing: doubtful, the audio is kept, no other model is asked on its own. */
  data class Doubtful(val millis: Long, val timings: LiveTimings) : LiveResult
  /**
   * Live did not give the text: the recording takes the chain, with [attempt] first in its attempts, [skip] for the
   * providers this request must not call (the Gemini key rejected or out of quota: straight to Groq) and
   * [spentMillis] taken out of the global budget.
   */
  data class Fallback(
    val attempt: RemoteAttempt, val skip: Map<TranscriptionSource, FallbackReason>, val spentMillis: Long,
    val timings: LiveTimings,
  ) : LiveResult
  /** Cancelled (closed, edited, a new capture, «Cancelar»): nothing applies. */
  data object Cancelled : LiveResult
}

/**
 * The panel's Live session, bound to the generation of [com.example.ui.FloatingSessionController] and independent of
 * the view model (docs/TRANSCRIPCION-GEMINI-LIVE.md). Main thread only, except the [PcmTap] it hands to the capture.
 *
 * - [begin] when the microphone opens: connects at once (without delaying the microphone) and returns the tap;
 * - [partial] relays what Live hears while the person speaks, for display only;
 * - [take] when the capture of that generation is sent: the session leaves the controller, so its final can be used
 *   only once; a session of another generation is cancelled;
 * - [cancel] on close, edition, a new capture, a pause or «Cancelar».
 */
class LiveTranscriptionController(
  /** Null when Live is not the chosen engine for this capture (or a test runs without it). */
  private val transcriber: () -> GeminiLiveTranscriber?,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  class Taken internal constructor(val generation: Long, internal val started: GeminiLiveTranscriber.Started) {
    val session: LiveTranscriptionSession get() = started.session
  }

  private class Current(val generation: Long, val started: GeminiLiveTranscriber.Started, val relay: Job)

  private var current: Current? = null
  private var taken: Taken? = null
  private val partialState = MutableStateFlow<LivePartial?>(null)
  /** The provisional and final text of the utterance in progress; null when there is none. Display only. */
  val partial: StateFlow<LivePartial?> = partialState

  /**
   * The capture of [generation] starts: the previous session (if any) is cancelled and a new one connects. Null when
   * Live is not used for this capture (another engine, circuit open, the Gemini key restricted): the capture then
   * goes on in the conventional mode, with its speculative transcription.
   */
  fun begin(scope: CoroutineScope, generation: Long): PcmTap? {
    cancel()
    val started = transcriber()?.start(scope) ?: return null
    val relay = scope.launch {
      started.session.partial.collect { if (current?.started === started) partialState.value = it }
    }
    current = Current(generation, started, relay)
    return started.session
  }

  /** A session of [generation] is streaming or may still answer: the speculative transcription stays off. */
  fun active(generation: Long): Boolean = current?.let { it.generation == generation && it.started.session.failedEarly == null } == true

  /** The session of [generation], out of the controller, to await its final once; another generation's is cancelled. */
  fun take(generation: Long): Taken? {
    val now = current ?: return null
    if (now.generation != generation) { cancel(); return null }
    current = null
    now.relay.cancel()
    return Taken(generation, now.started).also { taken = it }
  }

  /**
   * The final transcription of [taken], waiting at most [limitMillis] (the finalization limit). Records the outcome in
   * Live's circuit and diagnostics; [speechEndedMillisAgo] gives the time from the end of speech to the final.
   */
  suspend fun finish(taken: Taken, limitMillis: Long, manualCut: Boolean = false, speechEndedMillisAgo: () -> Long?): LiveResult {
    val started = clock()
    val outcome = taken.session.await(limitMillis, manualCut)
    if (this.taken === taken) this.taken = null
    val millis = clock() - started
    val speechToFinal = if (outcome is LiveOutcome.Text || outcome is LiveOutcome.Empty) speechEndedMillisAgo() else null
    taken.started.owner.complete(taken.started, outcome, speechToFinal)
    return when (outcome) {
      is LiveOutcome.Text -> LiveResult.Text(outcome.text, millis, outcome.timings)
      is LiveOutcome.Empty -> LiveResult.Doubtful(millis, outcome.timings)
      is LiveOutcome.Cancelled -> LiveResult.Cancelled
      is LiveOutcome.Failed -> {
        val failure = outcome.failure
        val attempt = if (failure.skipped) RemoteAttempt(TranscriptionSource.GEMINI_LIVE,
          skipped = if (failure == LiveFailure.OFFLINE) FallbackReason.OFFLINE else FallbackReason.NO_KEY)
        else RemoteAttempt(TranscriptionSource.GEMINI_LIVE, millis, GeminiLiveTranscriber.exception(failure))
        val skip = when (failure) {
          LiveFailure.AUTH -> mapOf(TranscriptionSource.GEMINI to FallbackReason.AUTH)
          LiveFailure.QUOTA -> mapOf(TranscriptionSource.GEMINI to FallbackReason.QUOTA)
          else -> emptyMap()
        }
        LiveResult.Fallback(attempt, skip, millis, outcome.timings)
      }
    }
  }

  /** Cancels the session in progress and any taken one not finished yet; the partial text goes away. */
  fun cancel() {
    current?.let { now ->
      current = null
      now.relay.cancel()
      now.started.session.cancel()
      now.started.owner.complete(now.started, LiveOutcome.Cancelled(now.started.session.timings), null)
    }
    taken?.let(::drop)
    partialState.value = null
  }

  /** A taken session that will not be awaited (the request ended another way): cancelled and recorded once. */
  fun drop(taken: Taken) {
    if (this.taken === taken) this.taken = null
    taken.session.cancel()
    taken.started.owner.complete(taken.started, LiveOutcome.Cancelled(taken.session.timings), null)
    if (current == null && this.taken == null) partialState.value = null
  }

  /** The utterance's text was used or dropped: nothing provisional stays on screen (unless a new capture streams). */
  fun clearPartial() { if (current == null) partialState.value = null }
}

