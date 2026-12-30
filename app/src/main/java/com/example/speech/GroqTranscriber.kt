package com.example.speech

import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import com.example.phone.providerHealth
import com.example.phone.readBounded
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject

/** Upload a copy of the existing recording; never log keys, audio, or provider error bodies. */
class GroqTranscriber(
  private val key: () -> String?,
  /** Test seam replacing the network; production uses the shared transport. */
  private val transport: Interceptor? = null,
  private val prompt: () -> String? = { null },
  /** Model and language, read for each request (Ajustes → Voz e IA → Transcripción). */
  private val settings: () -> GroqTranscriptionSettings = { GroqTranscriptionSettings() },
  /**
   * 1.57.0: false only for the music second hearing ([MusicRehearTranscriber]), which must not count as a general
   * transcription in the diagnostics. The request is the same either way.
   */
  private val diagnostics: Boolean = true,
) : AudioTranscriber {
  private inline fun diag(block: TranscriptionDiagnostics.() -> Unit) {
    if (diagnostics) TranscriptionDiagnostics.safely(block)
  }

  override suspend fun transcribe(file: File): String {
    val token = key()?.trim()?.takeIf { it.isNotEmpty() }
      ?: throw TranscriptionException("Configurá tu clave de Groq para interpretar el audio.", true, HealthCode.CREDENTIAL_MISSING,
        ProviderHttp.FailureKind.AUTH)
    if (!file.isFile || file.length() == 0L || file.length() > MAX_AUDIO_BYTES) {
      throw TranscriptionException.audioRejected("El audio está vacío o supera el límite de 24 MB. La grabación se conserva.")
    }
    val config = settings()
    val model = config.model
    val hint = prompt()?.takeIf { it.isNotBlank() }
    // Only the text field of the answer ever leaves this function: segments and metadata go to the diagnostics.
    // The fields, their order and their values are those of Insto 1.46.0 (before #177); only the model may differ,
    // when the person chose Large V3, and the language, when they asked for automatic detection.
    val body = requestBody(model, config.language, hint, file)
    val exchange = currentCoroutineContext()[ProviderHttp.Exchange] ?: ProviderHttp.Exchange()
    val started = System.nanoTime()
    fun elapsed() = (System.nanoTime() - started) / 1_000_000L
    return try { withTimeout(ProviderHttp.Limits.UPLOAD.callMillis - ProviderHttp.Limits.GRACE_MILLIS) {
      try {
        ProviderHttp.postReadingHeaders(TRANSCRIPTIONS_URL, mapOf("Authorization" to "Bearer $token"), body,
          ProviderHttp.Limits.UPLOAD, transport, exchange) { code, header, input ->
          ProviderHttp.classifyStatus(code)?.let { kind ->
            diag { failed(model, hint, "HTTP $code") }
            val body = if (code == 429) try {
              input().use { it.readBounded(16_384) { ProviderHttp.ResponseTooLarge() }.toString(Charsets.UTF_8) }
            } catch (_: ProviderHttp.ResponseTooLarge) { null } else null
            throw TranscriptionException(statusMessage(kind), kind == ProviderHttp.FailureKind.AUTH,
              providerHealth(code, body) ?: HealthCode.RESPONSE, kind, ProviderHttp.retryAfterMillis(code, header("Retry-After")))
          }
          val bytes = input().use { it.readBounded(MAX_RESPONSE_BYTES) { ProviderHttp.ResponseTooLarge() } }
          val response = JSONObject(bytes.toString(Charsets.UTF_8))
          val text = response.optString("text").trim()
          val segments = TranscriptionConfidence.segments(response)
          // Diagnostics only: a failure reading them is no reason to lose a valid transcription.
          val quality = runCatching { TranscriptionDiagnostics.Quality.of(response, segments) }.getOrNull()
          // An answer without its «text» is a technical failure; a «text» that is empty is Whisper hearing no speech
          // (2026-12 audit): doubtful, as with Gemini Transcribe 1. Silence never counts against Groq's circuit nor
          // sends the same audio to the phone's recognizer.
          if (!response.has("text")) {
            diag { answered(model, elapsed(), hint, quality, TranscriptionDiagnostics.Outcome.EMPTY) }
            throw TranscriptionException("Groq respondió sin transcripción. El audio se conserva.", false,
              HealthCode.RESPONSE, ProviderHttp.FailureKind.INVALID_RESPONSE)
          }
          if (text.isBlank()) {
            diag { answered(model, elapsed(), hint, quality, TranscriptionDiagnostics.Outcome.EMPTY) }
            throw TranscriptionException.doubtful()
          }
          // verbose_json: every segment doubtful (silence with an unlikely text, or a repetition) means Whisper
          // probably invented it. Missing segments or fields accept the text, as with plain json.
          if (TranscriptionConfidence.rejects(segments)) {
            diag { answered(model, elapsed(), hint, quality, TranscriptionDiagnostics.Outcome.DOUBTFUL) }
            throw TranscriptionException.doubtful()
          }
          diag {
            answered(model, elapsed(), hint, quality, TranscriptionDiagnostics.Outcome.OK)
            accepted(file, model)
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
        // A cancellation that surfaced as an I/O error (the call was cancelled) is not a Groq failure.
        if (kind != ProviderHttp.FailureKind.CANCELLED && currentCoroutineContext().isActive) {
          diag { failed(model, hint, kind.name) }
        }
        throw TranscriptionException("No se pudo transcribir. Revisá la conexión y reintentá; el audio se conserva.", false, code, kind)
      }
    } } catch (timeout: TimeoutCancellationException) {
      diag { failed(model, hint, ProviderHttp.FailureKind.TIMEOUT.name) }
      throw timeout
    }
  }

  /**
   * Streams the recording from disk on each write; never loads it into memory. One-shot: the upload is
   * never replayed by the HTTP layer, a retry is always an explicit new request.
   */
  private class AudioFileBody(private val file: File) : RequestBody() {
    override fun contentType() = "audio/mp4".toMediaType()
    override fun contentLength(): Long = file.length()
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: BufferedSink) {
      file.source().use { sink.writeAll(it) }
    }
  }

  /** OkHttp 4 does not mark a multipart body as one-shot even when a part is: declare it for the whole upload. */
  private class OneShotBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
  }

  internal companion object {
    /**
     * The multipart request, field by field as Insto 1.46.0 sent it: model, language, response_format, temperature,
     * prompt (only when there is one), file. #177 added `timestamp_granularities[]`; it is gone again. Internal so a
     * test compares it with the 1.46.0 request.
     */
    fun requestBody(model: GroqWhisperModel, language: String?, prompt: String?, file: File): RequestBody =
      MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("model", model.id)
        .apply { language?.let { addFormDataPart("language", it) } }
        .addFormDataPart("response_format", "verbose_json")
        .addFormDataPart("temperature", "0")
        .apply { prompt?.takeIf { it.isNotBlank() }?.let { addFormDataPart("prompt", it) } }
        .addFormDataPart("file", "recording.m4a", AudioFileBody(file))
        .build()
        .let(::OneShotBody)

    const val TRANSCRIPTIONS_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
    const val MAX_AUDIO_BYTES = 24L * 1024 * 1024
    /**
     * verbose_json adds ~0.5 KB of metadata per segment (one per ≤30 s window): a panel recording (at most a few
     * tens of seconds) answers in a few KB, far below this unchanged bound.
     */
    const val MAX_RESPONSE_BYTES = 256 * 1024

    fun statusMessage(kind: ProviderHttp.FailureKind): String = when (kind) {
      ProviderHttp.FailureKind.AUTH -> "Groq rechazó la clave. Revisala en la configuración."
      ProviderHttp.FailureKind.QUOTA -> "Groq alcanzó su cuota o límite de pedidos. Esperá antes de reintentar."
      else -> "Groq no pudo interpretar el audio. Podés reintentar sin volver a grabar."
    }
  }
}
