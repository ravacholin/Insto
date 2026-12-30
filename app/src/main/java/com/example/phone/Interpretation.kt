package com.example.phone

import java.util.Calendar
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class InterpretationRequest(
  val text: String,
  val draft: DraftPlan? = null,
  val now: Calendar = Calendar.getInstance(),
  val requestId: String = UUID.randomUUID().toString(),
  val revision: Long = draft?.revision ?: 0,
  val sourceContext: com.example.context.SharedTextContext? = null,
  /** The correction lookup the panel already made for [text] in this turn ([ResolvedCorrection]); null: not made. */
  val resolvedCorrection: ResolvedCorrection? = null,
) {
  /**
   * One lexical reading of [text] shared by every stage of its interpretation (routing guards, the mixed-request check,
   * the external gates): each was recomputed up to three times per request. Pure functions of [text], computed on first
   * use; outside the data class's equality, so a [copy] starts with its own.
   */
  internal val normalized: String by lazy(LazyThreadSafetyMode.PUBLICATION) { PhoneCommandParser.normalize(text) }
  internal val steps: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { ConversationSession.splitSteps(text) }
  /** Several steps or a draft in progress: a «pedido complejo» of the model center. */
  internal val complex: Boolean get() = draft != null || steps.size > 1
  internal val generalRequest: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) { RequestSafetyPolicy.isGeneralRequest(text) }
  internal val indirectPhoneRequest: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
    RequestSafetyPolicy.isIndirectPhoneRequest(text)
  }
  internal val joinedActions: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) { RequestSafetyPolicy.hasJoinedActions(normalized) }

  /** Reference material is a separate data field, never appended to the executable turn. */
  fun modelInput(): String {
    if (draft == null && sourceContext == null) return text
    return JSONObject().put("turn", text).apply {
      sourceContext?.let { put("sourceContext", it.json()) }
      draft?.let { active ->
        put("draft", JSONArray(active.steps.map { it.jsonWithId() }))
        active.pendingEdit?.let { put("pendingEdit", it) }
        active.selectedStepId?.let { put("selectedStepId", it) }
        put("revision", revision)
      }
    }.toString()
  }
}

sealed interface InterpretationResult {
  /**
   * Not a phone action: a request for ChatGPT ([Destination.CHATGPT]), a task for the Dot ([Destination.DOT]), or one
   * whose destination is still undetermined ([destination] null, [DeliveryMode.CHOOSE]). [mode] says whether the panel
   * may deliver it unasked; it never authorizes anything by itself (docs/ENRUTAMIENTO-SEMANTICO.md). [confidence] is
   * the classifier's probability when there is one, never presented as a guarantee. [failure]: a technical failure
   * left only a manual decision; it is never delivered automatically.
   */
  data class External(
    val destination: Destination? = null,
    val mode: DeliveryMode = if (destination == null) DeliveryMode.CHOOSE else DeliveryMode.CONFIRM,
    val basis: DestinationBasis = DestinationBasis.NONE,
    val confidence: Double? = null,
    val reason: ExternalReason = if (destination == null) ExternalReason.AMBIGUOUS else ExternalReason.CLASSIFIED,
    val failure: Failure? = null,
    /** 1.114.1: why the main provider did not decide, when the backup suggested this destination ([ModelFirstStage]). */
    val mainFailure: String? = null,
  ) : InterpretationResult {
    init {
      require(destination != null || mode == DeliveryMode.CHOOSE) { "Sin destino solo se puede elegir" }
      require(failure == null || mode == DeliveryMode.CHOOSE) { "Un fallo técnico nunca se entrega solo" }
      require(mode != DeliveryMode.AUTO || basis != DestinationBasis.FALLBACK && basis != DestinationBasis.NONE)
    }

    val needsConfirmation: Boolean get() = mode != DeliveryMode.AUTO

    companion object {
      /** No valid classification: keep the request and let the person decide. */
      fun undecided(reason: ExternalReason, failure: Failure? = null) =
        External(null, DeliveryMode.CHOOSE, DestinationBasis.NONE, reason = reason, failure = failure)

      fun recognized(destination: Destination, basis: DestinationBasis) =
        External(destination, DeliveryMode.AUTO, basis, 1.0)
    }
  }
  /**
   * [learned]: an exact learned phrase or, with [pattern], a learned structure. [contextual]: resolved or completed
   * by the brief operational context stage. Neither comes from a model, so neither teaches phrases or structures.
   */
  data class Direct(
    val command: PhoneCommand,
    val learned: Boolean = false,
    val pattern: String? = null,
    val contextual: Boolean = false,
  ) : InterpretationResult
  /** [source]: the request the local grammar understood, when it differs from the text the user wrote. */
  data class Clarification(val prompt: String, val context: String, val source: String? = null) : InterpretationResult
  /**
   * [reviewed]: the phone's own reading held the wording back (a condition word) and Decisions read an explicit request
   * for now ([SemanticRefusalReview]). Always confirmed by the person; never a learned phrase.
   */
  data class Plan(val commands: List<PhoneCommand>, val fallback: Boolean = false, val draft: DraftPlan? = null,
    val reviewed: Boolean = false,
    /** The grammar read it with no model to ask, and a free text may hold another part of the request: said before anything runs. */
    val partial: Boolean = false) : InterpretationResult {
    val notice: String? get() = when {
      partial -> "Entendí solo esto, y puede faltar una parte del pedido. Revisalo y confirmá."
      fallback -> "Revisá el pedido interpretado con Groq y confirmá."
      else -> null
    }
  }
  data class Incomplete(val draft: DraftPlan, val prompt: String = draft.prompt(), val fallback: Boolean = false,
    val failure: Failure? = null,
    /** The question is about something the person did not say; false when it is about a part Insto could not represent. */
    val missingData: Boolean = true) : InterpretationResult
  /** [message] is what the user sees; [reason] lets callers and metrics tell the cases apart without parsing it. */
  data class Rejected(val message: String, val reason: RejectionReason = RejectionReason.NOT_UNDERSTOOD) : InterpretationResult
  data class Failure(val kind: GeminiFailureKind, val message: String, val operationalCode: String? = null) : InterpretationResult {
    internal fun healthCode() = HealthCode.entries.firstOrNull { it.name == operationalCode } ?: kind.healthCode()
  }
}

internal fun InterpretationResult.failureCause(): InterpretationResult.Failure? = when (this) {
  is InterpretationResult.Failure -> this
  is InterpretationResult.Incomplete -> failure
  is InterpretationResult.External -> failure
  else -> null
}

/** Why a request was not executed. A technical provider error is never a rejection: it is [InterpretationResult.Failure]. */
enum class RejectionReason {
  /** No valid phone action represents the request, or a proposal changed or lost its data. */
  NOT_UNDERSTOOD,
  /** Understood, but the action, option or restriction is not available. */
  UNAVAILABLE,
  /** A condition, in the request («cuando…», «si…») or in the session (a pending request), prevents executing now. */
  BLOCKING_CONDITION,
  /** A quote or a hypothesis: the text is not an order to execute now. A negation alone is never this. */
  UNSAFE_OR_HYPOTHETICAL,
  /** The phone action is only the topic of the request (a search or a message), or outside what Insto covers. */
  OUT_OF_SCOPE,
  /** The person cancelled or took back the order («cancelá», «Prendé la linterna, no»): nothing is pending. */
  CANCELLED,
  /** The request only prohibits («No abras WhatsApp»): understood, and doing nothing is what was asked. */
  PROHIBITED,
  /**
   * A phone action joined to a query or a task for ChatGPT or the Dot («Bajá el volumen y revisá mis correos»): nothing
   * runs partially and nothing is delegated whole; the person splits it. Also a request with a part no action represents
   * ([ModelProposalCheck]): what was understood and what is missing are said, and nothing runs.
   */
  MIXED;

  companion object {
    /** The request was understood as written and nothing more is to be done: no external offer, nothing to learn. */
    val FINAL = setOf(UNSAFE_OR_HYPOTHETICAL, BLOCKING_CONDITION, CANCELLED, PROHIBITED, MIXED)
  }
}

enum class GeminiFailureKind(val label: String) {
  AUTH("Clave o acceso"), QUOTA("Cuota agotada"), UNAVAILABLE("Servicio no disponible"),
  NETWORK("Conexión"), SERVER("Problema temporal del servicio"), INVALID_RESPONSE("Respuesta inválida"),
  INVALID_REQUEST("Pedido inválido"), TIMEOUT("Tiempo de espera agotado")
}

open class DecisionException(
  message: String,
  val kind: GeminiFailureKind = GeminiFailureKind.NETWORK,
) : Exception(message) {
  internal var operationalCode: HealthCode = kind.healthCode()
    private set

  internal var retryAfterMillis: Long? = null
    private set

  internal constructor(message: String, kind: GeminiFailureKind, code: HealthCode, retryAfterMillis: Long? = null) : this(message, kind) {
    operationalCode = code
    this.retryAfterMillis = retryAfterMillis
  }

  internal fun asFailure() = InterpretationResult.Failure(kind, message ?: kind.label,
    operationalCode.name.takeIf { operationalCode != kind.healthCode() })
}
