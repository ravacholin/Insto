package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/**
 * Semantic reconsideration (docs/INTERPRETACION-HIBRIDA.md, «Reconsideración»): when Decisions classified a phone
 * action without enough certainty to act, but with affirmative safety (the doubt is *which* action, not *whether*), the
 * request is read again with a different, specialized question set (`reconsider-1`): only the categories it doubted
 * between, the parser's own reading and, when the words refer to something not said, the recent verified actions.
 *
 * - It is semantic recovery, not a technical fallback: it never runs after a failure, a safety refusal or a negative
 *   «unconditional», and it never asks another provider to get around a refusal.
 * - What it answers re-enters the same thresholds, verification, extraction, guard and confirmations.
 * - It never repeats a query: the candidates, the evidence and the questions differ from the classification.
 * - At most [RecoveryBudget.limit] reconsiderations per request (one by default).
 */
internal class SemanticRecoveryCoordinator(
  private val router: HybridPhoneRouter,
  private val providers: InterpretationProviders,
  private val breaker: DecisionsCircuitBreaker,
  private val context: OperationalContext?,
) {
  enum class Cause { LOW_CONFIDENCE, CLOSE_ALTERNATIVES }

  /** Why [decision] would be reconsidered, or null when it must not be. */
  fun cause(decision: SemanticDecision): Cause? {
    if (decision.choice in ExternalChoices.ids || !router.policy.hasAffirmativeSafety(decision)) return null
    if (phoneCandidates(decision).size < 2) return null
    return if (decision.runnerUp >= .2) Cause.CLOSE_ALTERNATIVES else Cause.LOW_CONFIDENCE
  }

  private fun phoneCandidates(decision: SemanticDecision): List<String> =
    (listOf(decision.choice) + decision.candidates().filter { it.value >= .03 }.keys)
      .filter { it !in ExternalChoices.ids && it in CapabilityCatalog.choices && it != "workflow" }.distinct().take(5)

  /** A reconsidered decision, or null to keep the first one exactly as it was. */
  suspend fun reconsider(request: InterpretationRequest, decision: SemanticDecision, local: PhoneRoute): SemanticDecision? {
    val cause = cause(decision) ?: return null
    val budget = currentCoroutineContext()[RecoveryBudget] ?: return null
    if (!budget.take()) return null
    val attempt = breaker.acquire() ?: return null
    LocalCounters.add(LocalCounters.Key.HYBRID_RECONSIDERED)
    val candidates = phoneCandidates(decision)
    val input = JSONObject().put("pedido", request.text).put("evidencia", JSONObject().apply {
      put("motivo", if (cause == Cause.CLOSE_ALTERNATIVES) "alternativas cercanas" else "baja certeza")
      put("lectura_del_telefono", when (local) {
        is PhoneRoute.Clarify -> "acción reconocida sin datos completos: ${local.context.removePrefix("intent:")}"
        is PhoneRoute.Unsupported -> "no la puede ejecutar así"
        else -> "sin lectura"
      })
      context?.evidenceFor(request.text)?.let { put("contexto", it) }
    }).toString()
    val answers = try {
      providers.ask(DecisionQuestionSets.reconsider(candidates), input, attempt)
    } catch (error: CancellationException) {
      throw error
    } catch (_: Exception) {
      return null
    }
    currentCoroutineContext().ensureActive()
    val choice = answers.choice("intent").takeIf { it != DecisionQuestionSets.NONE } ?: return null
    val p = answers.probability("intent")
    val explicit = answers.yes("explicit_now")
    val reconsidered = SemanticDecision(choice, p, p, explicit, maxOf(explicit, 1 - explicit), answers.runnerUp("intent"),
      model = answers.model)
    val improved = router.policy.action(reconsidered, simpleTurn = false, request.text) != DecisionAction.RETAIN
    ReconciliationLog.record(Resolution(if (improved) ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED else ResolutionOutcome.UNRESOLVED,
      "reconsideración (${cause.name.lowercase()})", Discrepancy(DiscrepancyKind.INTENT_MISMATCH,
        InterpretationCandidate(EvidenceKind.SEMANTIC, choice = decision.choice, confidence = minOf(decision.probability, decision.confidence)),
        InterpretationCandidate(EvidenceKind.SEMANTIC, choice = choice, confidence = p))), null)
    if (!improved) return null
    LocalCounters.add(LocalCounters.Key.HYBRID_RECONSIDERATION_IMPROVED)
    return reconsidered
  }
}

/**
 * How many semantic reconsiderations one request may still make ([SemanticRecoveryCoordinator]); travels in the
 * request's context so no path can loop. The Inteligente profile allows more.
 */
class RecoveryBudget(val limit: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<RecoveryBudget>
  private val used = java.util.concurrent.atomic.AtomicInteger()
  fun take(): Boolean = used.incrementAndGet() <= limit
  val spent: Int get() = minOf(used.get(), limit)
}
