package com.example.phone

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

fun interface DecisionClassifier {
  suspend fun classify(text: String): SemanticDecision
  suspend fun classify(request: InterpretationRequest): SemanticDecision = classify(request.modelInput())

  /**
   * A specialized question set about [input] ([DecisionQuestionSet]): the review of a refusal, a reconsideration, the
   * choice of an entity. A classifier that cannot ask one says so with [DecisionQuestionsUnavailable]; the caller then
   * keeps its conservative reading.
   */
  suspend fun ask(set: DecisionQuestionSet, input: String): DecisionAnswers = throw DecisionQuestionsUnavailable()
}

data class SemanticDecision(
  val choice: String,
  val probability: Double,
  val confidence: Double,
  val unconditional: Double,
  val safetyConfidence: Double,
  /** The highest probability among the other categories: a near tie never delivers externally unasked. */
  val runnerUp: Double = 0.0,
  /** The multidimensional answers this decision was combined from ([MultidimensionalPolicy]); null for the classic one. */
  val dimensions: DecisionDimensions? = null,
  /** The model that actually answered, when the client says it (not the configured one); null for tests and oracles. */
  val model: String? = null,
  /**
   * The best other categories and their probabilities, highest first (at most five), for a reconsideration
   * ([SemanticRecoveryCoordinator]). Empty for tests and oracles; the multidimensional answer reads its intents.
   */
  val alternatives: Map<String, Double> = emptyMap(),
) {
  /** [alternatives], or the multidimensional intents other than the chosen one. */
  fun candidates(): Map<String, Double> = alternatives.ifEmpty {
    dimensions?.intent?.filterKeys { it != choice && it != DecisionsDimensions.OTHER }?.entries
      ?.sortedByDescending { it.value }?.take(5)?.associate { it.key to it.value } ?: emptyMap()
  }
}


internal fun SemanticDecision.canonical(): SemanticDecision =
  CapabilityCatalog.canonical(choice).let { if (it == choice) this else copy(choice = it) }

/** Registry access and compatibility routing for callers outside the coordinator. */
class HybridPhoneRouter(
  private val enabled: () -> Boolean,
  private val classifier: DecisionClassifier,
  private val registry: LocalIntentRegistry = LocalIntentRegistry.default,
  internal val policy: DecisionsPolicy = DecisionsPolicy(),
) {
  private val fixedCommands = (CapabilityCatalog.fixed.values + registry.definitions.mapNotNull { it.fixed }).toSet()

  internal fun isFixedCommand(command: PhoneCommand): Boolean = command in fixedCommands

  fun isEnabled(): Boolean = enabled()
  fun needsDecision(text: String, local: PhoneRoute): Boolean = enabled() && local != PhoneRoute.Cancel && CapabilityHealthCommand.of((local as? PhoneRoute.Local)?.command) == null
  /** Older category names are read as the canonical one ([CapabilityCatalog.canonical]) before any check. */
  suspend fun classify(request: InterpretationRequest): SemanticDecision = classifier.classify(request).canonical()
  suspend fun ask(set: DecisionQuestionSet, input: String): DecisionAnswers = classifier.ask(set, input)
  fun resolve(choice: String, text: String): PhoneRoute = registry.resolve(choice, text)
  fun hasIntent(choice: String): Boolean = choice in registry.choices && choice !in LocalIntentRegistry.fallbackIds
  fun recoverSearch(text: String): PhoneRoute.Local? {
    val command = (PhoneCommandParser().parse(text) as? PhoneRoute.Local)?.command ?: return null
    val id = when (command) { is PhoneCommand.YouTubeSearch -> "youtube"; is PhoneCommand.SpotifySearch -> "spotify"; else -> return null }
    return if (registry.definitions.any { it.id == id } && NativeIntentSpec.forCommand(command) != null) registry.resolve(id,text) as? PhoneRoute.Local else null
  }
  suspend fun route(text: String): PhoneRoute {
    if (!enabled()) throw DecisionException("Configurá y activá Gemini Decisions en IA. El pedido se conserva.")
    val result = classifier.classify(text).canonical()
    currentCoroutineContext().ensureActive()
    try {
      policy.validate(result)
      require(result.choice in registry.choices)
    } catch (_: IllegalArgumentException) {
      throw DecisionException("Respuesta inválida de Gemini Decisions. El pedido se conserva para reintentar.",
        GeminiFailureKind.INVALID_RESPONSE)
    }
    val simpleTurn = ConversationSession.splitSteps(text).size == 1 &&
      !RequestSafetyPolicy.fixedActionHasExtraParameters(text) && RequestSafetyPolicy.rejection(text) == null
    if (result.choice in LocalIntentRegistry.fallbackIds || policy.action(result, simpleTurn, text) != DecisionAction.ACCEPT) {
      return recoverSearch(text) ?: PhoneRoute.Instinct
    }
    return registry.resolve(result.choice, text)
  }

  /** Compatibility for callers migrating from parser-first: the candidate never authorizes execution. */
  @Suppress("UNUSED_PARAMETER")
  suspend fun route(text: String, local: PhoneRoute): PhoneRoute = route(text)

  fun reply(context: String, text: String, source: Pair<String, java.util.Calendar>? = null): PhoneRoute? =
    context.takeIf { it.startsWith("intent:") }?.removePrefix("intent:")?.let { registry.reply(it, text, source) }
}
