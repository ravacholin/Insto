package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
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
   * The Lab's and the probes' own circuits ([Simulation]): a test that hits a quota never
   * suspends the panel's provider, and the panel's suspension never decides what a test measures.
   */
  private val simulationQuotas = ModelQuotas()

  /** The circuits a call in this context opens and consults. */
  internal fun circuitsInUse(): ModelQuotas = if (Simulation.running) simulationQuotas else quotas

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
    circuits: ModelQuotas = circuitsInUse(),
    /**
     * Decisions shares one endpoint for every model: a 404 is a model rejection only when Google's error names the
     * model ([modelRejected] on its body). Extraction keeps its rule (any 404 names its per-model URL).
     */
    modelRejectionNeedsDetail: Boolean = false,
    /** The model the request names, for a traced call ([com.example.ai.AiCallTrace]). */
    traceModel: String? = model,
  ): String {
    val service = provider.label
    val token = key()?.trim()?.takeIf { it.isNotBlank() }
      ?: throw DecisionException("Configurá tu clave de $service. El pedido se conserva.", GeminiFailureKind.AUTH, HealthCode.CREDENTIAL_MISSING)
    val headers = when (provider) {
      Provider.GEMINI -> mapOf("x-goog-api-key" to token)
      Provider.GROQ -> mapOf("Authorization" to "Bearer $token")
    }
    // The request's whole budget (com.example.ai.AiDeadline): a call that cannot finish in what is left is not sent.
    val deadline = com.example.ai.AiDeadline.current()
    if (deadline != null && deadline.remaining() < com.example.ai.AiBudgets.MIN_ATTEMPT_MILLIS) throw DecisionException(
      "Se agotó el tiempo del pedido. El pedido se conserva.", GeminiFailureKind.TIMEOUT, HealthCode.BUDGET_EXHAUSTED)
    val circuit = if (transport == null || circuits !== quotas && circuits !== simulationQuotas)
      circuits.circuit(provider, model ?: url, token) else null
    val attempt = circuit?.acquire()
    if (circuit != null && attempt == null) throw DecisionException(
      "$service está temporalmente suspendido. Esperá antes de reintentar.", GeminiFailureKind.UNAVAILABLE, HealthCode.CIRCUIT_OPEN)
    val exchange = ProviderHttp.Exchange()
    val requestBytes = body.toByteArray(Charsets.UTF_8)
    val requestBody = object : RequestBody() {
      override fun contentType() = "application/json; charset=utf-8".toMediaType()
      override fun contentLength() = requestBytes.size.toLong()
      override fun isOneShot() = true
      override fun writeTo(sink: BufferedSink) { sink.write(requestBytes) }
    }
    val limit = (currentCoroutineContext()[ProviderStageLimit]?.millis?.let { minOf(it, timeoutMillis) } ?: timeoutMillis)
      .let { deadline?.let { d -> minOf(it, d.remaining()) } ?: it }
    fun complete(outcome: ProviderCircuit.Outcome) {
      if (attempt != null) circuit?.complete(attempt, outcome)
    }
    // Only a traced call ([com.example.ai.AiCallTrace]) records anything: what was sent, never what it said.
    val trace = currentCoroutineContext()[com.example.ai.AiCallTrace]
    // The request's own ledger ([com.example.ai.AiRequestCalls]): function, model, provider and outcome, never text.
    val calls = currentCoroutineContext()[com.example.ai.AiRequestCalls]
    val stage = currentCoroutineContext()[com.example.ai.AiCallPurpose]
    val purpose = stage?.function
    val speculative = currentCoroutineContext()[com.example.ai.AiAheadOfNeed]?.op
    val sent = System.nanoTime()
    fun traced(failure: com.example.ai.AiFailure?, answer: String? = null, cancelled: Boolean = false, code: HealthCode? = null) {
      val aiProvider = if (provider == Provider.GROQ) com.example.ai.AiProvider.GROQ else com.example.ai.AiProvider.GEMINI
      val modelId = traceModel ?: url.substringAfterLast('/')
      val millis = (System.nanoTime() - sent) / 1_000_000
      val tokens = answer?.let(com.example.ai.AiCallTrace::tokens)
      if (!cancelled) trace?.record(com.example.ai.AiCallTrace.Attempt(aiProvider, modelId, millis, failure, tokens))
      calls?.record(com.example.ai.AiRequestCalls.Call(purpose, aiProvider, modelId, millis, tokens?.total ?: 0,
        when {
          cancelled -> com.example.ai.AiRequestCalls.Outcome.CANCELLED
          failure != null -> com.example.ai.AiRequestCalls.Outcome.FAILED
          // Settled by whoever reads it: used, discarded by a validation, or wasted ([com.example.ai.forAiFunction]).
          else -> com.example.ai.AiRequestCalls.Outcome.RECEIVED
        }, speculative, stage))
      if (!GeminiDiagnostics.probing) HealthCalls.report(purpose?.id, aiProvider.name, modelId, when {
        cancelled -> HealthOutcome.CANCELLED
        failure == null -> HealthOutcome.VERIFIED
        else -> code?.outcome ?: HealthOutcome.TECHNICAL
      }, millis)
    }
    suspend fun send(): String {
      val context = currentCoroutineContext()
      context[InterpretationTimings]?.calledProvider()
      return ProviderHttp.postReadingHeaders(url, headers, requestBody,
        ProviderHttp.Limits.json(limit), transport, exchange) { status, header, input ->
        ProviderHttp.classifyStatus(status)?.let { kind ->
          val retry = ProviderHttp.retryAfterMillis(status, header("Retry-After"))
          val strict404 = status == 404 && modelRejected != null && modelRejectionNeedsDetail
          // Every 400 is read: Decisions reports a safety block there ([ProviderSafety]), which no fallback may answer.
          val detail = if (strict404 || status == 429 || status == 400) try {
            input().use { it.readBounded(16_384) { OversizedErrorBody() }.toString(Charsets.UTF_8) }
          } catch (_: OversizedErrorBody) { null }
          catch (_: java.io.IOException) { null } else null
          if (status == 400 && ProviderSafety.isBlockedError(detail)) throw ProviderSafety.blocked()
          if (modelRejected != null && (status == 404 && !modelRejectionNeedsDetail ||
              (status == 400 || strict404) && detail != null && modelRejected(detail))) throw ModelUnavailable()
          val groqModelError = provider == Provider.GROQ && status == 400 && detail != null &&
            runCatching { org.json.JSONObject(detail).getJSONObject("error").optString("code") }.getOrNull() in
              setOf("model_not_found", "model_decommissioned", "model_not_available")
          val error = failure(service, if (groqModelError) ProviderHttp.FailureKind.UNAVAILABLE else kind)
          throw DecisionException(error.message ?: service, error.kind,
            when {
              groqModelError -> HealthCode.MODEL
              kind == ProviderHttp.FailureKind.INVALID_REQUEST -> HealthCode.HTTP_REQUEST_REJECTED
              else -> providerHealth(status, detail) ?: error.operationalCode
            }, retry)
        }
        input().use {
          it.readBounded(MAX_RESPONSE_BYTES) { failure(service, ProviderHttp.FailureKind.TOO_LARGE) }.toString(Charsets.UTF_8)
        }
      }
    }
    return try {
      val patience = currentCoroutineContext()[ProviderPatience]
      val result = (if (patience == null) withTimeoutOrNull(limit) { send() } else patience.within(limit, margin = 50) { send() })
        ?: throw failure(service, ProviderHttp.FailureKind.TIMEOUT)
      currentCoroutineContext().ensureActive()
      complete(ProviderCircuit.Outcome.Success)
      traced(null, result)
      result
    } catch (error: CancellationException) {
      traced(null, cancelled = true)
      throw error
    } catch (error: ModelUnavailable) {
      complete(ProviderCircuit.Outcome.Neutral)
      traced(com.example.ai.AiFailure.MODEL_MISSING, code = HealthCode.MODEL)
      throw error
    } catch (error: Exception) {
      currentCoroutineContext().ensureActive()
      val thrown = error as? DecisionException ?: failure(service, ProviderHttp.classify(error)).let { failure ->
        ProviderHttp.networkHealth(error, exchange)?.let { DecisionException(failure.message ?: service, failure.kind, it) } ?: failure
      }
      // Whichever limit ended first: the provider may never have seen a request sent on a connection that was already dead.
      val classified = if (thrown.operationalCode != HealthCode.TIMEOUT || exchange.timeoutHealth == HealthCode.TIMEOUT) thrown
        else DecisionException(thrown.message ?: service, thrown.kind, exchange.timeoutHealth)
      // The shared table ([com.example.ai.AiCircuitPolicy]): Groq's chat circuit counts outages, Gemini's only quotas.
      val service = if (provider == Provider.GROQ) com.example.ai.AiCircuitPolicy.Service.GROQ_CHAT
        else com.example.ai.AiCircuitPolicy.Service.GEMINI_CHAT
      val failure = com.example.ai.AiFailure.of(classified.kind, classified.operationalCode)
      complete(com.example.ai.AiCircuitPolicy.outcome(service, failure, classified.retryAfterMillis))
      traced(failure, code = classified.operationalCode)
      throw classified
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
    ProviderHttp.FailureKind.INVALID_REQUEST -> DecisionException("$service rechazó el formato de la solicitud. El pedido se conserva.", GeminiFailureKind.INVALID_REQUEST, HealthCode.HTTP_REQUEST_REJECTED)
    ProviderHttp.FailureKind.TOO_LARGE -> DecisionException("La respuesta de $service es demasiado grande. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
    ProviderHttp.FailureKind.NETWORK -> DecisionException("No se pudo conectar con $service. El pedido se conserva.", GeminiFailureKind.NETWORK)
    ProviderHttp.FailureKind.INVALID_RESPONSE, ProviderHttp.FailureKind.CANCELLED ->
      DecisionException("Respuesta inválida de $service. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
  }
}
