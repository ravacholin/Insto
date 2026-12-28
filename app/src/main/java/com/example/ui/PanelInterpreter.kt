package com.example.ui

import android.app.Application
import com.example.data.LearnedPhraseStore
import com.example.phone.AiOutcomeTracker
import com.example.phone.AiStage
import com.example.phone.AndroidShortcutEngine
import com.example.phone.GeminiCoordinator
import com.example.phone.GeminiDiagnostics
import com.example.phone.GeminiSettings
import com.example.phone.GroqIntentVerifier
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.InterpretationTimings
import com.example.phone.LocalCounters
import com.example.phone.MissedRequests
import com.example.phone.OperationalContext
import com.example.phone.PhrasePatterns
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.ShortcutAccess
import com.example.phone.ShortcutResolver
import com.example.phone.StructuredCommandExtractor
import com.example.speech.GroqKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Connects Gemini Decisions to the phone's catalog and tracks interpretation through review and execution. */
internal class PanelInterpreter(
  app: Application,
  private val hybrid: HybridPhoneRouter,
  extractor: StructuredCommandExtractor,
  fallback: StructuredCommandExtractor?,
  private val learned: LearnedPhraseStore,
  context: OperationalContext,
  parser: PhoneCommandParser,
  private val shortcuts: AndroidShortcutEngine,
  private val online: () -> Boolean,
  private val clock: () -> Long,
  private val origin: () -> MissedRequests.Origin,
  private val keepOutcome: (AiOutcomeTracker.Resolved) -> Unit,
  io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
  /** What the interpretation decided and whether a model was asked, for [PanelRequestMetrics]. */
  private val decided: (InterpretationResult, Boolean) -> Unit = { _, _ -> },
) {
  private val destinations = com.example.data.AssistantRoutingSettings(app).destinationPreferences
  private val shortcutDecisions = GeminiSettings(app).decisionsClient()
  private val verifier = GroqIntentVerifier({ GroqKeyStore(app).readValue() })
  private val coordinator = GeminiCoordinator(hybrid, extractor, verifier = verifier, fallback = fallback ?: verifier,
    lookupLearnedPhrase = { learned.lookup(it) }, lookupLearnedPattern = learned::lookupPattern,
    operationalContext = context, parseWithShortcuts = parser::parse, resolveShortcutWithDecisions = ::resolveShortcut,
    online = online, onTerminal = { result, duration -> GeminiDiagnostics.routerResult(result, duration) },
    lookupDestination = { request -> destinations.lookup(request.text) },
    lookupCorrection = { request -> com.example.data.RoutingLearningCoordinator.correctionFor(request, learned, destinations) },
    // Gemini off or without a key while classification is remote in this profile and Groq has its key: GPT-OSS 20B
    // interprets directly (docs/MODELOS-IA.md, «Independencia entre proveedores»). A classification set to the
    // phone's rules by hand is a choice, not an outage: then nothing changes.
    // Installed apps as real candidates for an approximate name (docs/INTERPRETACION-HIBRIDA.md, «Entidades»): only
    // their labels are sent; the package stays on the phone. From the catalog the executor uses too
    // (com.example.phone.AppCatalog): an app the phone already knows opens without waiting for the network.
    entityCandidates = {
      com.example.phone.AppCatalog.of(app).await(io).map { com.example.phone.SemanticEntityResolver.Candidate(it.packageName, it.label) }
    },
    readers = listOfNotNull(extractor as? com.example.phone.RequestReader, verifier),
    modelFirst = { com.example.ai.AiModelCenter.config().modelFirst }, onFellBack = { fellBack = true },
    directAlternative = {
      !GeminiSettings(app).isEnabled() &&
        com.example.ai.AiModelCenter.plan(com.example.ai.AiFunction.CLASSIFICATION).remote &&
        runCatching { GroqKeyStore(app).readValue() }.getOrNull() != null
    })
  /** The setting, whatever can answer now: with it on, what a grammar reads in part is said to be a part. */
  val prefersModel: Boolean get() = com.example.ai.AiModelCenter.config().modelFirst
  /** Whether what the phone does not read whole goes to a model now: the coordinator's own decision. */
  fun modelFirstNow(text: String? = null): Boolean = coordinator.modelFirstNow(text?.let { InterpretationRequest(it) })
  /** The last request had to be read by the grammar because no model answered. */
  @Volatile var fellBack = false
    private set
  private val outcomes = AiOutcomeTracker()
  private var patternExample: Pair<InterpretationRequest, PhoneCommand>? = null
  var preview: InterpretationRequest? = null
  var learnedConfirmation = false

  fun clearLearning() {
    preview = null
    patternExample = null
  }

  fun abandoned() = outcomes.abandon()

  fun executed(command: PhoneCommand, result: PhoneActionResult): AiOutcomeTracker.Resolved? =
    outcomes.executed(command, result)?.also(keepOutcome)

  fun recordPattern(command: PhoneCommand, result: PhoneActionResult, inWorkflow: Boolean) {
    val (request, proposed) = patternExample ?: return
    if (proposed != command || result.confirmation != null) return
    patternExample = null
    if (!inWorkflow) learned.savePatternExample(request, command, result)
  }

  /**
   * 1.86.0: the exact correction the person saved for [text], if any ([GeminiCoordinator.correctionFor]); local only.
   * Passed back to [forSession] for the same words, so the turn looks it up once.
   */
  suspend fun correctionFor(text: String): com.example.phone.ResolvedCorrection =
    coordinator.correctionFor(InterpretationRequest(text))

  /**
   * Whether a refusal of the wording waits for Decisions' review in the interpretation instead of ending the turn
   * here (docs/INTERPRETACION-HIBRIDA.md, «Rechazos»): the same rule the coordinator applies.
   */
  fun reviewsRefusal(refusal: com.example.phone.RequestSafetyPolicy.Refusal, text: String): Boolean =
    coordinator.reviewsRefusal(refusal, InterpretationRequest(text))

  suspend fun interpret(request: InterpretationRequest, local: PhoneRoute, ref: String? = null, stage: (String) -> Unit = {}): InterpretationResult {
    val timings = currentCoroutineContext()[InterpretationTimings] ?: InterpretationTimings()
    val began = clock()
    fellBack = false
    // One ledger per request: which AI calls it made and what became of each (com.example.ai.AiCallLedger).
    val result = com.example.ai.AiCallLedger.request(id = ref) {
      withContext(timings) { coordinator.interpret(request, local, stage) }
    }
    val latency = clock() - began
    val aiStage = AiStage.of(timings.snapshot().keys)
    LocalCounters.add(LocalCounters.Key.REQUESTS_INTERPRETED)
    if (aiStage != null) LocalCounters.add(LocalCounters.Key.REQUESTS_NEEDED_AI)
    outcomes.interpreted(request, result, aiStage, latency, origin())
    decided(result, aiStage != null)
    return result
  }

  sealed interface Reading {
    data class Decision(val request: InterpretationRequest, val result: InterpretationResult) : Reading
    data object Interrupted : Reading
    data object Stale : Reading
  }

  suspend fun forSession(session: FloatingSessionController, state: MutableStateFlow<FloatingAssistantState>,
    text: String, local: PhoneRoute, draft: com.example.phone.DraftPlan?,
    resolved: com.example.phone.ResolvedCorrection? = null): Reading {
    val id = session.generation
    session.lifecycle.transition(id, com.example.session.SessionState.INTERPRETING)
    session.deciding = true
    state.value = state.value.copy(mode = FloatingMode.SENDING, deciding = true, error = null)
    // A lookup made without a draft or shared text answers only a request that still has neither.
    val sourceContext = state.value.sourceContext
    val request = InterpretationRequest(text, draft, sourceContext = sourceContext,
      resolvedCorrection = resolved?.takeIf { draft == null && sourceContext == null })
    return try {
      val result = interpret(request, local, com.example.phone.CapabilityHealthRuntime.current()?.localRef(id)) { stage ->
        if (session.lifecycle.isCurrent(id) && !session.paused) state.value = state.value.copy(status = stage)
      }
      if (session.lifecycle.isCurrent(id) && currentCoroutineContext().isActive && !session.paused)
        Reading.Decision(request, result) else Reading.Stale
    } catch (_: CancellationException) {
      if (session.lifecycle.isCurrent(id) && !session.paused) Reading.Interrupted else Reading.Stale
    } finally {
      if (session.lifecycle.isCurrent(id)) {
        session.deciding = false
        state.value = state.value.copy(deciding = false)
      }
    }
  }

  /** Records use while leaving execution and confirmation to the caller. */
  fun prepareLearning(request: InterpretationRequest, local: PhoneRoute, result: InterpretationResult): InterpretationRequest? {
    val direct = (result as? InterpretationResult.Direct)
    val inferred = direct?.takeIf { !it.learned && !it.contextual && local !is PhoneRoute.Local }
    // A plan Decisions reviewed against the parser's refusal is confirmed, never learned as a phrase.
    val proposed = (result as? InterpretationResult.Plan)?.takeUnless { it.reviewed }?.commands?.singleOrNull() ?: inferred?.command
    if (direct?.learned == true) {
      direct.pattern?.let(learned::savePatternUse) ?: learned.saveUse(request, direct.command)
    }
    patternExample = inferred?.takeIf { PhrasePatterns.actionFor(it.command) != null }?.let { request to it.command }
    return request.takeIf { proposed != null && LearnedPhraseStore.allows(proposed) && LearnedPhraseStore.key(it) != null }
  }

  private suspend fun resolveShortcut(text: String): PhoneRoute? {
    val target = ShortcutResolver.explicitTarget(text) ?: return null
    val catalog = shortcuts.state.value
    when (catalog.access) {
      ShortcutAccess.DENIED, ShortcutAccess.LOCKED, ShortcutAccess.ERROR ->
        return PhoneRoute.Unsupported("Los accesos directos no están disponibles. Revisá el diagnóstico en Configuración → Accesos directos.")
      ShortcutAccess.CHECKING -> return null
      ShortcutAccess.GRANTED -> if (!hybrid.isEnabled()) return null
    }
    val candidates = withContext(Dispatchers.Default) { ShortcutResolver.candidates(target, catalog.entries) }
    val input = ShortcutResolver.providerInput(text, candidates) ?: return null
    return try {
      shortcutDecisions.chooseShortcut(input, candidates)?.let { selected ->
        shortcuts.state.value.entries.singleOrNull { it.key == selected.key && it.usable && it.revision == selected.revision }
          ?.let { PhoneRoute.Local(it.command()) }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }
}
