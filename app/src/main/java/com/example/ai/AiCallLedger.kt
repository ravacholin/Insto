package com.example.ai

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * What one interactive request cost in AI calls (docs/RENDIMIENTO-DECISIONS.md, «Llamadas por pedido»): each HTTP
 * request with its function, provider, model, latency, tokens and outcome. [com.example.phone.GeminiTransport] records
 * it while the request's [AiRequestCalls] is in the context, so it counts exactly what left the phone.
 *
 * Outcomes ([Outcome]): an answer arrives as [Outcome.RECEIVED] and is settled by whoever reads it. [Outcome.USED]:
 * the stage that asked returned it; [Outcome.DISCARDED]: it arrived but failed validation (schema, policy, values);
 * [Outcome.WASTED]: fetched ahead of need and never used (an unused speculation); [Outcome.CANCELLED]: abandoned
 * while waiting, or after arriving, by a newer turn, a cancellation or a stage limit; [Outcome.FAILED]: the provider
 * failed or refused. An answer still [Outcome.RECEIVED] when the request ends was read by nobody that says so.
 *
 * Calls that end after their request closed (a speculation cancelled while its HTTP request was in flight) are still
 * added to it and counted then: the ledger never loses a call that left the phone.
 *
 * Only process memory, last [AiCallLedger.MAX] requests: never a text, a key or a provider body.
 */
class AiRequestCalls(val id: String = reference()) :
  AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiRequestCalls> {
    suspend fun current(): AiRequestCalls? = currentCoroutineContext()[Key]
    /** An opaque reference, the same shape the Centro de salud keeps. */
    fun reference(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(20)
  }

  enum class Outcome { RECEIVED, USED, DISCARDED, WASTED, CANCELLED, FAILED }

  data class Call(
    val function: AiFunction?, val provider: AiProvider, val model: String, val millis: Long, val tokens: Int,
    val outcome: Outcome, val speculative: String? = null,
    /** The [forAiFunction] stage that made it; settles its answers when that stage ends. */
    internal val stage: AiCallPurpose? = null,
  )

  private val lock = Any()
  private val calls = ArrayList<Call>()
  /** Speculations already declared unused: an answer that arrives for one later is wasted too. */
  private val wastedOps = HashSet<String>()
  /** Set once the request ended ([AiCallLedger.request]): later calls are counted as they arrive. */
  private var closed: ((Call) -> Unit)? = null

  internal fun record(call: Call) {
    val late = synchronized(lock) {
      val kept = if (call.outcome == Outcome.RECEIVED && call.speculative != null && call.speculative in wastedOps)
        call.copy(outcome = Outcome.WASTED) else call
      calls += kept
      closed?.let { it to kept }
    }
    late?.let { (count, call) -> count(call) }
  }

  /** The speculation [op] was never used: what its answers cost was wasted, including one that arrives later. */
  fun wasted(op: String) = synchronized(lock) {
    wastedOps += op
    calls.replaceAll { if (it.speculative == op && it.outcome == Outcome.RECEIVED) it.copy(outcome = Outcome.WASTED) else it }
  }

  /** The speculation [op] was awaited and its answer read: its received answers were used. */
  fun used(op: String) = synchronized(lock) {
    calls.replaceAll { if (it.speculative == op && it.outcome == Outcome.RECEIVED) it.copy(outcome = Outcome.USED) else it }
  }

  /** The latest received or used answer of [function] failed a validation after its stage returned it. */
  fun discardLast(function: AiFunction) = synchronized(lock) {
    val index = calls.indexOfLast { it.function == function && (it.outcome == Outcome.USED || it.outcome == Outcome.RECEIVED) }
    if (index >= 0) calls[index] = calls[index].copy(outcome = Outcome.DISCARDED)
  }

  /** The latest answer of [function] arrived and was read, but another provider's was the one used (1.114.0). */
  fun abandonLast(function: AiFunction) = synchronized(lock) {
    val index = calls.indexOfLast { it.function == function && (it.outcome == Outcome.USED || it.outcome == Outcome.RECEIVED) }
    if (index >= 0) calls[index] = calls[index].copy(outcome = Outcome.CANCELLED)
  }

  /**
   * Ends [stage]: its received answers become [outcome]. A speculation's answers wait for [used] or [wasted] when the
   * stage succeeded or was cancelled; one that failed validation is discarded either way.
   */
  internal fun settle(stage: AiCallPurpose, outcome: Outcome) = synchronized(lock) {
    calls.replaceAll {
      if (it.stage !== stage || it.outcome != Outcome.RECEIVED) it
      else if (it.speculative != null && outcome != Outcome.DISCARDED) it
      else it.copy(outcome = outcome)
    }
  }

  /** Closes the request: what it made so far, and every later call handed to [late] as it arrives. */
  internal fun close(late: (Call) -> Unit): List<Call> = synchronized(lock) {
    closed = late
    calls.toList()
  }

  fun calls(): List<Call> = synchronized(lock) { calls.toList() }
}

/** The provider calls below it run ahead of need, for the operation [op] ([AiRequestCalls.used], [AiRequestCalls.wasted]). */
class AiAheadOfNeed(val op: String) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiAheadOfNeed>
}

/** The function a provider call serves, for [AiRequestCalls]; set by the coordinator around each stage. */
class AiCallPurpose(val function: AiFunction) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiCallPurpose>
}

/**
 * Runs [block], whose provider calls serve [function] ([AiRequestCalls]). When it returns, the answers it received
 * were used; when it throws, they were discarded (the answer arrived but could not be read or validated); when it is
 * cancelled, they were abandoned.
 */
suspend fun <T> forAiFunction(function: AiFunction, block: suspend () -> T): T {
  val purpose = AiCallPurpose(function)
  val calls = AiRequestCalls.current()
  val result = try {
    withContext(purpose) { block() }
  } catch (cancelled: kotlinx.coroutines.CancellationException) {
    calls?.settle(purpose, AiRequestCalls.Outcome.CANCELLED)
    throw cancelled
  } catch (error: Throwable) {
    calls?.settle(purpose, AiRequestCalls.Outcome.DISCARDED)
    throw error
  }
  calls?.settle(purpose, AiRequestCalls.Outcome.USED)
  return result
}

object AiCallLedger {
  const val MAX = 30

  data class Request(val id: String, val at: Long, val calls: List<AiRequestCalls.Call>) {
    fun count(outcome: AiRequestCalls.Outcome) = calls.count { it.outcome == outcome }
  }

  private val requests = ArrayDeque<Request>()

  /**
   * Runs one interactive request with its own [AiRequestCalls] and keeps its calls, when it made any. [id]: the
   * request's reference in the Centro de salud, when it already has one (it came by voice).
   */
  suspend fun <T> request(clock: () -> Long = System::currentTimeMillis, id: String? = null, block: suspend () -> T): T {
    if (com.example.phone.Simulation.running) return block()
    val calls = AiRequestCalls(id ?: AiRequestCalls.reference())
    try {
      return withContext(calls) { block() }
    } finally {
      // A call still in flight (a cancelled speculation) is added to this request and counted when it ends.
      val made = calls.close { late -> lateCall(calls.id, late) }
      keep(Request(calls.id, clock(), made))
    }
  }

  @Synchronized internal fun keep(request: Request) {
    if (request.calls.isEmpty()) return
    requests.addLast(request)
    while (requests.size > MAX) requests.removeFirst()
    for (call in request.calls) count(call)
  }

  /** A call of request [id] that ended after the request did: kept with it while it is still among the recent ones. */
  @Synchronized private fun lateCall(id: String, call: AiRequestCalls.Call) {
    val index = requests.indexOfFirst { it.id == id }
    if (index >= 0) requests[index] = requests[index].let { it.copy(calls = it.calls + call) }
    else { requests.addLast(Request(id, System.currentTimeMillis(), listOf(call))); while (requests.size > MAX) requests.removeFirst() }
    count(call)
  }

  private fun count(call: AiRequestCalls.Call) = com.example.phone.LocalCounters.add(when (call.outcome) {
    AiRequestCalls.Outcome.USED -> com.example.phone.LocalCounters.Key.AI_CALL_USEFUL
    AiRequestCalls.Outcome.RECEIVED -> com.example.phone.LocalCounters.Key.AI_CALL_RECEIVED
    AiRequestCalls.Outcome.DISCARDED -> com.example.phone.LocalCounters.Key.AI_CALL_DISCARDED
    AiRequestCalls.Outcome.FAILED -> com.example.phone.LocalCounters.Key.AI_CALL_FAILED
    AiRequestCalls.Outcome.CANCELLED -> com.example.phone.LocalCounters.Key.AI_CALL_CANCELLED
    AiRequestCalls.Outcome.WASTED -> com.example.phone.LocalCounters.Key.AI_CALL_WASTED
  })

  @Synchronized fun recent(): List<Request> = requests.toList()

  @Synchronized internal fun resetForTest() = requests.clear()

  /** One line per function, model and provider: calls by outcome, mean latency and tokens. No request text. */
  fun summary(requests: List<Request> = recent()): String = buildString {
    val calls = requests.flatMap { it.calls }
    appendLine("Llamadas a IA en los últimos ${requests.size} pedidos que usaron IA: ${calls.size} " +
      "(%.2f por pedido)".format(java.util.Locale.ROOT, if (requests.isEmpty()) 0.0 else calls.size.toDouble() / requests.size))
    calls.groupBy { Triple(it.function?.id ?: "sin función", it.provider.name, it.model) }.forEach { (key, group) ->
      fun n(o: AiRequestCalls.Outcome) = group.count { it.outcome == o }
      appendLine("· ${key.first} · ${key.second} · ${key.third}: usadas ${n(AiRequestCalls.Outcome.USED)}, " +
        "descartadas ${n(AiRequestCalls.Outcome.DISCARDED)}, desperdiciadas ${n(AiRequestCalls.Outcome.WASTED)}, " +
        "canceladas ${n(AiRequestCalls.Outcome.CANCELLED)}, fallidas ${n(AiRequestCalls.Outcome.FAILED)}" +
        (n(AiRequestCalls.Outcome.RECEIVED).takeIf { it > 0 }?.let { ", recibidas sin uso registrado $it" } ?: "") +
        " · ${group.sumOf { it.millis } / group.size} ms · ${group.sumOf { it.tokens }} tokens")
    }
  }.trimEnd()
}
