package com.example.lab

import com.example.lab.DecisionsModelComparison.Route

/**
 * Recalibration of the Decisions thresholds (0,85 verification, 0,92 simple, 0,95 high risk; DecisionsPolicy) per
 * model, schema, evaluation, destination and risk (docs/DECISIONS-MULTIDIMENSIONAL.md, «Calibración»). It only
 * recommends: nothing here changes a threshold, and a group with too few samples keeps its current one.
 *
 * Samples of different [Source]s are never mixed: a simulated or Lab answer says nothing about real traffic.
 */
object ThresholdCalibration {
  enum class Source(val label: String) { LAB("Laboratorio"), SHADOW("modo sombra (real)") }
  enum class Evaluation(val label: String) { CATEGORY("categoría"), UNCONDITIONAL("sin condición") }
  enum class Risk(val label: String) { LOW("riesgo bajo"), HIGH("riesgo alto") }

  /** [destination] null: every destination together (see [recommend]). */
  data class Key(val source: Source, val model: String, val schema: String, val evaluation: Evaluation,
    val destination: Route?, val risk: Risk)

  /** [score]: the probability (or `noul`) the threshold is compared with; [correct]: the answer was the expected one. */
  data class Sample(val key: Key, val score: Double, val correct: Boolean)

  data class Recommendation(
    val key: Key, val samples: Int, val current: Double, val precisionAtCurrent: Double?,
    /** Null: keep [current] (too few samples, or no threshold reaches the target precision). */
    val recommended: Double?, val reason: String,
  )

  /** Fewer samples than this in a group never move its threshold. */
  const val MIN_SAMPLES = 40
  /** At least this many answers must pass a recommended threshold for its precision to mean anything. */
  const val MIN_ACCEPTED = 10

  /** The thresholds in force: the same numbers DecisionsPolicy applies. */
  fun current(key: Key): Double = when {
    key.evaluation == Evaluation.UNCONDITIONAL -> .95
    key.risk == Risk.HIGH -> .95
    else -> .92
  }

  /** The precision a threshold must reach: stricter where acting wrongly costs more. */
  fun target(key: Key): Double = if (key.risk == Risk.HIGH || key.evaluation == Evaluation.UNCONDITIONAL) .99 else .97

  private val grid = (80..99).map { it / 100.0 }

  /**
   * One recommendation per group, and one more per group of every destination together: [current] does not depend on
   * the destination ([com.example.phone.DecisionsPolicy] has no threshold per destination), and the Lab's corpus has
   * too few ChatGPT and agent phrases for [MIN_SAMPLES] in each. The pooled group is the one a change would apply to;
   * a destination with enough samples shows whether it behaves differently.
   */
  fun recommend(samples: List<Sample>): List<Recommendation> =
    (samples.groupBy { it.key } + samples.groupBy { it.key.copy(destination = null) }).map { (key, group) ->
    val current = current(key)
    fun precision(threshold: Double): Pair<Double, Int>? {
      val passed = group.filter { it.score >= threshold }
      return if (passed.isEmpty()) null else passed.count { it.correct }.toDouble() / passed.size to passed.size
    }
    val atCurrent = precision(current)?.first
    if (group.size < MIN_SAMPLES) return@map Recommendation(key, group.size, current, atCurrent, null,
      "muestras insuficientes (${group.size} de $MIN_SAMPLES): se mantiene ${"%.2f".format(java.util.Locale.ROOT, current)}")
    val found = grid.firstOrNull { t -> precision(t)?.let { (p, n) -> p >= target(key) && n >= MIN_ACCEPTED } == true }
    Recommendation(key, group.size, current, atCurrent, found,
      if (found == null) "ningún umbral alcanza la precisión objetivo: se mantiene el actual"
      else "precisión ≥ ${"%.2f".format(java.util.Locale.ROOT, target(key))} desde ${"%.2f".format(java.util.Locale.ROOT, found)}")
  }.sortedWith(compareBy<Recommendation>({ it.key.source }, { it.key.model }, { it.key.evaluation }, { it.key.risk })
    .thenBy(nullsFirst()) { it.key.destination })

  /** Categories whose action is hard to undo; the same set the multidimensional policy treats as risky. */
  fun risk(choice: String): Risk =
    if (choice in com.example.phone.MultidimensionalPolicy.risky) Risk.HIGH else Risk.LOW

  /**
   * Samples of a Lab run, only from its calibration half: the validation half judges the result
   * ([AcceptanceCriteria]) and must not have shaped it.
   */
  fun labSamples(progress: ArchitectureComparison.Progress, schema: (String) -> String): List<Sample> {
    val cases = progress.kind.cases
    return progress.answers.mapNotNull { a ->
      val choice = a.choice ?: return@mapNotNull null
      val case = cases[a.case]
      if (ArchitectureCorpus.splitOf(case) != ArchitectureCorpus.Split.CALIBRATION) return@mapNotNull null
      val right = com.example.phone.CapabilityCatalog.canonical(choice) == com.example.phone.CapabilityCatalog.canonical(case.choice)
      val key = { e: Evaluation -> Key(Source.LAB, a.model, schema(a.model), e, DecisionsModelComparison.route(choice), risk(choice)) }
      // «Sin condición» decides whether to act: an answer with no destination (ambiguous, unsupported) acts on
      // nothing, so its «unconditional» has no threshold to calibrate.
      listOfNotNull(Sample(key(Evaluation.CATEGORY), minOf(a.probability, a.confidence), right),
        Sample(key(Evaluation.UNCONDITIONAL), a.unconditional, right && case.group !in setOf(
          DecisionsModelComparison.Group.NEGATION, DecisionsModelComparison.Group.UNSUPPORTED))
          .takeIf { DecisionsModelComparison.route(choice) != Route.NONE })
    }.flatten()
  }

  /**
   * The pooled groups, and a destination only when it has enough samples to say something of its own: the rest are
   * counted in one line, so a short run does not bury the report.
   */
  fun text(recommendations: List<Recommendation>): String {
    val (shown, thin) = recommendations.partition { it.key.destination == null || it.samples >= MIN_SAMPLES }
    return (shown.map { r ->
      "${r.key.source.label} · ${r.key.model} · ${r.key.schema} · ${r.key.evaluation.label} · " +
        "${r.key.destination?.name?.lowercase() ?: "todos los destinos"} · ${r.key.risk.label}: ${r.samples} muestras · ${r.reason}"
    } + listOfNotNull(thin.takeIf { it.isNotEmpty() }?.let {
      "${it.size} grupos por destino con menos de $MIN_SAMPLES muestras: los decide «todos los destinos»."
    })).joinToString("\n")
  }
}

/**
 * The quantitative criteria, fixed before any measurement, that the multidimensional architecture must meet on the
 * validation half and on real reviewed shadow data before it could stop being experimental. Meeting them only
 * allows recommending it; nothing switches by itself.
 */
object AcceptanceCriteria {
  /** Reviewed real discrepancies needed before real data can say anything. */
  const val MIN_REVIEWED = 100
  /** Extra p90 latency the multidimensional request may add. */
  const val MAX_EXTRA_P90_MILLIS = 300L
  /** Times the classic request's tokens the multidimensional one may use. */
  const val MAX_TOKEN_RATIO = 2.0

  data class Check(val name: String, val passed: Boolean, val detail: String)
  data class Verdict(val checks: List<Check>, val recommend: Boolean)

  /**
   * [classic] and [multi]: the same model's summaries on the validation half. [reviewed]: real shadow discrepancies
   * the person judged, with how many each architecture got right.
   */
  fun evaluate(
    classic: DecisionsModelComparison.Summary, multi: DecisionsModelComparison.Summary,
    reviewed: Int, classicRight: Int, multiRight: Int,
  ): Verdict {
    fun rate(n: Int, d: Int) = if (d == 0) 0.0 else n.toDouble() / d
    val c = classic; val m = multi
    val checks = listOf(
      Check("Destino correcto", rate(m.routeCorrect, m.cases - m.errors) >= rate(c.routeCorrect, c.cases - c.errors),
        "${m.routeCorrect}/${m.cases - m.errors} frente a ${c.routeCorrect}/${c.cases - c.errors}"),
      Check("Negaciones que actuarían", m.negationFalsePositives <= c.negationFalsePositives,
        "${m.negationFalsePositives} frente a ${c.negationFalsePositives}"),
      Check("Ambiguos reconocidos", m.ambiguousCorrect >= c.ambiguousCorrect, "${m.ambiguousCorrect} frente a ${c.ambiguousCorrect}"),
      Check("Errores", rate(m.errors, m.cases) <= rate(c.errors, c.cases) + .01, "${m.errors} frente a ${c.errors}"),
      Check("Tokens", c.tokens == 0 || m.tokens <= c.tokens * MAX_TOKEN_RATIO, "${m.tokens} frente a ${c.tokens}"),
      Check("Latencia p90", c.p90Millis == null || m.p90Millis == null || m.p90Millis <= c.p90Millis + MAX_EXTRA_P90_MILLIS,
        "${m.p90Millis ?: "—"} ms frente a ${c.p90Millis ?: "—"} ms"),
      Check("Datos reales revisados", reviewed >= MIN_REVIEWED && multiRight >= classicRight,
        "$reviewed revisadas (mínimo $MIN_REVIEWED): multidimensional $multiRight, clásica $classicRight"),
    )
    return Verdict(checks, checks.all { it.passed })
  }

  fun text(verdict: Verdict): String = (verdict.checks.map { "${if (it.passed) "✓" else "✗"} ${it.name}: ${it.detail}" } +
    if (verdict.recommend) "Cumple los criterios: se puede recomendar, no se activa sola."
    else "No cumple todos los criterios: sigue experimental.").joinToString("\n")
}
