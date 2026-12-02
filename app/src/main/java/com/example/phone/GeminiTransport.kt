package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

internal object GeminiTransport {
  enum class Provider(val label: String) { GEMINI("Gemini"), GROQ("Groq") }

  class ModelUnavailable : Exception()
  private class OversizedErrorBody : Exception()

  private const val MAX_RESPONSE_BYTES = 65536

  // The endpoint identifies the operation when Google does not expose a model (Decisions); Groq uses one quota for
  // all chat operations on the same model. Credential digests are process-local and never appear in metrics.
  internal class ModelQuotas(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Key(val provider: Provider, val modelOrOperation: String, val credential: String)
    private val recent = LinkedHashMap<Key, ProviderCircuit>(16, 0.75f, true)

    @Synchronized fun circuit(provider: Provider, modelOrOperation: String, token: String): ProviderCircuit {
      val key = Key(provider, modelOrOperation, sha256(token))
      val circuit = recent.getOrPut(key) { ProviderCircuit(2, 30_000, clock) }
      while (recent.size > 16) recent.remove(recent.keys.first())
      return circuit
    }
  }

  private val quotas = ModelQuotas()

  /**
   * One JSON POST to an interpretation provider, sent at most once. [transport] replaces the network in tests.
   * A coroutine cancellation is rethrown as is: it is never a provider failure and never triggers a fallback.
   */
  suspend fun post(
    key: () -> String?,
    body: String,
    url: String,
    transport: Interceptor?,
    timeoutMillis: Long,
    provider: Provider = Provider.GEMINI,
    modelRejected: ((String) -> Boolean)? = null,
    model: String? = null,
  ): String {
    val service = provider.label
    val token = key()?.trim()?.takeIf { it.isNotBlank() }
      ?: throw DecisionException("Configurá tu clave de $service. El pedido se conserva.", GeminiFailureKind.AUTH, HealthCode.CREDENTIAL_MISSING)
    val headers = when (provider) {
      Provider.GEMINI -> mapOf("x-goog-api-key" to token)
      Provider.GROQ -> mapOf("Authorization" to "Bearer $token")
    }
    val circuit = if (transport == null) quotas.circuit(provider, model ?: url, token) else null
    val attempt = circuit?.acquire()
    if (circuit != null && attempt == null) throw DecisionException(
      "$service limitó las solicitudes. Esperá antes de reintentar.", GeminiFailureKind.QUOTA, HealthCode.CIRCUIT_OPEN)
    val requestBytes = body.toByteArray(Charsets.UTF_8)
    val requestBody = object : RequestBody() {
      override fun contentType() = "application/json; charset=utf-8".toMediaType()
      override fun contentLength() = requestBytes.size.toLong()
      override fun isOneShot() = true
      override fun writeTo(sink: BufferedSink) { sink.write(requestBytes) }
    }
    return try {
      withTimeout(timeoutMillis) {
        try {
          val context = currentCoroutineContext()
          context[SpeculationTrack]?.call()
          context[InterpretationTimings]?.calledProvider()
          ProviderHttp.postReadingHeaders(url, headers, requestBody,
            ProviderHttp.Limits.json(timeoutMillis), transport) { status, header, input ->
            val retry = if (status == 429) ProviderHttp.retryAfterMillis(status, header("Retry-After")) else null
            if (circuit != null && attempt != null) {
              val outcome = if (status == 429) ProviderCircuit.Outcome.Open(retry ?: 60_000L)
                else ProviderCircuit.Outcome.Success
              circuit.complete(attempt, outcome)
            }
            if (modelRejected != null) {
              if (status == 404) throw ModelUnavailable()
              if (status == 400) {
                val errorBody = try {
                  input().use { it.readBounded(MAX_RESPONSE_BYTES) { OversizedErrorBody() }.toString(Charsets.UTF_8) }
                } catch (_: OversizedErrorBody) {
                  ""
                }
                if (modelRejected(errorBody)) throw ModelUnavailable()
              }
            }
            ProviderHttp.classifyStatus(status)?.let { kind ->
              val detail = if (status == 429) try {
                input().use { it.readBounded(16_384) { OversizedErrorBody() }.toString(Charsets.UTF_8) }
              } catch (_: OversizedErrorBody) { null }
              catch (_: java.io.IOException) { null } else null
              val error = failure(service, kind)
              throw DecisionException(error.message ?: service, error.kind,
                providerHealth(status, detail) ?: error.operationalCode, retry)
            }
            input().use {
              it.readBounded(MAX_RESPONSE_BYTES) { failure(service, ProviderHttp.FailureKind.TOO_LARGE) }.toString(Charsets.UTF_8)
            }
          }
        } catch (error: CancellationException) {
          throw error
        } catch (error: ModelUnavailable) {
          throw error
        } catch (error: DecisionException) {
          throw error
        } catch (error: Exception) {
          val kind = ProviderHttp.classify(error)
          throw failure(service, if (kind == ProviderHttp.FailureKind.TIMEOUT) kind else ProviderHttp.FailureKind.NETWORK)
        }
      }
    } finally {
      if (attempt != null) circuit?.abandon(attempt)
    }
  }

  /** One message per failure kind. Never includes the key, the request or the provider's body. */
  internal fun failure(service: String, kind: ProviderHttp.FailureKind): DecisionException = when (kind) {
    ProviderHttp.FailureKind.AUTH -> DecisionException("$service rechazó la clave o el acceso. Revisá la configuración; el pedido se conserva.", GeminiFailureKind.AUTH)
    ProviderHttp.FailureKind.TIMEOUT -> DecisionException("$service tardó demasiado. El pedido se conserva.", GeminiFailureKind.TIMEOUT)
    ProviderHttp.FailureKind.QUOTA -> DecisionException("$service alcanzó su cuota. Esperá antes de reintentar; el pedido se conserva.", GeminiFailureKind.QUOTA)
    ProviderHttp.FailureKind.UNAVAILABLE -> DecisionException("El servicio de $service no está disponible para esta cuenta. El pedido se conserva.", GeminiFailureKind.UNAVAILABLE)
    ProviderHttp.FailureKind.SERVER -> DecisionException("$service tiene un problema temporal. El pedido se conserva para reintentar.", GeminiFailureKind.SERVER)
    ProviderHttp.FailureKind.INVALID_REQUEST -> DecisionException("$service rechazó la solicitud. El pedido se conserva.", GeminiFailureKind.INVALID_REQUEST)
    ProviderHttp.FailureKind.TOO_LARGE -> DecisionException("La respuesta de $service es demasiado grande. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
    ProviderHttp.FailureKind.NETWORK -> DecisionException("No se pudo conectar con $service. El pedido se conserva.", GeminiFailureKind.NETWORK)
    ProviderHttp.FailureKind.INVALID_RESPONSE, ProviderHttp.FailureKind.CANCELLED ->
      DecisionException("Respuesta inválida de $service. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
  }
}
