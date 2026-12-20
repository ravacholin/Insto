package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Semantic review of a refusal that only came from the form of the words (docs/INTERPRETACION-HIBRIDA.md, «Rechazos»).
 *
 * The phone refuses «si podés, prendé la linterna» or «cuando puedas, apagá el wifi» because a condition word governs a
 * phone order: a constraint of the parser, not of the language. Before that refusal is final, Decisions reads the
 * request once with specialized questions ([DecisionQuestionSets.refusalReview]: the action or query named, whether it
 * waits for something that has not happened, whether it is asked explicitly now), under the same circuit, budget and
 * ledger as the classification, and
 * [ReconciliationPolicy] decides:
 *
 * - a real pending condition («si llueve, prendé la linterna»), a quote, a hypothesis, a low certainty or any technical
 *   failure keep the refusal exactly as it was;
 * - an explicit, unconditional request for now becomes the order the parser reads without the condition clause
 *   ([RequestSafetyPolicy.orderWithoutCondition]), as a plan the person confirms ([InterpretationResult.Plan.reviewed]),
 *   or the clarification of its missing datum; it never runs unasked;
 * - a question goes where questions go, with confirmation.
 *
 * Real constraints (prohibitions, retractions, forbidden deliveries, restrictions no capability represents) never reach
 * here ([RefusalNature.reviewable]).
 */
internal class SemanticRefusalReview(
  private val providers: InterpretationProviders,
  private val breaker: DecisionsCircuitBreaker,
) {
  suspend fun review(request: InterpretationRequest, refusal: RequestSafetyPolicy.Refusal): InterpretationResult {
    LocalCounters.add(LocalCounters.Key.HYBRID_REFUSAL_REVIEWED)
    val core = if (refusal.nature == RefusalNature.CONDITION) RequestSafetyPolicy.orderWithoutCondition(request.text) else null
    // The order without its condition, read again by the same grammar; its own refusal (a second condition, a
    // prohibition inside) is never reviewed twice.
    val route = core?.takeIf { RequestSafetyPolicy.refusal(it) == null }?.let { PhoneCommandParser { request.now }.parse(it) }
    val local = InterpretationCandidate(EvidenceKind.PARSER_INFERENCE, command = (route as? PhoneRoute.Local)?.command,
      refusal = refusal.nature, asks = route is PhoneRoute.Clarify, note = core)
    val attempt = breaker.acquire() ?: return keep(refusal, Resolution(ResolutionOutcome.UNRESOLVED, "Decisions suspendido"))
    val answers = try {
      // The request's own words only: no shared text, no draft, no context.
      providers.ask(DecisionQuestionSets.refusalReview, request.text, attempt)
    } catch (error: CancellationException) {
      throw error
    } catch (error: Exception) {
      // A technical failure, an invalid answer or a classifier that cannot ask never relaxes a refusal.
      return keep(refusal, Resolution(ResolutionOutcome.UNRESOLVED, "sin revisión: ${(error as? DecisionException)?.kind?.name ?: "ERROR"}"))
    }
    currentCoroutineContext().ensureActive()
    val semantic = ReconciliationPolicy.reviewed(answers, refusal.nature)
    val resolution = ReconciliationPolicy.reviewRefusal(local, semantic)
    if (resolution.outcome != ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED) return keep(refusal, resolution)
    ReconciliationLog.record(resolution, refusal.nature)
    LocalCounters.add(LocalCounters.Key.HYBRID_REFUSAL_CLEARED)
    LocalCounters.add(LocalCounters.Key.HYBRID_DISCREPANCY)
    return when {
      semantic.choice == ExternalChoices.GENERAL_QUERY -> InterpretationResult.External(Destination.CHATGPT, DeliveryMode.CONFIRM,
        DestinationBasis.DECISIONS, semantic.confidence, ExternalReason.CLASSIFIED)
      route is PhoneRoute.Local -> InterpretationResult.Plan(listOf(route.command), reviewed = true)
      route is PhoneRoute.Clarify -> InterpretationResult.Clarification(route.prompt, route.context, source = core)
      else -> refusal.asResult()
    }
  }

  private fun keep(refusal: RequestSafetyPolicy.Refusal, resolution: Resolution): InterpretationResult {
    ReconciliationLog.record(resolution, refusal.nature)
    if (resolution.discrepancy != null) LocalCounters.add(LocalCounters.Key.HYBRID_DISCREPANCY)
    if (resolution.outcome == ResolutionOutcome.CONFIRM_REFUSAL) LocalCounters.add(LocalCounters.Key.HYBRID_REFUSAL_CONFIRMED)
    return refusal.asResult()
  }
}
