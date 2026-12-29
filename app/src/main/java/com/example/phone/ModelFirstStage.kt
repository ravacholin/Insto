package com.example.phone

import com.example.ai.AiRecoveryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * «IA primero» (docs/INTERPRETACION-HIBRIDA.md): the phone ends what it reads whole; everything else is read by one
 * model call, checked by [ModelProposalCheck] and confirmed by [ModelActionPolicy]. A second call exists only after a
 * technical failure or an invalid answer, and never a third. With no answer, null: the grammar of always stands.
 */
internal class ModelFirstStage(
  private val local: LocalInterpretationStage,
  private val readers: List<RequestReader>,
  /** The circuit of whoever is asked first: open, the other provider is asked directly. */
  private val breaker: DecisionsCircuitBreaker,
) {
  /** [result] null: no model answered, because of [failure]. [calls]: how many were made. */
  class Outcome(val result: InterpretationResult?, val failure: InterpretationResult.Failure? = null, val calls: Int = 0)

  suspend fun interpret(request: InterpretationRequest, route: PhoneRoute, stage: (String) -> Unit): Outcome {
    RequestSafetyPolicy.refusal(request.text)?.takeIf(::final)?.let { return Outcome(it.asResult()) }
    if (route == PhoneRoute.Cancel) return Outcome(InterpretationResult.Rejected("Pedido cancelado.", RejectionReason.CANCELLED))
    local.complete(request, route)?.let { return Outcome(it) }
    stage("Interpretando…")
    val pending = readers.flatMap { it.attempts(request) }.toMutableList()
    val input = RequestContract.Input(request, route)
    var failure: InterpretationResult.Failure? = null
    var calls = 0
    // The circuit guards the first provider only while another one can answer instead.
    val first = pending.firstOrNull()?.provider
    val guarded = pending.any { it.provider != first }
    var circuit = if (guarded) breaker.acquire() else null
    var backup = guarded && circuit == null
    if (backup) pending.removeAll { it.provider == first }
    while (pending.isNotEmpty() && calls < MAX_CALLS) {
      val attempt = pending.removeAt(0)
      calls++
      val began = System.nanoTime()
      fun backupEnded(code: HealthCode) {
        if (backup) GeminiDiagnostics.observe("ai.fallback", code, (System.nanoTime() - began) / 1_000_000)
      }
      try {
        val reading = ask(attempt, input, if (guarded && !backup) PRIMARY_MILLIS else FALLBACK_MILLIS, backup)
        val judged = try { judged(request, reading, backup) } catch (error: Exception) {
          // It arrived and was read, but what it says breaks the contract: discarded, not used.
          com.example.ai.AiRequestCalls.current()?.discardLast(attempt.function)
          throw error
        }
        backupEnded(GeminiDiagnostics.resultCode(judged))
        circuit?.let { breaker.complete(it, null) }
        return Outcome(judged, calls = calls)
      } catch (error: DecisionException) {
        backupEnded(error.operationalCode)
        circuit?.let { breaker.complete(it, error) }
        failure = error.asFailure()
        // Another provider first; a second model of the same one only when this model does not exist.
        val next = pending.sortedBy { it.provider == attempt.provider }.firstOrNull { AiRecoveryPolicy.allowsNext(error, attempt.provider, it.provider) }
        pending.clear()
        next?.let(pending::add)
        backup = true
      } finally {
        circuit?.let(breaker::abandon)
        circuit = null
      }
    }
    return Outcome(null, failure ?: InterpretationResult.Failure(GeminiFailureKind.UNAVAILABLE, "No hay un modelo disponible. El pedido se conserva.",
      HealthCode.DISABLED.name), calls)
  }

  private suspend fun ask(attempt: ReadAttempt, input: RequestContract.Input, millis: Long, backup: Boolean): ModelReading {
    GeminiDiagnostics.extraction()
    val reading = try {
      timedStage(if (backup) InterpretationStage.FALLBACK else InterpretationStage.EXTRACTION) {
        providerStage(millis) { com.example.ai.forAiFunction(attempt.function) { attempt.read(input) } }
      }
    } catch (_: TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      null
    } catch (missing: GeminiTransport.ModelUnavailable) {
      throw DecisionException("El modelo elegido no está disponible. El pedido se conserva.", GeminiFailureKind.UNAVAILABLE, HealthCode.MODEL)
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      throw error
    } catch (_: Exception) {
      throw DecisionException("La interpretación no fue válida. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
    } ?: throw DecisionException("La interpretación tardó demasiado. El pedido se conserva.", GeminiFailureKind.TIMEOUT)
    // A late answer to a request that is no longer current is dropped here.
    currentCoroutineContext().ensureActive()
    return reading
  }

  /** What the reading becomes. A proposal that breaks the draft's contract is an invalid answer. */
  private fun judged(request: InterpretationRequest, reading: ModelReading, backup: Boolean): InterpretationResult = when (reading) {
    is ModelReading.Unusable -> InterpretationResult.Rejected("${reading.message} No hice nada.", RejectionReason.UNAVAILABLE)
    is ModelReading.Unavailable -> InterpretationResult.Rejected(listOfNotNull(reading.reason?.trimEnd('.')?.plus("."),
      "Insto no puede hacerlo. No hice nada.").joinToString(" "), RejectionReason.UNAVAILABLE)
    is ModelReading.External -> outside(request, reading.kind, backup)
    is ModelReading.Steps -> {
      val plan = try { request.draft?.merge(reading.plan) ?: reading.plan } catch (_: Exception) {
        throw DecisionException("La interpretación cambió el pedido en curso. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
      }
      val verdict = try { ModelProposalCheck(request).check(plan, reading.unrepresented) } catch (_: Exception) {
        throw DecisionException("La interpretación no fue válida. El pedido se conserva.", GeminiFailureKind.INVALID_RESPONSE)
      }
      when (verdict) {
        is ModelProposalCheck.Verdict.Refused -> InterpretationResult.Rejected(verdict.message, verdict.reason)
        is ModelProposalCheck.Verdict.Partial -> InterpretationResult.Rejected("Entendí: ${verdict.understood.joinToString("; ")}. " +
          "No pude hacer esta parte: ${verdict.parts.joinToString("; ") { "«$it»" }}. No hice nada.", RejectionReason.MIXED)
        is ModelProposalCheck.Verdict.Asks -> InterpretationResult.Incomplete(verdict.plan, question(verdict.plan, reading.question), backup)
        is ModelProposalCheck.Verdict.Holds -> verdict.commands.singleOrNull()?.takeIf { request.draft == null && ModelActionPolicy.direct(it) }
          ?.let { InterpretationResult.Direct(it) } ?: InterpretationResult.Plan(verdict.commands, backup, verdict.plan)
      }
    }
  }

  /** The model's own question only for one step and one datum: with more, the draft says which step it asks about. */
  private fun question(plan: DraftPlan, asked: String?): String {
    val missing = plan.steps.singleOrNull()?.missing()?.singleOrNull()
    return asked?.takeIf { missing != null && missing != "period" && '?' in it && it.length <= 120 } ?: plan.prompt()
  }

  private fun outside(request: InterpretationRequest, kind: String, backup: Boolean): InterpretationResult = when {
    request.draft != null -> InterpretationResult.Rejected("Hay un pedido pendiente. Completalo o cancelalo antes de enviar una consulta.", RejectionReason.BLOCKING_CONDITION)
    // «Si llueve, pausá la música»: doubtful only for its condition, which Insto cannot wait for. Said, never offered to others.
    kind == ExternalChoices.AMBIGUOUS && RequestSafetyPolicy.refusal(request.text)?.nature == RefusalNature.CONDITION ->
      RequestSafetyPolicy.refusal(request.text)!!.asResult()
    kind == ExternalChoices.AMBIGUOUS -> InterpretationResult.External.undecided(ExternalReason.AMBIGUOUS)
    // The only ones the backup suggested, and the only ones that say so.
    backup -> InterpretationResult.External(ExternalChoices.destination(kind), DeliveryMode.CONFIRM, DestinationBasis.FALLBACK, reason = ExternalReason.FALLBACK)
    else -> InterpretationResult.External(ExternalChoices.destination(kind),
      if (clearDestination(request)) DeliveryMode.AUTO else DeliveryMode.CONFIRM, DestinationBasis.DECISIONS)
  }

  /**
   * 1.102.0: a destination the main provider read leaves unasked, as in «Clásica», unless the request carries shared
   * text, joins a phone action to something else, or asks about what this phone holds of the person. Whether it is
   * worded as a question or has several steps does not matter: «fijate qué festivales cierran en enero y pasame la
   * lista» is one task.
   */
  private fun clearDestination(request: InterpretationRequest): Boolean = request.sourceContext == null && !request.joinedActions &&
    !InterpretationRules.joinsPhoneOrder(request) && !RequestSafetyPolicy.asksOwnPhoneData(request.text)

  companion object {
    const val MAX_CALLS = 2
    /** Leaves room for the backup inside [com.example.ai.AiBudgets.COMMAND_MILLIS]. */
    /** With another provider waiting, a slow first one is not waited for: in the evaluation of 1.99.2 it cost 6.5 s eleven times. */
    private const val PRIMARY_MILLIS = 4_000L
    private const val FALLBACK_MILLIS = 8_000L

    /** What no model reviews: a real prohibition, a retraction and a forbidden delivery. */
    fun final(refusal: RequestSafetyPolicy.Refusal): Boolean = refusal.nature in setOf(RefusalNature.PROHIBITION,
      RefusalNature.DELIVERY_PROHIBITION, RefusalNature.RETRACTION, RefusalNature.OTHER)
  }
}

/**
 * What a model's reading may run without a confirmation: one complete action, reversible or a query. Messages, calls,
 * events and reminders are left to their own cards, which show the exact data and wait; everything else is a plan to
 * confirm. It never removes a confirmation the executor asks by itself.
 */
internal object ModelActionPolicy {
  private val queries = setOf(PlatformAction.BATTERY, PlatformAction.CALENDAR_AGENDA, PlatformAction.CALENDAR_QUERY, PlatformAction.WEATHER_TEMPERATURE,
    PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST, PlatformAction.NOTIFICATION_LIST, PlatformAction.ROUTINE_LIST)
  private val ownCard = setOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY)

  /** Its card shows the exact data and waits. */
  fun asksByItself(command: PhoneCommand): Boolean = command is PhoneCommand.CalendarEvent || command is PhoneCommand.Arrival ||
    command is PhoneCommand.Platform && command.action in ownCard

  fun direct(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Timer, is PhoneCommand.Volume, is PhoneCommand.Torch, is PhoneCommand.Media, is PhoneCommand.MusicSearch,
    is PhoneCommand.SpotifySearch, is PhoneCommand.YouTubeSearch, is PhoneCommand.MapSearch, is PhoneCommand.OpenApp, is PhoneCommand.ClockList -> true
    is PhoneCommand.TimerControl -> command.operation == TimerOp.STATUS
    is PhoneCommand.Stopwatch -> command.operation == StopwatchOp.STATUS
    is PhoneCommand.Platform -> command.action in queries || command.action in ownCard || command.action == PlatformAction.BRIGHTNESS
    // Their own cards ask before anything is saved.
    is PhoneCommand.CalendarEvent, is PhoneCommand.Arrival -> true
    is PhoneCommand.Reminder -> command.order !is ReminderOrder.Delete
    // Emptying a list has its own question; crossing out and removing change what was there.
    is PhoneCommand.Notes -> command.command !is NotesCommand.Check && command.command !is NotesCommand.Remove
    else -> false
  }
}
