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
  private val activeRules: () -> List<LocalRules.Rule>,
  private val lookupLearnedPhrase: suspend (InterpretationRequest) -> PhoneCommand?,
  private val lookupLearnedPattern: suspend (InterpretationRequest) -> PhrasePatterns.Match?,
  private val lookupDestination: suspend (InterpretationRequest) -> Destination?,
  /**
   * Whether a refusal that only reads the wording ([RefusalNature.reviewable]) waits for Decisions' review instead of
   * ending here ([SemanticRefusalReview]). False offline, without Decisions, or for a draft.
   */
  private val reviewsRefusal: (RequestSafetyPolicy.Refusal) -> Boolean = { false },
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

  suspend fun read(request: InterpretationRequest, local: PhoneRoute): Reading {
    val steps = request.steps
      .let { if (operationalContext != null) OperationalContext.withoutDiscourseLead(it) else it }
    val isSingleNewTurn = request.draft == null && steps.size == 1
    RequestSafetyPolicy.refusal(request.text)?.let { refusal ->
      if (request.draft == null && reviewsRefusal(refusal))
        return Reading(null, steps, directSequence = false, isSingleNewTurn, provisionalRefusal = refusal)
      return Reading(refusal.asResult(), steps, directSequence = false, isSingleNewTurn)
    }
    answer(request, local, steps)?.let { return Reading(it, steps, directSequence = false, isSingleNewTurn) }
    val directSequence = request.draft == null && steps.size in 2..10 && !explicitQuestion(request) &&
      steps.all { step -> directStep(request, step) }
    return Reading(null, steps, directSequence, isSingleNewTurn)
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
    val canDeferToInstinct = canDeferToInstinct(request, local)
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
            // A date-bearing alarm needs the registry continuation's source-date guard.
            val datedAlarm = local.context == "alarm" && datedAlarmWords
              .containsMatchIn(request.normalized.replace("de la manana", ""))
            return InterpretationResult.Clarification(local.prompt, if (datedAlarm) "intent:alarm" else local.context)
          }
        }
        // «Instinct, …»: the agent's legacy address, sent whole as it always was.
        PhoneRoute.Instinct -> if (legacyAgentAddress.containsMatchIn(request.normalized))
          return InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.EXPLICIT)
          // An unequivocal general request («¿cómo se prende la linterna?», «escribime un cuento…») needs no model. What
          // the phone holds of the person never leaves by this rule («qué es lo próximo que tengo en la agenda»).
          else if (PhoneCommandParser.isExplicitGeneralRequest(request.text) ||
            canDeferToInstinct && RequestSafetyPolicy.isExplicitQuery(request.text) &&
            !RequestSafetyPolicy.asksOwnPhoneData(request.text))
            return InterpretationResult.External.recognized(
              DestinationCues.recognized(request.text) ?: Destination.CHATGPT, DestinationBasis.LOCAL_RULE)
        else -> Unit
      }
    }
    // An ACTIVE rule extends the local grammar (step 3 of docs/LOCAL-LEARNING.md): after it, before learned phrases.
    if (isSingleNewTurn && (local == PhoneRoute.Instinct || local is PhoneRoute.Unsupported && local.recoverable))
      activeRules().takeIf { it.isNotEmpty() }?.let { rules -> LocalRules.active(request, rules)?.let { return it } }
    learnedOrContextual(request, local, isSingleNewTurn)?.let { return it }
    if (isSingleNewTurn && request.sourceContext == null && canGoExternal(request, local, steps)) {
      // A destination the person taught (precedence 6), then unequivocal local readings (precedence 7).
      lookupDestination(request)?.let {
        currentCoroutineContext().ensureActive()
        return InterpretationResult.External.recognized(it, DestinationBasis.LEARNED)
      }
      DestinationCues.recognized(request.text)?.let {
        return InterpretationResult.External.recognized(it, DestinationBasis.LOCAL_RULE)
      }
    }
    return null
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
    val datedAlarmWords = Regex("\\b(?:hoy|manana)\\b")
  }
}
