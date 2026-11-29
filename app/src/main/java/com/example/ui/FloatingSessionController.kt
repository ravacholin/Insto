package com.example.ui

import com.example.audio.FloatingAudioCapture
import com.example.audio.RecordedAudio
import com.example.session.SessionLifecycle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

/**
 * The voice and text session of the floating panel, on top of [SessionLifecycle]: which request is current, the
 * microphone capture and its job, and the audio and transcript kept for a retry. Extracted from [MainViewModel]
 * without changing behaviour; routing, confirmations and the screenshot stay there.
 */
internal class FloatingSessionController(
  val capture: FloatingAudioCapture,
  private val audioDispatcher: CoroutineDispatcher,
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

  /** Stops the capture loop and the microphone, discarding what was being recorded. */
  fun stopCapture(discard: Boolean) {
    check(discard) { "Use asynchronous finalization when retaining audio" }
    job?.cancel()
    job = null
    capture.cancel()
  }

  /** Finishes the recording off the main thread; a cancelled caller leaves no file behind. */
  suspend fun finishCapture(): RecordedAudio? {
    var audio: RecordedAudio? = null
    try {
      return withContext(audioDispatcher) { capture.finish().also { audio = it } }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      audio?.file?.delete()
      throw cancelled
    }
  }

  /** Forgets the audio and transcript of the previous request. */
  fun discardPending() {
    pendingAudio?.file?.delete()
    pendingAudio = null
    pendingTranscript = null
  }

  /** A new capture or text: the microphone stops and the previous request's audio is discarded. */
  fun discardCapture() {
    stopCapture(discard = true)
    discardPending()
  }
}
