package com.example.audio

import java.io.File

/** Hardware boundary permits session behavior tests without opening a microphone. */
interface FloatingAudioCapture {
  val snapshot: FloatingVoiceCapture.Snapshot
  fun start(): Result<Unit>
  fun finish(): RecordedAudio?
  fun cancel()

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
