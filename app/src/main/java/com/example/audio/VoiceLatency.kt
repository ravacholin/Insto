package com.example.audio

/** Durations only; scoped to the current voice request. Null means that stage was not measured. */
data class VoiceLatency(
  val endpointMs: Long? = null,
  val finalizationMs: Long? = null,
  val transcriptionMs: Long? = null,
  val interpretationMs: Long? = null,
  /**
   * Gemini Transcribe Live 1 (docs/TRANSCRIPCION-GEMINI-LIVE.md): connection (microphone → ready), first partial text
   * (first audio → first text) and end of speech → final text. They overlap the stages above (the connection and the
   * partials happen while the person speaks), so they are not part of [totalMs].
   */
  val liveConnectMs: Long? = null,
  val liveFirstPartialMs: Long? = null,
  val liveFinalMs: Long? = null,
) {
  val totalMs: Long get() = listOfNotNull(endpointMs, finalizationMs, transcriptionMs, interpretationMs).sum()
  fun summary(): String = listOf("Silencio" to endpointMs, "Audio" to finalizationMs,
    "Transcripción" to transcriptionMs, "Interpretación" to interpretationMs, "Live conexión" to liveConnectMs,
    "Live primer parcial" to liveFirstPartialMs, "Live final" to liveFinalMs)
    .mapNotNull { (stage, duration) -> duration?.let { "$stage: $it ms" } }.joinToString(" · ")
}
