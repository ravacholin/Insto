package com.example.phone

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/** Stages of one interpretation whose duration the voice latency record keeps. */
enum class InterpretationStage { LOCAL, DECISIONS, EXTRACTION, FALLBACK }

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

  /** Whether any provider (Decisions, extraction, fallback) was reached, even if it was cancelled meanwhile. */
  fun providerStarted(): Boolean = entered.any { it != InterpretationStage.LOCAL }

  fun add(stage: InterpretationStage, durationMillis: Long) {
    millis.merge(stage, durationMillis.coerceAtLeast(0), Long::plus)
  }

  /** Time spent waiting for the providers (Decisions, extraction and fallback). */
  fun providerMillis(): Long = millis.entries.filter { it.key != InterpretationStage.LOCAL }.sumOf { it.value }

  fun snapshot(): Map<InterpretationStage, Long> = HashMap(millis)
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
