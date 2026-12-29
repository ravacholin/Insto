package com.example.phone

import com.example.session.DispatchState

/**
 * Insto Assurance (1.59.0), the pure part: one reading of what an action really did, shared by every path that runs
 * actions. Nothing here adds a state: it translates the existing ones ([PhoneActionOutcome] + [PhoneActionResult.effectUnverified],
 * [OutcomeVerdict], [DispatchState]) into the step status of a [WorkflowRunner], the mark of a chain's card, the kind
 * of Instinct's acknowledgement and the decision to try again.
 *
 * The rule all of them follow: **executed is not completed**. A failure whose effect could not be verified (an
 * automation that touched controls, a write that timed out) may already have happened: it is uncertain, never
 * failed, so nothing retries it as if it had not run. Only an observed state (or a local result that verified itself)
 * is a confirmation; a handoff to another app is delegated, not done.
 *
 * Why the three compound paths still differ on an uncertain step (point 4 of the audit, kept on purpose):
 * - **Chain** («… y …», [com.example.ui.ChainExecution]): the person is looking at the panel and the card marks the
 *   step «?». The next step runs, because every step was confirmed together and an unconfirmed reading is not evidence
 *   of a failure. A step that **failed** stops the chain.
 * - **Panel workflow** (a configured routine, a plan): waits for an explicit «Continuar» on the uncertain step. The plan
 *   is long-lived (persisted) and may be resumed after the panel closed: the person acknowledges before going on.
 * - **Instinct's routine** ([InstinctRoutineRun]): stops. Nobody is watching and Instinct cannot answer a question;
 *   continuing blindly could pile effects on top of one that is unknown. The acknowledgement says «incierto».
 */
object ActionAssurance {

  /** The dispatch state of [result], refined by what was observed when there is an [observation]. */
  fun dispatch(result: PhoneActionResult, observation: Observation? = null): DispatchState {
    val base = DispatchState.of(result)
    if (observation == null || base == DispatchState.NOT_DISPATCHED) return base
    return when (observation.verdict) {
      OutcomeVerdict.VERIFIED -> DispatchState.CONFIRMED
      // A failure observed after an unverified effect is still only a reading: never a proof that nothing happened.
      OutcomeVerdict.NOT_ACHIEVED -> if (base == DispatchState.DISPATCHED_UNCERTAIN && result.outcome != PhoneActionOutcome.HANDOFF)
        DispatchState.DISPATCHED_UNCERTAIN else DispatchState.FAILED
      OutcomeVerdict.INDETERMINATE, OutcomeVerdict.NOT_OBSERVABLE ->
        if (base == DispatchState.FAILED) DispatchState.FAILED else DispatchState.DISPATCHED_UNCERTAIN
    }
  }

  /** Whether [result] reports a failure that may nonetheless have had its effect. */
  fun possiblyApplied(result: PhoneActionResult): Boolean =
    result.outcome == PhoneActionOutcome.REJECTED && result.effectUnverified

  /** The status a [WorkflowRunner] step takes from [result]. Uncertain is never FAILED, so «Reintentar» cannot reach it. */
  fun stepStatus(result: PhoneActionResult): StepStatus = when (result.outcome) {
    PhoneActionOutcome.NEEDS_INPUT -> StepStatus.WAITING_INPUT
    PhoneActionOutcome.UNCERTAIN -> StepStatus.UNCERTAIN
    PhoneActionOutcome.REJECTED -> if (result.effectUnverified) StepStatus.UNCERTAIN else StepStatus.FAILED
    PhoneActionOutcome.HANDOFF -> StepStatus.HANDED_OFF
    PhoneActionOutcome.COMPLETED -> StepStatus.COMPLETED
  }

  /**
   * What the person sees about [result] once judged: a failure whose effect is unverified stays INDETERMINATE even
   * where a path used to collapse every rejection into NOT_ACHIEVED.
   */
  fun verdict(result: PhoneActionResult, observation: Observation): OutcomeVerdict = when {
    possiblyApplied(result) -> OutcomeVerdict.INDETERMINATE
    result.outcome == PhoneActionOutcome.REJECTED -> OutcomeVerdict.NOT_ACHIEVED
    else -> observation.verdict
  }

  /** A chain's card mark for one step: «?» for a possibly applied effect, never «✗». */
  fun chainMark(result: PhoneActionResult, observation: Observation): CompoundChainPolicy.Mark = when (verdict(result, observation)) {
    OutcomeVerdict.NOT_ACHIEVED -> CompoundChainPolicy.Mark.FAILED
    OutcomeVerdict.VERIFIED -> CompoundChainPolicy.Mark.DONE
    OutcomeVerdict.NOT_OBSERVABLE -> CompoundChainPolicy.Mark.HANDED
    OutcomeVerdict.INDETERMINATE -> CompoundChainPolicy.Mark.UNCERTAIN
  }

  /** The acknowledgement kind for a result not judged further (the same as [ActionOutcomeRules.ack] on its verdict). */
  fun ackKind(result: PhoneActionResult, needsUser: Boolean): AckKind = when {
    result.outcome == PhoneActionOutcome.UNCERTAIN || possiblyApplied(result) -> AckKind.UNCERTAIN
    result.outcome == PhoneActionOutcome.REJECTED -> AckKind.ERROR
    needsUser -> AckKind.WAITING
    else -> AckKind.OK
  }

  /** Counts how an action ended (the Centro de salud's «Acciones: …»), and a verification slower than 2 s. */
  fun count(verdict: OutcomeVerdict, verifyMillis: Long? = null) {
    LocalCounters.add(when (verdict) {
      OutcomeVerdict.VERIFIED -> LocalCounters.Key.ASSURANCE_VERIFIED
      OutcomeVerdict.NOT_OBSERVABLE -> LocalCounters.Key.ASSURANCE_DELEGATED
      OutcomeVerdict.INDETERMINATE -> LocalCounters.Key.ASSURANCE_UNCERTAIN
      OutcomeVerdict.NOT_ACHIEVED -> LocalCounters.Key.ASSURANCE_FAILED
    })
    if (verifyMillis != null && verifyMillis > SLOW_VERIFY_MILLIS) LocalCounters.add(LocalCounters.Key.ASSURANCE_VERIFY_SLOW)
  }

  const val SLOW_VERIFY_MILLIS = 2_000L

  // ---- Recovery (1.4) ----

  /** Why an action did not end verified, before deciding anything about trying again. */
  enum class Cause(val label: String) {
    PERMISSION("Hace falta un permiso"),
    BUSY("Recurso ocupado por otra orden"),
    STARTING("La app se está iniciando"),
    UNAVAILABLE("Servicio no disponible"),
    CONNECTION("Conexión cortada"),
    STALE("Estado desactualizado"),
    DEFINITIVE("Fallo definitivo"),
    NOT_OBSERVABLE("No se puede observar"),
    POSSIBLY_APPLIED("Posiblemente ejecutada"),
    CANCELLED("Cancelada o reemplazada"),
  }

  fun cause(result: PhoneActionResult, observation: Observation?): Cause = when {
    result.needsCamera || result.needsContacts || result.needsNotifications || result.accessSettingsAction != null ||
      result.healthCode == HealthCode.PERMISSION.name -> Cause.PERMISSION
    result.message == ActionResources.BUSY_MESSAGE -> Cause.BUSY
    possiblyApplied(result) || result.outcome == PhoneActionOutcome.UNCERTAIN -> Cause.POSSIBLY_APPLIED
    result.healthCode in connectionCodes -> Cause.CONNECTION
    result.healthCode in unavailableCodes -> Cause.UNAVAILABLE
    result.outcome == PhoneActionOutcome.REJECTED -> Cause.DEFINITIVE
    observation?.verdict == OutcomeVerdict.INDETERMINATE -> Cause.STARTING
    observation?.verdict == OutcomeVerdict.NOT_OBSERVABLE || result.outcome == PhoneActionOutcome.HANDOFF -> Cause.NOT_OBSERVABLE
    observation?.verdict == OutcomeVerdict.NOT_ACHIEVED -> Cause.STALE
    else -> Cause.DEFINITIVE
  }

  private val connectionCodes = setOf(HealthCode.TIMEOUT, HealthCode.NETWORK, HealthCode.OFFLINE, HealthCode.CONNECT, HealthCode.DNS,
    HealthCode.TLS, HealthCode.STALE_CONNECTION).map { it.name }.toSet()
  private val unavailableCodes = setOf(HealthCode.PROVIDER_DOWN, HealthCode.UNSUPPORTED, HealthCode.DISABLED, HealthCode.CIRCUIT_OPEN)
    .map { it.name }.toSet()

  sealed interface Recovery {
    /** Send the same command once more, with the same target. */
    data object RetryOnce : Recovery
    /** Nothing automatic; [offer]: «Reintentar» may be shown because nothing could have happened. */
    data class None(val reason: String, val offer: Boolean = false, val avoidedDuplicate: Boolean = false) : Recovery
  }

  /**
   * Whether an action that did not end verified may be sent again on its own. Only an idempotent command with an
   * absolute target ([OutcomeSettling.Retry.AUTOMATIC_ONCE]), only once ([attempts] so far), only when the reading
   * shows that nothing changed at all ([untouched]: a different value means someone, or Android, changed it: never
   * overwritten), and only while the request is still current. A command whose last dispatch is uncertain is never
   * repeated: the incertitude stops the recovery when it could duplicate an effect.
   */
  fun recovery(
    command: PhoneCommand,
    result: PhoneActionResult,
    observation: Observation,
    attempts: Int,
    lastState: DispatchState?,
    current: Boolean,
    untouched: Boolean,
  ): Recovery {
    val policy = OutcomeSettling.policy(command)
    if (observation.verdict == OutcomeVerdict.VERIFIED) return Recovery.None("verificada")
    if (!current) return Recovery.None("hubo un pedido nuevo")
    if (possiblyApplied(result) || result.outcome == PhoneActionOutcome.UNCERTAIN || lastState == DispatchState.DISPATCHED_UNCERTAIN)
      return Recovery.None("puede haberse hecho; no se repite", avoidedDuplicate = policy.retry != OutcomeSettling.Retry.AUTOMATIC_ONCE)
    if (policy.retry != OutcomeSettling.Retry.AUTOMATIC_ONCE) return Recovery.None("no se reintenta sola",
      offer = result.outcome == PhoneActionOutcome.REJECTED && !result.effectUnverified && policy.retry == OutcomeSettling.Retry.ON_REQUEST,
      avoidedDuplicate = observation.verdict == OutcomeVerdict.INDETERMINATE && policy.retry == OutcomeSettling.Retry.NEVER)
    if (attempts >= 1) return Recovery.None("reintento agotado")
    if (observation.verdict != OutcomeVerdict.NOT_ACHIEVED || result.outcome != PhoneActionOutcome.COMPLETED)
      return Recovery.None("sin evidencia de que no ocurrió")
    if (!untouched) return Recovery.None("el estado cambió por otro lado; no se pisa")
    return Recovery.RetryOnce
  }

  /**
   * Whether the reading after the action shows exactly the state before it, for the field [command] changes: the
   * write did not take. Unknown readings are never «untouched».
   */
  fun untouched(command: PhoneCommand, before: DeviceReading?, after: DeviceReading?): Boolean {
    if (before == null || after == null) return false
    fun <T> same(a: T?, b: T?) = a != null && b != null && a == b
    return when (command) {
      is PhoneCommand.Volume -> same(before.volume, after.volume)
      is PhoneCommand.Torch -> same(before.torch, after.torch)
      is PhoneCommand.Platform -> when (command.action) {
        PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON -> same(before.ringerMode, after.ringerMode)
        PlatformAction.DND_ON, PlatformAction.DND_OFF -> same(before.interruptionFilter, after.interruptionFilter)
        else -> false
      }
      else -> false
    }
  }

  /**
   * The card's words for a state without confirmation, by capability (1.7): what was asked, what is known, and when it
   * is wise to look before trying again. Null where the card's usual wording already says it.
   */
  fun unconfirmedNote(command: PhoneCommand, verdict: OutcomeVerdict): String? {
    if (verdict == OutcomeVerdict.VERIFIED || verdict == OutcomeVerdict.NOT_ACHIEVED) return null
    return when (OutcomeSettling.policy(command).capability) {
      OutcomeSettling.Capability.CALENDAR -> "No pude verificar si se creó el evento. Revisalo antes de volver a intentarlo."
      OutcomeSettling.Capability.MESSAGE -> "No pude verificar si se envió. Revisá la conversación antes de volver a intentarlo."
      OutcomeSettling.Capability.CLOCK_ALARM -> "El reloj recibió la alarma; revisala en la app Reloj."
      OutcomeSettling.Capability.OMNIREMOTE -> "No pude verificar si el dispositivo respondió. Revisalo antes de repetir."
      OutcomeSettling.Capability.APP -> "La app se abrió; eso no confirma nada más."
      else -> null
    }
  }
}
