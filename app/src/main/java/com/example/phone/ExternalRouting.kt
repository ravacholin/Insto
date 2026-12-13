package com.example.phone

/**
 * Where a request that is not a phone action goes (docs/ENRUTAMIENTO-SEMANTICO.md). One classification decides it: the
 * same Gemini Decisions call that chooses local intents also chooses [Destination.CHATGPT] (`general_query`) or
 * [Destination.DOT] (`delegated_task`), or says the destination is undetermined (`ambiguous`). Classification never
 * authorizes anything: [ExternalRoutingPolicy] decides whether it may be delivered without asking, and the panel still
 * checks settings, safety, pending requests and the session before delivering.
 */
enum class Destination { CHATGPT, DOT }

/** Why the destination is what it is. Only [EXPLICIT], [LEARNED] and [LOCAL_RULE] never consult a provider. */
enum class DestinationBasis {
  /** The person named it («preguntale a ChatGPT…», «mandáselo al Dot»). */
  EXPLICIT,
  /** A destination preference the person authorized ([DestinationPreferences]). */
  LEARNED,
  /** An unequivocal general question or delegated task recognized on the phone ([DestinationCues]). */
  LOCAL_RULE,
  /** Gemini Decisions' classification, with its probabilities. */
  DECISIONS,
  /** The fallback extractor (Groq or Gemini's extraction): no calibrated probability, so never delivered unasked. */
  FALLBACK,
  /** No valid classification (technical failure, invalid answer): only a manual decision. */
  NONE,
}

/** What the panel does with an external request. */
enum class DeliveryMode {
  /** Deliver to the destination without another step, if settings and the destination's checks allow it. */
  AUTO,
  /** Show the suggested destination and ask for confirmation before anything leaves the phone. */
  CONFIRM,
  /** The destination is undetermined: ask which one (ChatGPT, the Dot, a phone order, edit or cancel). */
  CHOOSE,
}

/** Why a request has no automatic destination. Diagnostics tell a legitimate clarification from a failure. */
enum class ExternalReason {
  CLASSIFIED, AMBIGUOUS, LOW_CONFIDENCE, UNVERIFIED_SAFETY, FALLBACK, TECHNICAL_FAILURE, OFFLINE,
  /** No classifier was asked (automatic routing or Gemini Decisions off): the person chooses. */
  UNCLASSIFIED,
}

/** Decisions categories outside the local catalogue. The ids are part of the request sent to Decisions. */
object ExternalChoices {
  const val GENERAL_QUERY = "general_query"
  const val DELEGATED_TASK = "delegated_task"
  const val AMBIGUOUS = "ambiguous"
  const val UNSUPPORTED = "unsupported"
  /** The category before 1.83.0: an undifferentiated query. Accepted from fallback providers as [GENERAL_QUERY]'s twin. */
  const val LEGACY_INSTINCT = "instinct"

  val ids = setOf(GENERAL_QUERY, DELEGATED_TASK, AMBIGUOUS, UNSUPPORTED)

  val descriptions: Map<String, String> = linkedMapOf(
    GENERAL_QUERY to "Consulta para ChatGPT: la persona quiere una respuesta, explicación, recomendación, análisis, " +
      "redacción o contenido generado, sin operar el teléfono ni trabajo delegado que continúe después.",
    DELEGATED_TASK to "Tarea para el agente: revisar o averiguar en cuentas, correos, repositorios o servicios de la " +
      "persona, hacer gestiones externas, monitorear o avisar de algo futuro, o un trabajo que sigue después de cerrar Insto.",
    AMBIGUOUS to "No se puede saber qué quiere ni a quién va: referencias sin contexto, pedidos incompletos o mezcla " +
      "de una acción del teléfono con una consulta o tarea.",
    UNSUPPORTED to "Operación del teléfono fuera del catálogo, hipótesis, cita o condición que ninguna acción representa.",
  )

  fun destination(choice: String): Destination? = when (choice) {
    GENERAL_QUERY, LEGACY_INSTINCT -> Destination.CHATGPT
    DELEGATED_TASK -> Destination.DOT
    else -> null
  }
}

/**
 * Confidence policy for external destinations only; local actions keep [DecisionsPolicy]. Probabilities are the
 * model's own, not a guarantee of accuracy: the thresholds are starting values to tune with evidence
 * (docs/metrics/external-routing.md), and the margin over the competing category guards near ties.
 */
class ExternalRoutingPolicy(
  val autoThreshold: Double = .95,
  val confirmThreshold: Double = .85,
  /** The chosen category must lead the runner-up by this much to deliver unasked. */
  val autoMargin: Double = .5,
) {
  init {
    require(confirmThreshold in 0.0..autoThreshold && autoThreshold <= 1.0 && autoMargin in 0.0..1.0)
  }

  data class Verdict(val mode: DeliveryMode, val reason: ExternalReason)

  fun decide(decision: SemanticDecision): Verdict {
    val confidence = minOf(decision.probability, decision.confidence)
    val safe = decision.unconditional >= SAFETY && decision.safetyConfidence >= SAFETY
    return when {
      ExternalChoices.destination(decision.choice) == null -> Verdict(DeliveryMode.CHOOSE, ExternalReason.AMBIGUOUS)
      confidence < confirmThreshold -> Verdict(DeliveryMode.CHOOSE, ExternalReason.LOW_CONFIDENCE)
      confidence >= autoThreshold && decision.probability - decision.runnerUp >= autoMargin && safe ->
        Verdict(DeliveryMode.AUTO, ExternalReason.CLASSIFIED)
      !safe -> Verdict(DeliveryMode.CONFIRM, ExternalReason.UNVERIFIED_SAFETY)
      else -> Verdict(DeliveryMode.CONFIRM, ExternalReason.LOW_CONFIDENCE)
    }
  }

  private companion object {
    const val SAFETY = .95
  }
}
