package com.example.ai

import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.HealthCode
import com.example.phone.ProviderCircuit
import com.example.phone.ProviderHttp
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext

/**
 * Recovery policy of every AI client (docs/MODELOS-IA.md, «Respaldo y plazos»): one table says what a failure means,
 * whether another model may answer the same request, what remains when none does, and how each provider's circuit
 * counts it. Decisions, extraction, Groq's verification and alternative interpretation, the dictation rewrite, context
 * reading and transcription all ask here instead of keeping their own rule. Pure Kotlin, tested in the JVM.
 */
enum class AiFailure(val label: String) {
  /** A missing or rejected key: every model of the provider shares it. */
  AUTH("Clave o acceso"),
  /** 429 or an exhausted quota. Google and Groq count it per model, but Insto has no evidence yet that another model of the same key answers. */
  QUOTA("Cuota agotada"),
  /** DNS, TCP, TLS or an incomplete HTTP answer: the provider's host is unreachable for every model. */
  CONNECTION("Conexión"),
  /** The attempt ran out of time. Another model of the same provider would only have what is left. */
  TIMEOUT("Tiempo de espera"),
  /**
   * It ran out of time on a connection that was already open and gave no answer at all: probably the connection died
   * in silence. Another provider may answer, and no circuit counts it. On a new connection it is [TIMEOUT].
   */
  STALE_CONNECTION("Conexión anterior caída"),
  /** The provider rejected this model by name (404, «model not found»): the only cause proven to be per model. */
  MODEL_MISSING("Modelo inexistente"),
  /** The answer did not fit the contract (schema, JSON, values out of range). */
  INVALID_FORMAT("Formato inválido"),
  /** The provider stopped the generation (finish reason other than STOP, output budget exhausted). */
  INTERRUPTED("Generación interrumpida"),
  /** A valid answer that says no: a verification denied, a proposal refused by the local checks. Never a fallback. */
  SEMANTIC_REJECTION("Rechazo semántico"),
  /**
   * The provider refused the content for safety (Decisions' 400 `safety`, a generateContent safety finish, Groq's
   * `content_filter`): never a technical failure, and never sent to another model or provider to get around it.
   */
  SAFETY_BLOCK("Rechazo de seguridad del proveedor"),
  /** The provider rejected the request itself (400): another API may accept it, the same one will not. */
  REQUEST_REJECTED("Solicitud rechazada"),
  /** 5xx: the provider failed this time. */
  SERVER("Problema del servicio"),
  /** The request cannot be sent as is (empty, too long): only the person can fix it. */
  INVALID_INPUT("Pedido inválido"),
  /** This profile or a setting keeps the function off (Solo local, Gemini paused). */
  DISABLED("Desactivado"),
  /** A circuit is holding the provider after recent failures. */
  CIRCUIT_OPEN("Suspendido"),
  /** The request's whole budget ran out before this step: nothing else is started. */
  BUDGET_EXHAUSTED("Presupuesto agotado"),
  /** The person or a newer request cancelled it. Never a provider failure. */
  CANCELLED("Cancelado");

  /** Which of the diagnostic classes (docs/MODELOS-IA.md, «Diagnóstico») this failure belongs to. */
  val kind: AiFailureClass get() = when (this) {
    INVALID_FORMAT, INTERRUPTED -> AiFailureClass.INVALID_RESPONSE
    SEMANTIC_REJECTION -> AiFailureClass.SEMANTIC
    SAFETY_BLOCK -> AiFailureClass.SAFETY
    INVALID_INPUT, DISABLED, BUDGET_EXHAUSTED, CANCELLED -> AiFailureClass.LOCAL
    AUTH, QUOTA, CONNECTION, TIMEOUT, STALE_CONNECTION, MODEL_MISSING, REQUEST_REJECTED, SERVER, CIRCUIT_OPEN -> AiFailureClass.TRANSPORT
  }

  companion object {
    /** The failure an Insto provider error stands for, from its kind and its operational code. */
    internal fun of(kind: GeminiFailureKind, code: HealthCode? = null): AiFailure = when {
      code == HealthCode.MODEL -> MODEL_MISSING
      code == HealthCode.GENERATION -> INTERRUPTED
      code == HealthCode.STALE_CONNECTION -> STALE_CONNECTION
      code == HealthCode.DISABLED -> DISABLED
      code == HealthCode.CIRCUIT_OPEN -> CIRCUIT_OPEN
      code == HealthCode.BUDGET_EXHAUSTED -> BUDGET_EXHAUSTED
      code == HealthCode.SEMANTIC_REJECTION -> SEMANTIC_REJECTION
      code == HealthCode.SAFETY_BLOCK -> SAFETY_BLOCK
      code == HealthCode.HTTP_REQUEST_REJECTED -> REQUEST_REJECTED
      else -> when (kind) {
        GeminiFailureKind.AUTH -> AUTH
        GeminiFailureKind.QUOTA -> QUOTA
        GeminiFailureKind.NETWORK -> CONNECTION
        GeminiFailureKind.TIMEOUT -> TIMEOUT
        GeminiFailureKind.SERVER -> SERVER
        GeminiFailureKind.INVALID_RESPONSE -> INVALID_FORMAT
        GeminiFailureKind.INVALID_REQUEST -> INVALID_INPUT
        // Without a code, an unavailable service is a model or endpoint the key cannot reach.
        GeminiFailureKind.UNAVAILABLE -> MODEL_MISSING
      }
    }

    internal fun of(kind: ProviderHttp.FailureKind): AiFailure = when (kind) {
      ProviderHttp.FailureKind.AUTH -> AUTH
      ProviderHttp.FailureKind.QUOTA -> QUOTA
      ProviderHttp.FailureKind.TIMEOUT -> TIMEOUT
      ProviderHttp.FailureKind.NETWORK -> CONNECTION
      ProviderHttp.FailureKind.SERVER -> SERVER
      ProviderHttp.FailureKind.UNAVAILABLE -> MODEL_MISSING
      ProviderHttp.FailureKind.INVALID_REQUEST -> REQUEST_REJECTED
      ProviderHttp.FailureKind.INVALID_RESPONSE, ProviderHttp.FailureKind.TOO_LARGE -> INVALID_FORMAT
      ProviderHttp.FailureKind.CANCELLED -> CANCELLED
    }

    /** Any error a client caught. Unknown exceptions are answers Insto could not read. */
    fun of(error: Throwable): AiFailure = when (error) {
      is TimeoutCancellationException -> TIMEOUT
      is CancellationException -> CANCELLED
      is DecisionException -> of(error.kind, error.operationalCode)
      is com.example.phone.GeminiTransport.ModelUnavailable -> MODEL_MISSING
      is AiBudgetExhausted -> BUDGET_EXHAUSTED
      is com.example.speech.TranscriptionException -> if (error.healthCode == HealthCode.STALE_CONNECTION) STALE_CONNECTION
        else error.failureKind?.let(::of) ?: INVALID_FORMAT
      else -> INVALID_FORMAT
    }
  }
}

/**
 * The classes the diagnostics keep apart: a provider that could not be reached or refused the call, an answer that broke
 * the contract, a valid answer that says no, the provider's own safety refusal, and what Insto stopped by itself.
 */
enum class AiFailureClass(val label: String) {
  TRANSPORT("Error de transporte"),
  INVALID_RESPONSE("Respuesta inválida"),
  SEMANTIC("Rechazo semántico"),
  SAFETY("Rechazo de seguridad del proveedor"),
  LOCAL("Detenido por Insto"),
}

/** What is left for the person when no model answered. */
enum class AiDisposition {
  /** The provider asked to wait (quota, a circuit): the request is kept and nothing is retried on its own. */
  WAIT,
  /** Only the person can fix it: a semantic refusal or a request that cannot be sent. */
  CLARIFY,
  /** A technical failure: the request is kept for a retry or a manual decision, never delivered anywhere. */
  RETAIN,
}

object AiRecoveryPolicy {
  /** Failures that end the request's recovery wherever the next model is. */
  private val final = setOf(AiFailure.CANCELLED, AiFailure.SEMANTIC_REJECTION, AiFailure.SAFETY_BLOCK, AiFailure.INVALID_INPUT,
    AiFailure.BUDGET_EXHAUSTED)

  /** Whether [failure] ends the request's recovery: no other model and no other provider may answer it. */
  fun final(failure: AiFailure): Boolean = failure in final

  /**
   * Whether [next] may answer the request [failed] could not, after [failure]:
   * - the same remote provider only when the provider rejected [failed] as a model ([AiFailure.MODEL_MISSING]). Key,
   *   host, timeout, quota and server failures are not proven to spare another model of the same key, so asking it
   *   would only repeat the failure and spend the budget;
   * - another remote provider after any technical failure: its own key, host and limits;
   * - the phone after any technical failure except a request the provider rejected as such, which a local recognizer
   *   or rule would not fix.
   * Never after a cancellation, a semantic refusal, a provider's safety refusal, an invalid input or an exhausted budget.
   */
  fun allowsNext(failure: AiFailure, failed: AiProvider, next: AiProvider): Boolean = when {
    failure in final -> false
    !next.remote -> failure != AiFailure.REQUEST_REJECTED
    next == failed -> failure == AiFailure.MODEL_MISSING
    else -> true
  }

  fun allowsNext(error: Throwable, failed: AiProvider, next: AiProvider): Boolean = allowsNext(AiFailure.of(error), failed, next)

  /** Whether the failure is shared by every model of the provider and the same key: the reason no sibling is asked. */
  fun sharedByProvider(failure: AiFailure): Boolean = failure != AiFailure.MODEL_MISSING &&
    failure != AiFailure.INVALID_FORMAT && failure != AiFailure.INTERRUPTED

  fun disposition(failure: AiFailure): AiDisposition = when (failure) {
    AiFailure.QUOTA, AiFailure.CIRCUIT_OPEN -> AiDisposition.WAIT
    AiFailure.SEMANTIC_REJECTION, AiFailure.SAFETY_BLOCK, AiFailure.INVALID_INPUT -> AiDisposition.CLARIFY
    else -> AiDisposition.RETAIN
  }

  /**
   * The line Modelos de IA shows under a function's chain: exactly when its second model is asked, from [allowsNext].
   * Null when the plan has a single model.
   */
  fun describe(plan: AiPlan): String? {
    val first = plan.steps.getOrNull(0)?.model ?: return null
    val next = plan.steps.getOrNull(1)?.model ?: return null
    return when {
      !next.provider.remote -> "El respaldo responde en el teléfono si ${first.provider.label} falla por un motivo técnico."
      next.provider == first.provider -> "El respaldo solo se consulta si ${first.provider.label} rechaza el modelo principal. " +
        "Una clave, una cuota, la conexión o el tiempo agotado afectan a los dos, así que no se repite la llamada."
      else -> "El respaldo (${next.provider.label}) responde si ${first.provider.label} falla por clave, cuota, conexión, " +
        "tiempo, modelo o respuesta inválida, con el tiempo que queda del pedido."
    }
  }
}

/** A request's whole budget ran out before a step could start: nothing was sent. */
class AiBudgetExhausted : Exception("Se agotó el tiempo del pedido. Se conserva.")

/**
 * The end-to-end budget of one request ([AiBudgets]), carried in its coroutine context: every model of every stage
 * shares it, so a fallback uses what is left instead of starting a full window of its own. [clock] is milliseconds
 * from any origin; tests pass a virtual one.
 */
class AiDeadline(
  val kind: AiBudgets.Kind,
  val totalMillis: Long,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiDeadline> {
    /** The deadline of the request running in this coroutine, if any. */
    suspend fun current(): AiDeadline? = currentCoroutineContext()[Key]

    /** [millis] limited by the current request's remaining budget (unchanged outside a request). */
    suspend fun cap(millis: Long): Long = current()?.let { minOf(millis, it.remaining()) } ?: millis
  }

  private val started = clock()

  fun elapsed(): Long = clock() - started
  fun remaining(): Long = (totalMillis - elapsed()).coerceAtLeast(0)

  /**
   * What one attempt may use: what is left, and, when [successors] more models may still answer, no more than
   * [AiBudgets.PRIMARY_SHARE] of it, so a slow first answer leaves the fallback real time. Throws
   * [AiBudgetExhausted] when less than [AiBudgets.MIN_ATTEMPT_MILLIS] is left: a call that cannot finish is not sent.
   */
  fun attempt(capMillis: Long = Long.MAX_VALUE, successors: Int = 0): Long {
    val left = remaining()
    if (left < AiBudgets.MIN_ATTEMPT_MILLIS) throw AiBudgetExhausted()
    val share = if (successors > 0) left * AiBudgets.PRIMARY_SHARE / 100 else left
    return minOf(capMillis, share.coerceAtLeast(AiBudgets.MIN_ATTEMPT_MILLIS))
  }
}

/**
 * The budgets by kind of request. A short order, a long dictation, an image and a recording never share a limit:
 * each kind is sized for its own work, and every attempt inside it uses what is left ([AiDeadline]).
 */
object AiBudgets {
  enum class Kind { COMMAND, REWRITE, CONTEXT_TEXT, CONTEXT_IMAGE, TRANSCRIPTION }

  /** The interpretation of an order, from the first provider request to the last answer (unchanged since 1.80). */
  const val COMMAND_MILLIS = 12_000L
  /** Less than this left: no new call is started (as transcription already did, [com.example.speech.TranscriptionFallbackPolicy]). */
  const val MIN_ATTEMPT_MILLIS = 500L
  /** The first of several models may use this percentage of what is left. */
  const val PRIMARY_SHARE = 60L

  const val REWRITE_FLOOR_MILLIS = 24_000L
  /** A dictation of 20 000 characters (the maximum) gets 40 s for every model together. */
  const val REWRITE_MILLIS_PER_KCHAR = 800L
  const val REWRITE_MAX_MILLIS = 40_000L
  const val CONTEXT_TEXT_MILLIS = 12_000L
  const val CONTEXT_IMAGE_MILLIS = 20_000L

  fun command(clock: () -> Long = ::now) = AiDeadline(Kind.COMMAND, COMMAND_MILLIS, clock)

  fun rewrite(chars: Int, clock: () -> Long = ::now) = AiDeadline(Kind.REWRITE,
    (REWRITE_FLOOR_MILLIS + chars.coerceAtLeast(0) / 1000L * REWRITE_MILLIS_PER_KCHAR).coerceAtMost(REWRITE_MAX_MILLIS), clock)

  fun context(image: Boolean, clock: () -> Long = ::now) =
    if (image) AiDeadline(Kind.CONTEXT_IMAGE, CONTEXT_IMAGE_MILLIS, clock) else AiDeadline(Kind.CONTEXT_TEXT, CONTEXT_TEXT_MILLIS, clock)

  /** A recording: the chain budget transcription already applies (scaled by the audio's length). */
  fun transcription(fileBytes: Long, providers: Int, localReady: Boolean, clock: () -> Long = ::now) =
    AiDeadline(Kind.TRANSCRIPTION, com.example.speech.TranscriptionFallbackPolicy.chainBudgetMillis(fileBytes, providers, localReady), clock)

  private fun now() = System.nanoTime() / 1_000_000
}

/**
 * How each provider's circuit counts a failure. One table for every breaker ([ProviderCircuit]); the differences are
 * kept on purpose and written next to each case:
 * - Decisions closes on an answer that is not an outage (a rejected key, a bad request), as it always did: a key
 *   problem is reported by the panel, not hidden behind a suspension; a budget already spent is neutral;
 * - Gemini's model circuits in the transport only open on quota: its outages are counted by the Decisions circuit,
 *   which also observes extraction, so one Gemini failure never opens two circuits;
 * - Groq's chat circuit opens on a rejected key (5 min) and on a model it does not serve (1 min), since nothing else
 *   observes Groq; network, timeout and 5xx count towards opening after two in a row, or open for a `Retry-After`;
 * - transcription keeps a rejected key open until the key changes, and is neutral on a request it rejected;
 * - none counts [AiFailure.STALE_CONNECTION]: the next request leaves on a new connection, where a slow provider counts.
 */
internal object AiCircuitPolicy {
  enum class Service { DECISIONS, GEMINI_CHAT, GROQ_CHAT, TRANSCRIPTION }

  const val QUOTA_MILLIS = 60_000L
  const val GROQ_AUTH_MILLIS = 5 * 60_000L
  const val GROQ_MODEL_MILLIS = 60_000L

  /**
   * [failure] null is an answer. [recoveryMillis] is the breaker's own window for an outage; [unavailableMillis] the
   * transcription window for a model the key cannot reach.
   */
  fun outcome(
    service: Service, failure: AiFailure?, retryAfterMillis: Long? = null,
    recoveryMillis: Long = 30_000L, quotaMillis: Long = QUOTA_MILLIS, unavailableMillis: Long = recoveryMillis,
  ): ProviderCircuit.Outcome {
    val retry = retryAfterMillis?.takeIf { it > 0 }
    return when (service) {
      Service.DECISIONS -> when (failure) {
        null -> ProviderCircuit.Outcome.Success
        AiFailure.QUOTA -> ProviderCircuit.Outcome.Open(retryAfterMillis ?: quotaMillis)
        AiFailure.MODEL_MISSING, AiFailure.DISABLED, AiFailure.CIRCUIT_OPEN -> ProviderCircuit.Outcome.Open(recoveryMillis)
        AiFailure.CONNECTION, AiFailure.SERVER, AiFailure.TIMEOUT, AiFailure.INVALID_FORMAT, AiFailure.INTERRUPTED ->
          ProviderCircuit.Outcome.Failure
        // What earlier stages spent, or a dead connection, says nothing about Gemini: neither a failure nor an answer.
        AiFailure.BUDGET_EXHAUSTED, AiFailure.STALE_CONNECTION -> ProviderCircuit.Outcome.Neutral
        else -> ProviderCircuit.Outcome.Success
      }
      Service.GEMINI_CHAT -> when (failure) {
        null -> ProviderCircuit.Outcome.Success
        AiFailure.QUOTA -> ProviderCircuit.Outcome.Open(retryAfterMillis ?: quotaMillis)
        else -> ProviderCircuit.Outcome.Neutral
      }
      Service.GROQ_CHAT -> when (failure) {
        null -> ProviderCircuit.Outcome.Success
        AiFailure.QUOTA -> ProviderCircuit.Outcome.Open(retryAfterMillis ?: quotaMillis)
        AiFailure.AUTH -> ProviderCircuit.Outcome.Open(GROQ_AUTH_MILLIS)
        AiFailure.MODEL_MISSING, AiFailure.DISABLED, AiFailure.CIRCUIT_OPEN -> ProviderCircuit.Outcome.Open(GROQ_MODEL_MILLIS)
        AiFailure.CONNECTION, AiFailure.TIMEOUT, AiFailure.SERVER ->
          if (retryAfterMillis != null) ProviderCircuit.Outcome.Open(retryAfterMillis) else ProviderCircuit.Outcome.Failure
        else -> ProviderCircuit.Outcome.Neutral
      }
      Service.TRANSCRIPTION -> when (failure) {
        null -> ProviderCircuit.Outcome.Success
        AiFailure.AUTH -> ProviderCircuit.Outcome.Open(ProviderCircuit.UNTIL_RESET)
        AiFailure.QUOTA -> ProviderCircuit.Outcome.Open(retry ?: quotaMillis)
        AiFailure.MODEL_MISSING -> ProviderCircuit.Outcome.Open(unavailableMillis)
        AiFailure.REQUEST_REJECTED, AiFailure.CANCELLED, AiFailure.SAFETY_BLOCK, AiFailure.STALE_CONNECTION -> ProviderCircuit.Outcome.Neutral
        else -> ProviderCircuit.Outcome.Failure
      }
    }
  }
}
