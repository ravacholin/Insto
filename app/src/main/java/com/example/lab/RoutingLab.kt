package com.example.lab

import com.example.phone.ChosenDestination
import com.example.phone.CorrectableAction
import com.example.phone.DecisionClassifier
import com.example.phone.Destination
import com.example.phone.DestinationBasis
import com.example.phone.ExternalReason
import com.example.phone.GeminiCoordinator
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.InterpretationStage
import com.example.phone.InterpretationTimings
import com.example.phone.LocalPreinterpretation
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.RouteFollowUp
import com.example.phone.SemanticDecision
import com.example.phone.SimulationReadings
import com.example.phone.Simulation
import com.example.ui.ExternalDelivery
import com.example.ui.RequestRoutingCoordinator
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * The routing lab (1.85.0, Ajustes → Enrutamiento automático → Laboratorio de enrutamiento; docs/ENRUTAMIENTO-SEMANTICO.md
 * «Laboratorio de enrutamiento»): how Insto would route a request, without running or delivering it.
 *
 * It is not another classifier. It goes through the production pieces in the panel's order for a new turn with nothing
 * pending ([RequestRoutingCoordinator]'s safety review, the quick selector, the explicit address, the local reading and
 * ChatGPT's search, then [GeminiCoordinator] with the same precedence, and [ExternalDelivery]'s decision) and stops
 * before any effect. Isolation is architectural, as [LabSimulator]'s: it receives read-only views of what the person
 * taught ([Readings]) and the providers' `fun interface`s, never a Context, an executor, a transport or a store that
 * writes. It runs inside [Simulation]: no counter, no provider health and no diagnostics move, and its circuit breakers
 * are its own. The follow-ups about the last routed request depend on the phone's record: they are named, not run.
 *
 * - Local analysis ([LabSimulator.Providers.OFFLINE]): rules, grammar, catalog and what was taught; a stage that needs
 *   Gemini Decisions or an extraction ends there and says so.
 * - Full analysis: the real providers, only after the person authorized them by name (they get the text and use quota).
 */
class RoutingLab(
  private val providers: LabSimulator.Providers = LabSimulator.Providers.OFFLINE,
  private val readings: Readings = Readings(),
  private val now: () -> Calendar = { Calendar.getInstance() },
) {
  /**
   * What the lab may read of the phone, only reading. Built outside the lab package, so the package never names a store
   * that writes. [decisionsEnabled]: Gemini Decisions is on (off, the panel leaves the destination to the person).
   */
  class Readings(
    val taught: SimulationReadings = SimulationReadings(),
    val allowsAuto: (Destination) -> Boolean = { true },
    val chatGptInstalled: () -> Boolean = { true },
    val agentConfigured: () -> Boolean = { true },
    val decisionsEnabled: () -> Boolean = { true },
    val agent: String = "Dot",
  )

  /** Where the decision came from, in the panel's precedence. */
  enum class Origin(val label: String) {
    SAFETY("Política de seguridad"),
    FOLLOW_UP("Seguimiento del pedido anterior"),
    CHOSEN("Destino elegido en el selector"),
    EXPLICIT("Destino nombrado en el pedido"),
    LEARNED_CORRECTION("Corrección guardada por vos"),
    LOCAL_GRAMMAR("Gramática local del teléfono"),
    SEARCH("Búsqueda de ChatGPT (regla local)"),
    LEARNED_PHRASE("Frase aprendida"),
    LEARNED_PATTERN("Estructura aprendida"),
    LEARNED_DESTINATION("Destino aprendido"),
    LOCAL_CUE("Consulta o tarea reconocida en el teléfono"),
    DECISIONS("Gemini Decisions"),
    FALLBACK("Intérprete de respaldo"),
    LOCAL_OTHER("Lectura local (reglas activas o catálogo)"),
    UNCLASSIFIED("Sin clasificación (Decisions apagado o sin respuesta)"),
    NEEDS_PROVIDER("Necesita un proveedor que el análisis local no usa"),
  }

  /** One analysis. Values the mechanism does not give are null, never guessed. */
  data class Report(
    val text: String,
    val chosen: ChosenDestination,
    val mode: String,
    val origin: Origin,
    /** The comparable decision ([LabDecision]); null for a follow-up, which depends on the record. */
    val decision: LabDecision?,
    val destination: Destination?,
    val commands: List<PhoneCommand> = emptyList(),
    /** The local intent: the command's type, or the Decisions category. */
    val intent: String? = null,
    /** What is missing (a clarification's question). */
    val missing: String? = null,
    val decisionsChoice: String? = null,
    val decisionsProbability: Double? = null,
    val decisionsRunnerUp: Double? = null,
    val learnedMatch: String? = null,
    val safety: String? = null,
    val reason: String? = null,
    /** Whether the panel would ask before it acts or delivers (a confirmation or the destination card). */
    val asks: Boolean = false,
    val delivery: String? = null,
    val availability: String? = null,
    val stages: Map<InterpretationStage, Long> = emptyMap(),
    val totalMillis: Long = 0,
    val externalCalls: Int = 0,
    val notes: List<String> = emptyList(),
  ) {
    /** The commands as the codec writes them (parameters), for the report and the comparison. */
    val parameters: List<String> get() = commands.map { PhoneCommandCodec.encode(it).toString() }

    /** The lab's outcome, for a case of the Insto Lab. */
    val outcome: LabOutcome? get() = decision?.let { LabOutcome(it, commands) }
  }

  private class Watch {
    var decision: SemanticDecision? = null
    var learned: String? = null
    /** The specialized question sets asked ([com.example.phone.DecisionQuestionSet.version]), in order. */
    val questions = java.util.Collections.synchronizedList(mutableListOf<String>())
  }

  suspend fun analyze(text: String, chosen: ChosenDestination = ChosenDestination.AUTO): Report = Simulation.run {
    val began = System.nanoTime()
    val timings = InterpretationTimings()
    val watch = Watch()
    val report = withContext(timings) { route(text.trim(), chosen, watch) }
    report.copy(stages = timings.snapshot(), totalMillis = (System.nanoTime() - began) / 1_000_000L,
      externalCalls = timings.callCount())
  }

  private fun base(text: String, chosen: ChosenDestination, origin: Origin, decision: LabDecision?, destination: Destination? = null) =
    Report(text, chosen, providers.label, origin, decision, destination)

  private suspend fun route(text: String, chosen: ChosenDestination, watch: Watch): Report {
    val agent = readings.agent
    val parser = PhoneCommandParser(now)
    val routing = RequestRoutingCoordinator(parser, LocalPreinterpretation(parser::parse, validity = { Unit }, count = {}), { null },
      CorrectableAction())
    val turn = RequestRoutingCoordinator.Turn(text)
    val nothing = RequestRoutingCoordinator.Pending(null, false, false, null,
      RequestRoutingCoordinator.Options(emptyList(), emptyList(), emptyList()))
    // The panel's order (MainViewModel.routeTurn) for a new turn with nothing pending.
    if (chosen.destination == null) RouteFollowUp.parse(text, agent)?.let { followUp ->
      return base(text, chosen, Origin.FOLLOW_UP, null).copy(reason = "Se leería como «${followUp::class.simpleName}» sobre el " +
        "último pedido enviado: lo que hace depende del registro reciente y no se simula.")
    }
    when (val review = routing.review(turn, nothing)) {
      is RequestRoutingCoordinator.Review.Refused -> return refused(text, chosen, review.refusal)
      is RequestRoutingCoordinator.Review.Retain -> return base(text, chosen, Origin.SAFETY, LabDecision.REJECTED)
        .copy(safety = review.message, reason = review.message)
      RequestRoutingCoordinator.Review.Cancel -> return base(text, chosen, Origin.SAFETY, LabDecision.REJECTED)
        .copy(reason = "Cancelaría lo pendiente.")
      null -> Unit
    }
    routing.chosenDestination(turn, nothing, chosen)?.let { choice ->
      return when (choice) {
        is RequestRoutingCoordinator.Chosen.Refused -> refused(text, chosen, choice.refusal)
        is RequestRoutingCoordinator.Chosen.Route -> external(text, chosen, Origin.CHOSEN, choice.result, choice.text)
      }
    }
    // The panel reads the order without its courtesy («si podés, …») unless these exact words were taught.
    if (readings.taught.correction(InterpretationRequest(text, now = now())) == null)
      com.example.phone.CourtesyFormulas.strip(text)?.let { return route(it, chosen, watch).copy(text = text) }
    routing.explicitDestination(turn, nothing)?.let { explicit ->
      com.example.phone.RequestSafetyPolicy.refusal(explicit.body)?.let { return refused(text, chosen, it) }
      return external(text, chosen, Origin.EXPLICIT,
        InterpretationResult.External.recognized(explicit.destination, DestinationBasis.EXPLICIT), explicit.body)
    }
    val reading = routing.readLocal(turn, voice = false)
    val notes = buildList { if (reading.remote != null) add("Una orden para un control remoto se resuelve con los equipos guardados: no se simula.") }
    val candidate = routing.classify(turn, reading.route)
    candidate.search?.let { query ->
      if (chosen == ChosenDestination.INSTO) return insto(text, chosen, Origin.SEARCH)
      return base(text, chosen, Origin.SEARCH, LabDecision.CHATGPT, Destination.CHATGPT)
        .copy(reason = "Abriría la búsqueda de ChatGPT con «$query».", delivery = "Se abre sin preguntar.", notes = notes)
    }
    com.example.phone.RequestSafetyPolicy.refusal(text)?.takeUnless { coordinator(watch).reviewsRefusal(it, InterpretationRequest(text)) }
      ?.let { return refused(text, chosen, it) }
    val local = reading.route
    val result = try {
      coordinator(watch).interpret(InterpretationRequest(text, now = now()), local)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: LabSimulator.NoProvider) {
      return base(text, chosen, Origin.NEEDS_PROVIDER, null).copy(learnedMatch = watch.learned, notes = notes,
        reason = "Hasta acá decide el teléfono. El paso siguiente consultaría a ${if (watch.decision == null) "Gemini Decisions" else
          "la extracción de parámetros"}: usá el análisis completo para verlo.")
    }
    val asked = watch.questions.toList().takeIf { it.isNotEmpty() }
      ?.let { listOf("Preguntas especializadas a Decisions: ${it.joinToString(", ")}.") }.orEmpty()
    return interpreted(text, chosen, local, result, watch).let { it.copy(notes = it.notes + notes + asked) }
  }

  /** The panel's coordinator ([SimulationReadings.coordinator]), watched: which reading answered, what Decisions said. */
  private fun coordinator(watch: Watch): GeminiCoordinator {
    val classifier = object : DecisionClassifier {
      override suspend fun classify(text: String): SemanticDecision = providers.classifier.classify(text).also { watch.decision = it }
      override suspend fun classify(request: InterpretationRequest): SemanticDecision =
        providers.classifier.classify(request).also { watch.decision = it }
      // The specialized questions too (a refusal by wording, a reconsideration, an entity, a plan): without them the
      // Lab showed as refused what the panel reviews with Decisions. Asked, never executed.
      override suspend fun ask(set: com.example.phone.DecisionQuestionSet, input: String) =
        providers.classifier.ask(set, input).also { watch.questions += set.version }
    }
    val taught = readings.taught
    val watched = SimulationReadings(
      phrase = { request -> taught.phrase(request)?.also { watch.learned = Origin.LEARNED_PHRASE.label } },
      pattern = { request -> taught.pattern(request)?.also { watch.learned = Origin.LEARNED_PATTERN.label } },
      destination = { request -> taught.destination(request)?.also { watch.learned = Origin.LEARNED_DESTINATION.label } },
      correction = { request -> taught.correction(request)?.also { watch.learned = Origin.LEARNED_CORRECTION.label } },
    )
    return watched.coordinator(HybridPhoneRouter(readings.decisionsEnabled, classifier), providers.extractor,
      providers.verifier, providers.fallback, providers.readers, online = { providers.online })
  }

  private fun interpreted(text: String, chosen: ChosenDestination, local: PhoneRoute, result: InterpretationResult,
    watch: Watch): Report {
    val decision = watch.decision
    val outcome = LabSimulator.outcomeOf(result, now())
    val origin = when {
      watch.learned == Origin.LEARNED_CORRECTION.label -> Origin.LEARNED_CORRECTION
      result is InterpretationResult.External -> when (result.basis) {
        DestinationBasis.EXPLICIT -> Origin.EXPLICIT
        DestinationBasis.LEARNED -> Origin.LEARNED_DESTINATION
        DestinationBasis.LOCAL_RULE -> Origin.LOCAL_CUE
        DestinationBasis.DECISIONS -> Origin.DECISIONS
        DestinationBasis.FALLBACK -> Origin.FALLBACK
        DestinationBasis.NONE -> if (decision != null) Origin.DECISIONS else Origin.UNCLASSIFIED
      }
      result is InterpretationResult.Direct && result.pattern != null -> Origin.LEARNED_PATTERN
      result is InterpretationResult.Direct && result.learned -> Origin.LEARNED_PHRASE
      local is PhoneRoute.Local || local is PhoneRoute.Clarify -> Origin.LOCAL_GRAMMAR
      decision != null -> Origin.DECISIONS
      result is InterpretationResult.Rejected && result.reason != null && result.reason in com.example.phone.RejectionReason.FINAL ->
        Origin.SAFETY
      else -> Origin.LOCAL_OTHER
    }
    val report = base(text, chosen, origin, outcome.decision, (result as? InterpretationResult.External)?.destination).copy(
      commands = outcome.commands,
      intent = outcome.commands.firstOrNull()?.let { PhoneCommandCodec.encode(it).optString("type").ifBlank { it::class.simpleName } }
        ?: decision?.choice,
      decisionsChoice = decision?.choice,
      decisionsProbability = decision?.probability,
      decisionsRunnerUp = decision?.runnerUp?.takeIf { it > 0 },
      learnedMatch = watch.learned,
      missing = (result as? InterpretationResult.Clarification)?.prompt ?: (result as? InterpretationResult.Incomplete)?.prompt,
      reason = when (result) {
        is InterpretationResult.Rejected -> result.message
        is InterpretationResult.Failure -> result.message
        is InterpretationResult.External -> result.failure?.message ?: reasonOf(result.reason)
        else -> null
      },
      safety = (result as? InterpretationResult.Rejected)?.reason?.takeIf { it in com.example.phone.RejectionReason.FINAL }?.name,
      asks = outcome.decision == LabDecision.CONFIRMATION || outcome.decision == LabDecision.CLARIFICATION,
    )
    if (result !is InterpretationResult.External) return report.copy(delivery = when (outcome.decision) {
      LabDecision.LOCAL -> "Se ejecutaría en el teléfono sin preguntar (no se ejecutó)."
      LabDecision.CONFIRMATION -> "Pediría confirmación antes de ejecutarse."
      LabDecision.QUERY -> "Respondería en el teléfono con datos reales: no se consultaron."
      LabDecision.CLARIFICATION -> "Pediría el dato que falta."
      else -> null
    })
    if (chosen == ChosenDestination.INSTO) return insto(text, chosen, origin).copy(decisionsChoice = report.decisionsChoice,
      decisionsProbability = report.decisionsProbability, learnedMatch = report.learnedMatch)
    return deliver(report, result)
  }

  private fun external(text: String, chosen: ChosenDestination, origin: Origin, result: InterpretationResult.External,
    body: String): Report {
    if (chosen == ChosenDestination.INSTO) return insto(text, chosen, origin)
    val report = base(text, chosen, origin, LabSimulator.outcomeOf(result, now()).decision, result.destination)
      .copy(notes = listOfNotNull(("Se enviaría «$body»").takeIf { body != text }))
    return deliver(report, result)
  }

  /** [ExternalDelivery]'s decision with the person's settings, and whether the destination is there. */
  private fun deliver(report: Report, result: InterpretationResult.External): Report {
    val decision = ExternalDelivery.decide(result, ExternalDelivery.Context(readings.allowsAuto, readings.chatGptInstalled,
      localTranscription = false, dictation = false))
    val destination = result.destination
    val availability = when (destination) {
      Destination.CHATGPT -> if (readings.chatGptInstalled()) "ChatGPT está instalado." else "ChatGPT no está instalado o no acepta texto."
      Destination.DOT -> if (readings.agentConfigured()) "${readings.agent} está configurado." else
        "${readings.agent} no está configurado: el pedido quedaría en la tarjeta."
      null -> null
    }
    return when (decision) {
      is ExternalDelivery.Decision.Deliver -> report.copy(asks = false, availability = availability,
        delivery = "Se entregaría sin preguntar (no se envió).")
      is ExternalDelivery.Decision.Ask -> report.copy(asks = true, availability = availability,
        delivery = "Mostraría la tarjeta de destino." + (decision.reason?.let { " $it" } ?: ""))
    }
  }

  private fun insto(text: String, chosen: ChosenDestination, origin: Origin) = base(text, chosen, origin, LabDecision.REJECTED)
    .copy(reason = ChosenDestination.INSTO_ONLY, delivery = "No se enviaría a ningún lado.")

  private fun refused(text: String, chosen: ChosenDestination, refusal: com.example.phone.RequestSafetyPolicy.Refusal) =
    base(text, chosen, Origin.SAFETY, LabDecision.REJECTED).copy(safety = refusal.reason.name, reason = refusal.message,
      delivery = "No se ejecutaría ni se enviaría nada.")

  private fun reasonOf(reason: ExternalReason?): String? = when (reason) {
    ExternalReason.AMBIGUOUS -> "Destino ambiguo: la persona elige."
    ExternalReason.LOW_CONFIDENCE -> "Confianza baja: la persona elige."
    ExternalReason.UNVERIFIED_SAFETY -> "No quedó claro que sea un pedido para hacer ahora."
    ExternalReason.FALLBACK -> "Lo sugirió el intérprete de respaldo."
    ExternalReason.TECHNICAL_FAILURE -> "Falla técnica del proveedor."
    ExternalReason.OFFLINE -> "Sin conexión."
    ExternalReason.UNCLASSIFIED -> "Nada lo clasificó: la persona elige."
    ExternalReason.CLASSIFIED, null -> null
  }

  companion object {
    /** The first stage of a case saved here: [cases] tells them from the Insto Lab's own. */
    const val STAGE = "laboratorio de enrutamiento"

    /**
     * A case for the Insto Lab with the destination the person expected. Saving it teaches nothing: no phrase, structure,
     * destination preference or correction changes; it is only kept to compare later runs (docs/LAB.md).
     */
    fun case(report: Report, expected: LabDecision, version: String, now: Long, id: String): LabCase = LabCase(
      id = id, createdAt = now, version = version,
      kind = if (expected == report.decision) LabKind.PROTECT else LabKind.WRONG_INTENT,
      origin = LabOrigin.TEXT, text = report.text, correctedText = report.text,
      expected = LabOutcome(expected, if (expected == report.decision) report.commands else emptyList()),
      observed = report.outcome, stages = listOf(STAGE, "origen: ${report.origin.label}", "selector: ${report.chosen.name}"),
      provider = report.mode, reasons = listOfNotNull(report.reason), latencyMillis = report.totalMillis)

    /** The cases saved from the routing lab. */
    fun cases(all: List<LabCase>): List<LabCase> = all.filter { it.stages.firstOrNull() == STAGE }

    /** The examples the lab offers (they run through the real system; nothing is predefined for them). */
    val EXAMPLES = listOf(
      "Bajá el volumen al 30 %",
      "Poné una alarma para mañana",
      "Explicame cómo funciona RAG",
      "Revisá los últimos PR de Insto",
      "Consultá cuándo es mi próximo turno médico",
      "Avisame cuando anuncien una muestra nueva",
      "No se lo mandes al Dot",
      "Bajá el volumen y revisá mis correos",
      "Apagá el wifi cuando llegue a casa",
      "Preguntale a ChatGPT cómo funciona esto",
    )

    /**
     * The report in plain text, to copy. Without [includeText] the request's words are left out (they may be private);
     * parameters and the learned match are left out too, since they repeat its data.
     */
    fun text(report: Report, includeText: Boolean): String = buildString {
      appendLine("Laboratorio de enrutamiento — Insto")
      if (includeText) appendLine("Pedido: ${report.text}") else appendLine("Pedido: (omitido)")
      appendLine("Selector: ${report.chosen.name} · Análisis: ${report.mode}")
      appendLine("Origen: ${report.origin.label}")
      appendLine("Decisión: ${report.decision?.label ?: "—"}")
      report.destination?.let { appendLine("Destino: ${if (it == Destination.CHATGPT) "ChatGPT" else "agente"}") }
      report.intent?.let { appendLine("Intent: $it") }
      if (includeText && report.parameters.isNotEmpty()) appendLine("Parámetros: ${report.parameters.joinToString("; ")}")
      report.missing?.let { appendLine("Falta: $it") }
      report.decisionsChoice?.let { appendLine("Decisions: $it" + (report.decisionsProbability?.let { p -> " (probabilidad ${"%.2f".format(java.util.Locale.ROOT, p)})" } ?: "")) }
      if (includeText) report.learnedMatch?.let { appendLine("Aprendido: $it") }
      report.safety?.let { appendLine("Seguridad: $it") }
      report.reason?.let { appendLine("Motivo: $it") }
      report.delivery?.let { appendLine("Entrega: $it") }
      report.availability?.let { appendLine("Disponibilidad: $it") }
      appendLine("Llamadas externas: ${report.externalCalls} · Total: ${report.totalMillis} ms" +
        report.stages.entries.sortedBy { it.key.ordinal }.joinToString("") { " · ${it.key.name.lowercase()} ${it.value} ms" })
    }.trimEnd()
  }
}
