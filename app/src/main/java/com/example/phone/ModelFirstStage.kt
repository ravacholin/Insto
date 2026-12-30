package com.example.phone

import com.example.ai.AiFailure
import com.example.ai.AiRecoveryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * «IA primero» (docs/INTERPRETACION-HIBRIDA.md): the phone ends what it reads whole; everything else is read by one
 * model call, checked by [ModelProposalCheck] and confirmed by [ModelActionPolicy]. A second call exists only after a
 * technical failure, an invalid answer or, 1.114.0, a slow one ([both]), and never a third. With no answer, null: the grammar of always stands.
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
    val attempts = readers.flatMap { it.attempts(request) }
    val main = attempts.firstOrNull() ?: return Outcome(null, NO_MODEL)
    val other = attempts.firstOrNull { it.provider != main.provider }
    // The circuit guards the first provider only while another one can answer instead.
    val circuit = if (other != null) breaker.acquire() else null
    return when {
      other == null -> alone(request, route, main, attempts.drop(1), backup = false)
      circuit == null -> alone(request, route, other, attempts.filter { it.provider != main.provider && it !== other }, backup = true)
        .let { explained(it, "${main.provider.label} está en pausa" + (lastFailure?.let { why -> " ($why)" } ?: "")) }
      else -> try { both(request, route, main, other, circuit) } finally { breaker.abandon(circuit) }
    }
  }

  /** The last failure of the main provider: while its circuit is open, the reason it is not asked. */
  @Volatile private var lastFailure: String? = null

  /** «Gemini tardó demasiado»: the main provider's failure in a few words, never its text. */
  private fun said(provider: com.example.ai.AiProvider, error: DecisionException): String = provider.label + " " + when (AiFailure.of(error)) {
    AiFailure.QUOTA -> "alcanzó su cuota"
    AiFailure.AUTH -> "rechazó la clave"
    AiFailure.TIMEOUT, AiFailure.BUDGET_EXHAUSTED -> "tardó demasiado"
    AiFailure.STALE_CONNECTION -> "no contestó por una conexión caída"
    AiFailure.CONNECTION -> "no se pudo conectar"
    AiFailure.SERVER -> "tuvo un problema en su servidor"
    AiFailure.MODEL_MISSING -> "no tiene disponible el modelo elegido"
    AiFailure.INVALID_FORMAT, AiFailure.INTERRUPTED -> "contestó algo que no se pudo leer"
    AiFailure.REQUEST_REJECTED -> "rechazó la solicitud"
    AiFailure.CIRCUIT_OPEN -> "está en pausa"
    else -> "no contestó"
  }

  /** [outcome] of the backup, saying also why the main provider did not answer. */
  private fun explained(outcome: Outcome, why: String?): Outcome {
    if (why == null) return outcome
    val external = outcome.result as? InterpretationResult.External
    return when {
      external != null && external.basis == DestinationBasis.FALLBACK -> Outcome(external.copy(mainFailure = why), calls = outcome.calls)
      outcome.failure != null && outcome.failure.healthCode() != HealthCode.SAFETY_BLOCK ->
        Outcome(null, outcome.failure.copy(message = "${outcome.failure.message} Antes, $why."), outcome.calls)
      else -> outcome
    }
  }

  /** What a provider's call ended in: the result its reading becomes, or why there is none. */
  private class Ended(val result: InterpretationResult?, val error: DecisionException?)

  private suspend fun judge(request: InterpretationRequest, attempt: ReadAttempt, read: Result<ModelReading>, backup: Boolean): Ended = try {
    Ended(judged(request, read.getOrThrow(), backup), null)
  } catch (error: DecisionException) {
    // It arrived and was read, but what it says breaks the contract: discarded, not used.
    if (read.isSuccess) com.example.ai.AiRequestCalls.current()?.discardLast(attempt.function)
    Ended(null, error)
  }

  /** The call of [attempt], with its failure kept for whoever awaits it. A cancellation is never one. */
  private suspend fun read(attempt: ReadAttempt, request: InterpretationRequest, route: PhoneRoute, millis: Long, backup: Boolean, patience: ProviderPatience? = null): Result<ModelReading> =
    // Its own copy of the clock: a Calendar is not safe to read from two calls at once.
    try { Result.success(ask(attempt, RequestContract.Input(request.copy(now = request.now.clone() as java.util.Calendar), route), millis, backup, patience)) }
    catch (error: DecisionException) { Result.failure(error) }

  /** Only one provider can answer: one call, and a second model of it only when the first does not exist. */
  private suspend fun alone(request: InterpretationRequest, route: PhoneRoute, first: ReadAttempt, siblings: List<ReadAttempt>, backup: Boolean): Outcome {
    var attempt = first
    var calls = 0
    while (true) {
      calls++
      val began = System.nanoTime()
      val ended = judge(request, attempt, read(attempt, request, route, FALLBACK_MILLIS, backup || calls > 1), backup || calls > 1)
      if (backup || calls > 1) fallbackEnded(ended, began)
      if (ended.result != null) return Outcome(ended.result, calls = calls)
      val error = ended.error!!
      attempt = siblings.takeIf { calls < MAX_CALLS }?.firstOrNull { AiRecoveryPolicy.allowsNext(error, attempt.provider, it.provider) }
        ?: return Outcome(null, error.asFailure(), calls)
    }
  }

  private fun fallbackEnded(ended: Ended, began: Long) = GeminiDiagnostics.observe("ai.fallback",
    ended.result?.let(GeminiDiagnostics::resultCode) ?: ended.error!!.operationalCode, (System.nanoTime() - began) / 1_000_000)

  /**
   * [main], and [other] as soon as it fails or, 1.114.0, when it has not answered in [PARALLEL_AFTER_MILLIS]: then both are
   * waited for and one result comes out. An action or a question of whichever is first ends the race and cancels the other
   * call. What only the main provider may decide alone (a destination, «no se puede», a reading the code refuses) waits
   * for it: its answer stands and, without one, the backup's does with the rules of a backup. Everything is decided here,
   * in one coroutine; the calls only return what they read.
   */
  private suspend fun both(request: InterpretationRequest, route: PhoneRoute, main: ReadAttempt, other: ReadAttempt, circuit: CircuitAttempt): Outcome = coroutineScope {
    val patience = ProviderPatience(PRIMARY_MILLIS, FALLBACK_MILLIS)
    val mainCall = async { read(main, request, route, FALLBACK_MILLIS, backup = false, patience = patience) }
    var why: String? = null
    fun failed(error: DecisionException): Boolean {
      breaker.complete(circuit, error)
      why = said(main.provider, error)
      lastFailure = why
      return AiRecoveryPolicy.allowsNext(error, main.provider, other.provider)
    }
    var mainFailed = false
    // A circuit trying the main provider again after its failures needs its real answer: that one is not raced.
    (if (circuit.probe) mainCall.await() else withTimeoutOrNull(PARALLEL_AFTER_MILLIS) { mainCall.await() })?.let { read ->
      val ended = judge(request, main, read, backup = false)
      if (ended.result != null) { breaker.complete(circuit, null); return@coroutineScope Outcome(ended.result, calls = 1) }
      if (!failed(ended.error!!)) return@coroutineScope Outcome(null, ended.error.asFailure(), 1)
      mainFailed = true
    }
    val parallel = !mainFailed
    if (parallel) {
      LocalCounters.add(LocalCounters.Key.AI_PARALLEL_ASKED)
      // 1.114.1: the silence may be the connection's, and the backup's idle one may have died with it. Until 1.113 the
      // backup left after the main call failed, which already renewed it; asked earlier, it has to be renewed here.
      ProviderHttp.suspectConnections()
    }
    val began = System.nanoTime()
    val otherCall = async { read(other, request, route, FALLBACK_MILLIS, backup = true) }
    var backup: Ended? = null
    fun useBackup(ended: Ended): Outcome {
      // «ai.fallback» is what answered after a failure: a race the backup won says nothing of it.
      if (mainFailed) fallbackEnded(ended, began)
      if (parallel && ended.result != null) LocalCounters.add(LocalCounters.Key.AI_PARALLEL_WON)
      return explained(Outcome(ended.result, ended.error?.asFailure(), MAX_CALLS), why)
    }
    try {
      while (true) {
        val (fromMain, read) = select<Pair<Boolean, Result<ModelReading>>> {
          // The main provider first: with both answers here, its own is the one used.
          if (!mainFailed) mainCall.onAwait { true to it }
          if (backup == null) otherCall.onAwait { false to it }
        }
        if (fromMain) {
          val ended = judge(request, main, read, backup = false)
          if (ended.result != null || !failed(ended.error!!)) {
            if (ended.result != null) breaker.complete(circuit, null)
            drop(otherCall, other, InterpretationStage.FALLBACK)
            return@coroutineScope Outcome(ended.result, ended.error?.asFailure(), MAX_CALLS)
          }
          mainFailed = true
          backup?.let { return@coroutineScope useBackup(it) }
        } else {
          val ended = judge(request, other, read, backup = true)
          backup = ended
          if (mainFailed) return@coroutineScope useBackup(ended)
          if (ended.result.let { it is InterpretationResult.Direct || it is InterpretationResult.Plan || it is InterpretationResult.Incomplete }) {
            // Losing the race is no failure of the main provider: its circuit is left as it was.
            drop(mainCall, main, InterpretationStage.EXTRACTION)
            return@coroutineScope useBackup(ended)
          }
          if (ended.result == null) patience.extend()
        }
      }
      @Suppress("UNREACHABLE_CODE") error("unreachable")
    } catch (cancelled: CancellationException) {
      if (backup?.result != null) com.example.ai.AiRequestCalls.current()?.abandonLast(other.function)
      throw cancelled
    }
  }

  /** The call that lost: cancelled if it was still out, and never counted as used if its answer had already arrived. */
  private suspend fun drop(call: Deferred<Result<ModelReading>>, attempt: ReadAttempt, stage: InterpretationStage) {
    call.cancel()
    call.join()
    com.example.ai.AiRequestCalls.current()?.abandonLast(attempt.function)
    currentCoroutineContext()[InterpretationTimings]?.lost(stage)
  }

  private suspend fun ask(attempt: ReadAttempt, input: RequestContract.Input, millis: Long, backup: Boolean, patience: ProviderPatience?): ModelReading {
    GeminiDiagnostics.extraction()
    val reading = try {
      timedStage(if (backup) InterpretationStage.FALLBACK else InterpretationStage.EXTRACTION) {
        providerStage(millis, patience) { com.example.ai.forAiFunction(attempt.function) { attempt.read(input) } }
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
    /** 1.114.0: how long the first provider has before the other one is asked too, without cancelling it. */
    const val PARALLEL_AFTER_MILLIS = 1_500L
    /** Leaves room for the backup inside [com.example.ai.AiBudgets.COMMAND_MILLIS]; [FALLBACK_MILLIS] when the backup already failed. */
    private const val PRIMARY_MILLIS = 4_000L
    private const val FALLBACK_MILLIS = 8_000L
    private val NO_MODEL = InterpretationResult.Failure(GeminiFailureKind.UNAVAILABLE, "No hay un modelo disponible. El pedido se conserva.", HealthCode.DISABLED.name)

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
