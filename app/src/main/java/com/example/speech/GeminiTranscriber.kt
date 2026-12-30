package com.example.speech

import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import com.example.phone.providerHealth
import com.example.phone.readBounded
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject

/**
 * What each Gemini Transcribe 1 request asks for besides the audio and the vocabulary. [languageCodes] empty lets the
 * model detect the language (and code-switching) on its own; by default Spanish with English, because the orders mix
 * both («poné el último de Coldplay», «abrí Google Maps»).
 */
data class GeminiTranscriptionSettings(val languageCodes: List<String> = SPANISH_AND_ENGLISH) {
  companion object {
    val SPANISH_AND_ENGLISH = listOf("es", "en")
    /** The same switch as Groq's «Detectar el idioma automáticamente». */
    fun of(autoLanguage: Boolean) = GeminiTranscriptionSettings(if (autoLanguage) emptyList() else SPANISH_AND_ENGLISH)
  }
}

/**
 * Gemini Transcribe 1 (`gemini-transcribe-1`) through the Gemini Developer API, with the person's Gemini key: one
 * `interactions.create` with the recording inline (base64) and a `transcription_config` in verbatim mode, so the text
 * is literal (negations, numbers, names, voseo and English words as said). Documented at
 * https://aistudio.google.com/docs/transcribe; see docs/TRANSCRIPCION-GEMINI.md for what was verified and what not.
 *
 * Same contract as [GroqTranscriber]: the recording is streamed from disk, sent at most once, never logged; neither
 * the key, the audio, the vocabulary nor the text reach the diagnostics. Failures are [TranscriptionException]s with
 * a [ProviderHttp.FailureKind], so the chain ([FallbackAudioTranscriber]) decides without reading messages.
 *
 * Transcribe 1 gives no per-segment confidence: an empty answer (silence, noise) is a doubtful transcription, never a
 * reason to ask Whisper, which tends to invent text on silence.
 */
class GeminiTranscriber(
  private val key: () -> String?,
  /** The terms of `custom_vocabulary` (up to [VocabularyHints.GEMINI_MAX_TERMS]), read for each request. */
  private val vocabulary: () -> List<String> = { emptyList() },
  private val settings: () -> GeminiTranscriptionSettings = { GeminiTranscriptionSettings() },
  /** Test seam replacing the network; production uses the shared transport. */
  private val transport: Interceptor? = null,
  /** False for the music second hearing: it is not counted as a general transcription. */
  private val diagnostics: Boolean = true,
) : AudioTranscriber {
  override suspend fun transcribe(file: File): String {
    val token = key()?.trim()?.takeIf { it.isNotEmpty() }
      ?: throw TranscriptionException("Configurá tu clave de Gemini para usar Gemini Transcribe 1.", false,
        HealthCode.CREDENTIAL_MISSING, ProviderHttp.FailureKind.AUTH)
    if (!file.isFile || file.length() == 0L) {
      throw TranscriptionException.audioRejected("El audio está vacío. La grabación se conserva.")
    }
    // Over the inline limit: not this provider's audio, but Groq (24 MB) may still take it. Says nothing about Gemini.
    if (file.length() > MAX_INLINE_AUDIO_BYTES) throw TranscriptionException(
      "El audio supera el límite de Gemini Transcribe 1. Se conserva.", false, HealthCode.HTTP_REQUEST_REJECTED,
      ProviderHttp.FailureKind.INVALID_REQUEST)
    val terms = vocabulary()
    val body = requestBody(settings(), terms, file)
    val exchange = currentCoroutineContext()[ProviderHttp.Exchange] ?: ProviderHttp.Exchange()
    val started = System.nanoTime()
    fun elapsed() = (System.nanoTime() - started) / 1_000_000L
    fun diag(block: TranscriptionDiagnostics.() -> Unit) { if (diagnostics) TranscriptionDiagnostics.safely(block) }
    return try { withTimeout(ProviderHttp.Limits.UPLOAD.callMillis - ProviderHttp.Limits.GRACE_MILLIS) {
      try {
        ProviderHttp.postReadingHeaders(INTERACTIONS_URL, mapOf("x-goog-api-key" to token), body,
          ProviderHttp.Limits.UPLOAD, transport, exchange) { code, header, input ->
          val status = ProviderHttp.classifyStatus(code)
          if (status != null) {
            val detail = try {
              input().use { it.readBounded(16_384) { ProviderHttp.ResponseTooLarge() }.toString(Charsets.UTF_8) }
            } catch (_: java.io.IOException) { null }
            val kind = errorKind(code, status, detail)
            val health = providerHealth(code, detail) ?: HealthCode.RESPONSE
            diag { geminiFailed("HTTP $code") }
            val retry = ProviderHttp.retryAfterMillis(code, header("Retry-After"))
              ?: if (kind == ProviderHttp.FailureKind.QUOTA) retryDelayMillis(detail, health) else null
            throw TranscriptionException(statusMessage(kind), false,
              if (kind == ProviderHttp.FailureKind.INVALID_REQUEST) HealthCode.HTTP_REQUEST_REJECTED else health, kind, retry)
          }
          val text = parseText(input().use { it.readBounded(MAX_RESPONSE_BYTES) { ProviderHttp.ResponseTooLarge() } })
          if (text == null) {
            diag { geminiFailed("respuesta") }
            throw TranscriptionException("Gemini Transcribe 1 respondió sin transcripción. El audio se conserva.", false,
              HealthCode.RESPONSE, ProviderHttp.FailureKind.INVALID_RESPONSE)
          }
          if (text.isBlank()) {
            // Gemini worked: it heard nothing. Doubtful, never sent on its own, never asked again elsewhere.
            diag { geminiAnswered(elapsed(), terms.size, empty = true) }
            throw TranscriptionException.doubtful()
          }
          diag {
            geminiAnswered(elapsed(), terms.size, empty = false)
            acceptedBy(file, TranscriptionDiagnostics.Source.GEMINI)
          }
          text
        }
      } catch (error: CancellationException) {
        throw error
      } catch (error: TranscriptionException) {
        throw error
      } catch (error: Exception) {
        val kind = ProviderHttp.classify(error)
        val code = when (kind) {
          ProviderHttp.FailureKind.TIMEOUT -> exchange.timeoutHealth
          ProviderHttp.FailureKind.NETWORK -> HealthCode.NETWORK
          else -> HealthCode.RESPONSE
        }
        if (kind != ProviderHttp.FailureKind.CANCELLED && currentCoroutineContext().isActive) diag { geminiFailed(kind.name) }
        throw TranscriptionException("No se pudo transcribir con Gemini. El audio se conserva.", false, code, kind)
      }
    } } catch (timeout: TimeoutCancellationException) {
      diag { geminiFailed(ProviderHttp.FailureKind.TIMEOUT.name) }
      throw timeout
    }
  }

  /** The JSON request, streamed: the base64 of the recording is written chunk by chunk, never held whole in memory. */
  private class InteractionBody(private val prefix: ByteArray, private val file: File, private val suffix: ByteArray) : RequestBody() {
    override fun contentType() = "application/json; charset=utf-8".toMediaType()
    override fun contentLength(): Long = prefix.size + base64Length(file.length()) + suffix.size
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: BufferedSink) {
      sink.write(prefix)
      file.inputStream().use { writeBase64(it, sink) }
      sink.write(suffix)
    }
  }

  internal companion object {
    const val MODEL = "gemini-transcribe-1"
    const val INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
    /**
     * The panel's recording is AAC in an MPEG-4 container (.m4a); `audio/m4a` is in the documented list of
     * Transcribe 1 (`audio/mp4` is not).
     */
    const val MIME_TYPE = "audio/m4a"
    /**
     * The Gemini API documents 20 MB per request for inline audio: 14 MB of audio is ≈18,7 MB of base64, with room
     * for the vocabulary. A panel recording (tens of seconds at 64 kbit/s) is a few hundred KB.
     */
    const val MAX_INLINE_AUDIO_BYTES = 14L * 1024 * 1024
    const val MAX_RESPONSE_BYTES = 512 * 1024
    /** A daily free-tier quota without a usable delay: Gemini is skipped for an hour, Groq answers meanwhile. */
    const val DAILY_QUOTA_MILLIS = 60 * 60_000L

    private const val CHUNK = 3 * 16 * 1024

    fun requestBody(settings: GeminiTranscriptionSettings, vocabulary: List<String>, file: File): RequestBody {
      val config = JSONObject()
        // Verbatim is the documented default; asked explicitly because literal text is what the router needs.
        .put("mode", JSONObject().put("type", "verbatim"))
        .apply {
          if (settings.languageCodes.isNotEmpty()) put("language_codes", JSONArray(settings.languageCodes))
          if (vocabulary.isNotEmpty()) put("custom_vocabulary", JSONArray(vocabulary.take(VocabularyHints.GEMINI_MAX_TERMS)))
        }
      val marker = "\u0000AUDIO\u0000"
      val json = JSONObject()
        .put("model", MODEL)
        .put("input", JSONArray().put(JSONObject().put("type", "audio").put("mime_type", MIME_TYPE).put("data", marker)))
        .put("generation_config", JSONObject().put("transcription_config", config))
        .toString()
      // org.json escapes the NUL marker: split there, so the audio is streamed between the two halves.
      val quoted = JSONObject.quote(marker)
      val at = json.indexOf(quoted)
      check(at >= 0) { "Marcador de audio" }
      return InteractionBody((json.substring(0, at) + "\"").toByteArray(Charsets.UTF_8), file,
        ("\"" + json.substring(at + quoted.length)).toByteArray(Charsets.UTF_8))
    }

    fun base64Length(bytes: Long): Long = (bytes + 2) / 3 * 4

    /** Standard base64 with padding, in chunks that are multiples of 3 bytes (padding only at the very end). */
    fun writeBase64(input: InputStream, sink: BufferedSink) {
      val encoder = java.util.Base64.getEncoder()
      val buffer = ByteArray(CHUNK)
      while (true) {
        var filled = 0
        while (filled < CHUNK) {
          val read = input.read(buffer, filled, CHUNK - filled)
          if (read < 0) break
          filled += read
        }
        if (filled == 0) return
        sink.write(encoder.encode(if (filled == CHUNK) buffer else buffer.copyOf(filled)))
        if (filled < CHUNK) return
      }
    }

    /**
     * The transcript of an Interaction: the `text` items of the `model_output` steps (`steps[].content[]`), joined.
     * Also reads `outputs[]`, which another page of the same documentation shows. Null when the answer is not a
     * completed interaction with a text; "" when it is, and the text is empty.
     */
    fun parseText(bytes: ByteArray): String? {
      val root = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
      val status = root.optString("status")
      if (status.isNotEmpty() && status != "completed") return null
      val parts = mutableListOf<String>()
      var found = false
      fun texts(content: JSONArray?) {
        if (content == null) return
        for (i in 0 until content.length()) {
          val item = content.optJSONObject(i) ?: continue
          if (item.optString("type", "text") != "text" || !item.has("text")) continue
          found = true
          parts += item.optString("text")
        }
      }
      root.optJSONArray("steps")?.let { steps ->
        for (i in 0 until steps.length()) {
          val step = steps.optJSONObject(i) ?: continue
          if (step.optString("type", "model_output") == "model_output") texts(step.optJSONArray("content"))
        }
      }
      if (!found) texts(root.optJSONArray("outputs"))
      return if (found) parts.joinToString(" ") { it.trim() }.trim() else null
    }

    /**
     * Google answers some account problems with a 400 (`API_KEY_INVALID`) or a `FAILED_PRECONDITION` (the API or the
     * free tier not offered there): they are a key or an availability problem, not a malformed request.
     */
    fun errorKind(code: Int, kind: ProviderHttp.FailureKind, detail: String?): ProviderHttp.FailureKind {
      if (code != 400 || detail == null) return kind
      val error = runCatching { JSONObject(detail).optJSONObject("error") }.getOrNull() ?: return kind
      val reasons = buildList {
        add(error.optString("status"))
        error.optJSONArray("details")?.let { details ->
          for (i in 0 until details.length()) add(details.optJSONObject(i)?.optString("reason").orEmpty())
        }
      }
      return when {
        "API_KEY_INVALID" in reasons -> ProviderHttp.FailureKind.AUTH
        "FAILED_PRECONDITION" in reasons -> ProviderHttp.FailureKind.UNAVAILABLE
        else -> kind
      }
    }

    /** `RetryInfo.retryDelay` of a 429 («37s»), else an hour for a daily quota; null leaves the circuit's default. */
    fun retryDelayMillis(detail: String?, health: HealthCode): Long? {
      val details = detail?.let { runCatching { JSONObject(it).optJSONObject("error")?.optJSONArray("details") }.getOrNull() }
      if (details != null) for (i in 0 until details.length()) {
        val item = details.optJSONObject(i) ?: continue
        if (item.optString("@type") != "type.googleapis.com/google.rpc.RetryInfo") continue
        val seconds = item.optString("retryDelay").removeSuffix("s").toDoubleOrNull() ?: continue
        if (seconds > 0) return (seconds * 1000).toLong().coerceAtMost(ProviderHttp.MAX_RETRY_AFTER_MILLIS)
      }
      return if (health == HealthCode.QUOTA) DAILY_QUOTA_MILLIS else null
    }

    fun statusMessage(kind: ProviderHttp.FailureKind): String = when (kind) {
      ProviderHttp.FailureKind.AUTH -> "Gemini rechazó la clave o no tiene acceso a Gemini Transcribe 1. Revisala en la configuración."
      ProviderHttp.FailureKind.QUOTA -> "Gemini Transcribe 1 alcanzó su cuota. Esperá antes de reintentar."
      ProviderHttp.FailureKind.UNAVAILABLE -> "Gemini Transcribe 1 no está disponible para esta clave."
      else -> "Gemini Transcribe 1 no pudo transcribir el audio. Podés reintentar sin volver a grabar."
    }
  }
}
