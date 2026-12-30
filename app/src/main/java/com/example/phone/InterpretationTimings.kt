package com.example.phone

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/** Stages of one interpretation whose duration the voice latency record keeps. */
/** [VERIFICATION]: Groq's confirmation of a choice, measured apart so it is never counted as local work. */
enum class InterpretationStage { LOCAL, DECISIONS, VERIFICATION, EXTRACTION, FALLBACK }

/**
 * Durations of the stages of one request, carried in the coroutine context so the interpretation code needs no new
 * parameters: a caller that wants them runs the request inside `withContext(InterpretationTimings())`. Without it
 * nothing is measured. Durations only: never text, providers' answers or credentials.
 */
class InterpretationTimings : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<InterpretationTimings>

  private val externalCalls = java.util.concurrent.atomic.AtomicInteger()

  fun calledProvider() { externalCalls.incrementAndGet() }
  fun callCount(): Int = externalCalls.get()

  private val millis = java.util.concurrent.ConcurrentHashMap<InterpretationStage, Long>()
  /** Stages that started, ended or not: a provider stage that started means its external call may have started. */
  private val entered = java.util.concurrent.ConcurrentHashMap.newKeySet<InterpretationStage>()

  fun enter(stage: InterpretationStage) { entered += stage }

  fun add(stage: InterpretationStage, durationMillis: Long) {
    millis.merge(stage, durationMillis.coerceAtLeast(0), Long::plus)
  }

  /** Time spent waiting for the providers (Decisions, verification, extraction and fallback). */
  fun providerMillis(): Long = millis.entries.filter { it.key != InterpretationStage.LOCAL }.sumOf { it.value }

  fun snapshot(): Map<InterpretationStage, Long> = HashMap(millis)

  private val unused = java.util.concurrent.ConcurrentHashMap.newKeySet<InterpretationStage>()
  /** [stage] ran beside another one that answered first (1.114.0): its time counts, but it resolved nothing. */
  fun lost(stage: InterpretationStage) { unused += stage }
  /** The stages that may have resolved the request ([AiStage.of]). */
  fun resolving(): Set<InterpretationStage> = millis.keys.toSet() - unused
}

/** Runs [block] and adds its duration to [stage] when the caller asked for timings. */
internal suspend inline fun <T> timedStage(stage: InterpretationStage, block: () -> T): T {
  val timings = currentCoroutineContext()[InterpretationTimings] ?: return block()
  timings.enter(stage)
  val started = System.nanoTime()
  try {
    return block()
  } finally {
    timings.add(stage, (System.nanoTime() - started) / 1_000_000L)
  }
}
