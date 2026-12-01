package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Instinct choice («Enviar texto / Enviar audio / Editar») shown as soon as the transcript is ready, while
 * Gemini still interprets the request in the background. This class only decides WHEN things are shown and which
 * answer is accepted: the interpretation it waits for is the usual [GeminiCoordinator.interpret], with its guard and
 * confirmations, and nothing reaches Instinct unless the person touches a button.
 *
 * - A button touched first cancels the interpretation ([chosen]).
 * - An interpretation that ends first yields an [Outcome]: [Outcome.Keep] for a query, a clarification, a rejection
 *   or a failure (the card stays: for these general requests that is where a failure ends today), and
 *   [Outcome.Offer] for a phone action. The offer never replaces the card nor runs by itself: it goes in a slot the
 *   card reserved below its buttons, so nothing moves under the person's finger, and runs only through [takeOffer]
 *   when the person touches it.
 * - Closing the panel, editing or a new request cancel it ([cancel]); an answer for another generation is ignored.
 *
 * Exactly one answer is accepted per card: a button ([chosen]) or the offer ([takeOffer]), whichever comes first.
 * Each [start] gets its own operation number before its coroutine can run (it starts lazily, after the number and the
 * job are set), so even an interpretation that answers at once is matched to its own card.
 * Callers use it from one thread (the main one), so a touch and a delivery never interleave.
 */
class EarlyInstinctChoice(
  private val scope: CoroutineScope,
  /** Measures each background interpretation for the adaptive policy ([SpeculativeOp.EARLY_INTERPRETATION]). */
  private val gate: SpeculationGate = SpeculationGate.Always,
) {
  sealed interface Outcome {
    /** Nothing for the phone: the card stays and only the «checking» line goes away. */
    data object Keep : Outcome
    /** A phone action offered beside the Instinct buttons. Always a plan; it runs only if the person takes it. */
    data class Offer(val plan: InterpretationResult.Plan) : Outcome
  }

  private var job: Job? = null
  private var generation: Long? = null
  /** The current card's operation; a finished or cancelled one never matches again. */
  private var operation = 0L
  private var offer: Pair<Long, InterpretationResult.Plan>? = null
  /** The measure of the current card's interpretation until it ends: answered, offered and taken or left, cancelled. */
  private var track: SpeculationTrack? = null

  /** True while the interpretation behind the shown card has not answered. */
  val checking: Boolean get() = job?.isActive == true

  /**
   * Starts [interpret] for the card of [generation]. [deliver] runs once, only if the interpretation ends first and
   * [isCurrent] still holds for that generation. [measured] is false when the person asked for it (the policy had
   * reduced it): that is not a speculation and is not counted as one.
   *
   * Metrics, one terminal result each: a failure, «nothing for the phone» (unused), an offer taken (used) or left
   * (unused, offered), or a cancellation (before or after a provider was reached: the interpretation runs with its
   * own [InterpretationTimings], which records whether Decisions, the extraction or the fallback started).
   */
  fun start(
    generation: Long,
    interpret: suspend () -> InterpretationResult,
    isCurrent: (Long) -> Boolean,
    deliver: (Outcome) -> Unit,
    measured: Boolean = true,
  ) {
    cancel()
    if (measured) LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_SHOWN)
    val op = ++operation
    this.generation = generation
    val measure = SpeculationTrack(SpeculativeOp.EARLY_INTERPRETATION, if (measured) gate else SpeculationGate.Always).also { track = it }
    val timings = InterpretationTimings()
    // Lazy: the operation and the job are known before the body can run, even on an immediate dispatcher.
    val launched = scope.launch(start = CoroutineStart.LAZY) {
      val result = try {
        withContext(timings) { interpret() }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      if (timings.providerStarted()) measure.call()
      measure.finished()
      // Cancelled, replaced by another card or another request: a late answer changes nothing.
      if (op != operation || this@EarlyInstinctChoice.generation != generation || !isCurrent(generation)) {
        measure.discarded()
        return@launch
      }
      job = null
      val outcome = result?.let(::outcome) ?: Outcome.Keep
      when {
        // Offered only: counted when the person takes it ([takeOffer]) or leaves it ([cancel]).
        outcome is Outcome.Offer -> measure.offered()
        result == null -> measure.failed(quota = false)
        result is InterpretationResult.Failure -> measure.failed(quota = result.kind == GeminiFailureKind.QUOTA)
        else -> measure.unused()
      }
      if (measure.ended) track = null
      if (outcome is Outcome.Offer) {
        offer = op to outcome.plan
        LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_REPLACED)
      }
      deliver(outcome)
    }
    // Cancelled before or while running (also before its body ever ran): exactly one «discarded», after the
    // interpretation's own cleanup, so whether a provider was reached is known.
    launched.invokeOnCompletion { cause ->
      if (cause != null && !measure.ended) {
        if (timings.providerStarted()) measure.call()
        measure.discarded()
      }
    }
    job = launched
    launched.start()
  }

  /**
   * A button of the card was touched. The interpretation is no longer needed and is cancelled, and an offer already
   * shown is dropped; [sent] counts it as sent before Gemini answered (not for «Editar»). Returns whether it was
   * still running.
   */
  fun chosen(sent: Boolean): Boolean {
    val running = checking
    cancel()
    if (running && sent) LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_SENT)
    return running
  }

  /**
   * The person touched the offered phone action: its plan, once, only for the card of [generation]. Everything else
   * for the card ends here, so neither a button nor a late answer can be accepted after it. Only this counts the
   * interpretation as used.
   */
  fun takeOffer(generation: Long): InterpretationResult.Plan? {
    val (op, plan) = offer ?: return null
    if (op != operation || this.generation != generation) return null
    track?.used()
    track = null
    cancel()
    LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_LOCAL_RUN)
    return plan
  }

  /** Closing the panel, editing or a new request. */
  fun cancel() {
    // An offer shown and left: offered, not chosen. A running interpretation reports itself on completion.
    if (job?.isActive != true) track?.unused()
    track = null
    job?.cancel()
    job = null
    generation = null
    offer = null
    operation++
  }

  companion object {
    fun outcome(result: InterpretationResult): Outcome = when (result) {
      is InterpretationResult.Direct -> Outcome.Offer(InterpretationResult.Plan(listOf(result.command)))
      is InterpretationResult.Plan -> Outcome.Offer(result)
      else -> Outcome.Keep
    }
  }
}
