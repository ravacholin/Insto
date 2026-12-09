package com.example.phone

import org.json.JSONObject

/**
 * The panel's single result card (pure part): what it says for each [OutcomeVerdict] and what gets «Deshacer».
 * Handing an intent to another app is never shown as verified (rule of 1.20.0): it says «Se lo pasé a la app».
 * Nothing here touches Android.
 */
data class ActionResultCard(
  val verdict: OutcomeVerdict,
  val title: String,
  /** One line: what happened. */
  val line: String,
  /** Why it failed; only with [OutcomeVerdict.NOT_ACHIEVED]. */
  val reason: String? = null,
  /** Elapsed realtime millis until which «Deshacer» is offered; null when it is not. */
  val undoUntil: Long? = null,
  /** The card answers an undo: no second «Deshacer». */
  val isUndo: Boolean = false,
  /**
   * Android has not reported the new state yet: the card says so discreetly and is replaced, for this same [id] only,
   * once the check is conclusive or its time is up. Never a reason to run the action again.
   */
  val verifying: Boolean = false,
  /** Which action the card belongs to: a late check or undo updates only the card with its own id. */
  val id: Long = 0,
  /** Follow-ups on what the action touched (an Omniremote device): typed, few ([InfoActions]). */
  val actions: List<InfoAction> = emptyList(),
  /** A remark that is not a failure, in the reason's slot (a voice correction: «La de las 7:00 sigue…»). */
  val note: String? = null,
  /** 1.45.0: what plays, for the live media card (app, track, artist and its three buttons). */
  val media: MediaSnapshot? = null,
  /** 1.45.0: a scene's end (wall clock), for its countdown. */
  val endsAt: Long? = null,
  /** 1.45.0: the error of a step that failed (a scene's), whose one-touch fix the card offers. */
  val fixError: String? = null,
  /** 1.55.0: the Insto timer the card is about (started, paused, resumed or lengthened), for its live time and thread. */
  val timerId: String? = null,
)

/** What a «Deshacer» puts back. Only what is really reversible; never a message, a call or an app opened. */
enum class UndoKind { VOLUME, RINGER, DND, TORCH, TEMPORARY_MODE, CALENDAR_EVENT }

object ResultUndoPolicy {
  /** How long the card offers «Deshacer». */
  const val WINDOW_MILLIS = 6_000L

  /**
   * What a result of [command] can be undone as; null when it never gets «Deshacer». The states [UndoPolicy] already
   * reverts for Instinct (volume, silence and vibrate, Do not disturb, torch, temporary modes) and a calendar event
   * Insto itself created ([executionData] with `"undo":"create"`, the same mark Instinct's calendar actions leave).
   */
  fun kind(command: PhoneCommand, executionData: String? = null): UndoKind? = when {
    calendarCreated(executionData) -> UndoKind.CALENDAR_EVENT
    !UndoPolicy.reversible(command) -> null
    command is PhoneCommand.Volume -> UndoKind.VOLUME
    command is PhoneCommand.Torch -> UndoKind.TORCH
    command is PhoneCommand.TemporaryMode -> UndoKind.TEMPORARY_MODE
    command is PhoneCommand.Platform && (command.action == PlatformAction.DND_ON || command.action == PlatformAction.DND_OFF) -> UndoKind.DND
    command is PhoneCommand.Platform -> UndoKind.RINGER
    else -> null
  }

  fun calendarCreated(executionData: String?): Boolean = executionData != null &&
    runCatching { JSONObject(executionData).optString("undo") == "create" }.getOrDefault(false)

  /** «Deshacer» only for something reversible that was observed to happen: an unverified change is not undone blind. */
  fun offered(kind: UndoKind?, verdict: OutcomeVerdict): Boolean = kind != null && verdict == OutcomeVerdict.VERIFIED

  /** Whether «Deshacer» is still on the card at [now]. */
  fun open(card: ActionResultCard?, now: Long): Boolean = card?.undoUntil != null && now in 0..card.undoUntil

  /**
   * Whether an undo of [reversal] put the state back, read again with the same verifier as the action ([after]).
   * [dispatched] false: the person changed it after the order, or Android refused it.
   */
  fun judgeUndo(reversal: Reversal, dispatched: Boolean, after: DeviceReading?): Observation {
    if (!dispatched) return Observation(OutcomeVerdict.NOT_ACHIEVED, detail = ResultCardText.UNDO_REFUSED)
    val back: Boolean? = when (reversal) {
      is Reversal.Volume -> after?.volume?.let { it == reversal.previous }
      is Reversal.Ringer -> after?.ringerMode?.let { it == reversal.previous }
      is Reversal.Interruptions -> after?.interruptionFilter?.let { it == reversal.previous }
      is Reversal.Torch -> after?.torch?.let { it == reversal.restore }
      is Reversal.Temporary -> when {
        after?.temporaryActive == true -> false
        after?.temporaryActive == false -> after.temporaryCurrent?.let { it == reversal.previous }
        else -> null
      }
    }
    return when (back) {
      true -> Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.CAUSED, "volvió a como estaba")
      false -> Observation(OutcomeVerdict.NOT_ACHIEVED, detail = "no volvió a como estaba")
      null -> Observation(OutcomeVerdict.INDETERMINATE, detail = "no pude leer el estado")
    }
  }

  /** A calendar undo checks itself ([PhoneActionResult.verifiedLocally]): its result, as a verdict. */
  fun verdictOf(result: PhoneActionResult): OutcomeVerdict = when (result.outcome) {
    PhoneActionOutcome.COMPLETED -> if (result.verifiedLocally) OutcomeVerdict.VERIFIED else OutcomeVerdict.INDETERMINATE
    PhoneActionOutcome.HANDOFF -> OutcomeVerdict.NOT_OBSERVABLE
    PhoneActionOutcome.UNCERTAIN -> OutcomeVerdict.INDETERMINATE
    PhoneActionOutcome.REJECTED, PhoneActionOutcome.NEEDS_INPUT -> OutcomeVerdict.NOT_ACHIEVED
  }

  /** The journal state an undo ends in. */
  fun journalState(verdict: OutcomeVerdict): ExecutionState = when (verdict) {
    OutcomeVerdict.VERIFIED -> ExecutionState.VERIFIED
    OutcomeVerdict.NOT_ACHIEVED -> ExecutionState.FAILED
    OutcomeVerdict.NOT_OBSERVABLE, OutcomeVerdict.INDETERMINATE -> ExecutionState.UNCERTAIN
  }
}

/** The card's wording, short and in Spanish. */
object ResultCardText {
  const val UNDO = "Deshacer"
  const val CLOSE = "Cerrar"
  const val RETRY = "Reintentar"
  const val UNDO_REFUSED = "lo cambiaste después o Android no lo permitió"

  fun title(verdict: OutcomeVerdict): String = when (verdict) {
    OutcomeVerdict.VERIFIED -> "Hecho"
    OutcomeVerdict.NOT_OBSERVABLE -> "Se lo pasé a la app"
    OutcomeVerdict.INDETERMINATE -> "No pude confirmarlo"
    OutcomeVerdict.NOT_ACHIEVED -> "No se pudo"
  }

  /**
   * The card for a result: [message] is what the action said, [detail] the verifier's observation. A failure keeps the
   * line on what was asked ([command]) and the reason apart.
   */
  fun of(verdict: OutcomeVerdict, command: PhoneCommand, message: String, detail: String, undoUntil: Long? = null): ActionResultCard {
    val summary = runCatching { PhoneCommandCodec.summary(command) }.getOrDefault("")
    val clean = message.trim()
    return when (verdict) {
      OutcomeVerdict.NOT_ACHIEVED -> ActionResultCard(verdict, title(verdict), summary.ifBlank { clean },
        reason = detail.trim().takeIf { it.isNotEmpty() && it != summary } ?: clean.takeIf { it.isNotEmpty() } ?: "sin motivo conocido")
      // 1.50.0: a playback request says what was observed («Reproduciendo…», «Envié la solicitud…, pero…»), not «pedí».
      else -> ActionResultCard(verdict, title(verdict),
        detail.trim().takeIf { command is PhoneCommand.MusicSearch && it.isNotEmpty() && it != ActionOutcomeRules.HANDED_OFF }
          ?: verifiedLine(verdict, command) ?: clean.ifBlank { summary }, undoUntil = undoUntil,
        // 1.59.0: what an unconfirmed result means for that capability («revisalo antes de volver a intentarlo»).
        note = ActionAssurance.unconfirmedNote(command, verdict))
    }
  }

  /** 1.59.0: an observed absolute level says the level («Volumen multimedia al 40 %»), not «ajustado». */
  private fun verifiedLine(verdict: OutcomeVerdict, command: PhoneCommand): String? =
    if (verdict == OutcomeVerdict.VERIFIED && command is PhoneCommand.Volume && command.operation == VolumeOp.SET)
      "Volumen multimedia al ${command.percent.coerceIn(0, 100)} %" else null

  const val CHECKING = "Comprobando…"

  /** While Android has not reported the new state: what was said, and a discreet «Comprobando…». */
  fun checking(command: PhoneCommand, message: String, id: Long): ActionResultCard {
    val summary = runCatching { PhoneCommandCodec.summary(command) }.getOrDefault("")
    return ActionResultCard(OutcomeVerdict.INDETERMINATE, CHECKING, message.trim().ifBlank { summary }, verifying = true, id = id)
  }

  /** The card after «Deshacer»: never offers another. */
  fun undone(verdict: OutcomeVerdict, command: PhoneCommand, detail: String): ActionResultCard {
    val summary = runCatching { PhoneCommandCodec.summary(command) }.getOrDefault("")
    val line = "Deshacer: " + summary.ifBlank { "la última acción" }
    return ActionResultCard(verdict, title(verdict), line,
      reason = detail.takeIf { verdict == OutcomeVerdict.NOT_ACHIEVED && it.isNotBlank() }, isUndo = true)
  }

  /** The journal's line for an undo: what it reverts, never more. */
  fun journalLine(command: PhoneCommand): String = "deshacer: " + runCatching { PhoneCommandCodec.summary(command) }.getOrDefault("acción")
}
