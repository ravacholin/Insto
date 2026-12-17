package com.example.lab

import com.example.lab.DecisionsModelComparison.Case
import com.example.lab.DecisionsModelComparison.Classified
import com.example.lab.DecisionsModelComparison.Model
import com.example.lab.DecisionsModelComparison.Observed
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import org.json.JSONArray
import org.json.JSONObject

/**
 * «Comparación de arquitecturas» (docs/DECISIONS-MULTIDIMENSIONAL.md): the quick test (30 phrases) or the full one
 * (300) over the classic and multidimensional variants, Decision 1 optional. Each phrase is asked of each variant in
 * order and its answer kept in a [Progress] the caller saves after every step, so a cancelled run resumes where it
 * stopped and an answer already paid for is never asked again. Only classifies, inside [Simulation.run].
 *
 * A progress keeps the numbers of each answer and never a phrase: the phrases are the corpus's own.
 */
class ArchitectureComparison(private val models: List<Model>, private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
  enum class Kind(val id: String, val label: String) {
    QUICK("quick", "Prueba rápida"), FULL("full", "Prueba completa");
    val cases: List<Case> get() = if (this == QUICK) ArchitectureCorpus.QUICK else ArchitectureCorpus.FULL
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
  }

  /** One answer: [choice] null is an error. [notes]: how many rules of the multidimensional policy changed it. */
  data class Answer(
    val case: Int, val model: String, val choice: String?, val probability: Double = 0.0, val confidence: Double = 0.0,
    val unconditional: Double = 0.0, val safety: Double = 0.0, val runnerUp: Double = 0.0, val millis: Long = 0,
    val requests: Int = 1, val http: Int = 0, val tokens: Int = 0, val notes: Int = 0,
  )

  data class Progress(val kind: Kind, val models: List<String>, val answers: List<Answer> = emptyList()) {
    val total: Int get() = kind.cases.size * models.size
    val done: Boolean get() = answers.size >= total
    /** The next (phrase, variant) to ask: phrases in order, every variant for one phrase before the next. */
    val next: Pair<Int, Int>? get() = if (done) null else answers.size / models.size to answers.size % models.size
  }

  /**
   * Asks what [progress] still lacks, calling [saved] after each answer. A cancellation propagates after the last
   * saved answer; nothing else is lost.
   */
  suspend fun run(progress: Progress, saved: (Progress) -> Unit = {}): Progress = Simulation.run {
    require(progress.models == models.map { it.name }) { "La corrida guardada usa otras variantes." }
    val cases = progress.kind.cases
    var current = progress
    while (true) {
      val (case, variant) = current.next ?: break
      val model = models[variant]
      val began = clock()
      val (result, trace) = com.example.ai.AiCallTrace.traced { model.classify(cases[case].text) }
      val millis = clock() - began
      val answer = result.getOrNull()?.let { a ->
        val d = a.decision
        Answer(case, model.name, d.choice, d.probability, d.confidence, d.unconditional, d.safetyConfidence, d.runnerUp,
          millis, a.requests, trace.httpCalls, trace.tokens, a.notes.size)
      } ?: Answer(case, model.name, null, millis = millis, http = trace.httpCalls, tokens = trace.tokens)
      current = current.copy(answers = current.answers + answer)
      saved(current)
    }
    current
  }

  companion object {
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
        appendLine(DecisionsModelComparison.text(summaries(progress)))
        val validation = summaries(progress, ArchitectureCorpus.Split.VALIDATION)
        val classic = validation.firstOrNull { schema(it.model) != com.example.phone.DecisionsDimensions.VERSION && it.model.startsWith(progress.models.last().substringBefore(" · ")) }
        val multi = validation.firstOrNull { schema(it.model) == com.example.phone.DecisionsDimensions.VERSION }
        if (progress.done && classic != null && multi != null) {
          appendLine("Criterios de aceptación (mitad de validación):")
          appendLine(AcceptanceCriteria.text(AcceptanceCriteria.evaluate(classic, multi, reviewed, classicRight, multiRight)))
        }
        val recommendations = ThresholdCalibration.recommend(ThresholdCalibration.labSamples(progress, schema))
        if (recommendations.isNotEmpty()) {
          appendLine("Umbrales (mitad de calibración; nada cambia solo):")
          appendLine(ThresholdCalibration.text(recommendations))
        }
      }.trimEnd()

    fun Answer.decision(): SemanticDecision? =
      choice?.let { SemanticDecision(it, probability, confidence, unconditional, safety, runnerUp) }

    fun encode(progress: Progress): String = JSONObject().put("v", 1).put("kind", progress.kind.id)
      .put("models", JSONArray(progress.models))
      .put("answers", JSONArray(progress.answers.map { a ->
        JSONObject().put("case", a.case).put("model", a.model).put("choice", a.choice ?: JSONObject.NULL)
          .put("p", a.probability).put("c", a.confidence).put("u", a.unconditional).put("s", a.safety)
          .put("r", a.runnerUp).put("ms", a.millis).put("req", a.requests).put("http", a.http).put("tok", a.tokens)
          .put("notes", a.notes)
      })).toString()

    /** Null for anything that is not a progress this version wrote: a broken file starts over. */
    fun decode(text: String): Progress? = runCatching {
      val o = JSONObject(text)
      require(o.getInt("v") == 1)
      val kind = Kind.of(o.getString("kind"))!!
      val models = o.getJSONArray("models").let { a -> (0 until a.length()).map(a::getString) }
      val answers = o.getJSONArray("answers").let { a -> (0 until a.length()).map { i ->
        val x = a.getJSONObject(i)
        Answer(x.getInt("case"), x.getString("model"), if (x.isNull("choice")) null else x.getString("choice"),
          x.getDouble("p"), x.getDouble("c"), x.getDouble("u"), x.getDouble("s"), x.getDouble("r"), x.getLong("ms"),
          x.getInt("req"), x.getInt("http"), x.getInt("tok"), x.getInt("notes"))
      } }
      Progress(kind, models, answers).also { p ->
        require(p.answers.size <= p.total && p.answers.withIndex().all { (i, a) ->
          a.case == i / models.size && a.model == models[i % models.size] })
      }
    }.getOrNull()
  }
}
