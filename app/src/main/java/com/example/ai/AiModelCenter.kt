package com.example.ai

import com.example.phone.DecisionException
import com.example.phone.DecisionsModelMode
import com.example.phone.GeminiFailureKind
import com.example.phone.HealthCode
import com.example.phone.Simulation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The process-wide view of the person's model configuration (docs/MODELOS-IA.md). [AssistantPreferencesRepository]
 * publishes every value it reads, and [InstoApplication] keeps reading it, so the next request after a change in
 * Ajustes already uses it; nothing restarts. Until the first value arrives the clients read the recommended
 * configuration, except for the remote guard, which waits for it ([requireRemote]).
 */
object AiModelCenter {
  @Volatile private var current: AiModelConfig? = null
  /** Reads the stored configuration once, for a guard that runs before anything published it. Set by the app. */
  @Volatile var loader: (suspend () -> AiModelConfig)? = null

  const val LOCAL_ONLY_MESSAGE = "Solo local está activo: Insto no usa servicios remotos de IA. El pedido se conserva."
  private const val LOAD_MILLIS = 2_000L

  fun publish(config: AiModelConfig) { current = config }

  /** The configuration in force; the recommended one until the stored value is read. */
  fun config(): AiModelConfig = current ?: AiModelConfig()

  fun plan(function: AiFunction): AiPlan = AiModelPlanner.plan(function, config())

  /**
   * The configuration of the request running in this coroutine ([AiRequestConfig], set once when it starts), so every
   * stage of one request uses the same profile, models, fallbacks and reasoning even if Ajustes changes meanwhile.
   * Outside a request, the one in force. A restrictive privacy change (Solo local) applies at once, mid-request too:
   * the live configuration wins then, as [requireRemote] already enforces on every upload.
   */
  suspend fun requestConfig(): AiModelConfig {
    val live = config()
    val started = kotlinx.coroutines.currentCoroutineContext()[AiRequestConfig]?.config ?: return live
    return if (live.profile == AiProfile.LOCAL_ONLY) live else started
  }

  /** [plan] under [requestConfig]: what the clients ask on every call. */
  suspend fun requestPlan(function: AiFunction): AiPlan = AiModelPlanner.plan(function, requestConfig())

  /** The element a request starts with: the configuration in force now, for every stage that follows. */
  fun snapshot(): AiRequestConfig = AiRequestConfig(config())

  /**
   * The Decisions models to ask, in order; empty when classification does not use Decisions (Solo local, or the
   * phone's rules chosen by hand). [legacy] is the «Modelo de Decisions» saved before the center: it still applies to
   * an installation that never saved a configuration here.
   */
  fun decisionsModels(legacy: DecisionsModelMode, config: AiModelConfig = config()): List<String> {
    if (!config.explicit && config.profile == AiProfile.AUTO && legacy == DecisionsModelMode.DECISION_1)
      return listOf(AiModelCatalog.DECISION_1.id)
    // The plan of [config], never of the one in force: a request keeps the models it started with (AiRequestConfig).
    return AiModelPlanner.plan(AiFunction.CLASSIFICATION, config).steps
      .filter { it.model.provider == AiProvider.GEMINI }.map { it.model.id }
  }

  /** Whether a remote AI service may be called now, from what is known without waiting. */
  fun remoteAllowedNow(): Boolean = current?.profile != AiProfile.LOCAL_ONLY

  /**
   * The single guard every upload to an AI provider goes through ([com.example.phone.ProviderHttp] and the Live
   * socket): with Solo local it throws, whichever client asked and whatever was chosen by hand. Before the first
   * value is published it reads the stored one; if even that fails, the recommended configuration applies.
   */
  suspend fun requireRemote() {
    val config = current ?: loader?.let { load ->
      try { withTimeoutOrNull(LOAD_MILLIS) { load() } } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { null }
    }?.also { if (current == null) publish(it) } ?: config()
    if (config.profile == AiProfile.LOCAL_ONLY)
      throw DecisionException(LOCAL_ONLY_MESSAGE, GeminiFailureKind.UNAVAILABLE, HealthCode.DISABLED)
  }

  /** A client's answer when its function has no model in this profile. */
  fun disabled(plan: AiPlan): DecisionException = DecisionException(
    (plan.unavailable ?: "${plan.function.label}: desactivada en la configuración de modelos.") + " El pedido se conserva.",
    GeminiFailureKind.UNAVAILABLE, HealthCode.DISABLED)

  /** Tests: back to «not read yet». */
  fun resetForTest() { current = null; loader = null; AiFunctionStats.reset() }
}

/** The model configuration one request started with ([AiModelCenter.requestConfig]). */
class AiRequestConfig(val config: AiModelConfig) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<AiRequestConfig>
}

/**
 * What each function did since Insto started: calls, successes, mean latency, the model that answered last and why
 * the last change of model happened. Process-local and in memory: no text, no key, no body, no timer and no call made
 * only to fill it. Fed by the clients at the points they already measured ([com.example.phone.GeminiDiagnostics]);
 * transcription keeps its own, richer numbers in [com.example.speech.TranscriptionDiagnostics].
 */
object AiFunctionStats {
  data class Entry(
    val calls: Long = 0,
    val successes: Long = 0,
    val totalMillis: Long = 0,
    val lastModel: String? = null,
    val lastMillis: Long? = null,
    val lastChange: String? = null,
  ) {
    val successPercent: Int? get() = if (calls == 0L) null else ((successes * 100) / calls).toInt()
    val meanMillis: Long? get() = if (successes == 0L) null else totalMillis / successes
  }

  private val entries = HashMap<AiFunction, Entry>()

  /** [model] answered [function] in [millis]. [change]: why it was not the first model of the plan, if it was not. */
  @Synchronized fun answered(function: AiFunction, model: String, millis: Long, change: String? = null) {
    if (Simulation.running) return
    val e = entries[function] ?: Entry()
    entries[function] = e.copy(calls = e.calls + 1, successes = e.successes + 1, totalMillis = e.totalMillis + millis,
      lastModel = model, lastMillis = millis, lastChange = change ?: e.lastChange)
  }

  @Synchronized fun failed(function: AiFunction) {
    if (Simulation.running) return
    val e = entries[function] ?: Entry()
    entries[function] = e.copy(calls = e.calls + 1)
  }

  @Synchronized fun snapshot(): Map<AiFunction, Entry> = HashMap(entries)
  @Synchronized internal fun reset() = entries.clear()
}
