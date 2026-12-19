package com.example.lab

import com.example.lab.DecisionsModelComparison.Case
import com.example.lab.DecisionsModelComparison.Classified
import com.example.lab.DecisionsModelComparison.Model
import com.example.lab.DecisionsModelComparison.Observed
import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.HealthCode
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * «Comparación de arquitecturas» (docs/DECISIONS-MULTIDIMENSIONAL.md): the quick test (30 phrases) or the full one
 * (300) over the classic and multidimensional variants, Decision 1 optional. Each phrase is asked of each variant in
 * order and its answer kept in a [Progress] the caller saves after every step, so a cancelled run resumes where it
 * stopped and an answer already paid for is never asked again. Only classifies, inside [Simulation.run].
 *
 * A progress keeps the numbers of each answer and never a phrase: the phrases are the corpus's own.
 *
 * Only what the model answered is kept as an answer, or as an error of that phrase (an invalid answer, a rejected or
 * blocked request). A failure that says nothing about the phrase (quota, a suspended circuit, the network, the
 * service) is never recorded: the run waits and asks the same phrase again, and after [MAX_WAITS] waits in a row it
 * stops with [Paused], so «Reanudar» asks it later; so does a failure waiting cannot fix (the key). Each model is paced
 * under [tokensPerMinute] (the free tier allows 50 000 per model and minute; classic and multidimensional share
 * Decision 2's).
 */
class ArchitectureComparison(
  private val models: List<Model>,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val sleep: suspend (Long) -> Unit = { delay(it) },
  /**
   * Holds the next request while an interactive one is in progress ([com.example.ai.InteractivePriority]); false
   * when the wait ran out with one still going: the run waits again, never asks next to it.
   */
  private val yieldToInteractive: suspend () -> Boolean = { com.example.ai.InteractivePriority.awaitIdle() },
  private val tokensPerMinute: Int = TOKENS_PER_MINUTE,
  /** What the run is waiting for, null once it asks again: for the screen. */
  private val waiting: (String?) -> Unit = {},
) {
  /** The run stopped without losing anything: [reason] says why; what was answered is saved. */
  class Paused(val reason: String) : Exception(reason)
  enum class Kind(val id: String, val label: String) {
    QUICK("quick", "Prueba rápida"), FULL("full", "Prueba completa");
    val cases: List<Case> get() = if (this == QUICK) ArchitectureCorpus.QUICK else ArchitectureCorpus.FULL
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
  }

  /**
   * One answer: [choice] null is an error of that phrase, [failure] its kind. [notes]: how many rules of the
   * multidimensional policy changed it, [rules] which ones (their fixed labels), [dimensions] what the multidimensional
   * schema answered, in short: to see why a phrase failed.
   */
  data class Answer(
    val case: Int, val model: String, val choice: String?, val probability: Double = 0.0, val confidence: Double = 0.0,
    val unconditional: Double = 0.0, val safety: Double = 0.0, val runnerUp: Double = 0.0, val millis: Long = 0,
    val requests: Int = 1, val http: Int = 0, val tokens: Int = 0, val notes: Int = 0, val failure: String? = null,
    val rules: List<String> = emptyList(), val dimensions: String? = null,
  )

  /** What a failed classification means for the run. */
  internal sealed interface Failure {
    /** The model's own answer to that phrase: kept as its error. */
    data class Record(val label: String) : Failure
    /** Says nothing about the phrase: wait [millis] and ask again. */
    data class Retry(val label: String, val millis: Long) : Failure
    /** Waiting will not help (the key, a model the key cannot reach): stop and keep what was answered. */
    data class Stop(val reason: String) : Failure
  }

  data class Progress(val kind: Kind, val models: List<String>, val answers: List<Answer> = emptyList()) {
    val total: Int get() = kind.cases.size * models.size
    val done: Boolean get() = answers.size >= total
    /** The next (phrase, variant) to ask: phrases in order, every variant for one phrase before the next. */
    val next: Pair<Int, Int>? get() = if (done) null else answers.size / models.size to answers.size % models.size
  }

  /**
   * Asks what [progress] still lacks, calling [saved] after each answer. A cancellation propagates after the last
   * saved answer, and so does [Paused]; nothing else is lost.
   */
  suspend fun run(progress: Progress, saved: (Progress) -> Unit = {}): Progress = Simulation.run {
    require(progress.models == models.map { it.name }) { "La corrida guardada usa otras variantes." }
    val cases = progress.kind.cases
    val spent = HashMap<String, ArrayDeque<Pair<Long, Int>>>()
    val lastTokens = HashMap<String, Int>()
    var current = progress
    while (true) {
      val (case, variant) = current.next ?: break
      val model = models[variant]
      val window = spent.getOrPut(poolOf(model.name)) { ArrayDeque() }
      var waits = 0
      var answer: Answer? = null
      while (answer == null) {
        pace(window, lastTokens[model.name] ?: 0)
        // A request the person waits for goes first: the comparison holds its next one meanwhile, however long it
        // lasts. Waiting for the person is not a provider failure: it never counts towards [MAX_WAITS].
        if (!yieldToInteractive()) {
          waiting("Un pedido en curso tiene prioridad. Esperando que termine…")
          try { while (!yieldToInteractive()) Unit } finally { waiting(null) }
        }
        val began = clock()
        val (result, trace) = com.example.ai.AiCallTrace.traced {
          com.example.ai.InteractivePriority.background { model.classify(cases[case].text) }
        }
        val millis = clock() - began
        // Not sent: an interactive request began between the wait and the send. Ask the same phrase again.
        if (result.exceptionOrNull() is com.example.ai.InteractivePriority.Busy) continue
        if (trace.tokens > 0) window.addLast(clock() to trace.tokens)
        val classified = result.getOrNull()
        if (classified != null) {
          if (trace.tokens > 0) lastTokens[model.name] = trace.tokens
          val d = classified.decision
          answer = Answer(case, model.name, d.choice, d.probability, d.confidence, d.unconditional, d.safetyConfidence,
            d.runnerUp, millis, classified.requests, trace.httpCalls, trace.tokens, classified.notes.size,
            rules = classified.notes, dimensions = d.dimensions?.let(::describe))
          continue
        }
        when (val failure = failureOf(result.exceptionOrNull())) {
          is Failure.Record -> answer = Answer(case, model.name, null, millis = millis, http = trace.httpCalls,
            tokens = trace.tokens, failure = failure.label)
          is Failure.Stop -> throw Paused(failure.reason)
          is Failure.Retry -> {
            if (++waits > MAX_WAITS) throw Paused("${failure.label}: Google siguió sin responder después de " +
              "$MAX_WAITS esperas. Lo respondido está guardado; reanudala más tarde.")
            waiting("${failure.label}. Esperando ${seconds(failure.millis)} s antes de reintentar…")
            try { sleep(failure.millis) } finally { waiting(null) }
          }
        }
      }
      current = current.copy(answers = current.answers + answer)
      saved(current)
    }
    current
  }

  /** Waits until [estimate] more tokens fit in the model's last minute. */
  private suspend fun pace(window: ArrayDeque<Pair<Long, Int>>, estimate: Int) {
    while (true) {
      val now = clock()
      while (window.isNotEmpty() && now - window.first().first >= MINUTE) window.removeFirst()
      if (window.isEmpty() || window.sumOf { it.second } + estimate <= tokensPerMinute) return
      val wait = window.first().first + MINUTE - now
      waiting("Respetando el límite de tokens por minuto de Google. Esperando ${seconds(wait)} s…")
      try { sleep(wait) } finally { waiting(null) }
    }
  }

  companion object {
    /** Below the free tier's 50 000 tokens per model and minute, with room for what the estimate misses. */
    const val TOKENS_PER_MINUTE = 40_000
    /** Waits in a row for one phrase before the run pauses. */
    const val MAX_WAITS = 6
    /** The share of a variant's phrases that must have a valid answer for the report to judge it. */
    const val MIN_ANSWERED = .9
    private const val MINUTE = 60_000L
    private const val QUOTA_WAIT = 61_000L
    private const val CIRCUIT_WAIT = 31_000L

    private fun seconds(millis: Long) = (millis + 999) / 1000

    /** Variants of one model share its quota: «Gemini Decision 2 · clásica» and «… · multidimensional». */
    internal fun poolOf(variant: String) = variant.substringBefore(" · ")

    internal fun failureOf(error: Throwable?): Failure {
      val e = error as? DecisionException ?: return Failure.Stop("No se pudo consultar el modelo: " +
        "${error?.message ?: error?.let { it::class.simpleName } ?: "sin detalle"}. Lo respondido está guardado.")
      return when {
        e.operationalCode == HealthCode.SAFETY_BLOCK -> Failure.Record("bloqueo de seguridad")
        e.operationalCode == HealthCode.CIRCUIT_OPEN -> Failure.Retry("Pedidos suspendidos por un momento", CIRCUIT_WAIT)
        else -> when (e.kind) {
          GeminiFailureKind.INVALID_RESPONSE -> Failure.Record("respuesta inválida")
          GeminiFailureKind.INVALID_REQUEST -> Failure.Record("pedido rechazado")
          GeminiFailureKind.QUOTA -> Failure.Retry("Cuota por minuto agotada", maxOf(e.retryAfterMillis ?: 0, QUOTA_WAIT))
          GeminiFailureKind.NETWORK -> Failure.Retry("Sin conexión", e.retryAfterMillis ?: 10_000)
          GeminiFailureKind.SERVER -> Failure.Retry("Problema temporal de Google", e.retryAfterMillis ?: 15_000)
          GeminiFailureKind.TIMEOUT -> Failure.Retry("Google tardó demasiado", 10_000)
          GeminiFailureKind.AUTH, GeminiFailureKind.UNAVAILABLE ->
            Failure.Stop("${e.message ?: e.kind.label} Lo respondido está guardado.")
        }
      }
    }

    fun start(kind: Kind, models: List<Model>) = Progress(kind, models.map { it.name })

    /** The same summary as the Decision 1 / Decision 2 comparison, per variant, from what was answered. */
    fun summaries(progress: Progress, split: ArchitectureCorpus.Split? = null): List<DecisionsModelComparison.Summary> {
      val cases = progress.kind.cases
      return progress.models.map { name ->
        DecisionsModelComparison.summary(name, progress.answers.filter { it.model == name }
          .filter { split == null || ArchitectureCorpus.splitOf(cases[it.case]) == split }
          .map { a -> Observed(cases[a.case], a.decision()?.let { Classified(it, a.requests, List(a.notes) { "" }) },
            a.millis, a.http, a.tokens) })
      }
    }

    /**
     * The whole report: every variant on all phrases, then on the validation half only, the acceptance criteria
     * (classic against multidimensional on Decision 2) and the threshold recommendations from the calibration half.
     * [reviewed], [classicRight] and [multiRight]: the real shadow data the person reviewed, kept apart.
     */
    fun report(progress: Progress, schema: (String) -> String, reviewed: Int = 0, classicRight: Int = 0, multiRight: Int = 0): String =
      buildString {
        appendLine("${progress.kind.label} · ${progress.answers.size}/${progress.total} respuestas" +
          (if (progress.done) "" else " (incompleta)") + " · datos de prueba, no tráfico real")
        val all = summaries(progress)
        appendLine(DecisionsModelComparison.text(all))
        progress.answers.filter { it.choice == null }.groupBy { it.model }.forEach { (model, errors) ->
          appendLine("$model · errores por causa: " + errors.groupingBy { it.failure ?: "sin detalle" }.eachCount()
            .entries.joinToString(" · ") { (cause, n) -> "$cause $n" })
        }
        failures(progress).takeIf { it.isNotEmpty() }?.let { appendLine(it) }
        val thin = all.filter { it.cases > 0 && answered(it) < MIN_ANSWERED }
        thin.forEach { s -> appendLine("⚠ ${s.model}: datos insuficientes, solo ${(answered(s) * 100).toInt()} % de " +
          "respuestas válidas (mínimo ${(MIN_ANSWERED * 100).toInt()} %). No sirve para comparar.") }
        val validation = summaries(progress, ArchitectureCorpus.Split.VALIDATION)
        val classic = validation.firstOrNull { schema(it.model) != com.example.phone.DecisionsDimensions.VERSION && it.model.startsWith(progress.models.last().substringBefore(" · ")) }
        val multi = validation.firstOrNull { schema(it.model) == com.example.phone.DecisionsDimensions.VERSION }
        if (progress.done && classic != null && multi != null) {
          appendLine("Criterios de aceptación (mitad de validación):")
          if (thin.isNotEmpty()) appendLine("Sin evaluar: hay variantes con datos insuficientes.")
          else appendLine(AcceptanceCriteria.text(AcceptanceCriteria.evaluate(classic, multi, reviewed, classicRight, multiRight)))
        }
        val recommendations = ThresholdCalibration.recommend(ThresholdCalibration.labSamples(progress, schema))
        if (recommendations.isNotEmpty()) {
          appendLine("Umbrales (mitad de calibración; nada cambia solo):")
          appendLine(ThresholdCalibration.text(recommendations))
        }
      }.trimEnd()

    /** How many failed phrases the report lists per variant. */
    const val MAX_LISTED = 40

    private fun p(value: Double) = "%.2f".format(java.util.Locale.ROOT, value).removePrefix("0")

    /** The multidimensional answer in one line: the two choices and the P(yes) of each other question. */
    internal fun describe(d: com.example.phone.DecisionDimensions): String =
      "destino ${d.destinationChoice} ${p(d.destinationProbability())} · acción ${d.intentChoice} ${p(d.intentProbability())} · " +
        "pedido ${p(d.request)} · prohibición ${p(d.prohibition)} · condición ${p(d.condition)} · " +
        "varias ${p(d.compound)} · contexto ${p(d.needsContext)}"

    /**
     * Per variant: how often each rule of the multidimensional policy fired and how many of those answers ended wrong,
     * then each phrase whose category was wrong (a phrase of the corpus, never one of yours) with what was expected,
     * what came back, the rules and the dimensions.
     */
    fun failures(progress: Progress): String = buildString {
      val cases = progress.kind.cases
      fun right(a: Answer) = a.choice != null && com.example.phone.CapabilityCatalog.canonical(a.choice) ==
        com.example.phone.CapabilityCatalog.canonical(cases[a.case].choice)
      for (model in progress.models) {
        val answers = progress.answers.filter { it.model == model && it.choice != null }
        val fired = answers.flatMap { a -> a.rules.distinct().map { it to right(a) } }.groupBy({ it.first }, { it.second })
        if (fired.isNotEmpty()) appendLine("$model · reglas de la política: " + fired.entries.sortedByDescending { it.value.size }
          .joinToString(" · ") { (rule, outcomes) -> "$rule ${outcomes.size} (${outcomes.count { !it }} incorrectas)" })
        val wrong = answers.filterNot(::right)
        if (wrong.isEmpty()) continue
        appendLine("$model · frases falladas (${wrong.size}):")
        wrong.take(MAX_LISTED).forEach { a ->
          val case = cases[a.case]
          appendLine("  • «${case.text}» (${case.group.label}) · esperada ${case.choice} · obtuvo ${a.choice}" +
            " (${p(minOf(a.probability, a.confidence))})" +
            (if (a.rules.isNotEmpty()) " · regla: ${a.rules.joinToString(", ")}" else "") +
            (a.dimensions?.let { " · $it" } ?: ""))
        }
        if (wrong.size > MAX_LISTED) appendLine("  … y ${wrong.size - MAX_LISTED} más")
      }
    }.trimEnd()

    private fun answered(s: DecisionsModelComparison.Summary) = (s.cases - s.errors).toDouble() / s.cases

    fun Answer.decision(): SemanticDecision? =
      choice?.let { SemanticDecision(it, probability, confidence, unconditional, safety, runnerUp) }

    fun encode(progress: Progress): String = JSONObject().put("v", 2).put("kind", progress.kind.id)
      .put("models", JSONArray(progress.models))
      .put("answers", JSONArray(progress.answers.map { a ->
        JSONObject().put("case", a.case).put("model", a.model).put("choice", a.choice ?: JSONObject.NULL)
          .put("p", a.probability).put("c", a.confidence).put("u", a.unconditional).put("s", a.safety)
          .put("r", a.runnerUp).put("ms", a.millis).put("req", a.requests).put("http", a.http).put("tok", a.tokens)
          .put("notes", a.notes).apply {
            a.failure?.let { put("err", it) }
            if (a.rules.isNotEmpty()) put("rules", JSONArray(a.rules))
            a.dimensions?.let { put("dims", it) }
          }
      })).toString()

    /**
     * Null for anything that is not a progress this version wrote: a broken file starts over. A version 1 run is kept
     * only without errors: that version recorded a quota or a suspended circuit as an error of the phrase.
     */
    fun decode(text: String): Progress? = runCatching {
      val o = JSONObject(text)
      val version = o.getInt("v")
      require(version == 2 || version == 1)
      val kind = Kind.of(o.getString("kind"))!!
      val models = o.getJSONArray("models").let { a -> (0 until a.length()).map(a::getString) }
      val answers = o.getJSONArray("answers").let { a -> (0 until a.length()).map { i ->
        val x = a.getJSONObject(i)
        Answer(x.getInt("case"), x.getString("model"), if (x.isNull("choice")) null else x.getString("choice"),
          x.getDouble("p"), x.getDouble("c"), x.getDouble("u"), x.getDouble("s"), x.getDouble("r"), x.getLong("ms"),
          x.getInt("req"), x.getInt("http"), x.getInt("tok"), x.getInt("notes"), x.optString("err").ifEmpty { null },
          x.optJSONArray("rules")?.let { r -> (0 until r.length()).map(r::getString) } ?: emptyList(),
          x.optString("dims").ifEmpty { null })
      } }
      require(version == 2 || answers.all { it.choice != null })
      Progress(kind, models, answers).also { p ->
        require(p.answers.size <= p.total && p.answers.withIndex().all { (i, a) ->
          a.case == i / models.size && a.model == models[i % models.size] })
      }
    }.getOrNull()
  }
}
