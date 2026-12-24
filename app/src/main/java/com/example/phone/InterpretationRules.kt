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
    val steps = parts(request)
    if (steps.size < 2) return null
    val phone = hasPhoneOrder(request, steps)
    val external = steps.any { DestinationCues.recognized(it) != null || DestinationCues.explicit(it) != null }
    return if (phone && external) InterpretationResult.Rejected(GeminiCoordinator.MIXED_MESSAGE, RejectionReason.MIXED) else null
  }

  /**
   * The step splitter only cuts before verbs the phone knows; «bajá el volumen y revisá mis correos» also splits
   * before a ChatGPT or Dot request.
   */
  private fun parts(request: InterpretationRequest): List<String> = request.steps.flatMap { step ->
    step.split(mixedBreak).map(String::trim).filter(String::isNotEmpty)
  }

  private fun hasPhoneOrder(request: InterpretationRequest, steps: List<String>): Boolean {
    val parser = PhoneCommandParser { request.now }
    return steps.any { step ->
      val route = parser.parse(step)
      (route is PhoneRoute.Local || route is PhoneRoute.Clarify) && !DestinationCues.futureTask(step) &&
        RequestSafetyPolicy.startsAction(PhoneCommandParser.normalize(step))
    }
  }

  /**
   * A phone order joined to anything else, whether or not the phone recognizes the other part («Pausá la música y
   * averiguá a qué hora abre el banco»): what a model reads as one task is not delivered unasked.
   */
  fun joinsPhoneOrder(request: InterpretationRequest): Boolean = parts(request).let { it.size > 1 && hasPhoneOrder(request, it) }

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
