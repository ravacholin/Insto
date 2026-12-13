package com.example.ui

import com.example.audio.VoiceLatency
import com.example.audio.VoiceLatencyStage
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The panel's latencies for the Centro de salud, extracted from [MainViewModel] without changing behaviour. [store]
 * gives the view model's lazy [com.example.audio.VoiceLatencyStore] (read only when something is recorded); the
 * voice latency shown is written in the view model's own [floatingState].
 */
internal class PanelLatencies(
  private val store: () -> com.example.audio.VoiceLatencyStore,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
) {
  private val voiceLatencyStore: com.example.audio.VoiceLatencyStore get() = store()

  fun recordAssistantLatency(stage: VoiceLatencyStage, millis: Long) {
    voiceLatencyStore.record(mapOf(stage to millis))
  }

  fun recordTextInterpretation(millis: Long, timings: com.example.phone.InterpretationTimings) {
    voiceLatencyStore.record(mapOf(VoiceLatencyStage.INTERPRETATION to millis,
      VoiceLatencyStage.EXTERNAL_CALLS to timings.callCount().toLong()))
  }

  /** Centro de salud: one complete voice request, from the end of speech to the result, by stage. Durations only. */
  fun recordVoiceLatency(
    latency: VoiceLatency, timings: com.example.phone.InterpretationTimings, local: com.example.speech.Transcription? = null,
    /** The remote engine that wrote the text, for the per-engine comparison; null when unknown or local. */
    source: com.example.speech.TranscriptionSource? = null,
  ) {
    val sample = buildMap {
      put(VoiceLatencyStage.TOTAL, latency.totalMs)
      latency.interpretationMs?.let { put(VoiceLatencyStage.INTERPRETATION, it) }
      val whisper = if (local?.remoteMillis != null || local == null && latency.transcriptionMs != null) 1L else 0L
      put(VoiceLatencyStage.EXTERNAL_CALLS, timings.callCount() + whisper)
      // «Transcripción» stays Groq's: a local one has its own stage, plus the failed attempt and the model load.
      if (local == null) latency.transcriptionMs?.let {
        put(com.example.audio.VoiceLatencyStage.TRANSCRIPTION, it)
        VoiceLatencyStage.transcriptionOf(source)?.let { stage -> put(stage, it) }
      }
      else {
        local.localMillis?.let { put(com.example.audio.VoiceLatencyStage.LOCAL_TRANSCRIPTION, it) }
        local.remoteMillis?.let { put(com.example.audio.VoiceLatencyStage.REMOTE_ATTEMPT, it) }
        local.modelLoadMillis?.let { put(com.example.audio.VoiceLatencyStage.MODEL_LOAD, it) }
      }
      latency.liveConnectMs?.let { put(VoiceLatencyStage.LIVE_CONNECT, it) }
      latency.liveFirstPartialMs?.let { put(VoiceLatencyStage.LIVE_FIRST_PARTIAL, it) }
      latency.liveFinalMs?.let { put(VoiceLatencyStage.LIVE_FINAL, it) }
      timings.snapshot().forEach { (stage, millis) -> put(com.example.audio.VoiceLatencyStage.of(stage), millis) }
    }
    runCatching { voiceLatencyStore.record(sample) }
  }

  fun updateVoiceLatency(latency: VoiceLatency) {
    floatingState.value = floatingState.value.copy(voiceLatency = latency)
    // A debug line only: never a failure of the request (nor of a JVM test, where Log is a stub).
    if (com.example.BuildConfig.DEBUG) runCatching { android.util.Log.d("InstoVoiceLatency", latency.summary()) }
  }
}
