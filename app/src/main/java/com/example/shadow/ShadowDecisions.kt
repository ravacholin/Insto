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
  /** Deletes every record and today's use; the settings stay. */
  fun clear()
}

/**
 * The shadow mode's entry point (docs/DECISIONS-MULTIDIMENSIONAL.md, «Modo sombra»). The coordinator offers each
 * classic classification here; nothing happens unless the app installed a [runner]. The offer returns at once: the
 * comparison waits for the request's own stage to finish, never runs if it was cancelled, and runs on its own scope.
 */
object ShadowDecisions {
  @Volatile internal var runner: ShadowRunner? = null

  /** Never throws and never suspends: the main path does not wait for anything here. */
  fun offer(request: InterpretationRequest, classic: SemanticDecision, config: AiModelConfig, stage: Job?) {
    if (Simulation.running) return
    val runner = runner ?: return
    runCatching { runner.offer(request, classic, config, stage) }
  }
}

/**
 * Runs the comparisons. [classify]: the multidimensional architecture, pinned, as the shadow asks it. Each
 * comparison runs inside [Simulation.run]: its own circuits and model memory, no counters, health observations,
 * learning or metrics of the panel. It only classifies: no extraction, verification or execution.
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
) {
  /** Skips by reason since the process started; for the report only. */
  val skipped = java.util.concurrent.ConcurrentHashMap<ShadowSkip, Int>()

  private val lock = Any()

  fun offer(request: InterpretationRequest, classic: SemanticDecision, config: AiModelConfig, stage: Job?) {
    val decide = { cancelled: Boolean -> decideAndLaunch(request, classic, config, cancelled) }
    // After the main path's own stage, so it is never delayed; a cancelled one is never compared.
    if (stage == null) decide(false)
    else stage.invokeOnCompletion { cause -> decide(cause is CancellationException) }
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
      val skip = ShadowGate.skip(settings, ledger.day(day), ShadowRequest(text,
        localOnly = config.profile == AiProfile.LOCAL_ONLY,
        multidimensional = config.decisionsArchitecture == DecisionsArchitecture.MULTIDIMENSIONAL,
        cancelled = cancelled, online = runCatching(online).getOrDefault(false), simulation = false,
        hasSourceContext = request.sourceContext != null || request.draft != null), now, roll())
      if (skip != null) { skipped.merge(skip, 1, Int::plus); return }
      // Counted before the call, so two concurrent offers cannot both pass the daily limit.
      ledger.saveDay(ledger.day(day).let { it.copy(runs = it.runs + 1) })
      scope.launch { compare(text, classic, settings, day, now) }
    }
  }

  private suspend fun compare(text: String, classic: SemanticDecision, settings: ShadowSettings, day: String, started: Long) {
    val (result, trace) = Simulation.run { AiCallTrace.traced { classify(text) } }
    val answer = result.getOrNull()
    val multi = answer?.decision?.let { ShadowSide(it.choice, it.probability, it.confidence, it.unconditional) }
    val classicSide = ShadowSide(classic.choice, classic.probability, classic.confidence, classic.unconditional)
    var record = ShadowRecord(newId(), started, answer?.model ?: "—", classicSide, multi, clock() - started,
      trace.tokens, answer?.notes?.size ?: 0,
      error = result.exceptionOrNull()?.let { (it as? com.example.phone.DecisionException)?.kind?.name ?: "ERROR" })
    if (record.discrepancy && settings.keepText) record = record.copy(text = text)
    synchronized(lock) {
      ledger.saveDay(ledger.day(day).let { it.copy(tokens = it.tokens + trace.tokens) })
      ledger.add(record)
    }
  }
}
