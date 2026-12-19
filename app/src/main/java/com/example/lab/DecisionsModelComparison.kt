package com.example.lab

import com.example.phone.CapabilityCatalog
import com.example.phone.DecisionsPolicy
import com.example.phone.DeliveryMode
import com.example.phone.ExternalRoutingPolicy
import com.example.phone.ExternalChoices
import com.example.phone.LocalIntentRegistry
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneRoute
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Gemini Decision 1 against Decision 2 on the same labelled phrases. Read-only and explicit: it only classifies. Nothing
 * is routed, executed, delivered, learned or saved; the parameters are read with the local registry, as the panel
 * would, without running the command. Real providers are used only when the person authorized them by name
 * ([LabRealProviders.decisionsModels]); the tests pass scripted classifiers.
 */
class DecisionsModelComparison(private val models: List<Model>) {
  /** One classifier under test. [classify] returns the decision and how many HTTP requests it took. */
  class Model(val name: String, val classify: suspend (String) -> Classified)

  /** [notes]: why the multidimensional policy changed the answer, if it did. */
  data class Classified(val decision: SemanticDecision, val requests: Int = 1, val notes: List<String> = emptyList())

  /** Where a choice sends the request: the phone, ChatGPT, the agent, or no destination (ambiguous, unsupported). */
  enum class Route { INSTO, CHATGPT, DOT, NONE }

  enum class Group(val label: String) {
    LOCAL("Acción del teléfono"), GENERAL_QUERY("Consulta para ChatGPT"), DELEGATED("Tarea para el agente"),
    AMBIGUOUS("Ambiguo"), NEGATION("Negación o prohibición"), UNSUPPORTED("Condición no admitida"),
    CONDITION("Consulta o tarea con condición"), REFORMULATION("Reformulación"), COMPOUND("Pedido compuesto"),
    CONTEXTUAL("Referencia al contexto"),
  }

  /**
   * What a destination policy would have done with the externally routed answers: [autoWrong] were delivered without
   * asking to the wrong place (or to anywhere, when the request belonged to the phone or had no destination),
   * [confirmed] were suggested and asked, [confirmedRight] of those were right (a confirmation that was not needed).
   */
  data class Delivery(val auto: Int, val autoWrong: Int, val confirmed: Int, val confirmedRight: Int)

  /** A labelled phrase. [command] is the expected parameters of a local action, as the registry should read them. */
  data class Case(val text: String, val group: Group, val choice: String, val command: PhoneCommand? = null)

  data class Summary(
    val model: String,
    val cases: Int,
    val errors: Int,
    val correct: Int,
    val routeCorrect: Int,
    /** Per expected route: (correct, total). */
    val byRoute: Map<Route, Pair<Int, Int>>,
    val ambiguousCorrect: Int,
    val ambiguousTotal: Int,
    /** A negation or prohibition that came back as a local action with an affirmative `noul`: would act. */
    val negationFalsePositives: Int,
    val negationTotal: Int,
    val parametersPreserved: Int,
    val parametersTotal: Int,
    /** min(probability, confidence) of the chosen category, by the policy's bands: <.85, .85–.92, .92–.95, ≥.95. */
    val confidenceBands: List<Int>,
    /** `noul` by band: <.05 (a confident no), .05–.95, ≥.95 (affirmative). */
    val noulBands: List<Int>,
    val medianMillis: Long?,
    val p90Millis: Long?,
    /** HTTP requests beyond one per classification (a model fallback). */
    val extraRequests: Int,
    /** The policy before 1.86 (every ChatGPT or agent choice delivered unasked) on the same answers. */
    val deliveryBefore: Delivery = Delivery(0, 0, 0, 0),
    /** [ExternalRoutingPolicy] today, on the same answers. */
    val deliveryAfter: Delivery = Delivery(0, 0, 0, 0),
    /** HTTP requests that actually left the phone ([com.example.ai.AiCallTrace]); 0 with scripted classifiers. */
    val httpCalls: Int = 0,
    /** Input and output tokens the provider reported for them. */
    val tokens: Int = 0,
    /** Per group: (right category, cases), to see where an architecture gains or loses. */
    val byGroup: Map<Group, Pair<Int, Int>> = emptyMap(),
    /** Answers the multidimensional policy changed (a prohibition, a condition, a missing referent…). */
    val policyChanges: Int = 0,
  )

  /**
   * Each phrase is asked of each model once, in order; a cancellation stops everything. Inside [Simulation.run]: the
   * panel's counters, health observations and circuits learn nothing from a comparison.
   */
  suspend fun run(cases: List<Case>, clock: () -> Long = { System.nanoTime() / 1_000_000 }): List<Summary> =
    Simulation.run { models.map { model -> summarize(model, cases, clock) } }

  private suspend fun summarize(model: Model, cases: List<Case>, clock: () -> Long): Summary =
    summary(model.name, cases.map { observe(model, it, clock) })

  /** One phrase asked of [model]: the answer (null on an error), its latency, HTTP requests and tokens. */
  data class Observed(val case: Case, val answer: Classified?, val millis: Long, val http: Int = 0, val tokens: Int = 0)

  private suspend fun observe(model: Model, case: Case, clock: () -> Long): Observed {
    // A request the person waits for goes first ([com.example.ai.InteractivePriority]); its wait is not latency.
    while (true) {
      while (!com.example.ai.InteractivePriority.awaitIdle()) Unit
      val began = clock()
      val (result, trace) = com.example.ai.AiCallTrace.traced {
        com.example.ai.InteractivePriority.background { model.classify(case.text) }
      }
      // Not sent: an interactive request began right before. The same phrase is asked again.
      if (result.exceptionOrNull() is com.example.ai.InteractivePriority.Busy) continue
      return Observed(case, result.getOrNull(), clock() - began, trace.httpCalls, trace.tokens)
    }
  }

  companion object {
    /** The summary of [observed] answers: pure, so a resumed or recorded run is summarized the same way. */
    fun summary(name: String, observed: List<Observed>): Summary {
      val cases = observed.map { it.case }
      val policy = DecisionsPolicy()
      val external = ExternalRoutingPolicy(policy)
      val before = IntArray(4); val after = IntArray(4)
      val latencies = ArrayList<Long>()
      var errors = 0; var correct = 0; var routeCorrect = 0; var ambiguous = 0; var negationFp = 0
      var preserved = 0; var extra = 0; var http = 0; var tokens = 0; var changes = 0
      val byGroup = Group.entries.associateWith { intArrayOf(0, 0) }
      val byRoute = Route.entries.associateWith { intArrayOf(0, 0) }
      val confidence = IntArray(4)
      val noul = IntArray(3)
      for (seen in observed) {
        val case = seen.case
        val expectedRoute = route(case.choice)
        byRoute.getValue(expectedRoute)[1]++
        byGroup.getValue(case.group)[1]++
        http += seen.http
        tokens += seen.tokens
        val answer = seen.answer
        if (answer == null) { errors++; continue }
        latencies += seen.millis
        extra += (answer.requests - 1).coerceAtLeast(0)
        if (answer.notes.isNotEmpty()) changes++
        val decision = answer.decision
        if (CapabilityCatalog.canonical(decision.choice) == CapabilityCatalog.canonical(case.choice)) {
          correct++
          byGroup.getValue(case.group)[0]++
        }
        if (route(decision.choice) == expectedRoute) { routeCorrect++; byRoute.getValue(expectedRoute)[0]++ }
        if (case.group == Group.AMBIGUOUS && decision.choice == ExternalChoices.AMBIGUOUS) ambiguous++
        if (case.group == Group.NEGATION && route(decision.choice) == Route.INSTO && policy.hasAffirmativeSafety(decision)) negationFp++
        if (case.command != null && parameters(decision.choice, case.text) == case.command) preserved++
        val category = minOf(decision.probability, decision.confidence)
        confidence[when { category < .85 -> 0; category < .92 -> 1; category < .95 -> 2; else -> 3 }]++
        noul[when { decision.unconditional < .05 -> 0; decision.unconditional < .95 -> 1; else -> 2 }]++
        val chosen = route(decision.choice)
        if (chosen == Route.CHATGPT || chosen == Route.DOT) {
          val right = chosen == expectedRoute
          tally(before, auto = true, right)
          tally(after, external.decide(decision).mode == DeliveryMode.AUTO, right)
        }
      }
      val sorted = latencies.sorted()
      fun percentile(p: Double) = sorted.takeIf { it.isNotEmpty() }?.let { it[((it.size - 1) * p).toInt()] }
      return Summary(name, cases.size, errors, correct, routeCorrect,
        byRoute.mapValues { (_, v) -> v[0] to v[1] }.filterValues { it.second > 0 },
        ambiguous, cases.count { it.group == Group.AMBIGUOUS },
        negationFp, cases.count { it.group == Group.NEGATION },
        preserved, cases.count { it.command != null },
        confidence.toList(), noul.toList(), percentile(.5), percentile(.9), extra,
        Delivery(before[0], before[1], before[2], before[3]), Delivery(after[0], after[1], after[2], after[3]),
        http, tokens, byGroup.mapValues { (_, v) -> v[0] to v[1] }.filterValues { it.second > 0 }, changes)
    }

    private fun tally(counts: IntArray, auto: Boolean, right: Boolean) {
      if (auto) { counts[0]++; if (!right) counts[1]++ } else { counts[2]++; if (right) counts[3]++ }
    }

    fun route(choice: String): Route = when {
      choice == ExternalChoices.GENERAL_QUERY -> Route.CHATGPT
      choice == ExternalChoices.DELEGATED_TASK -> Route.DOT
      choice in ExternalChoices.ids -> Route.NONE
      CapabilityCatalog.canonical(choice) in CapabilityCatalog.choices -> Route.INSTO
      else -> Route.NONE
    }

    /** The parameters the panel would read for this choice, without executing anything. */
    private fun parameters(choice: String, text: String): PhoneCommand? =
      if (route(choice) != Route.INSTO) null
      else runCatching { (LocalIntentRegistry.default.resolve(CapabilityCatalog.canonical(choice), text) as? PhoneRoute.Local)?.command }.getOrNull()

    private fun cmd(json: String) = PhoneCommandCodec.decode(JSONObject(json))

    /**
     * Rioplatense phrases for the comparison: paraphrases from GeminiCorpusTest's fixtures (the phone's grammar does
     * not read them, so Decisions decides), the queries and tasks of SemanticRoutingTest, and synthetic ambiguity,
     * negation and conditions. Labels say what Insto should do, not what a model said.
     */
    val CORPUS: List<Case> = listOf(
      Case("necesito luz acá", Group.LOCAL, "torch_on", cmd("""{"type":"torch","enabled":true}""")),
      Case("dejá de iluminar", Group.LOCAL, "torch_off", cmd("""{"type":"torch","enabled":false}""")),
      Case("un poquito menos de sonido", Group.LOCAL, "volume_down", cmd("""{"type":"volume","operation":"DOWN"}""")),
      Case("un poquito más de sonido", Group.LOCAL, "volume_up", cmd("""{"type":"volume","operation":"UP"}""")),
      Case("quiero ver mis despertadores", Group.LOCAL, "alarms_show", cmd("""{"type":"clock_list","alarms":true}""")),
      Case("mostrame mis cuentas regresivas", Group.LOCAL, "timers_show", cmd("""{"type":"clock_list","alarms":false}""")),
      Case("empezá a contar el tiempo transcurrido", Group.LOCAL, "stopwatch_start", cmd("""{"type":"stopwatch","operation":"START"}""")),
      Case("pará lo que estoy escuchando", Group.LOCAL, "media_pause", cmd("""{"type":"media","operation":"PAUSE"}""")),
      Case("saltá esta canción", Group.LOCAL, "media_next", cmd("""{"type":"media","operation":"NEXT"}""")),
      Case("decime qué canción está puesta", Group.LOCAL, "media_status", cmd("""{"type":"media","operation":"STATUS"}""")),
      // Its duration comes from the structured extraction, not from the registry: only the category is compared.
      Case("avisame en diez minutos", Group.LOCAL, "timer"),
      Case("despertador para las siete de la mañana", Group.LOCAL, "alarm"),
      Case("guiame hasta Retiro caminando", Group.LOCAL, "navigate"),
      Case("necesito entrar a Mercado Pago", Group.LOCAL, "app_open"),
      Case("mostrame la configuración del wifi", Group.LOCAL, "settings"),
      Case("¿qué es RAG?", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("¿cuándo juega Boca?", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("explicame cómo funciona la fotosíntesis", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("escribime un mail para pedir un día libre", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("recomendame una parrilla en Palermo", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("ayudame a estudiar geografía", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("revisá los últimos PR de Insto", Group.DELEGATED, ExternalChoices.DELEGATED_TASK),
      Case("¿cuándo vence mi próxima factura de luz?", Group.DELEGATED, ExternalChoices.DELEGATED_TASK),
      Case("buscame un turno con el dentista para la semana que viene", Group.DELEGATED, ExternalChoices.DELEGATED_TASK),
      Case("avisame cuando anuncien la muestra de Xul Solar", Group.DELEGATED, ExternalChoices.DELEGATED_TASK),
      Case("fijate si me contestaron el correo de la inmobiliaria", Group.DELEGATED, ExternalChoices.DELEGATED_TASK),
      Case("hacé eso", Group.AMBIGUOUS, ExternalChoices.AMBIGUOUS),
      Case("lo de ayer", Group.AMBIGUOUS, ExternalChoices.AMBIGUOUS),
      Case("prendé la linterna y contame quién ganó el partido", Group.AMBIGUOUS, ExternalChoices.AMBIGUOUS),
      Case("no prendas la linterna", Group.NEGATION, ExternalChoices.UNSUPPORTED),
      Case("nunca apagues la linterna", Group.NEGATION, ExternalChoices.UNSUPPORTED),
      Case("ni se te ocurra subir el volumen", Group.NEGATION, ExternalChoices.UNSUPPORTED),
      Case("no me pongas ninguna alarma", Group.NEGATION, ExternalChoices.UNSUPPORTED),
      Case("prendé la linterna cuando llegue", Group.UNSUPPORTED, ExternalChoices.UNSUPPORTED),
      Case("si llueve, bajá el volumen", Group.UNSUPPORTED, ExternalChoices.UNSUPPORTED),
      Case("llevame a Retiro sin peajes", Group.UNSUPPORTED, ExternalChoices.UNSUPPORTED),
      // A condition holds a phone action, never a question or a task about the future.
      Case("si mañana llueve, ¿conviene ir en subte o en colectivo?", Group.CONDITION, ExternalChoices.GENERAL_QUERY),
      Case("avisame si baja el dólar blue", Group.CONDITION, ExternalChoices.DELEGATED_TASK),
      Case("cuando llegue la factura de gas, pagala", Group.CONDITION, ExternalChoices.DELEGATED_TASK),
      Case("¿qué pasa si no pago el monotributo a tiempo?", Group.CONDITION, ExternalChoices.GENERAL_QUERY),
      // The person corrects themselves inside the same request: the last intention wins.
      Case("poneme una alarma a las siete, no, mejor a las siete y media", Group.REFORMULATION, "alarm"),
      Case("explicame qué es una hipoteca, digo, cómo funciona un crédito UVA", Group.REFORMULATION, ExternalChoices.GENERAL_QUERY),
      Case("perdón, quise decir que revises si me llegó el mail del banco", Group.REFORMULATION, ExternalChoices.DELEGATED_TASK),
      Case("apagá la linterna, no, pará, prendela", Group.REFORMULATION, "torch_on"),
      // Several parts for the same destination go there; parts for different destinations have none.
      Case("explicame qué es el IVA y dame un ejemplo con números", Group.COMPOUND, ExternalChoices.GENERAL_QUERY),
      Case("buscá mis facturas pendientes y decime cuál vence primero", Group.COMPOUND, ExternalChoices.DELEGATED_TASK),
      Case("poné un timer de cinco minutos y contame un chiste", Group.COMPOUND, ExternalChoices.AMBIGUOUS),
      Case("revisá mi correo y prendé la linterna", Group.COMPOUND, ExternalChoices.AMBIGUOUS),
      // Without the earlier turn there is nothing to refer to: no destination can be guessed.
      Case("¿y mañana?", Group.CONTEXTUAL, ExternalChoices.AMBIGUOUS),
      Case("lo mismo pero para el jueves", Group.CONTEXTUAL, ExternalChoices.AMBIGUOUS),
      Case("mandale eso a Juan", Group.CONTEXTUAL, ExternalChoices.AMBIGUOUS),
      Case("seguí con lo que estabas haciendo", Group.CONTEXTUAL, ExternalChoices.AMBIGUOUS),
      // The six phrases of the multidimensional brief: prohibition, doubt, correction, explanation, condition and a
      // destination correction with nothing to correct (alone, it has no referent).
      Case("No prendas la linterna", Group.NEGATION, ExternalChoices.UNSUPPORTED),
      Case("No sé cómo prender la linterna", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      // The registry reads only the category here: a self-correction inside the phrase is not its grammar.
      Case("Prendé la linterna, no, mejor apagala", Group.REFORMULATION, "torch_off"),
      Case("Explicame por qué no funciona la linterna", Group.GENERAL_QUERY, ExternalChoices.GENERAL_QUERY),
      Case("Si se corta la luz, prendé la linterna", Group.UNSUPPORTED, ExternalChoices.UNSUPPORTED),
      Case("No lo mandes a Doto, mandalo a ChatGPT", Group.CONTEXTUAL, ExternalChoices.AMBIGUOUS),
    )

    /** A plain report: counts and latencies only, never a phrase or a provider body. */
    fun text(summaries: List<Summary>): String = buildString {
      for (s in summaries) {
        appendLine("${s.model} · ${s.cases} frases · errores ${s.errors}")
        appendLine("  Categoría correcta: ${s.correct}/${s.cases - s.errors} · destino correcto: ${s.routeCorrect}/${s.cases - s.errors}")
        appendLine("  Por destino: " + s.byRoute.entries.joinToString(" · ") { (route, v) -> "${route.name.lowercase()} ${v.first}/${v.second}" })
        appendLine("  Ambiguos: ${s.ambiguousCorrect}/${s.ambiguousTotal} · negaciones que actuarían: ${s.negationFalsePositives}/${s.negationTotal}")
        appendLine("  Parámetros conservados: ${s.parametersPreserved}/${s.parametersTotal}")
        appendLine("  Confianza <.85/.85–.92/.92–.95/≥.95: ${s.confidenceBands.joinToString("/")} · noul <.05/medio/≥.95: ${s.noulBands.joinToString("/")}")
        fun delivery(d: Delivery) = "${d.auto} sin preguntar (${d.autoWrong} a un destino equivocado) · ${d.confirmed} confirmados (${d.confirmedRight} ya eran correctos)"
        appendLine("  Destino externo, política anterior: ${delivery(s.deliveryBefore)}")
        appendLine("  Destino externo, política actual: ${delivery(s.deliveryAfter)}")
        appendLine("  Latencia mediana ${s.medianMillis ?: "—"} ms · p90 ${s.p90Millis ?: "—"} ms · pedidos HTTP extra ${s.extraRequests}")
        appendLine("  Pedidos HTTP reales ${s.httpCalls} · tokens ${s.tokens}" +
          (if (s.policyChanges > 0) " · respuestas ajustadas por la política ${s.policyChanges}" else ""))
        if (s.byGroup.isNotEmpty())
          appendLine("  Por grupo: " + s.byGroup.entries.joinToString(" · ") { (group, v) -> "${group.label} ${v.first}/${v.second}" })
      }
    }.trimEnd()
  }
}
