package com.example.speech

import java.io.File
import com.example.phone.ProviderHttp
import kotlinx.coroutines.CancellationException
import okhttp3.Interceptor

/**
 * La segunda escucha de un pedido de música (1.57.0): el mismo [GroqTranscriber] que la transcripción general, con la
 * misma clave, el modelo y el idioma que eligió la persona y el mismo circuito de Groq ([TranscriptionCircuitBreaker]),
 * solo con otro prompt (nombres musicales posibles). No usa el respaldo local ni escribe en los diagnósticos de la
 * transcripción general. Con el circuito abierto no sube nada. Nunca lanza: devuelve el texto o por qué no hubo.
 */
class MusicRehearTranscriber(
  private val key: () -> String?,
  private val settings: () -> GroqTranscriptionSettings,
  private val breaker: TranscriptionCircuitBreaker = TranscriptionCircuitBreaker.shared,
  private val transport: Interceptor? = null,
) {
  data class Result(val text: String?, val model: String, val failure: String? = null)

  suspend fun transcribe(file: File, prompt: String): Result {
    val config = settings()
    val model = config.model.id
    val secret = key()?.trim().orEmpty()
    if (secret.isEmpty()) return Result(null, model, "sin clave")
    val fingerprint = secret.hashCode()
    val attempt = breaker.acquire(fingerprint) ?: return Result(null, model, "circuito")
    val groq = GroqTranscriber({ secret }, transport, { prompt }, { config }, diagnostics = false)
    return try {
      val text = groq.transcribe(file)
      breaker.complete(attempt, null)
      Result(text, model)
    } catch (e: CancellationException) {
      breaker.abandon(attempt)
      throw e
    } catch (e: TranscriptionException) {
      // Una respuesta dudosa o vacía es Groq funcionando; un fallo de Groq cuenta para su circuito como siempre.
      val kind = e.failureKind
      val outcome = when {
        e.doubtful || kind == ProviderHttp.FailureKind.INVALID_RESPONSE -> null
        kind == null -> ProviderHttp.FailureKind.INVALID_REQUEST
        else -> kind
      }
      breaker.complete(attempt, outcome, e.retryAfterMillis, fingerprint, e)
      Result(null, model, if (kind == ProviderHttp.FailureKind.QUOTA) "cuota" else if (e.doubtful) "dudosa" else "error")
    } catch (e: Exception) {
      breaker.complete(attempt, ProviderHttp.FailureKind.INVALID_REQUEST)
      Result(null, model, "error")
    }
  }
}
