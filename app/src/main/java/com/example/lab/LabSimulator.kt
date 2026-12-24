package com.example.lab

import com.example.phone.CompoundChainPolicy
import com.example.phone.DecisionClassifier
import com.example.phone.DecisionsCircuitBreaker
import com.example.phone.GeminiCoordinator
import com.example.phone.HybridPhoneRouter
import com.example.phone.IntentVerifier
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.OutcomeSettling
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneCommandParser
import com.example.phone.PlatformAction
import com.example.phone.SemanticDecision
import com.example.phone.StructuredCommandExtractor
import com.example.phone.VerificationResult
import com.example.phone.WorkflowRunner
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CancellationException

/**
 * Insto Lab's replay (1.59.0): a phrase goes through the real interpretation (the local parser, [HybridPhoneRouter],
 * [GeminiCoordinator] with its [com.example.phone.SemanticCommandGuard], the confirmation rule and the verification
 * policy of each command) and **stops there**. Isolation is architectural: this class receives only the providers'
 * `fun interface`s and a clock. It has no Context, no executor, no accessibility, Spotify, Omniremote, Instinct,
 * learned phrases, habits or memories: the coordinator is built without `lookupLearnedPhrase`, without operational
 * context and without shortcuts, so nothing the person taught is read or written. LabIsolationTest scans the package.
 *
 * [Providers.OFFLINE] (the default) never reaches a model: a request that would need one ends as [LabDecision.FAILURE]
 * with «sin IA». Real providers are passed in only after the person authorized them by name.
 */
class LabSimulator(
  private val providers: Providers = Providers.OFFLINE,
  private val now: () -> Calendar = { Calendar.getInstance() },
) {
  /** The model side of the replay. [label] names who answers, as the person authorized it. */
  class Providers(
    val label: String,
    val online: Boolean,
    val classifier: DecisionClassifier,
    val extractor: StructuredCommandExtractor,
    val verifier: IntentVerifier? = null,
    val fallback: StructuredCommandExtractor? = null,
    /** Who answers the single call of «IA primero»; empty replays the classic path, as every stored case was recorded. */
    val readers: List<com.example.phone.RequestReader> = emptyList(),
  ) {
    companion object {
      val OFFLINE = Providers("determinista, sin IA", false,
        DecisionClassifier { throw NoProvider() }, StructuredCommandExtractor { throw NoProvider() })

      /** Scripted answers (a case's [LabProviderScript]): deterministic, no network. */
      fun scripted(script: LabProviderScript, fallbackExtraction: List<PhoneCommand>?) = Providers(
        "determinista, respuestas simuladas", script.choice != null,
        DecisionClassifier { SemanticDecision(script.choice ?: "unsupported", script.score, script.score, .99, .99) },
        StructuredCommandExtractor { script.extraction ?: fallbackExtraction ?: throw NoProvider() },
        IntentVerifier { _, _ -> if (script.verified) VerificationResult.Confirmed else VerificationResult.Denied })
    }
  }

  /** Thrown by [Providers.OFFLINE]: the replay needed a model it was not allowed to use. */
  class NoProvider : RuntimeException("sin IA autorizada")

  /** What a replay decided, plus what would have happened next: never executed. */
  data class Simulation(
    val outcome: LabOutcome,
    val stages: List<String>,
    val latencyMillis: Long,
    /** Per command: the verification and retry policy of Fase 1 ([OutcomeSettling.policy]). */
    val policies: List<OutcomeSettling.Policy>,
    /** A plan of several steps, as the workflow would prepare it; null for one step. */
    val planSteps: Int?,
    val message: String?,
    val error: String? = null,
    /** What stays pending when a datum is missing. */
    val draft: com.example.phone.DraftPlan? = null,
    /** Why no reading was possible, by its health code. */
    val failure: String? = null,
  )

  /** [draft]: the active draft [text] answers. */
  suspend fun simulate(text: String, draft: com.example.phone.DraftPlan? = null): Simulation {
    val stages = ArrayList<String>()
    val began = System.nanoTime()
    val parser = PhoneCommandParser(now)
    val router = HybridPhoneRouter({ providers.online }, providers.classifier)
    // No learned phrases, patterns, operational context or shortcuts: the replay reads nothing the person taught.
    val coordinator = GeminiCoordinator(router, providers.extractor, verifier = providers.verifier, fallback = providers.fallback,
      breaker = DecisionsCircuitBreaker(), extractionHealth = DecisionsCircuitBreaker(),
      readers = providers.readers, modelFirst = { providers.readers.isNotEmpty() })
    val result = try {
      val local = parser.parse(text)
      stages += "local: " + local::class.simpleName.orEmpty()
      (if (draft == null) LabPanelGrammars.read(text, now(), waits = providers.readers.isNotEmpty()) else null)
        ?: coordinator.interpret(InterpretationRequest(text, draft, now = now()), local) { stages += it }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: NoProvider) {
      return Simulation(LabOutcome(LabDecision.FAILURE), stages + "sin IA autorizada", elapsed(began), emptyList(), null,
        "Necesita un proveedor de IA y la simulación determinista no usa ninguno.", error.message)
    } catch (error: Exception) {
      return Simulation(LabOutcome(LabDecision.FAILURE), stages, elapsed(began), emptyList(), null, null,
        error::class.simpleName + ": " + error.message.orEmpty().take(120))
    }
    val outcome = outcomeOf(result, now())
    val plan = outcome.commands.takeIf { it.size > 1 }?.let { commands ->
      // The workflow's own check: a plan it would refuse is a rejection.
      runCatching { WorkflowRunner().prepare(commands); commands.size }.getOrNull()
    }
    return Simulation(outcome, stages + "resultado: " + result::class.simpleName.orEmpty(), elapsed(began),
      outcome.commands.map(OutcomeSettling::policy), plan, messageOf(result),
      draft = (result as? InterpretationResult.Incomplete)?.draft, failure = (result as? InterpretationResult.Failure)?.healthCode()?.name)
  }

  private fun elapsed(began: Long) = (System.nanoTime() - began) / 1_000_000L

  companion object {
    /** `GeminiCorpusTest.now()`: 17 de noviembre de 2026, 12:00 UTC. */
    const val DEFAULT_NOW = 1_794_916_800_000L

    fun fixedClock(millis: Long?): () -> Calendar = {
      Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis ?: DEFAULT_NOW }
    }

    /** The semantic decision of an interpretation (never the card's text). */
    fun outcomeOf(result: InterpretationResult, now: Calendar): LabOutcome = when (result) {
      is InterpretationResult.Direct -> LabOutcome(decisionOf(listOf(result.command), now), listOf(result.command))
      is InterpretationResult.Plan -> LabOutcome(decisionOf(result.commands, now), result.commands)
      is InterpretationResult.External -> LabOutcome(when {
        result.mode == com.example.phone.DeliveryMode.CHOOSE -> LabDecision.DESTINATION
        result.destination == com.example.phone.Destination.CHATGPT -> LabDecision.CHATGPT
        else -> LabDecision.INSTINCT
      }, asks = result.needsConfirmation)
      is InterpretationResult.Rejected -> LabOutcome(LabDecision.REJECTED)
      is InterpretationResult.Clarification, is InterpretationResult.Incomplete -> LabOutcome(LabDecision.CLARIFICATION)
      is InterpretationResult.Failure -> LabOutcome(LabDecision.FAILURE)
    }

    private fun messageOf(result: InterpretationResult): String? = when (result) {
      is InterpretationResult.Rejected -> result.message
      is InterpretationResult.Clarification -> result.prompt
      is InterpretationResult.Incomplete -> result.prompt
      is InterpretationResult.Failure -> result.message
      else -> null
    }

    private val reads = setOf(PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST,
      PlatformAction.WEATHER_LOCATION, PlatformAction.BATTERY, PlatformAction.CALENDAR_QUERY, PlatformAction.CALENDAR_AGENDA,
      PlatformAction.ROUTINE_LIST, PlatformAction.NOTIFICATION_LIST, PlatformAction.CAPABILITY_HEALTH)

    /** A confirmation wherever the panel asks one: the chain's rule, plus a message, a call or a sensitive file change. */
    fun decisionOf(commands: List<PhoneCommand>, now: Calendar): LabDecision = when {
      commands.isEmpty() -> LabDecision.REJECTED
      commands.all { it is PhoneCommand.Route || it is PhoneCommand.Platform && it.action in reads } -> LabDecision.QUERY
      commands.any { CompoundChainPolicy.needsConfirmation(it, now) || needsUser(it) } -> LabDecision.CONFIRMATION
      else -> LabDecision.LOCAL
    }

    private fun needsUser(command: PhoneCommand): Boolean = command is PhoneCommand.Reminder ||
      command is PhoneCommand.Platform && command.action in setOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.CALL_DIRECT, PlatformAction.FILE_DELETE,
        PlatformAction.FILE_MOVE, PlatformAction.FILE_RENAME, PlatformAction.CALENDAR_DELETE, PlatformAction.CALENDAR_UPDATE)

    /** The commands as compared: their codec form, so the order of fields or a default never makes a difference. */
    fun normalized(outcome: LabOutcome): Pair<LabDecision, List<String>> =
      outcome.decision to outcome.commands.map { canonical(PhoneCommandCodec.encode(it)) }

    private fun canonical(value: Any?): String = when (value) {
      is org.json.JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
        org.json.JSONObject.quote(it) + ":" + canonical(value.opt(it))
      }
      is org.json.JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
      is String -> org.json.JSONObject.quote(value)
      null, org.json.JSONObject.NULL -> "null"
      else -> value.toString()
    }
  }
}

/** Comparing a case with a replay, and the status it leads to (pure). */
object LabComparison {
  /** How many consecutive matching replays before a reproduced case counts as fixed: once is not enough. */
  const val FIXED_AFTER = 2

  fun matches(expected: LabOutcome, got: LabOutcome): Boolean =
    LabSimulator.normalized(expected) == LabSimulator.normalized(got)

  /** What differs, in words, for the detail of a case. Empty when nothing does. */
  fun differences(expected: LabOutcome, got: LabOutcome): List<String> = buildList {
    if (expected.decision != got.decision) add("Decisión: esperada ${expected.decision.label}, obtenida ${got.decision.label}")
    val want = LabSimulator.normalized(expected).second
    val have = LabSimulator.normalized(got).second
    if (want != have) {
      if (want.size != have.size) add("Pasos: esperados ${want.size}, obtenidos ${have.size}")
      want.zip(have).forEachIndexed { i, (w, h) -> if (w != h) add("Paso ${i + 1}: esperado $w, obtenido $h") }
    }
  }

  /** Records [run] on [case] and moves its status. */
  fun record(case: LabCase, run: LabRun): LabCase {
    val runs = (case.runs + run).takeLast(LabCodec.MAX_RUNS)
    val status = when {
      case.expected == null || run.matched == null -> LabStatus.NO_EXPECTATION
      !run.matched -> if (case.status == LabStatus.FIXED || case.kind == LabKind.PROTECT && runs.dropLast(1).any { it.matched == true })
        LabStatus.REGRESSION else LabStatus.REPRODUCED
      runs.takeLast(FIXED_AFTER).let { last -> last.size >= FIXED_AFTER && last.all { it.matched == true } } -> LabStatus.FIXED
      else -> LabStatus.NOT_REPRODUCED
    }
    return case.copy(runs = runs, status = status)
  }

  /** A replay of [case] made into a run of [version]. */
  fun runOf(case: LabCase, simulation: LabSimulator.Simulation, version: String, at: Long, mode: String): LabRun =
    LabRun(at, version, simulation.outcome, case.expected?.let { matches(it, simulation.outcome) }, mode,
      simulation.stages.take(12), simulation.latencyMillis, simulation.error)
}

/** Replays a case and records the run (pure but for the counters). */
object LabReplay {
  /**
   * [providers]: the real ones, only after the person authorized them; null for the deterministic replay, which uses
   * the case's scripted answers or none at all.
   */
  suspend fun replay(case: LabCase, providers: LabSimulator.Providers?, version: String, now: Long): LabCase {
    val text = case.replayText ?: return case
    val chosen = providers ?: case.script?.let { LabSimulator.Providers.scripted(it, case.expected?.commands) } ?: LabSimulator.Providers.OFFLINE
    val simulation = LabSimulator(chosen, LabSimulator.fixedClock(case.simulatedNow)).simulate(text)
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LAB_SIMULATED)
    val next = LabComparison.record(case, LabComparison.runOf(case, simulation, version, now, chosen.label))
    if (next.status == LabStatus.REGRESSION && case.status != LabStatus.REGRESSION)
      com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LAB_REGRESSION)
    return next
  }
}
