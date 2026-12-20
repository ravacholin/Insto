package com.example.phone

/**
 * The deterministic checks every interpretation stage shares: whether a request mixes a phone action with a query,
 * may leave for ChatGPT or the Dot, can wait for the person's choice, or holds a condition. No provider, no state.
 */
internal object InterpretationRules {
  /**
   * «Bajá el volumen y revisá mis correos»: a phone step joined to an unequivocal query or task. Nothing runs
   * partially and nothing is delegated whole (docs/ENRUTAMIENTO-SEMANTICO.md).
   */
  private val mixedBreak = Regex("\\s*(?:[,;]\\s*(?:y\\s+)?(?:despu[eé]s\\s+|luego\\s+)?|\\s+y\\s+(?:despu[eé]s\\s+|luego\\s+)?|\\s+(?:despu[eé]s|luego)\\s+)",
    RegexOption.IGNORE_CASE)

  fun mixedRequest(request: InterpretationRequest): InterpretationResult? {
    if (request.draft != null) return null
    // The step splitter only cuts before verbs the phone knows; «bajá el volumen y revisá mis correos» also splits
    // before a ChatGPT or Dot request.
    val steps = request.steps.flatMap { step ->
      step.split(mixedBreak).map(String::trim).filter(String::isNotEmpty)
    }
    if (steps.size < 2) return null
    val parser = PhoneCommandParser { request.now }
    val phone = steps.any { step ->
      val route = parser.parse(step)
      (route is PhoneRoute.Local || route is PhoneRoute.Clarify) && !DestinationCues.futureTask(step) &&
        RequestSafetyPolicy.startsAction(PhoneCommandParser.normalize(step))
    }
    val external = steps.any { DestinationCues.recognized(it) != null || DestinationCues.explicit(it) != null }
    return if (phone && external) InterpretationResult.Rejected(GeminiCoordinator.MIXED_MESSAGE, RejectionReason.MIXED) else null
  }

  /**
   * Whether a request may leave for ChatGPT or the Dot: new, not a phone order (no step the local grammar reads as
   * one), no draft pending, not an indirect phone request («avisame en 10 minutos»).
   */
  fun canGoExternal(request: InterpretationRequest, local: PhoneRoute, steps: List<String>): Boolean {
    if (request.draft != null || local != PhoneRoute.Instinct || request.indirectPhoneRequest) return false
    if (steps.size == 1) return true
    val parser = PhoneCommandParser { request.now }
    return steps.none { val route = parser.parse(it); route is PhoneRoute.Local || route is PhoneRoute.Clarify }
  }

  /**
   * Deterministic evidence that a new turn is not a phone action: nothing the grammar reads, no phone order inside, and
   * a question, an indirect question or a watch over an external event. Only used to skip speculative extraction.
   */
  fun clearlyExternal(request: InterpretationRequest, local: PhoneRoute, isSingleNewTurn: Boolean): Boolean =
    isSingleNewTurn && request.sourceContext == null && local == PhoneRoute.Instinct &&
      !request.indirectPhoneRequest && !request.joinedActions &&
      (request.generalRequest || DestinationCues.indirectQuestion(request.text) ||
        DestinationCues.futureTask(request.text))

  fun canDeferToInstinct(request: InterpretationRequest, local: PhoneRoute): Boolean =
    request.draft == null && local == PhoneRoute.Instinct &&
      request.generalRequest && !request.joinedActions && request.steps.size == 1

  /**
   * Execution conditions (docs/ENRUTAMIENTO-SEMANTICO.md, «Intención y lenguaje»): a condition never decided the
   * destination, so a question or a task with one reached its reading. A phone action that reading proposes for a
   * request that makes it depend on something that has not happened («si fuera de noche, prendería la linterna») is
   * held here, whichever reading proposed it, and never runs now. A draft's answer is the draft's own business.
   */
  fun heldByCondition(request: InterpretationRequest, result: InterpretationResult): InterpretationResult {
    if (request.draft != null || result !is InterpretationResult.Direct && result !is InterpretationResult.Plan) return result
    // The condition was the reading Decisions reviewed and cleared; the plan is confirmed before it runs.
    if (result is InterpretationResult.Plan && result.reviewed) return result
    return RequestSafetyPolicy.executionCondition(request.text)?.asResult() ?: result
  }

  fun correctable(request: InterpretationRequest, local: PhoneRoute): Boolean =
    request.draft == null && request.sourceContext == null && local != PhoneRoute.Cancel
}
