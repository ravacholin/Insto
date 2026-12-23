package com.example.lab

import com.example.phone.MissedRequests
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.RejectionReason

/**
 * «Guardar como caso de prueba» (1.59.0): a case made from what Insto already keeps, read from its own stores
 * ([com.example.phone.MissedRequestStore], [PanelHistory]); the Lab keeps only the cases chosen, never a log of its
 * own. Pure. The expectation starts empty unless the source says what it should have been: the person fills it in.
 */
internal object LabCapture {
  fun fromMissed(entry: MissedRequests.Entry, version: String, now: Long, id: String): LabCase = LabCase(
    id = id, createdAt = now, version = version,
    kind = when {
      entry.ending == MissedRequests.Ending.PROPOSAL_DISCARDED || entry.ending == MissedRequests.Ending.MISROUTED ||
        entry.ending == MissedRequests.Ending.WRONG_ACTION -> LabKind.WRONG_INTENT
      entry.reason == RejectionReason.NOT_UNDERSTOOD || entry.ending == MissedRequests.Ending.UNSUPPORTED -> LabKind.NOT_UNDERSTOOD
      else -> LabKind.REJECTED_BY_VALIDATION
    },
    origin = LabOrigin.FLOATING_PANEL,
    text = entry.text,
    observed = LabOutcome(when (entry.ending) {
      MissedRequests.Ending.CLARIFICATION_CANCELLED -> LabDecision.CLARIFICATION
      MissedRequests.Ending.PROPOSAL_DISCARDED -> LabDecision.CONFIRMATION
      MissedRequests.Ending.WRONG_ACTION -> LabDecision.LOCAL
      MissedRequests.Ending.MISROUTED -> LabDecision.DESTINATION
      else -> LabDecision.REJECTED
    }),
    reasons = listOfNotNull(entry.reason?.name, entry.proposal?.let { "propuesta descartada: $it" },
      entry.interpretation?.let { "interpretación: $it" }),
  )

  /** «Exportar» in Aprendizaje: its entries as test cases ([LabExport]), with contacts, numbers and places replaced. */
  fun export(entries: List<MissedRequests.Entry>, version: String): String = LabExport.export(
    entries.mapIndexed { i, entry -> fromMissed(entry, version, entry.at, "aprendizaje-${i + 1}") }, anonymize = true)

  /**
   * A row of the panel's history. Its text is not kept there (only the command): the person types the phrase, or the
   * case protects the command as it ran. An unconfirmed or failed row is an execution case: the replay can compare
   * the interpretation, never prove what the phone did.
   */
  fun fromHistory(entry: PanelHistory.Entry, version: String, now: Long, id: String, phrase: String?): LabCase {
    val kind = when (entry.verdict) {
      OutcomeVerdict.NOT_ACHIEVED -> LabKind.FAILED
      OutcomeVerdict.INDETERMINATE -> LabKind.UNCERTAIN
      else -> LabKind.PROTECT
    }
    val ran = LabOutcome(LabSimulator.decisionOf(listOf(entry.command), LabSimulator.fixedClock(null)()), listOf(entry.command))
    return LabCase(id = id, createdAt = now, version = version, kind = kind, origin = LabOrigin.FLOATING_PANEL,
      text = phrase?.takeIf { it.isNotBlank() }, expected = if (kind == LabKind.PROTECT) ran else null, observed = ran,
      observedResult = when (entry.verdict) {
        OutcomeVerdict.VERIFIED -> "verificada"
        OutcomeVerdict.NOT_OBSERVABLE -> "delegada o no observable"
        OutcomeVerdict.INDETERMINATE -> "incierta"
        OutcomeVerdict.NOT_ACHIEVED -> "fallo confirmado"
      } + ": " + entry.summary)
  }

  /** A phrase tried in «Probar una frase», saved as it was interpreted (the person may then correct the expectation). */
  fun fromTry(text: String, simulation: LabSimulator.Simulation, kind: LabKind, version: String, now: Long, id: String,
    expected: LabOutcome? = null): LabCase = LabCase(
    // Typed now to be tested: it is also the replay text, so it survives «Guardar la frase original» off.
    id = id, createdAt = now, version = version, kind = kind, origin = LabOrigin.TEXT, text = text, correctedText = text,
    expected = expected ?: simulation.outcome.takeIf { kind == LabKind.PROTECT },
    observed = simulation.outcome, stages = simulation.stages, latencyMillis = simulation.latencyMillis,
    reasons = listOfNotNull(simulation.message, simulation.error), simulatedNow = now)
}
