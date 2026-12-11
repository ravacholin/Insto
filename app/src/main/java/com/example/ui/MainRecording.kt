package com.example.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.audio.EyesFreeFeedbackManager
import com.example.audio.VoiceRecorderManager
import com.example.data.AssistantPreferences
import com.example.data.PingActionType
import com.example.whatsapp.DispatchResult
import com.example.whatsapp.WhatsAppDispatcher
import com.example.assist.PingAutoSendAccessibilityService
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
 * as a message; without a transcript the audio itself is uploaded. While driving with a driving contact it is that
 * person's WhatsApp, as before. It writes the view model's own [recordingState] and [bannerState], launches in its
 * [viewModelScope], and its jobs are still cancelled by [MainViewModel.onCleared].
 */
internal class MainRecording(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val recorder: VoiceRecorderManager,
  private val recordingState: MutableStateFlow<RecordingUiState>,
  private val bannerState: MutableStateFlow<Pair<String?, Boolean>>,
  private val livePreferences: () -> AssistantPreferences,
  private val liveContact: (AssistantPreferences) -> com.example.data.PinnedContact?,
  private val log: (PingActionType, String, Int?, String) -> Unit,
  /** The panel's transcription chain; null when nothing usable came out. */
  private val transcribe: suspend (java.io.File) -> String? = { null },
) {
  var amplitudeJob: Job? = null
  var stopDispatchJob: Job? = null
  var dynamicSessionJob: Job? = null
  var holdSessionJob: Job? = null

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

    if (liveContact(prefs) == null && !com.example.phone.AgentTransport.current.configured(app)) {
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
        val recordedAudio = withContext(Dispatchers.IO) { recorder.stopRecording() }
        if (recordedAudio == null) {
          recordingState.value = RecordingUiState.Idle
          EyesFreeFeedbackManager.playErrorCue(application, prefs.eyesFreeAudioCues)
          bannerState.value = "Recording failed to save audio." to true
          onComplete(false)
          return@launch
        }

        val contact = liveContact(prefs)
        if (contact == null) {
          onComplete(sendToAgent(recordedAudio, prefs, elapsedSec))
          return@launch
        }

        // Automatic Send only with the same checks as the floating panel: this chat (name and number) and this exact
        // recording. Without a connected Accessibility service (or with an unverifiable AMR fallback) the share opens
        // unarmed, as before, and the banner asks for the Send tap.
        val autoSend = com.example.assist.MainAudioSendPolicy.autoSend(
          accessibilityEnabled = PingAutoSendAccessibilityService.isEnabled(application),
          accessibilityConnected = PingAutoSendAccessibilityService.isConnected(),
          fileName = recordedAudio.file.name,
        )

        com.example.phone.ActionRepeatMemory.markOther()
        val dispatchResult =
          WhatsAppDispatcher.sendWhatsAppAudio(
            context = application,
            phoneNumber = contact.phoneNumber,
            audioFile = recordedAudio.file,
            preferredFlavor = prefs.preferredFlavor,
            isAutoSendServiceEnabled = autoSend,
            boomerangReturn = prefs.boomerangReturnEnabled,
            mimeType = recordedAudio.mimeType,
            recipientName = contact.displayName.takeIf { autoSend },
          )

        recordingState.value = RecordingUiState.Idle

        val success =
          when (dispatchResult) {
            is DispatchResult.AudioDispatched -> {
              if (!dispatchResult.autoSendArmed) {
                EyesFreeFeedbackManager.playSentCue(application, prefs.eyesFreeAudioCues)
              }
              val status =
                when {
                  dispatchResult.autoSendArmed -> "Auto-sending ${elapsedSec}s audio"
                  dispatchResult.usedChooserFallback -> "Choose app to send ${elapsedSec}s audio"
                  else -> "Audio de ${elapsedSec}s listo en WhatsApp: tocá Enviar para mandarlo."
                }
              logAction(
                type = PingActionType.AUDIO_SENT,
                contactName = contact.displayName,
                durationSeconds = elapsedSec,
                statusLabel = status,
              )
              bannerState.value = status to false
              true
            }
            is DispatchResult.Error -> {
              EyesFreeFeedbackManager.playErrorCue(application, prefs.eyesFreeAudioCues)
              bannerState.value = dispatchResult.message to true
              false
            }
            else -> false
          }
        onComplete(success)
      }
  }

  /** To the agent: the transcript as text, or the audio itself when there is none. The recording is deleted after. */
  private suspend fun sendToAgent(audio: com.example.audio.RecordedAudio, prefs: AssistantPreferences, elapsedSec: Int): Boolean {
    val transport = com.example.phone.AgentTransport.current
    val agent = com.example.phone.AgentIdentity.name(application)
    try {
      val text = runCatching { transcribe(audio.file) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
      com.example.phone.ActionRepeatMemory.markOther()
      val delivery = if (text != null) transport.send(application, text)
        else transport.sendFile(application, audio.file, "audio-${elapsedSec}s.m4a", audio.mimeType.ifBlank { "audio/mp4" }, "Audio de Insto")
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
    } finally {
      // The outbox keeps its own copy of what it sends.
      audio.file.delete()
    }
  }
}
