package com.example.ui

import com.example.phone.AgentDelivery
import com.example.runCatchingCancellable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What the orb does with a finished recording: the transcript as text or, when there is none, the audio itself.
 *
 * Handing it over is the point of no return: the outbox stores the send outside this coroutine and it survives the
 * screen. So a cancellation before that hands over nothing, not even the audio, and one after it loses nothing. The
 * recording is deleted in every case; the outbox keeps its own copy.
 */
internal object RecordingDelivery {
  suspend fun run(
    recording: File,
    transcribe: suspend (File) -> String?,
    sendText: suspend (String) -> AgentDelivery,
    sendAudio: suspend (File) -> AgentDelivery,
  ): AgentDelivery = try {
    val text = runCatchingCancellable { transcribe(recording) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    // Also when the transcription ignored the cancellation and answered anyway.
    currentCoroutineContext().ensureActive()
    if (text != null) sendText(text) else sendAudio(recording)
  } finally {
    recording.delete()
  }

  /** [stop] finishes a recording and may outlive the caller: cancelled meanwhile, nobody else deletes what it left. */
  suspend fun <T : Any> finished(stop: suspend (keep: (T) -> Unit) -> Unit, discard: (T) -> Unit): T? {
    var kept: T? = null
    try {
      stop { kept = it }
    } catch (cancelled: CancellationException) {
      kept?.let(discard)
      throw cancelled
    }
    return kept
  }
}
