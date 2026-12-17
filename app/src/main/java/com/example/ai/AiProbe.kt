package com.example.ai

import com.example.phone.Simulation

/**
 * The one way Insto reports a manual check of its AI (docs/MODELOS-IA.md, «Diagnóstico»): «Probar conexión de Gemini»,
 * «Probar IA» in the Centro de salud and «Probar» in Modelos de IA all run the production clients through [run] and
 * describe the result with [describe], so they can never disagree about which model is configured, which ones were
 * asked, which one answered and why the plan changed.
 *
 * A probe is isolated like the Lab ([Simulation]): it sends a fixed sample text, executes and delivers nothing, and moves
 * none of the panel's counters, health observations, circuits or model memories.
 */
object AiProbe {
  /** What one check observed. Model ids and classes only: never a key, a request or a provider body. */
  data class Report(
    val function: AiFunction,
    /** The first model of the plan in force: what Ajustes shows. */
    val configured: String?,
    /** The models that received an HTTP request, in order. */
    val requested: List<String>,
    /** The model whose answer the client used; null when none answered. */
    val answered: String?,
    /** Why [answered] is not [configured]: the failure of the earlier model, or why it was skipped. */
    val fallbackReason: String?,
    /** What ended the check, when it failed. */
    val failure: AiFailure?,
    val millis: Long,
    val httpCalls: Int,
    val tokens: Int,
  ) {
    val failureClass: AiFailureClass? get() = failure?.kind
    /** Whether the configured model itself answered and nothing failed. */
    val passed: Boolean get() = failure == null && answered != null && answered == configured
  }

  /**
   * Runs [block] (one call to a production client) isolated and traced. [configured] is the model the plan in force
   * names first. The block's own result is returned beside the report, for checks that look at what it answered.
   */
  suspend fun <T> run(function: AiFunction, configured: String?, block: suspend () -> T): Pair<Result<T>, Report> =
    Simulation.run {
      val started = System.nanoTime()
      val (result, trace) = AiCallTrace.traced(block)
      result to report(function, configured, trace, result.exceptionOrNull(), (System.nanoTime() - started) / 1_000_000)
    }

  fun report(function: AiFunction, configured: String?, trace: AiCallTrace, error: Throwable?, millis: Long): Report {
    val attempts = trace.attempts()
    val answered = if (error == null) trace.answered?.model else null
    val reason = if (answered != null && answered != configured)
      attempts.firstOrNull { it.failure != null }?.let { "${modelLabel(it.model)}: ${it.failure!!.label}" } ?: trace.notes().firstOrNull()
    else null
    return Report(function, configured, attempts.map { it.model }, answered, reason, error?.let(AiFailure::of),
      millis, trace.httpCalls, trace.tokens)
  }

  /** One line for the person: no request text, no key, no provider body. */
  fun describe(report: Report): String = buildString {
    append(report.function.label).append(": ")
    val configured = report.configured?.let(::modelLabel) ?: "sin modelo remoto"
    append("configurado $configured")
    if (report.requested.isNotEmpty()) append(" · solicitado ").append(report.requested.joinToString(" → ", transform = ::modelLabel))
    when {
      report.answered != null -> {
        append(" · respondió ").append(modelLabel(report.answered)).append(" en ").append(report.millis).append(" ms")
        report.fallbackReason?.let { append(" · respaldo: ").append(it) }
      }
      report.failure != null -> append(" · ").append(report.failure.kind.label).append(": ").append(report.failure.label)
      else -> append(" · sin respuesta")
    }
    if (report.tokens > 0) append(" · ").append(report.tokens).append(" tokens")
    append(". No se ejecutó ni envió nada.")
  }

  fun modelLabel(id: String): String = AiModelCatalog.model(id)?.label ?: id
}
