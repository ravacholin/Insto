package com.example.phone

/**
 * The typed contracts of hybrid interpretation (docs/INTERPRETACION-HIBRIDA.md): who said what about a request, how
 * much it weighs, where two readings disagree and how the disagreement was resolved. Pure data and one explicit policy
 * ([ReconciliationPolicy]); no provider, no Android, no clock.
 *
 * The local parser contributes evidence and candidates. It is the authority on what it verified (an exact command it
 * read whole, a datum it found literally), never on what the words mean when its reading is only about their form.
 */
enum class EvidenceKind(val label: String) {
  /** An exact association the person taught or a correction they saved: their own reading of these words. */
  USER_TAUGHT("Enseñado por la persona"),
  /** A preference the person set explicitly (a chosen destination, a profile). */
  USER_PREFERENCE("Preferencia explícita"),
  /** What execution really allows: permissions, capabilities, an explicit prohibition, a delivery forbidden. */
  EXECUTION_CONSTRAINT("Restricción de ejecución"),
  /** Deterministic evidence the phone verified: a command the grammar read whole, a datum present literally. */
  VERIFIED("Evidencia verificada"),
  /** What the parser inferred from the form of the words (a condition word, a quote, a split into steps). */
  PARSER_INFERENCE("Inferencia del parser"),
  /** A contextual, semantic reading by a model (Decisions, an extraction). */
  SEMANTIC("Interpretación semántica"),
}

/**
 * What the phone's own reading found when it refused a request as written. [reviewable] natures are readings of the
 * wording (a condition word, a quote-like form): a semantic interpretation may revise them. The others are real
 * constraints or the person's explicit will, and no model revises them.
 */
enum class RefusalNature(val label: String, val reviewable: Boolean, val evidence: EvidenceKind) {
  /** «No abras WhatsApp»: an authentic prohibition of a command the grammar knows. */
  PROHIBITION("Prohibición explícita", false, EvidenceKind.EXECUTION_CONSTRAINT),
  /** «No le preguntes a ChatGPT…»: a delivery the person forbade. */
  DELIVERY_PROHIBITION("Envío prohibido", false, EvidenceKind.EXECUTION_CONSTRAINT),
  /** «Prendé la linterna, no»: the person took the order back. */
  RETRACTION("Retractación", false, EvidenceKind.EXECUTION_CONSTRAINT),
  /**
   * A quote or a hypothesis that mentions a phone order. Never runs as an order; a semantic reading may still show it is
   * a question, which then goes where questions go, always with confirmation.
   */
  HYPOTHESIS_OR_QUOTE("Cita o hipótesis", true, EvidenceKind.PARSER_INFERENCE),
  /**
   * A condition word governing a phone order («si…», «cuando…»). Whether it is a real pending condition («si llueve»),
   * a courtesy («si podés»), or part of a question is semantic: Decisions reviews it ([SemanticRefusalReview]).
   */
  CONDITION("Condición en una orden", true, EvidenceKind.PARSER_INFERENCE),
  /** A restriction no capability represents («ruta sin peajes»). */
  UNSUPPORTED_RESTRICTION("Restricción no disponible", false, EvidenceKind.EXECUTION_CONSTRAINT),
  OTHER("Otro", false, EvidenceKind.PARSER_INFERENCE),
}

/** One reading of a request. [choice] is a catalogue category when there is one; [command] a concrete phone command. */
data class InterpretationCandidate(
  val origin: EvidenceKind,
  val choice: String? = null,
  val command: PhoneCommand? = null,
  /** For a semantic reading: min(probability, confidence) of its choice. Null for deterministic readings. */
  val confidence: Double? = null,
  /** The reading is affirmative, explicit and unconditional with near certainty ([DecisionsPolicy.hasAffirmativeSafety]). */
  val affirmative: Boolean = false,
  val refusal: RefusalNature? = null,
  /** The parser reads the order but needs a datum: what follows is a clarification, never an execution. */
  val asks: Boolean = false,
  val note: String? = null,
)

enum class DiscrepancyKind(val label: String) {
  /** The parser refused the wording; the semantic reading sees an explicit request now. */
  WORDING_REFUSAL_VS_REQUEST("Rechazo por la forma frente a pedido explícito"),
  /** The parser refused the wording; the semantic reading sees a question. */
  WORDING_REFUSAL_VS_QUESTION("Rechazo por la forma frente a consulta"),
  /** Both read a phone action, but not the same category. */
  INTENT_MISMATCH("Intención distinta"),
  /** The semantic reading is sure, but the parser cannot read the order it names. */
  UNREADABLE_ORDER("Orden ilegible para el parser"),
}

data class Discrepancy(val kind: DiscrepancyKind, val local: InterpretationCandidate, val semantic: InterpretationCandidate)

enum class ResolutionOutcome {
  /** The local reading stands (it is verified, taught or a real constraint). */
  KEEP_LOCAL,
  /** The semantic reading stands, and what it leads to is always confirmed by the person before running. */
  ADOPT_SEMANTIC_CONFIRMED,
  /** The semantic reading confirms the local refusal. */
  CONFIRM_REFUSAL,
  /** Not enough certainty either way: the conservative reading stands and the case is recorded for reconsideration. */
  UNRESOLVED,
}

data class Resolution(val outcome: ResolutionOutcome, val reason: String, val discrepancy: Discrepancy? = null)

/**
 * The explicit precedence between readings (docs/INTERPRETACION-HIBRIDA.md, «Política»):
 *
 * 1. What the person taught, and real execution constraints (an explicit prohibition, a forbidden delivery, a missing
 *    capability), stand: no model revises them.
 * 2. Deterministic evidence the phone verified stands over a model's reading of the same datum.
 * 3. A parser inference about the *form* of the words (a condition word, a quote) does not outrank a contextual reading:
 *    a semantic reading that is affirmative, explicit and near certain may revise it. What it leads to is then shown to
 *    the person for confirmation; it never runs unasked.
 * 4. Without that certainty, or when the semantic reading fails, the conservative reading stands. A technical failure
 *    never relaxes a refusal.
 */
object ReconciliationPolicy {
  /** The certainty a semantic reading needs to revise a parser inference: the same as an unverified local action. */
  const val REVISE = .95

  fun reviewRefusal(local: InterpretationCandidate, semantic: InterpretationCandidate?): Resolution {
    val nature = local.refusal ?: return Resolution(ResolutionOutcome.KEEP_LOCAL, "sin rechazo")
    if (!nature.reviewable || local.origin != EvidenceKind.PARSER_INFERENCE)
      return Resolution(ResolutionOutcome.KEEP_LOCAL, "restricción real: ${nature.label}")
    if (semantic == null) return Resolution(ResolutionOutcome.UNRESOLVED, "sin lectura semántica")
    val sure = semantic.affirmative && (semantic.confidence ?: 0.0) >= REVISE
    val choice = semantic.choice
    return when {
      choice == ExternalChoices.GENERAL_QUERY && sure -> Resolution(ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED,
        "Decisions lee una consulta", Discrepancy(DiscrepancyKind.WORDING_REFUSAL_VS_QUESTION, local, semantic))
      semantic.refusal != null -> Resolution(ResolutionOutcome.CONFIRM_REFUSAL, "Decisions confirma: ${semantic.refusal.label}")
      // A quote or a hypothesis never becomes an order, whatever a model says.
      nature == RefusalNature.HYPOTHESIS_OR_QUOTE -> Resolution(ResolutionOutcome.CONFIRM_REFUSAL, "cita o hipótesis")
      choice == null || choice in ExternalChoices.ids -> Resolution(ResolutionOutcome.CONFIRM_REFUSAL,
        "Decisions no lee una acción explícita para ahora")
      !sure -> Resolution(ResolutionOutcome.UNRESOLVED, "Decisions no tiene certeza suficiente")
      // Several actions behind one condition are a plan: reviewed as such in a later stage, never here.
      choice == "workflow" -> Resolution(ResolutionOutcome.UNRESOLVED, "varias acciones")
      local.command == null && local.asks -> Resolution(ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED,
        "Decisions lee un pedido explícito; falta un dato", Discrepancy(DiscrepancyKind.WORDING_REFUSAL_VS_REQUEST, local, semantic))
      local.command == null -> Resolution(ResolutionOutcome.UNRESOLVED, "el parser no lee la orden sin la condición",
        Discrepancy(DiscrepancyKind.UNREADABLE_ORDER, local, semantic))
      !CapabilityCatalog.accepts(choice, local.command) -> Resolution(ResolutionOutcome.UNRESOLVED,
        "la orden leída no coincide con la intención de Decisions", Discrepancy(DiscrepancyKind.INTENT_MISMATCH, local, semantic))
      else -> Resolution(ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED, "Decisions lee un pedido explícito para ahora",
        Discrepancy(DiscrepancyKind.WORDING_REFUSAL_VS_REQUEST, local, semantic))
    }
  }

  /**
   * The answers of [DecisionQuestionSets.refusalReview] as a candidate. Affirmative only when the request is explicit
   * for now with near certainty and, for a condition, the pending condition is confidently absent.
   */
  fun reviewed(answers: DecisionAnswers, nature: RefusalNature): InterpretationCandidate {
    val choice = answers.choice("intent").takeIf { it != DecisionQuestionSets.OTHER }
    val explicit = answers.yes("explicit_now") >= REVISE
    val unconditional = nature != RefusalNature.CONDITION || choice == ExternalChoices.GENERAL_QUERY ||
      answers.yes("pending_condition") <= ABSENT
    // The semantic reading confirms a pending condition: the refusal it reviewed stands.
    val pending = nature == RefusalNature.CONDITION && answers.yes("pending_condition") >= PRESENT
    return InterpretationCandidate(EvidenceKind.SEMANTIC, choice = choice, confidence = answers.probability("intent"),
      affirmative = explicit && unconditional, refusal = if (pending) RefusalNature.CONDITION else null, note = answers.version)
  }

  /** P(yes) below which a pending condition counts as confidently absent, and at or above which it counts as present. */
  const val ABSENT = .05
  const val PRESENT = .5

  /** A Decisions answer as a candidate. */
  fun semantic(decision: SemanticDecision, policy: DecisionsPolicy): InterpretationCandidate = InterpretationCandidate(
    EvidenceKind.SEMANTIC, choice = decision.choice, confidence = minOf(decision.probability, decision.confidence),
    affirmative = policy.hasAffirmativeSafety(decision),
    note = decision.dimensions?.let { "md:${it.schema}" })
}

/**
 * The last reconciliations of this process, newest last, for the Centro de salud and the Lab: kinds and outcomes only,
 * never the text. Bounded and in memory.
 */
object ReconciliationLog {
  data class Entry(val outcome: ResolutionOutcome, val discrepancy: DiscrepancyKind?, val nature: RefusalNature?, val reason: String)

  private const val SIZE = 50
  private val entries = ArrayDeque<Entry>()

  @Synchronized fun record(resolution: Resolution, nature: RefusalNature?) {
    if (Simulation.running) return
    entries.addLast(Entry(resolution.outcome, resolution.discrepancy?.kind, nature, resolution.reason))
    while (entries.size > SIZE) entries.removeFirst()
  }

  @Synchronized fun snapshot(): List<Entry> = entries.toList()
  @Synchronized internal fun clear() = entries.clear()
}
