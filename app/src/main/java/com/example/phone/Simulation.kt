package com.example.phone

import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/**
 * A simulation in progress (1.85.0, the routing lab): the production interpretation runs, but nothing it would note
 * about normal use is kept. Inside [run], [LocalCounters] counts nothing, [GeminiDiagnostics] neither aggregates nor
 * reports provider health, and so the Centro de salud, the circuit breakers it feeds and the habits read from counters
 * stay as they were. Carried by the coroutine context, so it follows the simulation across threads and ends with it.
 */
object Simulation {
  private val active = ThreadLocal<Boolean>()

  /** Whether the current code runs inside [run]. */
  val running: Boolean get() = active.get() == true

  suspend fun <T> run(block: suspend () -> T): T =
    withContext(active.asContextElement(true)) { GeminiDiagnostics.withoutHealthObservations { block() } }
}

/**
 * What a simulation may read of what the person taught, only reading: the exact phrases, the structures, the
 * destination preferences and the saved corrections, in [GeminiCoordinator]'s precedence. The caller builds them from
 * the stores' read-only lookups; nothing here prunes, counts or learns.
 */
class SimulationReadings(
  val phrase: suspend (InterpretationRequest) -> PhoneCommand? = { null },
  val pattern: suspend (InterpretationRequest) -> PhrasePatterns.Match? = { null },
  val destination: suspend (InterpretationRequest) -> Destination? = { null },
  val correction: suspend (InterpretationRequest) -> LearnedCorrection? = { null },
) {
  /**
   * The panel's coordinator with these readings: its own circuit breakers (a simulation never opens or closes the
   * panel's), no operational context (it would remember the request) and no shortcuts (they launch).
   */
  fun coordinator(router: HybridPhoneRouter, extractor: StructuredCommandExtractor, verifier: IntentVerifier?,
    fallback: StructuredCommandExtractor?, readers: List<RequestReader> = emptyList(), online: () -> Boolean): GeminiCoordinator =
    GeminiCoordinator(router, extractor, verifier = verifier, fallback = fallback, breaker = DecisionsCircuitBreaker(),
      lookupLearnedPhrase = phrase, lookupLearnedPattern = pattern,
      extractionHealth = DecisionsCircuitBreaker(), online = online, lookupDestination = destination,
      lookupCorrection = correction, readers = readers, modelFirst = { readers.isNotEmpty() })
}
