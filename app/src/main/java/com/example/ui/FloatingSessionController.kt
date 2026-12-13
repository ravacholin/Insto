package com.example.ui

import com.example.audio.FloatingAudioCapture
import com.example.audio.RecordedAudio
import com.example.audio.finishOn
import com.example.session.SessionLifecycle
import com.example.session.SessionState
import com.example.phone.LocalCounters
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The voice and text session of the floating panel, on top of [SessionLifecycle]: which request is current, the
 * microphone capture and its job, and the audio and transcript kept for a retry. Extracted from [MainViewModel]
 * without changing behaviour; routing, confirmations and the screenshot stay there.
 */
internal class FloatingSessionController(
  val capture: FloatingAudioCapture,
  private val audioDispatcher: CoroutineDispatcher,
  /** Measures each early transcription for the adaptive policy ([com.example.phone.SpeculativeOp.EARLY_TRANSCRIPTION]). */
  private val gate: com.example.phone.SpeculationGate = com.example.phone.SpeculationGate.Always,
  /**
   * Gemini Transcribe Live 1's session of the current capture (docs/TRANSCRIPCION-GEMINI-LIVE.md). Whatever ends the
   * capture here (a pause, a close, a new capture or text) ends its connection too.
   */
  val live: com.example.speech.LiveTranscriptionController? = null,
) {
  /** Identity and state of floating requests: a result applies only while its request is current. */
  val lifecycle = SessionLifecycle()
  val generation: Long get() = lifecycle.current

  /** The capture loop or the request in progress. */
  var job: Job? = null
  /** The panel went to the background: late answers keep the request instead of applying it. */
  @Volatile var paused = false
  /** The audio of the current request, kept for a retry until it is sent or discarded. */
  var pendingAudio: RecordedAudio? = null
  var pendingTranscript: String? = null
  var transcribing = false
  var deciding = false
  private var retainFinalization: Long? = null

  /**
   * «Transcripción anticipada»: a transcription of a copy of the utterance made during a pause, for the capture of
   * [generation]. Its result replaces the final upload only when the recording ends with the same [lastSpeechMs].
   */
  class Speculation(val generation: Long, val lastSpeechMs: Long, val file: File, val result: Deferred<String>,
    internal val track: com.example.phone.SpeculationTrack? = null) {
    /** Used, failed or discarded: counted once. */
    internal var resolved = false
  }

  var speculation: Speculation? = null
    private set
  /** Taken by the send in progress and not yet resolved: a pause or close still cancels it. */
  private var taken: Speculation? = null

  /**
   * Starts transcribing [file] in [scope] with the same [transcribe] as the final upload (same prompt, same checks,
   * including the low-confidence rejection). The request owns [file] and deletes it when it ends.
   */
  fun speculate(scope: CoroutineScope, generation: Long, file: File, lastSpeechMs: Long, transcribe: suspend (File) -> String) {
    speculation?.let { previous -> speculation = null; dropSpeculation(previous) }
    val track = com.example.phone.SpeculationTrack(com.example.phone.SpeculativeOp.EARLY_TRANSCRIPTION, gate)
    // The upload starts when the body runs: a cancellation before it costs nothing, after it Groq may count it.
    val result = scope.async { try { track.call(); transcribe(file) } finally { track.finished(); file.delete() } }
    speculation = Speculation(generation, lastSpeechMs, file, result, track)
  }

  /** The voice resumed after the copy for [lastSpeechMs]: that request is cancelled. */
  fun invalidateSpeculation(lastSpeechMs: Long) {
    if (speculation?.lastSpeechMs == lastSpeechMs) discardSpeculation()
  }

  /**
   * Pause, close, a new capture or text: the speculation in progress, if any, is cancelled and counted as discarded;
   * the Live connection of the capture is closed.
   */
  fun discardSpeculation() {
    live?.cancel()
    taken?.let(::dropSpeculation)
    val current = speculation ?: return
    speculation = null
    dropSpeculation(current)
  }

  /** The speculation of the capture of [generation], taken out to be awaited; one of another capture is discarded. */
  fun takeSpeculation(generation: Long): Speculation? {
    val current = speculation ?: return null
    if (current.generation != generation) { discardSpeculation(); return null }
    speculation = null
    taken = current
    return current
  }

  /**
   * The transcript of [taken] when the final recording ended at the same [finalLastSpeechMs], else null so the
   * caller uploads the final file as usual. A failure or a low-confidence rejection of the speculation is silent: it
   * is counted here only, never shown nor reported to the Centro de salud.
   */
  suspend fun awaitSpeculation(taken: Speculation, finalLastSpeechMs: Long?): String? {
    if (finalLastSpeechMs != taken.lastSpeechMs) { dropSpeculation(taken); return null }
    taken.track?.needed()
    var failure: Throwable? = null
    val transcript = try {
      taken.result.await()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      // The caller was cancelled (pause, close): the request goes too. Otherwise the request itself was (timeout).
      if (!currentCoroutineContext().isActive) { dropSpeculation(taken); throw cancelled }
      failure = cancelled
      null
    } catch (error: Exception) {
      failure = error
      null
    }?.takeIf { it.isNotBlank() }
    if (this.taken === taken) this.taken = null
    if (taken.resolved) return transcript
    taken.resolved = true
    LocalCounters.add(if (transcript != null) LocalCounters.Key.SPECULATION_USED else LocalCounters.Key.SPECULATION_FAILED)
    if (transcript == null) com.example.speech.TranscriptionDiagnostics.safely { speculationDiscarded() }
    if (transcript != null) taken.track?.used()
    else taken.track?.failed(quota = failure?.let {
      com.example.speech.TranscriptionFallbackPolicy.kindOf(it) == com.example.phone.ProviderHttp.FailureKind.QUOTA } == true)
    return transcript
  }

  /** A taken speculation that will not be used: cancelled, its copy deleted, counted as discarded. */
  fun dropSpeculation(taken: Speculation) {
    if (this.taken === taken) this.taken = null
    taken.result.cancel()
    taken.file.delete()
    if (taken.resolved) return
    taken.resolved = true
    LocalCounters.add(LocalCounters.Key.SPECULATION_DISCARDED)
    com.example.speech.TranscriptionDiagnostics.safely { speculationDiscarded() }
    taken.track?.discarded()
  }

  private fun cancelWork() {
    discardSpeculation()
    val currentJob = job
    job = null
    transcribing = false
    deciding = false
    currentJob?.cancel()
  }

  /** Stops the capture loop and the microphone, discarding what was being recorded. */
  fun stopCapture() {
    cancelWork()
    capture.cancel()
  }

  /** Invalidates UI results before stopping their jobs. Delivered work owns its own lifetime. */
  fun interrupt(discardAudio: Boolean, paused: Boolean = false) {
    lifecycle.cancel()
    this.paused = paused
    retainFinalization = null
    stopCapture()
    if (discardAudio) discardPending()
  }

  /** True when interpretation was stopped and the draft can be retried. */
  fun pause(): Boolean {
    paused = true
    if (transcribing || deciding) {
      interrupt(discardAudio = false, paused = true)
      return true
    }
    // Finalization may still be waiting on the codec. Returning to the panel never authorizes this audio to be sent.
    if (lifecycle.state == SessionState.TRANSCRIBING) retainFinalization = generation
    discardSpeculation()
    return false
  }

  fun shouldRetainFinalizedAudio(id: Long): Boolean = paused || retainFinalization == id

  /** The paused recording is kept for manual retry. Only its generation may publish the result or time out. */
  fun finishForPause(scope: CoroutineScope, onFinished: (RecordedAudio?) -> Unit) {
    val id = lifecycle.begin(SessionState.CAPTURING)
    cancelWork()
    job = scope.launch finish@{
      val deadline = launch {
        delay(PAUSE_FINISH_TIMEOUT_MS)
        if (lifecycle.cancelIfCurrent(id)) onFinished(null)
        this@finish.cancel()
      }
      try {
        val audio = try {
          finishCapture()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
        if (!lifecycle.transition(id, SessionState.IDLE)) {
          audio?.file?.delete()
          return@finish
        }
        pendingAudio = audio
        onFinished(audio)
      } finally {
        deadline.cancel()
      }
    }
  }

  /** Finishes the recording off the main thread; a cancelled caller leaves no file behind. */
  suspend fun finishCapture(): RecordedAudio? = capture.finishOn(audioDispatcher)

  /** Forgets the audio and transcript of the previous request. */
  fun discardPending() {
    pendingAudio?.file?.delete()
    pendingAudio = null
    pendingTranscript = null
  }

  /** The request of [audio] is done with it (handled, or its transcript became a screenshot's text): it goes. */
  fun release(audio: RecordedAudio) {
    audio.file.delete()
    if (pendingAudio === audio) {
      pendingAudio = null
      pendingTranscript = null
    }
  }

  /** A new capture or text: the microphone stops and the previous request's audio is discarded. */
  fun discardCapture() {
    stopCapture()
    discardPending()
  }

  private companion object {
    const val PAUSE_FINISH_TIMEOUT_MS = 5_000L
  }
}
