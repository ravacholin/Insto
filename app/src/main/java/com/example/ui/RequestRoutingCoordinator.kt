package com.example.ui

import com.example.phone.ActionCorrection
import com.example.phone.ActionCorrectionParser
import com.example.phone.ActionRepeatParser
import com.example.phone.CapabilityHealthCommand
import com.example.phone.CorrectableAction
import com.example.phone.GeminiCoordinator
import com.example.phone.InterpretationStage
import com.example.phone.LocalIntentRegistry
import com.example.phone.LocalPreinterpretation
import com.example.phone.OmniremoteCommands
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneNumbers
import com.example.phone.PhoneRoute
import com.example.phone.RejectionReason
import com.example.phone.RequestSafetyPolicy
import com.example.phone.WorkflowSnapshot
import com.example.phone.timedStage

/** Reads one panel turn and returns decisions. The caller owns the session, presentation, and effects. */
internal class RequestRoutingCoordinator(
  private val parser: PhoneCommandParser,
  private val preinterpretation: LocalPreinterpretation,
  private val weatherAlias: (String) -> PhoneCommand.Platform?,
  private val correctable: CorrectableAction,
) {
  private val actionCorrections = ActionCorrectionParser()

  sealed interface Outcome {
    data object Handled : Outcome
    data object AgentQuery : Outcome
    data class CheckForPhoneAction(val text: String, val local: PhoneRoute) : Outcome
  }

  class Turn(val text: String) {
    val normalized = PhoneCommandParser.normalize(text)

    fun diagnostic(): CapabilityHealthCommand? {
      val phrase = PhoneCommandParser.canonicalRequest(normalized)
      val route = LocalIntentRegistry.default.matchPhrase(phrase) as? PhoneRoute.Local
      return CapabilityHealthCommand.of(route?.command)
    }

    fun queryReply(): Boolean? = when (normalized) {
      "si", "dale", "confirmar", "confirmo", "ok" -> true
      "no", "cancelar" -> false
      else -> null
    }

    fun reminderReply(): Boolean? = when (normalized) {
      "si", "dale", "guardar", "guarda", "guardalo", "confirmar", "confirmo", "ok" -> true
      "no", "cancelar", "cancela", "dejalo" -> false
      else -> null
    }

    fun cancelsWorkflow(pending: Pending): Boolean =
      normalized in cancelWords || normalized == "no" && (pending.workflow != null || pending.hasAction)

    fun workflowReply(workflow: WorkflowSnapshot?): WorkflowReply? = when {
      workflow == null -> null
      !workflow.confirmed && normalized in workflowYes -> WorkflowReply.CONFIRM
      workflow.confirmed && normalized in workflowContinue -> WorkflowReply.CONTINUE
      normalized in workflowRetry -> WorkflowReply.RETRY
      else -> null
    }

    fun actionReply(): Boolean? = when (normalized) {
      "si", "si confirmo", "confirmo", "dale", "acepto" -> true
      "no" -> false
      else -> null
    }

    fun isCorrection() = correctionLead.containsMatchIn(normalized)
  }

  data class Pending(
    val workflow: WorkflowSnapshot?,
    val hasDraft: Boolean,
    val hasClarification: Boolean,
    val confirmation: PhoneCommand?,
    val options: Options,
  ) {
    val hasAction: Boolean get() = workflow?.confirmed == false || hasDraft || hasClarification ||
      confirmation != null || options.any
  }

  data class Options(
    val contacts: List<com.example.phone.ContactOption>,
    val repeats: List<RepeatOption>,
    val apps: List<com.example.phone.AppOption>,
  ) {
    val any: Boolean get() = contacts.isNotEmpty() || repeats.isNotEmpty() || apps.isNotEmpty()
  }

  enum class WorkflowReply { CONFIRM, CONTINUE, RETRY }

  sealed interface Review {
    data class Refused(val refusal: RequestSafetyPolicy.Refusal) : Review
    data class Retain(val message: String) : Review
    data object Cancel : Review
  }

  fun review(turn: Turn, pending: Pending): Review? {
    if (turn.cancelsWorkflow(pending)) return Review.Cancel
    if (RequestSafetyPolicy.cancelsPending(turn.text)) return if (pending.hasAction) Review.Cancel else
      Review.Retain("No hay ninguna acción pendiente. No se ejecutó ni se envió nada.")
    return RequestSafetyPolicy.prohibitionRefusal(turn.text)?.let { Review.Refused(it) }
  }

  data class Correction(val edit: ActionCorrection, val historyId: String?)

  fun correction(turn: Turn, pending: Pending): Correction? {
    val previous = if (pending.hasAction || pending.workflow != null) null else correctable.current()
    val change = previous?.let { actionCorrections.parse(turn.text, it.command, correctable.elapsed() ?: 0) }
    correctable.newRequest(isCorrection = change != null)
    if (change == null || previous == null) return null
    return Correction(change.copy(leaseId = previous.leaseId, timerId = previous.timerId), previous.historyId)
  }

  fun repeat(turn: Turn, pending: Pending, sharedContext: Boolean) =
    if (permitsLocalExtras(pending, sharedContext)) ActionRepeatParser.parse(turn.text) else null

  fun permitsLocalExtras(pending: Pending, sharedContext: Boolean) =
    !pending.hasAction && pending.workflow == null && !sharedContext

  sealed interface Rectification {
    data class Reroute(val order: String, val cancelPending: Boolean, val keepVoice: Boolean) : Rectification
    data class Retain(val message: String) : Rectification
  }

  fun rectification(turn: Turn, pending: Pending, context: () -> List<PhoneCommand>): Rectification? {
    val change = RequestSafetyPolicy.rectification(turn.text)
    if (change != null) {
      if (pending.workflow?.confirmed == true) return Rectification.Retain(WORKFLOW_RUNNING)
      val order = if (change.anaphoric) RequestSafetyPolicy.resolveAnaphora(change.order, context()) else change.order
      if (order == null) return Rectification.Retain(
        "¿Qué querés cambiar? Decí la orden completa, por ejemplo «poné el volumen al 30».")
      return Rectification.Reroute(order, cancelPending = pending.hasAction, keepVoice = false)
    }
    return RequestSafetyPolicy.withoutProhibitions(turn.text)?.let {
      Rectification.Reroute(it, cancelPending = false, keepVoice = true)
    }
  }

  data class LocalReading(val route: PhoneRoute, val weather: PhoneCommand.Platform?, val remote: OmniremoteCommands.Order?)

  suspend fun readLocal(turn: Turn, voice: Boolean): LocalReading {
    val alias = weatherAlias(turn.text)
    val route = alias?.let { PhoneRoute.Local(it) } ?: timedStage(InterpretationStage.LOCAL) {
      (if (voice) preinterpretation.take(turn.text) else null) ?: parser.parse(turn.text)
    }
    return LocalReading(route, alias, if (route is PhoneRoute.Local) null else OmniremoteCommands.parse(turn.text))
  }

  data class Candidate(val turn: Turn, val local: PhoneRoute, val search: String?, val fresh: Boolean)

  fun classify(turn: Turn, local: PhoneRoute): Candidate {
    val search = parser.chatGptSearchQuery(turn.text, local)
    val fresh = search != null || local is PhoneRoute.Local || RequestSafetyPolicy.isQuestion(turn.text) ||
      turn.text.trimStart().startsWith("¿") || freshLead.containsMatchIn(turn.normalized)
    return Candidate(turn, local, search, fresh)
  }

  sealed interface Next {
    data class Search(val query: String) : Next
    data class Weather(val command: PhoneCommand.Platform) : Next
    data class Context(val request: ContextPanel.Request) : Next
    data object Interpret : Next
  }

  suspend fun next(candidate: Candidate, weather: PhoneCommand.Platform?,
    context: suspend (String, Boolean) -> ContextPanel.Request?): Next {
    candidate.search?.let { return Next.Search(it) }
    weather?.let { return Next.Weather(it) }
    val reference = context(candidate.turn.text, candidate.local is PhoneRoute.Local)
    return if (reference == null) Next.Interpret else Next.Context(reference)
  }

  sealed interface Selection {
    data class Contact(val option: com.example.phone.ContactOption) : Selection
    data class Repeat(val option: RepeatOption) : Selection
    data class App(val option: com.example.phone.AppOption) : Selection
    data class Retain(val message: String) : Selection
  }

  fun select(candidate: Candidate, pending: Pending): Selection? {
    val turn = candidate.turn
    val options = pending.options
    if (options.any) {
      val index = PhoneCommandParser.choiceIndex(turn.normalized)
      val invalid = index != null || !candidate.fresh
      if (options.contacts.isNotEmpty()) {
        val contact = index?.let(options.contacts::getOrNull) ?: options.contacts.singleOrNull {
          PhoneCommandParser.normalize(it.name) == turn.normalized ||
            PhoneNumbers.canonical(turn.text)?.let { number -> number == PhoneNumbers.canonical(it.number) } == true
        }
        if (contact != null) return Selection.Contact(contact)
        if (invalid) return Selection.Retain(CHOOSE_OPTION)
      }
      if (options.repeats.isNotEmpty()) {
        index?.let(options.repeats::getOrNull)?.let { return Selection.Repeat(it) }
        if (invalid) return Selection.Retain(CHOOSE_OPTION)
      }
      if (options.apps.isNotEmpty()) {
        val app = index?.let(options.apps::getOrNull) ?: options.apps.singleOrNull {
          PhoneCommandParser.normalize(it.label) == turn.normalized
        }
        if (app != null) return Selection.App(app)
        if (invalid) return Selection.Retain(CHOOSE_OPTION)
      }
    }
    return when {
      pending.confirmation != null && !candidate.fresh -> Selection.Retain("Confirmá el pedido o decí cancelar.")
      pending.workflow?.confirmed == true -> Selection.Retain(WORKFLOW_RUNNING)
      else -> null
    }
  }

  fun allowsAgentOffer(candidate: String, reason: RejectionReason?, message: String, offline: Boolean,
    pending: Pending, workflowUnreadable: Boolean): Boolean =
    reason !in RejectionReason.FINAL && !offline && message != GeminiCoordinator.OFFLINE_MESSAGE &&
      candidate.isNotBlank() && pending.workflow == null && !pending.hasDraft && !pending.hasClarification &&
      pending.confirmation == null && !workflowUnreadable && pending.options.apps.isEmpty() &&
      pending.options.contacts.isEmpty() && RequestSafetyPolicy.refusal(candidate) == null &&
      !RequestSafetyPolicy.cancelsPending(candidate)

  companion object {
    private const val WORKFLOW_RUNNING = "Hay una secuencia en curso. Continuá o cancelala antes de iniciar otra acción."
    private const val CHOOSE_OPTION = "Elegí una de las opciones disponibles o decí cancelar."
    private val cancelWords = setOf("cancelar", "cancela", "dejalo", "olvidalo")
    private val workflowYes = setOf("si", "dale", "ejecutar", "confirmar", "confirmo", "ok")
    private val workflowContinue = setOf("continua", "continuar", "listo", "ya esta", "verificado", "omiti ese paso")
    private val workflowRetry = setOf("reintenta", "reintentar", "intenta de nuevo")
    private val freshLead = Regex("^(?:que|como|por que|donde|cual|instinct|explica|conta|ayuda|necesito|quiero|abri|busca|pone|agenda|llama)\\b")
    private val correctionLead = Regex("^(?:mejor|cambia|cambiale|que dure|durante|a las?|de la|el segundo|la segunda|el primero|la primera)\\b")
  }
}
