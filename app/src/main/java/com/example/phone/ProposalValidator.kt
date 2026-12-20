package com.example.phone

import com.example.phone.InterpretationRules.canDeferToInstinct
import com.example.phone.InterpretationRules.canGoExternal

/**
 * What a provider proposed, checked against what the phone already knows: the number of steps, the fields the local
 * grammar read, the classification, and how a failure is said. Deterministic: it calls no provider.
 */
internal class ProposalValidator(private val router: HybridPhoneRouter) {
  /** Provider output never defines how many explicit actions there were or overwrites locally known fields. */
  fun validateProposal(
    request: InterpretationRequest, local: PhoneRoute, steps: List<String>,
    result: InterpretationResult, choice: String?,
  ): InterpretationResult {
    // A fallback provider's destination has no calibrated probability: at most a suggestion to confirm.
    if (result is InterpretationResult.External) return if (choice == null && canGoExternal(request, local, steps))
      if (result.destination != null) result.copy(mode = DeliveryMode.CONFIRM, basis = DestinationBasis.FALLBACK,
        reason = ExternalReason.FALLBACK) else result
    else InterpretationResult.Rejected("El intérprete no identificó una acción válida del teléfono. Revisá la acción y los datos.")
    val commands = (result as? InterpretationResult.Plan)?.commands
    val drafts = when (result) {
      is InterpretationResult.Plan -> result.draft?.steps
      is InterpretationResult.Incomplete -> result.draft.steps
      else -> null
    }
    val count = commands?.size ?: drafts?.size ?: return result
    val expectedCount = request.draft?.steps?.size ?: steps.size
    val inferredWorkflow = choice == "workflow" && request.draft == null && steps.size == 1 && count in 2..10
    if (count != expectedCount && !inferredWorkflow)
      return InterpretationResult.Rejected("La propuesta cambió la cantidad de pasos. Revisá las acciones del pedido.")
    if (!preservesSteps(request, local, steps, result))
      return InterpretationResult.Rejected("La propuesta cambió datos o pasos ya reconocidos. Revisá el pedido.")
    if (request.draft == null && steps.size == 1 && commands != null &&
      RequestSafetyPolicy.fixedActionHasExtraParameters(request.text) &&
      commands.any(router::isFixedCommand)) {
      return InterpretationResult.Rejected("La acción propuesta omite detalles del pedido. Indicá la acción y su duración u horario.")
    }
    if (choice == null || choice == "workflow") return result
    val index = request.draft?.let { active -> active.steps.indexOfFirst { it.id == active.selectedStepId } }
      ?.takeIf { it >= 0 } ?: 0
    val matches = commands?.getOrNull(index)?.let { CapabilityCatalog.accepts(choice, it) }
      ?: drafts?.getOrNull(index)?.let { CapabilityCatalog.acceptsDraft(choice, it) } ?: false
    return if (matches) result
    else if (canDeferToInstinct(request, local)) InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS)
    else InterpretationResult.Rejected("La clasificación y los datos no coinciden. Revisá el pedido.")
  }

  private fun preservesSteps(request: InterpretationRequest, local: PhoneRoute, steps: List<String>, result: InterpretationResult): Boolean {
    if (request.draft != null || steps.size == 1 && local !is PhoneRoute.Clarify) return true
    val proposed = when (result) {
      is InterpretationResult.Plan -> result.draft?.steps
      is InterpretationResult.Incomplete -> result.draft.steps
      else -> null
    }
    if (result !is InterpretationResult.Plan && result !is InterpretationResult.Incomplete) return true
    if (proposed?.size != steps.size) return false
    return steps.zip(proposed).all { (text, step) ->
      RequestSafetyPolicy.rejection(text) == null && when (val route = if (steps.size == 1) local else PhoneCommandParser { request.now }.parse(text)) {
        is PhoneRoute.Local -> {
          val completed = step.complete(request.now)
          if (completed is PhoneCommand.Platform && route.command is PhoneCommand.Platform &&
            completed.action == route.command.action && completed.action in CalendarSelection.actions)
            CalendarSelection.decode(completed) == CalendarSelection.decode(route.command)
          else if (completed is PhoneCommand.OpenApp && route.command is PhoneCommand.OpenApp)
            PhoneCommandParser.normalize(completed.name) == PhoneCommandParser.normalize(route.command.name)
          else completed == route.command
        }
        is PhoneRoute.Clarify -> {
          val expected = when (route.context.removePrefix("intent:")) {
            "app", "app_open" -> "open_app"
            "volume_set" -> "volume"
            else -> route.context.removePrefix("intent:")
          }
          val known = ConversationSession.seedDraft(text, expected)?.steps?.single()?.json()
          val proposedFields = step.json()
          val fieldsPreserved = known?.keys()?.asSequence()?.all { key ->
            val value = known.get(key).toString()
            proposedFields.opt(key)?.toString() == value ||
              !proposedFields.has(key) && (value.isEmpty() || value == "[]")
          } ?: true
          step.type == expected && fieldsPreserved && (request.sourceContext != null || step.complete(request.now) == null)
        }
        is PhoneRoute.Unsupported -> route.recoverable
        else -> true
      }
    }
  }

  fun unavailableRoute(request: InterpretationRequest, local: PhoneRoute, kind: GeminiFailureKind, message: String) =
    unavailableRoute(request, local, InterpretationResult.Failure(kind, message))

  fun unavailableRoute(request: InterpretationRequest, local: PhoneRoute, failure: InterpretationResult.Failure): InterpretationResult =
    // A safety refusal is not a technical failure: it is said as such and never offered to another destination.
    if (failure.healthCode() == HealthCode.SAFETY_BLOCK)
      if (request.draft != null) InterpretationResult.Incomplete(request.draft, failure.message, failure = failure) else failure
    // A technical failure never delivers anywhere: the request stays for a manual decision.
    else if (canDeferToInstinct(request, local))
      InterpretationResult.External.undecided(ExternalReason.TECHNICAL_FAILURE, failure)
    else if (request.draft != null) InterpretationResult.Incomplete(request.draft, failure.message, failure = failure)
    else failure
}
