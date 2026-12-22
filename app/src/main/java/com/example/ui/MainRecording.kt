package com.example.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.audio.EyesFreeFeedbackManager
import com.example.audio.VoiceRecorderManager
import com.example.data.AssistantPreferences
import com.example.data.PingActionType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The home screen's recording (the orb, not the floating panel): start, the amplitude bars, cancel, and stop and send.
 * Since 1.67.0 it sends to the agent on Slack: the recording is transcribed with the panel's chain and the text goes
 * as a message; without a transcript the audio itself is uploaded (1.73.0: always; the driving contact's WhatsApp is
 * gone with the driving mode). It writes the view model's own [recordingState] and [bannerState], launches in its
 * [viewModelScope], and its jobs are still cancelled by [MainViewModel.onCleared].
 */
internal class MainRecording(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val recorder: VoiceRecorderManager,
  private val recordingState: MutableStateFlow<RecordingUiState>,
  private val bannerState: MutableStateFlow<Pair<String?, Boolean>>,
  private val livePreferences: () -> AssistantPreferences,
  private val log: (PingActionType, String, Int?, String) -> Unit,
  /** The panel's transcription chain; null when nothing usable came out. */
  private val transcribe: suspend (java.io.File) -> String? = { null },
) {
  private var amplitudeJob: Job? = null
  private var stopDispatchJob: Job? = null
  private var dynamicSessionJob: Job? = null
  private var holdSessionJob: Job? = null

  fun close() {
    holdSessionJob?.cancel()
    dynamicSessionJob?.cancel()
    stopDispatchJob?.cancel()
    amplitudeJob?.cancel()
    recorder.release()
  }

  private fun logAction(
    type: PingActionType,
    contactName: String,
    durationSeconds: Int?,
    statusLabel: String,
  ) = log(type, contactName, durationSeconds, statusLabel)

  fun startRecording(lockedHandsFree: Boolean = false): Boolean {
    dynamicSessionJob?.cancel()
    dynamicSessionJob = null
    if (recorder.isRecording) return true
    if (stopDispatchJob?.isActive == true) return false

    val app = application
    val prefs = livePreferences()

    val hasMicPermission =
      ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasMicPermission) {
      EyesFreeFeedbackManager.playErrorCue(app, prefs.eyesFreeAudioCues)
      bannerState.value = "Microphone permission is required to record voice notes." to true
      recordingState.value = RecordingUiState.Idle
      return false
    }

    if (!com.example.phone.AgentTransport.current.configured(app)) {
      EyesFreeFeedbackManager.playErrorCue(app, prefs.eyesFreeAudioCues)
      bannerState.value = com.example.phone.AgentDelivery.NOT_CONFIGURED to true
      return false
    }

    val startResult = recorder.startRecording()
    if (startResult.isFailure) {
      EyesFreeFeedbackManager.playErrorCue(app, prefs.eyesFreeAudioCues)
      bannerState.value =
        "Microphone unavailable: ${startResult.exceptionOrNull()?.localizedMessage ?: "Hardware error"}" to
          true
      recordingState.value = RecordingUiState.Idle
      return false
    }

    EyesFreeFeedbackManager.playStartCue(app, prefs.eyesFreeAudioCues)

    launchAmplitudeUpdates(lockedHandsFree)
    return true
  }

  private fun launchAmplitudeUpdates(lockedHandsFree: Boolean) {
    val initialBars = List(24) { 0.14f }
    recordingState.value =
      RecordingUiState.Recording(
        elapsedMs = recorder.elapsedMillis(),
        amplitudes = initialBars,
        isLockedHandsFree = lockedHandsFree,
      )

    amplitudeJob?.cancel()
    amplitudeJob =
      viewModelScope.launch {
        val rolling = initialBars.toMutableList()
        while (isActive && recorder.isRecording) {
          val amp = recorder.sampleNormalizedAmplitude()
          rolling.removeAt(0)
          rolling.add(amp)
          val current = recordingState.value
          val locked = (current as? RecordingUiState.Recording)?.isLockedHandsFree ?: lockedHandsFree
          recordingState.value =
            RecordingUiState.Recording(
              elapsedMs = recorder.elapsedMillis(),
              amplitudes = rolling.toList(),
              isLockedHandsFree = locked,
            )
          delay(65L)
        }
      }
  }

  fun cancelRecording() {
    holdSessionJob?.cancel()
    holdSessionJob = null
    dynamicSessionJob?.cancel()
    dynamicSessionJob = null
    stopDispatchJob?.cancel()
    stopDispatchJob = null
    amplitudeJob?.cancel()
    amplitudeJob = null
    recorder.cancelRecording()
    recordingState.value = RecordingUiState.Idle
    bannerState.value = "Voice recording cancelled." to false
  }

  fun stopAndSendRecording(onComplete: (Boolean) -> Unit = {}) {
    // Detach (don't cancel mid-flight): the hold session itself may be the caller.
    holdSessionJob.also { holdSessionJob = null }?.cancel()
    dynamicSessionJob?.cancel()
    dynamicSessionJob = null
    if (!recorder.isRecording) {
      recordingState.value = RecordingUiState.Idle
      onComplete(false)
      return
    }
    if (stopDispatchJob?.isActive == true) return

    stopDispatchJob =
      viewModelScope.launch {
        val remainingMs = recorder.remainingMinDurationMillis(minDurationMs = 650L)
        recordingState.value = RecordingUiState.Sending
        if (remainingMs > 0L) {
          delay(remainingMs)
        }

        val elapsedSec = ((recorder.elapsedMillis() / 1000L).toInt()).coerceAtLeast(1)
        amplitudeJob?.cancel()
        amplitudeJob = null

        val prefs = livePreferences()
        // MediaRecorder.stop() finalizes the MP4 container: it can block for a while, so not on the main thread.
        val recordedAudio = RecordingDelivery.finished<com.example.audio.RecordedAudio>(
          stop = { keep -> withContext(Dispatchers.IO) { recorder.stopRecording()?.let(keep) } },
          discard = { it.file.delete() })
        if (recordedAudio == null) {
          recordingState.value = RecordingUiState.Idle
          EyesFreeFeedbackManager.playErrorCue(application, prefs.eyesFreeAudioCues)
          bannerState.value = "Recording failed to save audio." to true
          onComplete(false)
          return@launch
        }

        onComplete(sendToAgent(recordedAudio, prefs, elapsedSec))
      }
  }

  /** To the agent: the transcript as text, or the audio itself when there is none. The recording is deleted after. */
  private suspend fun sendToAgent(audio: com.example.audio.RecordedAudio, prefs: AssistantPreferences, elapsedSec: Int): Boolean {
    val transport = com.example.phone.AgentTransport.current
    val agent = com.example.phone.AgentIdentity.name(application)
    val delivery = RecordingDelivery.run(audio.file, transcribe,
      sendText = { text ->
        com.example.phone.ActionRepeatMemory.markOther()
        transport.send(application, text)
      },
      sendAudio = { file ->
        com.example.phone.ActionRepeatMemory.markOther()
        transport.sendFile(application, file, "audio-${elapsedSec}s.m4a", audio.mimeType.ifBlank { "audio/mp4" }, "Audio de Insto")
      })
    recordingState.value = RecordingUiState.Idle
    if (!delivery.ok) {
      EyesFreeFeedbackManager.playErrorCue(application, prefs.eyesFreeAudioCues)
      bannerState.value = delivery.message() to true
      return false
    }
    EyesFreeFeedbackManager.playSentCue(application, prefs.eyesFreeAudioCues)
    logAction(PingActionType.AUDIO_SENT, agent, elapsedSec, delivery.message())
    bannerState.value = delivery.message() to false
    return true
  }
}
