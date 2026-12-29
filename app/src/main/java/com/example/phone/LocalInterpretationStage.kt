package com.example.phone

import com.example.phone.InterpretationRules.canDeferToInstinct
import com.example.phone.InterpretationRules.canGoExternal
import com.example.phone.InterpretationRules.mixedRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The phone's own reading of a request, before any provider (docs/APRENDIZAJE.md, «Precedencia»): safety refusals,
 * mixed requests, local plans and shortcuts, the local grammar, explicit addresses, ACTIVE rules, learned phrases and
 * structures, the operational context and the destinations the person taught. Calls no remote service.
 */
internal class LocalInterpretationStage(
  private val router: HybridPhoneRouter,
  private val operationalContext: OperationalContext?,
  private val parseWithShortcuts: (suspend (String) -> PhoneRoute)?,
  private val lookupLearnedPhrase: suspend (InterpretationRequest) -> PhoneCommand?,
  private val lookupLearnedPattern: suspend (InterpretationRequest) -> PhrasePatterns.Match?,
  private val lookupDestination: suspend (InterpretationRequest) -> Destination?,
  /**
   * Whether a refusal that only reads the wording ([RefusalNature.reviewable]) waits for Decisions' review instead of
   * ending here ([SemanticRefusalReview]). False offline, without Decisions, or for a draft.
   */
  private val reviewsRefusal: (RequestSafetyPolicy.Refusal, InterpretationRequest) -> Boolean = { _, _ -> false },
) {
  /** What the provider stage needs from this reading when it did not answer by itself. */
  class Reading(
    val result: InterpretationResult?,
    val steps: List<String>,
    val directSequence: Boolean,
    val isSingleNewTurn: Boolean,
    /** A refusal of the wording that Decisions reviews before it is final; [result] is then null. */
    val provisionalRefusal: RequestSafetyPolicy.Refusal? = null,
  )

  /** [reviews] false: this reading is the last one (no provider answered), so a refusal of the wording ends it. */
  suspend fun read(request: InterpretationRequest, local: PhoneRoute, reviews: Boolean = true): Reading {
    val steps = request.steps
      .let { if (operationalContext != null) OperationalContext.withoutDiscourseLead(it) else it }
    val isSingleNewTurn = request.draft == null && steps.size == 1
    RequestSafetyPolicy.refusal(request.text)?.let { refusal ->
      if (reviews && request.draft == null && reviewsRefusal(refusal, request))
        return Reading(null, steps, directSequence = false, isSingleNewTurn, provisionalRefusal = refusal)
      return Reading(refusal.asResult(), steps, directSequence = false, isSingleNewTurn)
    }
    answer(request, local, steps)?.let { return Reading(it, steps, directSequence = false, isSingleNewTurn) }
    val directSequence = request.draft == null && steps.size in 2..10 && !explicitQuestion(request) &&
      steps.all { step -> directStep(request, step) }
    return Reading(null, steps, directSequence, isSingleNewTurn)
  }

  /**
   * «IA primero»: only what the phone may end by itself. A complete order or sequence ([CompleteReading]), what the
   * person taught, the operational context, an unequivocal external request and the one question a model would only
   * repeat ([PeriodQuestion]). Null: a model reads it.
   */
  suspend fun complete(request: InterpretationRequest, local: PhoneRoute): InterpretationResult? {
    if (request.draft != null) return null
    val steps = request.steps.let { if (operationalContext != null) OperationalContext.withoutDiscourseLead(it) else it }
    val single = steps.size == 1
    if (request.sourceContext == null) when {
      single && local is PhoneRoute.Local -> if (CompleteReading.of(request.text, local.command, request.now)) {
        val command = operationalContext?.enrich(local.command) ?: local.command
        return InterpretationResult.Direct(command, contextual = command != local.command)
      }
      !single && !explicitQuestion(request) && CompleteReading.chain(request.text, request.now) -> {
        val plan = ConversationSession { request.now }.accept(request.text, allowSemantic = false) as? ConversationResult.Plan
        if (plan != null && plan.commands.size == steps.size && plan.commands.none { it is PhoneCommand.OpenApp }) return InterpretationResult.Plan(plan.commands)
      }
    }
    // The catalogue of shortcuts lives on the phone: an explicit one is asked and resolved there.
    if (single && local is PhoneRoute.Clarify && local.context.startsWith(ShortcutResolver.CONTEXT))
      return InterpretationResult.Clarification(local.prompt, local.context)
    // 1.106.0: only «¿de la mañana o de la tarde?» is missing: asked here, and the answer completes it on the phone.
    if (single && request.sourceContext == null && local is PhoneRoute.Clarify && PeriodQuestion.only(request.text, request.now))
      return clarification(request, local)
    if (InterpretationRules.mixedRequest(request) != null || RequestSafetyPolicy.refusal(request.text) != null) return null
    if (single && local == PhoneRoute.Instinct) recognizedOutside(request, local)?.let { return it }
    if (single && (local == PhoneRoute.Instinct || local is PhoneRoute.Unsupported && local.recoverable))
      LocalRules.propose(request)?.let { return InterpretationResult.Direct(it.command) }
    when (val learned = learnedOrContextual(request, local, single)) {
      null, is InterpretationResult.Clarification -> Unit
      else -> return learned
    }
    return taughtOrClearDestination(request, local, steps, single)
  }

  private fun recognizedOutside(request: InterpretationRequest, local: PhoneRoute): InterpretationResult? =
    // «Instinct, …»: the agent's legacy address, sent whole as it always was.
    if (legacyAgentAddress.containsMatchIn(request.normalized))
      InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.EXPLICIT)
    // An unequivocal general request («¿cómo se prende la linterna?», «escribime un cuento…») needs no model. What
    // the phone holds of the person never leaves by this rule («qué es lo próximo que tengo en la agenda»).
    else if (PhoneCommandParser.isExplicitGeneralRequest(request.text) ||
      canDeferToInstinct(request, local) && RequestSafetyPolicy.isExplicitQuery(request.text) &&
      !RequestSafetyPolicy.asksOwnPhoneData(request.text))
      InterpretationResult.External.recognized(
        DestinationCues.recognized(request.text) ?: Destination.CHATGPT, DestinationBasis.LOCAL_RULE)
    else null

  /** A destination the person taught (precedence 6), then unequivocal local readings (precedence 7). */
  private suspend fun taughtOrClearDestination(request: InterpretationRequest, local: PhoneRoute, steps: List<String>, single: Boolean): InterpretationResult? {
    if (!single || request.sourceContext != null || !canGoExternal(request, local, steps)) return null
    lookupDestination(request)?.let {
      currentCoroutineContext().ensureActive()
      return InterpretationResult.External.recognized(it, DestinationBasis.LEARNED)
    }
    return DestinationCues.recognized(request.text)?.let { InterpretationResult.External.recognized(it, DestinationBasis.LOCAL_RULE) }
  }

  private fun explicitQuestion(request: InterpretationRequest) =
    '?' in request.text || '¿' in request.text || request.generalRequest

  private fun directStep(request: InterpretationRequest, step: String): Boolean {
    val head = PhoneCommandParser.leadingWord.find(PhoneCommandParser.normalize(step))?.groupValues?.get(1)
    val explicit = head?.let(PhoneCommandParser::canonicalVerb) != null
    return explicit && when (val route = PhoneCommandParser { request.now }.parse(step)) {
      is PhoneRoute.Local -> true
      is PhoneRoute.Clarify -> route.context in setOf("alarm", "timer", "volume", "app")
      else -> false
    }
  }

  private suspend fun answer(request: InterpretationRequest, local: PhoneRoute, steps: List<String>): InterpretationResult? {
    mixedRequest(request)?.let { return it }
    val explicitQuestion = explicitQuestion(request)
    if (request.draft == null && steps.size > 1 && !explicitQuestion) {
      steps.firstNotNullOfOrNull(RequestSafetyPolicy::refusal)?.let { return it.asResult() }
      parseWithShortcuts?.let { parse ->
        val routes = steps.map { parse(it) }
        val hasShortcut = routes.any { route ->
          val command = (route as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
          command?.action == PlatformAction.EXECUTE_APP_SHORTCUT ||
            route is PhoneRoute.Clarify && route.context.startsWith(ShortcutResolver.CONTEXT)
        } || steps.any(ShortcutResolver::isShortcutOrder)
        if (hasShortcut) {
          if (routes.all { it is PhoneRoute.Local })
            return InterpretationResult.Plan(routes.filterIsInstance<PhoneRoute.Local>().map { it.command })
          val prompt = routes.filterIsInstance<PhoneRoute.Clarify>().firstOrNull()?.prompt
          return InterpretationResult.Rejected(listOfNotNull(prompt,
            "Indicá el acceso directo y la aplicación al repetir la secuencia completa.").joinToString(" "))
        }
      }
      // Plan locally only when the existing conversation parser understands every step.
      // Local and model plans enter the same confirmation flow.
      when (val plan = ConversationSession { request.now }.accept(request.text, allowSemantic = router.isEnabled())) {
        is ConversationResult.Plan -> {
          // Parsing an app's name does not resolve it to an installed handler.
          if (plan.commands.none { it is PhoneCommand.OpenApp }) return InterpretationResult.Plan(plan.commands)
        }
        is ConversationResult.Prompt -> return InterpretationResult.Rejected(plan.message, plan.reason)
        else -> Unit
      }
    }
    val isSingleNewTurn = request.draft == null && steps.size == 1
    if (isSingleNewTurn) {
      when (local) {
        is PhoneRoute.Local -> {
          // Context only fills the media app of a music request that named none; the parsed order prevails.
          val command = operationalContext?.enrich(local.command) ?: local.command
          return InterpretationResult.Direct(command, contextual = command != local.command)
        }
        is PhoneRoute.Clarify -> {
          // Missing fields may be present in the explicit reference. Otherwise retain the local fast path.
          if (local.context.startsWith(ShortcutResolver.CONTEXT) || request.sourceContext == null || !router.isEnabled()) {
            return clarification(request, local)
          }
        }
        PhoneRoute.Instinct -> recognizedOutside(request, local)?.let { return it }
        else -> Unit
      }
    }
    // A local rule extends the grammar (step 3 of docs/LOCAL-LEARNING.md): after it, before learned phrases.
    if (isSingleNewTurn && (local == PhoneRoute.Instinct || local is PhoneRoute.Unsupported && local.recoverable))
      LocalRules.propose(request)?.let { return InterpretationResult.Direct(it.command) }
    learnedOrContextual(request, local, isSingleNewTurn)?.let { return it }
    return taughtOrClearDestination(request, local, steps, isSingleNewTurn)
  }

  private fun clarification(request: InterpretationRequest, local: PhoneRoute.Clarify): InterpretationResult.Clarification {
    // A date-bearing alarm needs the registry continuation's source-date guard.
    val datedAlarm = local.context == "alarm" && datedAlarmWords.containsMatchIn(request.normalized.replace("de la manana", ""))
    return InterpretationResult.Clarification(local.prompt, if (datedAlarm) "intent:alarm" else local.context)
  }

  /** Learned phrases and structures, then the operational context: local readings, before any provider. */
  private suspend fun learnedOrContextual(
    request: InterpretationRequest, local: PhoneRoute, isSingleNewTurn: Boolean,
  ): InterpretationResult? {
    if (local == PhoneRoute.Cancel || local is PhoneRoute.Local || local is PhoneRoute.Clarify ||
      local is PhoneRoute.Unsupported && !local.recoverable) return null
    lookupLearnedPhrase(request)?.let {
      currentCoroutineContext().ensureActive()
      return InterpretationResult.Direct(it, learned = true)
    }
    if (isSingleNewTurn && request.sourceContext == null) {
      lookupLearnedPattern(request)?.let { match ->
        currentCoroutineContext().ensureActive()
        return when (match) {
          is PhrasePatterns.Match.Command -> InterpretationResult.Direct(match.command, learned = true, pattern = match.template)
          // The structure is known but the value is not complete: the usual clarification, never a guess.
          is PhrasePatterns.Match.Clarify -> InterpretationResult.Clarification(match.prompt, match.context, source = match.source)
        }
      }
      operationalContext?.resolve(request.text) { request.now.clone() as java.util.Calendar }?.let { resolution ->
        when (val route = resolution.route) {
          // Local readings, never model proposals: marked so they teach neither phrases nor structures.
          is PhoneRoute.Local -> return InterpretationResult.Direct(route.command, contextual = true)
          is PhoneRoute.Clarify -> return InterpretationResult.Clarification(route.prompt, route.context, source = resolution.source)
          else -> Unit
        }
      }
    }
    return null
  }

  private companion object {
    val legacyAgentAddress = Regex("^instinct\\b")
    val datedAlarmWords = Regex("\\b(?:hoy|manana|(?:el|este|proximo) (?:domingo|lunes|martes|miercoles|jueves|viernes|sabado))\\b")
  }
}
