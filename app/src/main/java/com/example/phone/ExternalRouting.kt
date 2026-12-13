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
    GENERAL_QUERY to "Consulta para ChatGPT: respuesta, explicación, recomendación, redacción o texto generado; " +
      "no opera el teléfono ni deja trabajo pendiente.",
    DELEGATED_TASK to "Tarea para el agente: revisar o averiguar en cuentas, correos o repos de la persona, gestiones, " +
      "avisos futuros o trabajo que sigue.",
    AMBIGUOUS to "Destino imposible de saber: referencia sin contexto, pedido incompleto o mezcla de acción del " +
      "teléfono con consulta o tarea.",
    UNSUPPORTED to "Operación del teléfono fuera del catálogo, hipótesis, cita o condición que ninguna acción representa.",
  )

  fun destination(choice: String): Destination? = when (choice) {
    GENERAL_QUERY, LEGACY_INSTINCT -> Destination.CHATGPT
    DELEGATED_TASK -> Destination.DOT
    else -> null
  }
}

/**
 * Delivery policy for external destinations only; local actions keep [DecisionsPolicy]. When Gemini Decisions chooses
 * ChatGPT or the agent, the request goes there without another step: the person asked not to confirm a destination the
 * classifier already chose. Only a choice without a destination (ambiguous, unsupported, a local intent) asks which
 * one. The panel still applies settings, the transcription and the destination's availability ([ExternalDelivery]).
 */
class ExternalRoutingPolicy {
  data class Verdict(val mode: DeliveryMode, val reason: ExternalReason)

  fun decide(decision: SemanticDecision): Verdict =
    if (ExternalChoices.destination(decision.choice) == null) Verdict(DeliveryMode.CHOOSE, ExternalReason.AMBIGUOUS)
    else Verdict(DeliveryMode.AUTO, ExternalReason.CLASSIFIED)
}
