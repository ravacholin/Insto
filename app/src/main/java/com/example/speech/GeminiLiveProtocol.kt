package com.example.speech

import com.example.phone.ProviderHttp
import org.json.JSONArray
import org.json.JSONObject

/**
 * The wire protocol of Gemini Transcribe Live 1 (`gemini-transcribe-live-1`) on the Gemini Developer API's Live
 * WebSocket (`BidiGenerateContent`), as documented at aistudio.google.com/docs/live-api/live-transcribe and
 * /api-reference/live (verified on 11/12/2026, see docs/TRANSCRIPCION-GEMINI-LIVE.md). Pure: JSON in, JSON out, so
 * every message is tested without a socket. Never logs the key, the audio, the vocabulary or the text.
 *
 * - Client: one `setup` first (model, TEXT modality, `inputAudioTranscription` in VERBATIM mode with the language codes
 *   and `customVocabulary`, and `realtimeInputConfig.automaticActivityDetection.disabled`: the phone's VAD marks the
 *   utterance with `activityStart` / `activityEnd`); then `realtimeInput.audio` chunks of 16 kHz mono 16-bit
 *   little-endian PCM in base64 (`audio/pcm;rate=16000`).
 * - Server: `setupComplete`, then `serverContent.interimInputTranscription` (provisional, replaced while the person
 *   speaks), `serverContent.inputTranscription` (final segments: appended in VERBATIM mode) and `turnComplete`; a
 *   `goAway` announces a disconnection.
 */
object GeminiLiveProtocol {
  const val MODEL = "gemini-transcribe-live-1"
  const val URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
  const val MIME_TYPE = "audio/pcm;rate=16000"
  const val SAMPLE_RATE = 16_000
  /** 100 ms of audio per message, the size the documentation recommends. */
  const val CHUNK_SAMPLES = 1_600

  /** The first message of a session. [languageCodes] empty: automatic detection (and code-switching). */
  fun setup(languageCodes: List<String>, vocabulary: List<String>, manualActivity: Boolean = true): String {
    // BCP-47 codes for Live; Transcribe 1's short codes ("es", "en") are valid BCP-47 too.
    val transcription = JSONObject()
      .put("mode", "VERBATIM")
      .put("languageCodes", JSONArray(languageCodes))
      .apply { if (vocabulary.isNotEmpty()) put("customVocabulary", JSONArray(vocabulary.take(VocabularyHints.GEMINI_MAX_TERMS))) }
    val setup = JSONObject()
      .put("model", "models/$MODEL")
      .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
      .put("inputAudioTranscription", transcription)
      .apply {
        if (manualActivity) put("realtimeInputConfig",
          JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", true)))
      }
    return JSONObject().put("setup", setup).toString()
  }

  fun activityStart(): String = """{"realtimeInput":{"activityStart":{}}}"""
  fun activityEnd(): String = """{"realtimeInput":{"activityEnd":{}}}"""
  /** Only with automatic activity detection; Insto marks the activity itself, so it is not sent. Kept for tests. */
  fun audioStreamEnd(): String = """{"realtimeInput":{"audioStreamEnd":true}}"""

  /** One chunk of PCM: [samples] from [offset], little-endian, base64. */
  fun audio(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset): String {
    val bytes = ByteArray(length * 2)
    for (i in 0 until length) {
      val value = samples[offset + i].toInt()
      bytes[2 * i] = (value and 0xFF).toByte()
      bytes[2 * i + 1] = (value shr 8 and 0xFF).toByte()
    }
    val data = java.util.Base64.getEncoder().encodeToString(bytes)
    return """{"realtimeInput":{"audio":{"data":"$data","mimeType":"$MIME_TYPE"}}}"""
  }

  /** What one server message says, for the session. A message may carry several of them. */
  sealed interface Event {
    data object SetupComplete : Event
    /** Provisional text of the current utterance; replaces the previous provisional text. */
    data class Interim(val text: String) : Event
    /** A final segment; segments are appended (VERBATIM mode). */
    data class Final(val text: String) : Event
    data object TurnComplete : Event
    data class GoAway(val timeLeftMillis: Long?) : Event
    /** Not JSON, or not a message this client understands. Never fatal on its own. */
    data object Unknown : Event
  }

  fun parse(message: String): List<Event> {
    val root = runCatching { JSONObject(message) }.getOrNull() ?: return listOf(Event.Unknown)
    val events = mutableListOf<Event>()
    if (root.has("setupComplete")) events += Event.SetupComplete
    root.optJSONObject("serverContent")?.let { content ->
      content.optJSONObject("interimInputTranscription")?.let { events += Event.Interim(it.optString("text")) }
      content.optJSONObject("inputTranscription")?.let { events += Event.Final(it.optString("text")) }
      if (content.optBoolean("turnComplete")) events += Event.TurnComplete
    }
    root.optJSONObject("goAway")?.let { events += Event.GoAway(duration(it.optString("timeLeft"))) }
    return events.ifEmpty { listOf(Event.Unknown) }
  }

  /** A protobuf duration in JSON («1.5s»). */
  internal fun duration(value: String?): Long? =
    value?.trim()?.removeSuffix("s")?.toDoubleOrNull()?.takeIf { it >= 0 }?.let { (it * 1000).toLong() }

  /**
   * Joins the final segments of one utterance. In VERBATIM mode each `inputTranscription` is the next segment; a
   * segment that already starts with what was gathered (a cumulative answer) replaces it, so no text is doubled.
   */
  fun append(gathered: String, segment: String): String {
    val next = segment.trim()
    if (next.isEmpty()) return gathered
    if (gathered.isEmpty()) return next
    if (next.startsWith(gathered)) return next
    return "$gathered $next"
  }

  /**
   * The failure a WebSocket close means (the reference's close-code table): 1008 with a credential problem is the key;
   * any other 1008 (a model, a plan or a permission) is the model's availability for this key, never the whole key; 1011 with RESOURCE_EXHAUSTED is
   * a quota, else a server error; 1007 a request this client built wrong; 1000 before the final, a disconnection.
   * The reason text is only matched, never stored.
   */
  internal fun closeKind(code: Int, reason: String?): ProviderHttp.FailureKind {
    val text = reason.orEmpty().lowercase()
    fun has(vararg words: String) = words.any { it in text }
    return when {
      has("api key", "api_key", "unauthenticated", "credential", "invalid key", "expired") -> ProviderHttp.FailureKind.AUTH
      has("resource_exhausted", "quota", "rate limit", "exceeded") -> ProviderHttp.FailureKind.QUOTA
      code == 1008 && has("inactivity") -> ProviderHttp.FailureKind.TIMEOUT
      // Any other policy close (a model or plan this key cannot use, a permission): Live only, never the whole key.
      code == 1008 -> ProviderHttp.FailureKind.UNAVAILABLE
      code == 1007 -> ProviderHttp.FailureKind.INVALID_REQUEST
      code == 1011 && has("deadline") -> ProviderHttp.FailureKind.TIMEOUT
      code == 1011 && has("unavailable") -> ProviderHttp.FailureKind.SERVER
      code == 1011 -> ProviderHttp.FailureKind.SERVER
      else -> ProviderHttp.FailureKind.NETWORK
    }
  }

  /** The failure of a refused WebSocket upgrade (an HTTP answer instead of 101), or of the transport. */
  internal fun handshakeKind(httpCode: Int?, body: String?): ProviderHttp.FailureKind {
    if (httpCode == null) return ProviderHttp.FailureKind.NETWORK
    val status = ProviderHttp.classifyStatus(httpCode) ?: return ProviderHttp.FailureKind.INVALID_RESPONSE
    // A 403 without a key problem is the Live model not being open to this key: Live only, Transcribe 1 still tries.
    if (httpCode == 403 && body?.contains("API_KEY", ignoreCase = true) != true) return ProviderHttp.FailureKind.UNAVAILABLE
    return GeminiTranscriber.errorKind(httpCode, status, body)
  }
}
