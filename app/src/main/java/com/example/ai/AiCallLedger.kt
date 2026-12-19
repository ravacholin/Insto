package com.example.ai

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * What one interactive request cost in AI calls (docs/RENDIMIENTO-DECISIONS.md, «Llamadas por pedido»): each HTTP
 * request with its function, provider, model, latency, tokens and outcome. [com.example.phone.GeminiTransport] records
 * it while the request's [AiRequestCalls] is in the context, so it counts exactly what left the phone.
 *
 * Outcomes: [Outcome.USEFUL] answered and its answer was used; [Outcome.FAILED] the provider failed or refused;
 * [Outcome.CANCELLED] the request was abandoned while waiting (a newer turn, a cancellation, a stage limit);
 * [Outcome.WASTED] answered, but ahead of need, and nobody used it (an unused speculation).
 *
 * Only process memory, last [AiCallLedger.MAX] requests: never a text, a key or a provider body.
 */
class AiRequestCalls(val id: String = java.util.UUID.randomUUID().toString().take(8)) :
  AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiRequestCalls> {
    suspend fun current(): AiRequestCalls? = currentCoroutineContext()[Key]
  }

  enum class Outcome { USEFUL, FAILED, CANCELLED, WASTED }

  data class Call(
    val function: AiFunction?, val provider: AiProvider, val model: String, val millis: Long, val tokens: Int,
    val outcome: Outcome, val speculative: String? = null,
  )

  private val calls = CopyOnWriteArrayList<Call>()

  internal fun record(call: Call) { calls += call }

  /** The answers of the speculation [op] were never used: what they cost was wasted. */
  fun wasted(op: String) {
    calls.replaceAll { if (it.speculative == op && it.outcome != Outcome.FAILED) it.copy(outcome = Outcome.WASTED) else it }
  }

  fun calls(): List<Call> = calls.toList()
}

/** The function a provider call serves, for [AiRequestCalls]; set by the coordinator around each stage. */
class AiCallPurpose(val function: AiFunction) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiCallPurpose>
}

/** Runs [block], whose provider calls serve [function] ([AiRequestCalls]). */
suspend fun <T> forAiFunction(function: AiFunction, block: suspend () -> T): T = withContext(AiCallPurpose(function)) { block() }

object AiCallLedger {
  const val MAX = 30

  data class Request(val id: String, val at: Long, val calls: List<AiRequestCalls.Call>) {
    fun count(outcome: AiRequestCalls.Outcome) = calls.count { it.outcome == outcome }
  }

  private val requests = ArrayDeque<Request>()

  /** Runs one interactive request with its own [AiRequestCalls] and keeps its calls, when it made any. */
  suspend fun <T> request(clock: () -> Long = System::currentTimeMillis, block: suspend () -> T): T {
    if (com.example.phone.Simulation.running) return block()
    val calls = AiRequestCalls()
    try {
      return withContext(calls) { block() }
    } finally {
      keep(Request(calls.id, clock(), calls.calls()))
    }
  }

  @Synchronized internal fun keep(request: Request) {
    if (request.calls.isEmpty()) return
    requests.addLast(request)
    while (requests.size > MAX) requests.removeFirst()
    for (call in request.calls) com.example.phone.LocalCounters.add(when (call.outcome) {
      AiRequestCalls.Outcome.USEFUL -> com.example.phone.LocalCounters.Key.AI_CALL_USEFUL
      AiRequestCalls.Outcome.FAILED -> com.example.phone.LocalCounters.Key.AI_CALL_FAILED
      AiRequestCalls.Outcome.CANCELLED -> com.example.phone.LocalCounters.Key.AI_CALL_CANCELLED
      AiRequestCalls.Outcome.WASTED -> com.example.phone.LocalCounters.Key.AI_CALL_WASTED
    })
  }

  @Synchronized fun recent(): List<Request> = requests.toList()

  @Synchronized internal fun resetForTest() = requests.clear()

  /** One line per function, model and provider: calls by outcome, mean latency and tokens. No request text. */
  fun summary(requests: List<Request> = recent()): String = buildString {
    val calls = requests.flatMap { it.calls }
    appendLine("Llamadas a IA en los últimos ${requests.size} pedidos que usaron IA: ${calls.size} " +
      "(%.2f por pedido)".format(java.util.Locale.ROOT, if (requests.isEmpty()) 0.0 else calls.size.toDouble() / requests.size))
    calls.groupBy { Triple(it.function?.id ?: "sin función", it.provider.name, it.model) }.forEach { (key, group) ->
      fun n(o: AiRequestCalls.Outcome) = group.count { it.outcome == o }
      appendLine("· ${key.first} · ${key.second} · ${key.third}: útiles ${n(AiRequestCalls.Outcome.USEFUL)}, fallidas " +
        "${n(AiRequestCalls.Outcome.FAILED)}, canceladas ${n(AiRequestCalls.Outcome.CANCELLED)}, desperdiciadas " +
        "${n(AiRequestCalls.Outcome.WASTED)} · ${group.sumOf { it.millis } / group.size} ms · ${group.sumOf { it.tokens }} tokens")
    }
  }.trimEnd()
}
