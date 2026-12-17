package com.example.phone

import org.json.JSONObject

/**
 * Which Gemini Decisions model the person chose (Ajustes › IA › Gemini). [AUTO], the default and what an installation
 * without the setting reads, asks `gemini-decision-2` and falls back to `gemini-decision-1` only when Google rejects the
 * model itself. [DECISION_1] is a manual rollback for troubleshooting: only `gemini-decision-1`, no fallback.
 */
enum class DecisionsModelMode(val stored: String, val label: String) {
  AUTO("auto", "Automático (recomendado)"),
  DECISION_1("gemini-decision-1", "Gemini Decision 1");

  companion object {
    /** The stored value; anything unknown is damage and reads as [AUTO] through [GeminiSettings]. */
    fun decode(text: String): DecisionsModelMode =
      entries.firstOrNull { it.stored == text.trim() } ?: throw IllegalArgumentException("modelo ilegible")
  }
}

/** Why a Decisions answer came from the compatibility model instead of the primary one. Counts only. */
enum class DecisionsFallbackReason(val label: String) {
  /** Google rejected `gemini-decision-2` itself (404 or 400 naming the model) in this call. */
  MODEL_REJECTED("Decision 2 rechazado por Google"),
  /** `gemini-decision-2` was rejected recently and its recovery window is still running: it was not asked. */
  MODEL_RECOVERING("Decision 2 en recuperación"),
}

/**
 * The single place that names the Decisions models, the endpoint and the budget. Every caller of
 * [GeminiDecisionsClient] (routing, shortcuts, the connection test, the health probe and the lab) goes through [plan].
 */
object DecisionsModels {
  const val PRIMARY = "gemini-decision-2"
  const val COMPATIBILITY = "gemini-decision-1"
  const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/decisions"
  /** The Decisions stage's budget: the primary and the fallback share it, never one each. */
  const val BUDGET_MILLIS = 4_000L
  /**
   * How long a model Google rejected is not asked again in this process. No timer: the first real call after the
   * window is the single probe ([ProviderCircuit]'s half-open state).
   */
  const val MODEL_RECOVERY_MILLIS = 10 * 60_000L

  /** The models to try, in order. The last one is never followed by another. */
  fun plan(mode: DecisionsModelMode): List<String> = when (mode) {
    DecisionsModelMode.AUTO -> listOf(PRIMARY, COMPATIBILITY)
    DecisionsModelMode.DECISION_1 -> listOf(COMPATIBILITY)
  }

  /** The model a mode asks first: what the settings show as «configurado». */
  fun primaryOf(mode: DecisionsModelMode): String = plan(mode).first()

  private val modelError = Regex(
    """(?:\b${Regex.escape(PRIMARY)}\b|\bmodels?\b)[^.\n]{0,80}?\b(?:(?:is|was)\s+)?""" +
      """(?:not\s+(?:found|supported|available|enabled)|does\s+not\s+exist|unsupported|unavailable)\b""" +
      """|\b(?:unsupported|unknown|unrecognized|invalid)\s+model\b""",
    RegexOption.IGNORE_CASE,
  )

  /**
   * Whether Google's error names the model itself as missing or unsupported. A bare 404, an authentication, quota,
   * size or format error does not: those are shared by every model on the same endpoint and key, and asking another
   * model would only repeat them. Google documents no dedicated code for an unsupported Decisions model, so the
   * message is the only evidence; without it there is no fallback.
   */
  fun isModelRejection(body: String): Boolean {
    val error = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull() ?: return false
    return modelError.containsMatchIn(error.optString("message").take(1_000))
  }

  /**
   * Process-local memory of models Google rejected, by model and credential digest: another key may have access. In
   * memory only; never persisted, never a background check. It is separate from [GeminiTransport]'s endpoint circuit,
   * which keeps the account's quota and outages shared by both models.
   */
  internal class Availability(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Key(val model: String, val credential: String)
    private val circuits = LinkedHashMap<Key, ProviderCircuit>(8, 0.75f, true)

    @Synchronized fun circuit(model: String, token: String?): ProviderCircuit {
      val key = Key(model, sha256(token?.trim().orEmpty()))
      val circuit = circuits.getOrPut(key) { ProviderCircuit(1, MODEL_RECOVERY_MILLIS, clock) }
      while (circuits.size > 8) circuits.remove(circuits.keys.first())
      return circuit
    }

    /** Tests and a manual rollback: every model is asked again. */
    @Synchronized fun reset() { circuits.values.forEach { it.reset() } }
  }

  internal val availability = Availability()
  /** A simulation's own memory ([Simulation]): a Lab test never marks a model as rejected for the panel. */
  internal val simulationAvailability = Availability()

  /** The memory a call in this context reads and writes. */
  internal fun availabilityInUse(): Availability = if (Simulation.running) simulationAvailability else availability
}
