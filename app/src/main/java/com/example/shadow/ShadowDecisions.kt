package com.example.shadow

import com.example.ai.AiCallTrace
import com.example.ai.AiModelConfig
import com.example.ai.AiProfile
import com.example.ai.DecisionsArchitecture
import com.example.phone.InterpretationRequest
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Where the shadow mode keeps its settings, today's use and its records. */
interface ShadowLedger {
  fun settings(): ShadowSettings
  fun saveSettings(settings: ShadowSettings)
  fun day(day: String): ShadowDay
  fun saveDay(day: ShadowDay)
  fun records(): List<ShadowRecord>
  fun add(record: ShadowRecord)
  fun review(id: String, verdict: ShadowVerdict?)
  /** Deletes every record and today's use; the settings stay. Starts a new [generation]. */
  fun clear()

  /** Changes with every [clear]: a comparison started under an older generation records nothing. */
  fun generation(): Long

  /**
   * Ends a comparison in one step: the day's tokens become what the provider reported ([tokens]) instead of the
   * [reserved] estimate, and [record] is added. Only while [generation] is current (nothing reappears after a
   * [clear]); the day's use only while [day] is still the stored day (a comparison begun before midnight never
   * touches the next day's budget). False when nothing was recorded.
   */
  fun settle(generation: Long, day: String, reserved: Int, tokens: Int, record: ShadowRecord?): Boolean
}

/**
 * The shadow mode's entry point (docs/DECISIONS-MULTIDIMENSIONAL.md, «Modo sombra»). The coordinator offers each
 * classic classification here; nothing happens unless the app installed a [runner]. The offer returns at once: the
 * comparison waits for the request's own stage to finish, never runs if it was cancelled, and runs on its own scope.
 */
object ShadowDecisions {
  @Volatile internal var runner: ShadowRunner? = null

  /** Never throws, never suspends and never touches the disk: the main path does not wait for anything here. */
  fun offer(request: InterpretationRequest, classic: SemanticDecision, config: AiModelConfig, stage: Job?) {
    if (Simulation.running) return
    val runner = runner ?: return
    runCatching { runner.offer(request, classic, config, stage) }
  }

  /** Saves [settings]; turning the mode off cancels the comparisons in flight, which then record nothing. */
  fun save(ledger: ShadowLedger, settings: ShadowSettings) {
    ledger.saveSettings(settings)
    if (!settings.enabled) runner?.stop()
  }

  /** Deletes the records and today's use; a comparison in flight is cancelled and can never add its result back. */
  fun clear(ledger: ShadowLedger) {
    runner?.stop()
    ledger.clear()
  }
}

/**
 * Runs the comparisons. [classify]: the multidimensional architecture, pinned, as the shadow asks it. Each
 * comparison runs inside [Simulation.run]: its own circuits and model memory, no counters, health observations,
 * learning or metrics of the panel. It only classifies: no extraction, verification or execution.
 *
 * Bounds (docs/DECISIONS-MULTIDIMENSIONAL.md, «Modo sombra → Límites»): at most [maxConcurrent] comparisons at once
 * (another offer is skipped, never queued); each one reserves its estimated tokens before the call, so concurrent
 * comparisons cannot pass the daily budget together; the reservation is settled with what the provider reported, on
 * the day it began. Every decision and disk access happens on [scope], after the main stage ended.
 */
internal class ShadowRunner(
  private val ledger: ShadowLedger,
  private val scope: CoroutineScope,
  private val online: () -> Boolean,
  private val classify: suspend (String) -> com.example.phone.DecisionsAnswer,
  private val clock: () -> Long = System::currentTimeMillis,
  private val roll: () -> Int = { kotlin.random.Random.nextInt(100) },
  private val today: (Long) -> String = { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date(it)) },
  private val newId: () -> String = { java.util.UUID.randomUUID().toString().replace("-", "").take(16) },
  private val maxConcurrent: Int = 1,
  /**
   * Waits, before the shadow's own request, until no interactive request is in progress; false when one still is
   * after the wait ([com.example.ai.InteractivePriority.awaitIdle]): the comparison is then skipped, never sent.
   */
  private val yieldToInteractive: suspend () -> Boolean = { com.example.ai.InteractivePriority.awaitIdle() },
) {
  /** Skips by reason since the process started; for the report only. */
  val skipped = java.util.concurrent.ConcurrentHashMap<ShadowSkip, Int>()

  private val lock = Any()
  private val inFlight = HashSet<Job>()
  /** The tokens the last comparisons reported, newest last: the next reservation is their maximum. */
  private val observed = ArrayDeque<Int>()

  fun offer(request: InterpretationRequest, classic: SemanticDecision, config: AiModelConfig, stage: Job?) {
    // The decision reads and writes files: never on the caller's thread, which may be the panel's.
    val decide = { cancelled: Boolean -> scope.launch { decideAndLaunch(request, classic, config, cancelled) }; Unit }
    // After the main path's own stage, so it is never delayed; a cancelled one is never compared.
    if (stage == null) decide(false)
    else stage.invokeOnCompletion { cause -> decide(cause is CancellationException) }
  }

  /** Cancels every comparison in flight: they record nothing and keep their reservation (the call may have left). */
  fun stop() {
    val jobs = synchronized(lock) { inFlight.toList() }
    jobs.forEach { it.cancel() }
  }

  private fun decideAndLaunch(request: InterpretationRequest, classic: SemanticDecision, config: AiModelConfig, cancelled: Boolean) {
    val now = clock()
    val day = today(now)
    synchronized(lock) {
      var settings = ledger.settings()
      if (settings.expired(now)) {
        settings = settings.copy(enabled = false)
        ledger.saveSettings(settings)
      }
      val text = request.modelInput()
      val reserved = observed.maxOrNull() ?: DEFAULT_RESERVE
      val skip = if (settings.enabled && inFlight.size >= maxConcurrent) ShadowSkip.BUSY
        else ShadowGate.skip(settings, ledger.day(day), ShadowRequest(text,
          localOnly = config.profile == AiProfile.LOCAL_ONLY,
          multidimensional = config.decisionsArchitecture == DecisionsArchitecture.MULTIDIMENSIONAL,
          cancelled = cancelled, online = runCatching(online).getOrDefault(false), simulation = false,
          hasSourceContext = request.sourceContext != null || request.draft != null), now, roll(), reserved)
      if (skip != null) { skipped.merge(skip, 1, Int::plus); return }
      // Counted and reserved before the call, so concurrent offers can pass neither the daily limit nor the tokens.
      ledger.saveDay(ledger.day(day).let { it.copy(runs = it.runs + 1, tokens = it.tokens + reserved) })
      val generation = ledger.generation()
      val classicSide = ShadowSide(classic.choice, classic.probability, classic.confidence, classic.unconditional,
        model = classic.model ?: config.decisionsModel(), architecture = DecisionsArchitecture.CLASSIC.name)
      val began = java.util.concurrent.atomic.AtomicBoolean(false)
      val job = scope.launch(start = CoroutineStart.LAZY) {
        began.set(true)
        compare(text, classicSide, settings, day, now, generation, reserved)
      }
      inFlight += job
      job.invokeOnCompletion {
        synchronized(lock) { inFlight -= job }
        // Cancelled before it began: nothing was sent, the reservation goes back.
        if (!began.get()) ledger.settle(generation, day, reserved, 0, null)
      }
      job.start()
    }
  }

  private suspend fun compare(text: String, classic: ShadowSide, settings: ShadowSettings, day: String, started: Long,
    generation: Long, reserved: Int) {
    var called = false
    try {
      // Interactive requests first: the shadow's own request waits until none is in progress, and is skipped when the
      // wait runs out with one still going (it never runs next to it).
      val idle = yieldToInteractive()
      // Turned off or cleared while waiting, or still busy: nothing is sent, and the reservation goes back.
      if (!idle || !ledger.settings().enabled || ledger.generation() != generation) {
        if (!idle) skipped.merge(ShadowSkip.INTERACTIVE, 1, Int::plus)
        ledger.settle(generation, day, reserved, 0, null)
        return
      }
      called = true
      // Each HTTP request is admitted again right before it leaves: an interactive request that began after the wait
      // above still goes first (com.example.ai.InteractivePriority.admitBackground).
      val (result, trace) = Simulation.run { AiCallTrace.traced { com.example.ai.InteractivePriority.background { classify(text) } } }
      kotlinx.coroutines.currentCoroutineContext().ensureActive()
      if (result.exceptionOrNull() is com.example.ai.InteractivePriority.Busy) {
        // Not sent: it says nothing about the phrase. Only what a request already spent stays counted.
        skipped.merge(ShadowSkip.INTERACTIVE, 1, Int::plus)
        ledger.settle(generation, day, reserved, trace.tokens, null)
        return
      }
      val answer = result.getOrNull()
      val multi = answer?.decision?.let {
        ShadowSide(it.choice, it.probability, it.confidence, it.unconditional, model = answer.model,
          architecture = answer.architecture.name)
      }
      var record = ShadowRecord(newId(), started, answer?.model ?: "—", classic, multi, clock() - started,
        trace.tokens, answer?.notes?.size ?: 0,
        error = result.exceptionOrNull()?.let { (it as? com.example.phone.DecisionException)?.kind?.name ?: "ERROR" })
      if (record.discrepancy && settings.keepText) record = record.copy(text = text)
      synchronized(lock) {
        observed.addLast(trace.tokens)
        while (observed.size > OBSERVED) observed.removeFirst()
      }
      // A late result after turning the mode off is not recorded; its tokens are still accounted for.
      ledger.settle(generation, day, reserved, trace.tokens, record.takeIf { ledger.settings().enabled })
    } catch (cancelled: CancellationException) {
      // Before the call nothing was spent; after it, the reservation stays: the request may have left the phone.
      if (!called) ledger.settle(generation, day, reserved, 0, null)
      throw cancelled
    }
  }

  companion object {
    /** Before any comparison reported its cost: about a third of the smallest daily budget. */
    const val DEFAULT_RESERVE = 1_500
    private const val OBSERVED = 5
  }
}

/** The model the configuration asks first for classification: what the classic side used if it does not say. */
private fun AiModelConfig.decisionsModel(): String =
  runCatching { com.example.ai.AiModelPlanner.plan(com.example.ai.AiFunction.CLASSIFICATION, this).primary?.id }
    .getOrNull() ?: com.example.phone.DecisionsModels.PRIMARY
