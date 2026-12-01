package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The Instinct choice («Enviar texto / Enviar audio / Editar») shown as soon as the transcript is ready, while
 * Gemini still interprets the request in the background. This class only decides WHEN things are shown: the
 * interpretation it waits for is the usual [GeminiCoordinator.interpret], with its guard and confirmations, and
 * nothing reaches Instinct unless the person touches a button.
 *
 * - A button touched first cancels the interpretation ([chosen]).
 * - An interpretation that ends first yields an [Outcome]: [Outcome.Keep] for a query, a clarification, a rejection
 *   or a failure (the card stays, as when [GeminiCoordinator.fallsBackToInstinct] sends it there today), and
 *   [Outcome.Replace] for a phone action, always as a [InterpretationResult.Plan] to confirm: the person was already
 *   looking at the card, so nothing runs without a new confirmation.
 * - Closing the panel, editing or a new request cancel it ([cancel]); an answer for another generation is ignored.
 *
 * Callers use it from one thread (the main one), so a touch and a delivery never interleave.
 */
class EarlyInstinctChoice(private val scope: CoroutineScope) {
  sealed interface Outcome {
    /** Nothing for the phone: the card stays and only the «checking» line goes away. */
    data object Keep : Outcome
    /** A phone action that replaces the card. Always a plan, so it needs a confirmation. */
    data class Replace(val plan: InterpretationResult.Plan) : Outcome
  }

  private var job: Job? = null
  private var generation: Long? = null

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
    this.generation = generation
    var self: Job? = null
    self = scope.launch {
      val result = try {
        interpret()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      // Cancelled, replaced by another card or another request: a late answer changes nothing.
      if (job !== self || this@EarlyInstinctChoice.generation != generation || !isCurrent(generation)) return@launch
      job = null
      val outcome = result?.let(::outcome) ?: Outcome.Keep
      if (outcome is Outcome.Replace) LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_REPLACED)
      deliver(outcome)
    }
    job = self
  }

  /**
   * A button of the card was touched. The interpretation is no longer needed and is cancelled; [sent] counts it as
   * sent before Gemini answered (not for «Editar»). Returns whether it was still running.
   */
  fun chosen(sent: Boolean): Boolean {
    val running = checking
    cancel()
    if (running && sent) LocalCounters.add(LocalCounters.Key.EARLY_INSTINCT_SENT)
    return running
  }

  /** Closing the panel, editing or a new request. */
  fun cancel() {
    job?.cancel()
    job = null
    generation = null
  }

  companion object {
    fun outcome(result: InterpretationResult): Outcome = when (result) {
      is InterpretationResult.Direct -> Outcome.Replace(InterpretationResult.Plan(listOf(result.command)))
      is InterpretationResult.Plan -> Outcome.Replace(result)
      else -> Outcome.Keep
    }
  }
}
