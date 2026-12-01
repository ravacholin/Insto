package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
  private var track: SpeculationTrack? = null

  /** True while the interpretation behind the shown card has not answered. */
  val checking: Boolean get() = job?.isActive == true

  /**
   * Starts [interpret] for the card of [generation]. [deliver] runs once, only if the interpretation ends first and
   * [isCurrent] still holds for that generation.
   */
  fun start(
    generation: Long,
    interpret: suspend () -> InterpretationResult,
    isCurrent: (Long) -> Boolean,
    deliver: (Outcome) -> Unit,
  ) {
    cancel()
    LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_SHOWN)
    val op = ++operation
    this.generation = generation
    val measured = SpeculationTrack(SpeculativeOp.EARLY_INTERPRETATION, gate).also { track = it }
    // Lazy: the operation and the job are known before the body can run, even on an immediate dispatcher.
    val launched = scope.launch(start = CoroutineStart.LAZY) {
      measured.call()
      val result = try {
        interpret()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      measured.finished()
      // Cancelled, replaced by another card or another request: a late answer changes nothing.
      if (op != operation || this@EarlyInstinctChoice.generation != generation || !isCurrent(generation)) {
        measured.discarded()
        return@launch
      }
      job = null
      track = null
      val outcome = result?.let(::outcome) ?: Outcome.Keep
      when {
        outcome is Outcome.Offer -> measured.used()
        result == null -> measured.failed(quota = false)
        result is InterpretationResult.Failure -> measured.failed(quota = result.kind == GeminiFailureKind.QUOTA)
        else -> measured.unused()
      }
      if (outcome is Outcome.Offer) {
        offer = op to outcome.plan
        LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_REPLACED)
      }
      deliver(outcome)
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
   * for the card ends here, so neither a button nor a late answer can be accepted after it.
   */
  fun takeOffer(generation: Long): InterpretationResult.Plan? {
    val (op, plan) = offer ?: return null
    if (op != operation || this.generation != generation) return null
    cancel()
    LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_LOCAL_RUN)
    return plan
  }

  /** Closing the panel, editing or a new request. */
  fun cancel() {
    // An interpretation still running is thrown away: Gemini may have counted the call already.
    if (job?.isActive == true) track?.discarded()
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
