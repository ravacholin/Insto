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
import com.example.phone.ReplyLexicon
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
    /**
     * Not a phone action (1.83.0): [text] is what would leave the phone (the body of an explicit address, otherwise the
     * request as written), and [result] its typed destination and delivery mode ([ExternalDelivery] decides).
     */
    data class External(val result: com.example.phone.InterpretationResult.External, val text: String) : Outcome
  }

  class Turn(val text: String) {
    val normalized = PhoneCommandParser.normalize(text)

    fun diagnostic(): CapabilityHealthCommand? {
      val phrase = PhoneCommandParser.canonicalRequest(normalized)
      val route = LocalIntentRegistry.default.matchPhrase(phrase) as? PhoneRoute.Local
      return CapabilityHealthCommand.of(route?.command)
    }

    /** The reply to a query the panel is about to send ([ReplyLexicon]). */
    fun queryReply(): Boolean? = ReplyLexicon.accepts(normalized)

    /** «Guardar» and «guardalo» say yes only to a reminder. */
    fun reminderReply(): Boolean? = ReplyLexicon.accepts(normalized, extraYes = reminderYes)

    /**
     * The lexicon's «no» cancels while a plan or an action waits. «Cancelar», «cancelá», «dejalo» and «olvidalo» on
     * their own cancel whatever waits, as always (an offer, a routine, an unlock).
     */
    fun cancelsWorkflow(pending: Pending): Boolean = ReplyLexicon.classify(normalized) == ReplyLexicon.Reply.NO &&
      (normalized in cancelWords || pending.workflow != null || pending.hasAction)

    /**
     * A plan's confirmation, continuation or retry. «Listo», «continuar» and «verificado» continue only a plan already
     * confirmed: they never confirm one.
     */
    fun workflowReply(workflow: WorkflowSnapshot?): WorkflowReply? = when {
      workflow == null -> null
      !workflow.confirmed && ReplyLexicon.classify(normalized, extraYes = workflowYes, excludeYes = workflowContinue) ==
        ReplyLexicon.Reply.YES -> WorkflowReply.CONFIRM
      workflow.confirmed && normalized in workflowContinue -> WorkflowReply.CONTINUE
      normalized in workflowRetry -> WorkflowReply.RETRY
      else -> null
    }

    fun actionReply(): Boolean? = ReplyLexicon.accepts(normalized)

    fun isCorrection() = correctionLead.containsMatchIn(normalized)

    /** «A la casa de mamá cómo llego»: a place and a question, a new request; never an answer to a draft. */
    fun asksAnew() = !isCorrection() && placeQuestion.containsMatchIn(normalized)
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

  /**
   * Cancellations first, always. [taught]: the person associated these exact words with an action or a destination
   * (docs/APRENDIZAJE.md); the words are then not read as a prohibition.
   */
  fun review(turn: Turn, pending: Pending, taught: Boolean = false): Review? {
    if (turn.cancelsWorkflow(pending)) return Review.Cancel
    if (RequestSafetyPolicy.cancelsPending(turn.text)) return if (pending.hasAction) Review.Cancel else
      Review.Retain("No hay ninguna acción pendiente. No se ejecutó ni se envió nada.")
    if (taught) return null
    return RequestSafetyPolicy.prohibitionRefusal(turn.text)?.let { Review.Refused(it) }
  }

  data class Correction(val edit: ActionCorrection, val historyId: String?)

  /**
   * The correction of the last action that [turn] asks for, or null. Pure: it changes nothing. The turn ends the last
   * correctable action, whatever its exit, through [closingTurn].
   */
  fun correction(turn: Turn, pending: Pending): Correction? {
    val previous = if (pending.hasAction || pending.workflow != null) null else correctable.current()
    val change = previous?.let { actionCorrections.parse(turn.text, it.command, correctable.elapsed() ?: 0) }
    if (change == null || previous == null) return null
    return Correction(change.copy(leaseId = previous.leaseId, timerId = previous.timerId), previous.historyId)
  }

  /** One panel turn in progress: [corrected] once it was resolved as a correction of the last action. */
  class TurnScope internal constructor(internal val seen: CorrectableAction.Entry?) {
    var corrected: Boolean = false
  }

  /**
   * Runs one panel turn ([body]), typed or spoken. When it ends, by any exit (an early answer, a choice, a refusal, an
   * error), the last correctable action ends unless the turn was its correction: «mejor a las 9» two turns later never
   * corrects an old action. An action that ran during the turn is not touched: it is the new correctable one.
   */
  suspend fun <T> closingTurn(body: suspend (TurnScope) -> T): T {
    val scope = TurnScope(correctable.snapshot())
    try {
      return body(scope)
    } finally {
      correctable.newRequest(isCorrection = scope.corrected, seen = scope.seen)
    }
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

  /**
   * «Preguntale a ChatGPT…», «…, mandáselo al Dot» (precedence 3): only for a new request, never over a confirmation,
   * a draft, a clarification or options that wait ([DestinationCues.explicit]).
   */
  fun explicitDestination(turn: Turn, pending: Pending): com.example.phone.DestinationCues.Explicit? =
    if (pending.hasAction || pending.workflow != null) null else com.example.phone.DestinationCues.explicit(turn.text)

  /** What a destination chosen with the quick selector does with a turn (1.85.0). */
  sealed interface Chosen {
    /** Goes as an explicit address: [result] is ChatGPT or the agent; undecided when the words name the other one. */
    data class Route(val result: com.example.phone.InterpretationResult.External, val text: String) : Chosen
    /** The safety policy refuses it, as it would refuse any explicit address. */
    data class Refused(val refusal: RequestSafetyPolicy.Refusal) : Chosen
  }

  /**
   * A destination chosen before speaking or typing ([com.example.phone.ChosenDestination]): the whole request goes there
   * without Gemini Decisions, as if the person had named it. Null for AUTO and INSTO, and over anything pending (a
   * confirmation, a draft, options, a plan): the selector never answers for them. An address in the words to the same
   * destination is dropped from the text; one to the other destination is a contradiction, and the card asks.
   */
  fun chosenDestination(turn: Turn, pending: Pending, chosen: com.example.phone.ChosenDestination): Chosen? {
    val destination = chosen.destination ?: return null
    if (pending.hasAction || pending.workflow != null) return null
    val spoken = com.example.phone.DestinationCues.explicit(turn.text)
    val text = spoken?.takeIf { it.destination == destination }?.body ?: turn.text
    RequestSafetyPolicy.refusal(text)?.let { return Chosen.Refused(it) }
    val result = if (spoken != null && spoken.destination != destination)
      com.example.phone.InterpretationResult.External.undecided(com.example.phone.ExternalReason.AMBIGUOUS)
    else com.example.phone.InterpretationResult.External.recognized(destination, com.example.phone.DestinationBasis.EXPLICIT)
    return Chosen.Route(result, text)
  }

  data class LocalReading(val route: PhoneRoute, val weather: PhoneCommand.Platform?, val remote: OmniremoteCommands.Order?)

  suspend fun readLocal(turn: Turn, voice: Boolean): LocalReading {
    val alias = weatherAlias(turn.text)
    val route = alias?.let { PhoneRoute.Local(it) } ?: timedStage(InterpretationStage.LOCAL) {
      (if (voice) preinterpretation.take(turn.text) else null) ?: parser.parse(turn.text)
    }
    // A device named explicitly in a new Omniremote form («pausá Spotify en la Mac») is weighed even over a local
    // reading; the resolver gives way to that reading when the name is no device (OmniremoteCommands.resolve).
    val remote = OmniremoteCommands.parse(turn.text)?.takeIf { route !is PhoneRoute.Local || it.explicit }
    return LocalReading(route, alias, remote)
  }

  data class Candidate(val turn: Turn, val local: PhoneRoute, val search: String?, val fresh: Boolean)

  fun classify(turn: Turn, local: PhoneRoute): Candidate {
    val search = parser.chatGptSearchQuery(turn.text, local)
    val fresh = search != null || local is PhoneRoute.Local || RequestSafetyPolicy.isQuestion(turn.text) ||
      turn.text.trimStart().startsWith("¿") || freshLead.containsMatchIn(turn.normalized) ||
      agentLead(turn.normalized)
    return Candidate(turn, local, search, fresh)
  }

  sealed interface Next {
    data class Search(val query: String) : Next
    /**
     * A ChatGPT web search for a request chosen for Insto: it would open ChatGPT, so the turn ends as an external
     * outcome and [MainViewModel]'s closing check answers that it is not a phone action.
     */
    data class Leaves(val result: com.example.phone.InterpretationResult.External) : Next
    data class Weather(val command: PhoneCommand.Platform) : Next
    data class Context(val request: ContextPanel.Request) : Next
    data object Interpret : Next
  }

  suspend fun next(candidate: Candidate, weather: PhoneCommand.Platform?,
    chosen: com.example.phone.ChosenDestination = com.example.phone.ChosenDestination.AUTO,
    context: suspend (String, Boolean) -> ContextPanel.Request?): Next {
    candidate.search?.let { query ->
      return if (chosen == com.example.phone.ChosenDestination.INSTO) Next.Leaves(
        com.example.phone.InterpretationResult.External.recognized(com.example.phone.Destination.CHATGPT,
          com.example.phone.DestinationBasis.LOCAL_RULE))
      else Next.Search(query)
    }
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
    private val reminderYes = setOf("guardar", "guarda", "guardalo")
    private val workflowYes = setOf("ejecutar")
    private val workflowContinue = setOf("continua", "continuar", "listo", "ya esta", "verificado", "omiti ese paso")
    private val workflowRetry = setOf("reintenta", "reintentar", "intenta de nuevo")
    /**
     * How a new request starts: a question, an explicit ask, a Rioplatense imperative (with or without its clitics) or
     * the agent's name. A bare number or ordinal never matches: it stays a choice among the options.
     */
    private val freshLead = Regex("^(?:que|como|por que|donde|cual|cuanto|cuando|quien|dot|explica|conta|ayuda|necesito|" +
      "quiero|abri|busca|pone|agenda|llama|" +
      "manda(?:le|les|lo|la|me|selo|sela)?|avisa(?:le|les|me)?|deci(?:le|les|me)|escribi(?:le|les|me)|" +
      "responde(?:le|les)|contesta(?:le|les)|recorda(?:me|le)|anota(?:me|lo|la)?|agrega(?:le|me|lo|la)?|" +
      "saca(?:le|me|lo|la)?|prende(?:lo|la|me)?|apaga(?:lo|la|me)?|activa(?:lo|la|me)?|desactiva(?:lo|la)?|" +
      "subi(?:le|lo|la|me)?|baja(?:le|lo|la|me)?|para(?:lo|la)|frena(?:lo|la)?|dicta(?:me|le)?)\\b|" +
      // «Pará», «pará la música»; «para el martes» or «para las 9» answer a question instead.
      "^para(?:$| (?:la (?:musica|alarma|cancion|radio)|el (?:temporizador|timer|cronometro|video|audio)|todo|de ))")

    /** The agent's visible name, from memory only ([AgentIdentity.current]): no I/O on the main thread. */
    private fun agentLead(normalized: String): Boolean {
      val name = com.example.phone.AgentIdentity.current.takeIf { it != com.example.phone.AgentIdentity.LEGACY }
        ?.let(PhoneCommandParser::normalize)?.takeIf { it.isNotBlank() } ?: return false
      return normalized == name || normalized.startsWith("$name ")
    }

    /**
     * A correction of what is pending. «A la/a las» only with a time of day: «a la noche», «a las 9» correct; «a la casa
     * de mamá cómo llego» does not.
     */
    private val placeQuestion = Regex("^a (?:la|las|lo|los|el) .*\\b(?:como|donde|cuanto|cuando|que hora|por donde)\\b")
    private val correctionLead = Regex("^(?:mejor|cambia|cambiale|que dure|durante|de la|el segundo|la segunda|" +
      "el primero|la primera|al mediodia|a la (?:noche|tarde|manana|madrugada|siesta|medianoche|una)|" +
      "a las (?:\\d|una|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce))\\b")
  }
}
