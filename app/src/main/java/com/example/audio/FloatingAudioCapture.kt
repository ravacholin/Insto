package com.example.audio

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Hardware boundary permits session behavior tests without opening a microphone. */
interface FloatingAudioCapture {
  val snapshot: FloatingVoiceCapture.Snapshot
  fun start(): Result<Unit>
  fun finish(): RecordedAudio?
  fun cancel()

  /** Claims the current recording before dispatching its blocking finalization. Run the returned operation once. */
  fun takeFinalization(): () -> RecordedAudio? = ::finish

  /**
   * «Transcripción anticipada»: who hears about speculative copies of the utterance. Read when a session starts;
   * null (the default) makes no copies. Captures that do not support it ignore it.
   */
  fun setSpeculationListener(listener: SpeculationListener?) {}

  /**
   * How long the next session waits for a voice before it ends silently (1.40.0, the follow-up listening). Read when
   * a session starts; null keeps [VoiceSessionPolicy.INITIAL_LISTEN_MS]. Captures that do not support it ignore it.
   */
  fun setInitialListen(millis: Long?) {}

  /**
   * Live transcription (docs/TRANSCRIPCION-GEMINI-LIVE.md): who receives the PCM of the next session's utterance while
   * it is recorded. Read when a session starts; null (the default) sends nothing. Captures that do not support it
   * ignore it.
   */
  fun setPcmTap(tap: PcmTap?) {}

  /**
   * What Gemini Live heard of the current session's utterance (1.72.0): read by [VoiceSessionPolicy] on every frame to
   * move the end of the recording; null removes it. Applies to the session running now and is cleared when a new one
   * starts. Captures that do not support it ignore it.
   */
  fun setTextHint(hint: TextEndpointHint?) {}

  /**
   * The microphone of a dictation (1.113.0): phrases one after another. By default this capture starts again for each;
   * the app's own keeps one microphone open for all of them ([DictationMicrophone]).
   */
  fun phrases(): PhraseCapture = PhraseByPhrase(this)
}

/** After claiming a recording, finish releasing the codec even if its caller stops waiting. */
internal suspend fun FloatingAudioCapture.finishOn(dispatcher: CoroutineDispatcher): RecordedAudio? {
  currentCoroutineContext().ensureActive()
  val finish = takeFinalization()
  var audio: RecordedAudio? = null
  try {
    withContext(dispatcher + NonCancellable) { audio = finish() }
    currentCoroutineContext().ensureActive()
    return audio
  } catch (cancelled: CancellationException) {
    audio?.file?.delete()
    throw cancelled
  }
}

/**
 * The 16 kHz mono PCM frames of one utterance, exactly those written to the AAC recording and in the same order: the
 * pre-roll and the candidate when speech is confirmed, then every frame until the end. The capture's VAD and
 * [VoiceSessionPolicy] stay the only authority on where the utterance starts and ends: nothing is sent while the
 * capture is only listening, and [onEnd] comes when the capture decided the end.
 *
 * Called from the capture thread: implementations must not block (no network, no locks held for long). An exception
 * thrown here is dropped; the recording never depends on the tap.
 */
interface PcmTap {
  /** One frame (320 samples, 20 ms). The array is the tap's: the capture never touches it again. */
  fun onFrame(frame: ShortArray)
  /** The capture ended. [complete]: the utterance was recorded whole (no failure, no cancellation). */
  fun onEnd(complete: Boolean)
}

/**
 * Speculative copies of the utterance, made during a pause ([VoiceSessionPolicy.shouldSpeculate]). Called from the
 * capture's threads, in order, and must not block. [lastSpeechMs] identifies the utterance: the final recording
 * reports the same value in [FloatingVoiceCapture.Snapshot.lastSpeechMs] when no speech came after the copy.
 */
interface SpeculationListener {
  /**
   * A finished AAC copy of the utterance until [lastSpeechMs] plus the pause so far. From here the listener owns
   * [file] and deletes it; the capture may still delete it when the voice resumes or the session is cancelled.
   */
  fun onSpeculation(file: File, lastSpeechMs: Long)
  /** The voice resumed: the copy for [lastSpeechMs] no longer covers the utterance and was deleted. */
  fun onSpeculationInvalidated(lastSpeechMs: Long)
}
