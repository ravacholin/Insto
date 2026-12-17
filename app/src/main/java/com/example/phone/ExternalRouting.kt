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
    GENERAL_QUERY to "Consulta para ChatGPT: explicación, dato público, recomendación o texto, aun hipotética; no usa datos " +
      "personales externos ni deja trabajo.",
    DELEGATED_TASK to "Tarea para el agente: consultar o gestionar cuentas, correos, facturas o repos de la persona, " +
      "enviar algo, vigilar o esperar hechos futuros.",
    AMBIGUOUS to "Destino imposible de saber: referencia sin contexto, pedido incompleto o mezcla de acción del " +
      "teléfono con consulta o tarea.",
    UNSUPPORTED to "Operación del teléfono fuera del catálogo, acción del teléfono que espera una condición, o " +
      "una cita que ninguna acción representa.",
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
 * classifier already chose. The one exception is a choice Decisions itself is unsure of: below the line where a phone
 * action would be kept instead of verified ([DecisionsPolicy.belowVerification], .85), the destination is suggested
 * and confirmed with one touch. No new threshold: the line is the one already calibrated for local actions, and since
 * the probabilities add up to one it also covers near ties (a runner-up above .15). Conditions do not count here: they
 * only hold phone actions ([RequestSafetyPolicy]). A choice without a destination (ambiguous, unsupported, a local
 * intent) asks which one. Explicit, learned and local-rule destinations never reach this policy. The panel still
 * applies settings, the transcription and the destination's availability ([ExternalDelivery]).
 */
class ExternalRoutingPolicy(private val policy: DecisionsPolicy = DecisionsPolicy()) {
  data class Verdict(val mode: DeliveryMode, val reason: ExternalReason)

  fun decide(decision: SemanticDecision): Verdict = when {
    ExternalChoices.destination(decision.choice) == null -> Verdict(DeliveryMode.CHOOSE, ExternalReason.AMBIGUOUS)
    policy.belowVerification(decision) -> Verdict(DeliveryMode.CONFIRM, ExternalReason.LOW_CONFIDENCE)
    else -> Verdict(DeliveryMode.AUTO, ExternalReason.CLASSIFIED)
  }
}

/**
 * The destination the person chose before speaking or typing (1.85.0, the quick selector of the pill and Insto Main).
 * It belongs to the request in progress: read once when the turn starts and carried with it, never a setting; a new,
 * independent session starts in [AUTO].
 *
 * - [AUTO]: today's routing, unchanged.
 * - [INSTO]: phone capabilities only. Gemini Decisions may still pick the local intent, but nothing is ever handed to
 *   ChatGPT or the agent: what the phone cannot do is said, and the person may choose another destination.
 * - [CHATGPT], [AGENT]: the whole request goes there as if the person had named it (an explicit address,
 *   [DestinationBasis.EXPLICIT]), without asking Decisions where it goes. Safety, prohibitions, pending confirmations,
 *   permissions and the destination's availability still apply.
 */
enum class ChosenDestination(val destination: Destination?) {
  AUTO(null), INSTO(null), CHATGPT(Destination.CHATGPT), AGENT(Destination.DOT);

  /** Whether the person chose a destination themselves. */
  val manual: Boolean get() = this != AUTO

  /** The short mono label of the selector: «AUTO», «INSTO», «CHATGPT» or the agent's name in capitals. */
  fun label(agent: String): String = when (this) {
    AUTO -> "AUTO"
    INSTO -> "INSTO"
    CHATGPT -> "CHATGPT"
    AGENT -> agent.uppercase()
  }

  /** The option's name in the selector's menu and for TalkBack. */
  fun title(agent: String): String = when (this) {
    AUTO -> "Auto"
    INSTO -> "Insto"
    CHATGPT -> "ChatGPT"
    AGENT -> agent
  }

  companion object {
    /** What the panel says when a request chosen for Insto is not something the phone can do. */
    const val INSTO_ONLY = "Elegiste Insto y no es una acción del teléfono. No se envió a ningún lado: cambiá el destino o reformulalo."
  }
}
