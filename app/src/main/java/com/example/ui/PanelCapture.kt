package com.example.ui

import com.example.audio.VoiceLatencyStage
import com.example.audio.VoiceSessionPolicy
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.HealthCode
import com.example.phone.HealthStage
import com.example.phone.LocalPreinterpretation
import com.example.phone.PhoneRoute
import com.example.phone.SpeculationGate
import com.example.speech.FallbackAudioTranscriber
import com.example.speech.LiveTranscriptionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Connects microphone capture, its waveform and final Live hint to one floating session. */
internal class PanelCapture(
  private val viewModelScope: CoroutineScope,
  private val floatingSession: FloatingSessionController,
  private val liveTranscription: LiveTranscriptionController,
  private val preinterpretation: LocalPreinterpretation,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val floatingLevel: MutableStateFlow<Float>,
  private val speculationGate: SpeculationGate,
  private val transcriber: FallbackAudioTranscriber,
  private val monotonicClock: () -> Long,
  private val recordAssistantLatency: (VoiceLatencyStage, Long) -> Unit,
) {
  private val floatingCapture get() = floatingSession.capture
  private val floatingGeneration get() = floatingSession.generation
  private val floatingPaused get() = floatingSession.paused
  private val sessions get() = floatingSession.lifecycle

  sealed interface Event {
    data object Ready : Event
    data object FollowUpEnded : Event
    data class Failed(val message: String) : Event
  }

  init {
    // What Live hears while the person speaks: display only, in the pill and in Inicio. Never a command.
    viewModelScope.launch {
      liveTranscription.partial.collect { partial ->
        if (floatingState.value.liveTranscript != partial) floatingState.value = floatingState.value.copy(liveTranscript = partial)
      }
    }
  }
  init {
    // What Live hears, for the end of the recording only (docs/TRANSCRIPCION-GEMINI-LIVE.md): a final text is read
    // by the local parser now (off the main thread) and handed to the capture as a hint; provisional text never is.
    // Nothing here runs an order: the routing gets the prepared route only for the same final text.
    viewModelScope.launch {
      liveTranscription.partial.collectLatest { partial ->
        val text = partial?.text?.trim().orEmpty()
        if (partial == null || text.isEmpty() || partial.provisional) {
          preinterpretation.invalidate()
          floatingCapture.setTextHint(text.takeIf { it.isNotEmpty() }?.let { com.example.audio.TextEndpointHint(it, final = false, recognized = false) })
          return@collectLatest
        }
        val route = withContext(Dispatchers.Default) { preinterpretation.prepare(text) }
        // With a screenshot the text is a query, not an order: a recognized command never shortens its capture.
        val recognized = route is PhoneRoute.Local && !floatingState.value.screenshotSelected
        floatingCapture.setTextHint(com.example.audio.TextEndpointHint(text, final = true, recognized = recognized))
      }
    }
  }
  fun start(captureGeneration: Long, followUp: Boolean, speculate: Boolean, prepare: () -> Unit,
    opened: () -> Unit, event: (Event) -> Unit) {
    com.example.phone.MusicAudio.revoke()
    floatingCapture.setInitialListen(if (followUp) com.example.phone.FollowUpPolicy.LISTEN_MILLIS else null)
    preinterpretation.invalidate()
    val requested = monotonicClock()
    floatingSession.discardCapture()
    // «Transcripción anticipada»: off with a screenshot (its transcript becomes the text) and while the setting is
    // unknown (cold start), so it never costs a request the user turned off.
    // The adaptive policy decides per capture whether the pauses are transcribed ahead ([SpeculativeOp.EARLY_TRANSCRIPTION]).
    // Gemini Transcribe Live 1: the connection starts now, off this thread, so the microphone opens without waiting;
    // the capture hands it the same PCM frames it records. Also with a screenshot (1.75.0): its final text only
    // becomes the query in the box, edited before it is sent; it is never routed as an order.
    val liveTap = liveTranscription.begin(viewModelScope, captureGeneration)
    floatingCapture.setPcmTap(liveTap)
    // With Live streaming, the speculative transcription by file stays off: it would only upload the same audio twice.
    val early = liveTap == null && !floatingState.value.screenshotSelected &&
      speculate &&
      speculationGate.allow(com.example.phone.SpeculativeOp.EARLY_TRANSCRIPTION)
    floatingCapture.setSpeculationListener(if (early) speculationListener(captureGeneration) else null)
    // The microphone opens first: the preparation (Keystore, auto-send health, temporary modes) only adjusts the panel
    // and used to delay the first captured frame by its reads.
    val result = floatingCapture.start()
    if (result.isSuccess) recordAssistantLatency(VoiceLatencyStage.MIC_READY, monotonicClock() - requested)
    if (!floatingState.value.screenshotSelected) prepare()
    if (result.isFailure) {
      floatingSession.interrupt(discardAudio = true)
      CapabilityHealthRuntime.current()?.report("microphone", HealthCode.MICROPHONE,
        stage = HealthStage.CAPTURE)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE,
        error = "Micrófono no disponible. Podés escribir o volver a intentarlo.")
      return
    }
    opened()
    floatingState.value = floatingState.value.copy(mode = FloatingMode.LISTENING, text = "", elapsedMs = 0, error = null, status = null, needsGroqKey = false, transcript = null, voiceLatency = null, needsWhatsAppAccessibility = false,
      resultCard = if (followUp) floatingState.value.resultCard else null, followUp = followUp)
    floatingSession.job = viewModelScope.launch {
      while (isActive && sessions.isCurrent(captureGeneration)) {
        val sample = floatingCapture.snapshot
        if (sample.error != null) {
          event(Event.Failed(sample.error))
          return@launch
        }
        when (sample.state) {
          VoiceSessionPolicy.State.IDLE -> {
            floatingSession.stopCapture()
            if (followUp) event(Event.FollowUpEnded)
            floatingLevel.value = 0f
            floatingState.value = floatingState.value.withoutVoiceCapture().copy(mode = FloatingMode.IDLE)
            return@launch
          }
          VoiceSessionPolicy.State.SEND -> {
            when (sample.endpoint) {
              VoiceSessionPolicy.TextEffect.EARLY -> com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LIVE_ENDPOINT_EARLY)
              VoiceSessionPolicy.TextEffect.LONGER -> com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LIVE_ENDPOINT_LONGER)
              null -> Unit
            }
            floatingState.value = floatingState.value.copy(followUp = false)
            event(Event.Ready)
            return@launch
          }
          else -> {
            // The level changes every frame and only the waveform draws it; the panel's state changes only with the
            // mode or the second it shows, instead of copying the whole state 25 times a second.
            floatingLevel.value = sample.amplitude
            val mode = if (sample.state == VoiceSessionPolicy.State.RECORDING) FloatingMode.RECORDING else FloatingMode.LISTENING
            val current = floatingState.value
            if (current.mode != mode || current.elapsedMs / 1000 != sample.elapsedMs / 1000)
              floatingState.value = current.copy(mode = mode, elapsedMs = sample.elapsedMs, amplitude = sample.amplitude)
          }
        }
        delay(40)
      }
    }
  }

  fun discardActive(disableFollowUp: () -> Unit) {
    val state = floatingState.value
    if (!state.capturing()) return
    floatingSession.interrupt(discardAudio = true)
    disableFollowUp()
    floatingLevel.value = 0f
    floatingState.value = state.withoutVoiceCapture().copy(mode = FloatingMode.IDLE, status = null)
  }

  fun pause(error: String?, stopInterpretation: () -> Unit, beforeRetaining: () -> Unit) {
    if (floatingSession.pause()) {
      stopInterpretation()
      floatingState.value = floatingState.value.copy(
        mode = if (floatingSession.pendingAudio != null) FloatingMode.AUDIO_READY else FloatingMode.TYPING,
        deciding = false, status = "Pedido guardado. Podés reintentar cuando vuelvas.")
      return
    }
    if (!floatingState.value.capturing()) return
    beforeRetaining()
    floatingLevel.value = 0f
    floatingState.value = floatingState.value.withoutVoiceCapture().copy(mode = FloatingMode.SENDING, status = null)
    floatingSession.finishForPause(viewModelScope) { audio ->
      floatingState.value = floatingState.value.copy(mode = if (audio != null) FloatingMode.AUDIO_READY else FloatingMode.IDLE,
        error = error ?: floatingCapture.snapshot.error)
    }
  }

  fun discardRetained(stopInterpretation: () -> Unit) {
    if (floatingState.value.mode != FloatingMode.AUDIO_READY) return
    floatingSession.interrupt(discardAudio = true)
    stopInterpretation()
    floatingLevel.value = 0f
    floatingState.value = floatingState.value.withoutVoiceCapture().copy(
      mode = FloatingMode.IDLE, error = null, needsGroqKey = false, status = "Audio descartado.",
      instinctChoice = null, instinctChecking = false, instinctEarly = false, instinctReason = null, instinctHasAudio = false)
  }

  private fun FloatingAssistantState.capturing() = mode == FloatingMode.LISTENING || mode == FloatingMode.RECORDING

  /**
   * Speculative copies of the capture of [generation] (from the capture's threads): each starts a transcription
   * with [transcriber], tied to that capture; any other state deletes the copy.
   */
  private fun speculationListener(generation: Long) = object : com.example.audio.SpeculationListener {
    override fun onSpeculation(file: java.io.File, lastSpeechMs: Long) {
      viewModelScope.launch {
        val mode = floatingState.value.mode
        if (generation != floatingGeneration || floatingPaused ||
          mode != FloatingMode.LISTENING && mode != FloatingMode.RECORDING) { file.delete(); return@launch }
        floatingSession.speculate(viewModelScope, generation, file, lastSpeechMs) { transcriber.transcribeSpeculation(it) }
      }
    }
    override fun onSpeculationInvalidated(lastSpeechMs: Long) {
      viewModelScope.launch {
        if (sessions.isCurrent(generation)) floatingSession.invalidateSpeculation(lastSpeechMs)
      }
    }
  }

}
