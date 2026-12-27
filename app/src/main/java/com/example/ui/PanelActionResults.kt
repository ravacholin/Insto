package com.example.ui

import android.os.SystemClock
import com.example.audio.VoiceLatencyStage
import android.app.Application
import com.example.phone.ActionResources
import com.example.phone.ActionResultCard
import com.example.phone.AndroidActionOutcomeVerifier
import com.example.phone.DeviceReading
import com.example.phone.InstinctUndoActions
import com.example.phone.Observation
import com.example.phone.OutcomeSettling
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelReversal
import com.example.phone.PanelHistory
import com.example.phone.PanelUndo
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.ResultCardText
import com.example.phone.ResultUndoPolicy
import com.example.phone.UndoKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The panel's result card for one action, with its check and its «Deshacer» (extracted from MainViewModel).
 *
 * The action is dispatched first; its check is separate. A reading on the main thread never waits: when Android
 * reports the new state asynchronously (torch, media, ringer, Do not disturb) the card first says «Comprobando…» and a
 * coroutine off the main thread waits for Android's change signal ([AndroidActionOutcomeVerifier.settle]), bounded per
 * kind of action. The card is then replaced only if it still is the card of that action ([ActionResultCard.id]) and
 * the request is still current: a late check or a late undo never touches a newer request's panel. The action is never
 * run again because its check is slow; «Deshacer» appears only once the change was observed.
 *
 * The history does not depend on the card ([PanelHistory]): each eligible execution gets its identity when it ran
 * ([PanelHistory.Ticket]) and its row is written at once in [history], a scope no screen owns, as «incierta» while
 * the check runs. Verification settles that same row in [history] even if the panel closes or a new request starts.
 * The panel observes the result only while that card is current. Undo uses the same process scope.
 */
internal class PanelActionResults(
  private val app: Application,
  private val scope: CoroutineScope,
  private val generation: () -> Long,
  private val card: () -> ActionResultCard?,
  private val show: (ActionResultCard?) -> Unit,
  private val io: CoroutineDispatcher = Dispatchers.IO,
  /** Writes to the history and undo: outlives the panel (the process's [com.example.BackgroundScope] by default). */
  private val history: CoroutineScope = com.example.BackgroundScope.scope,
  private val verifier: AndroidActionOutcomeVerifier = AndroidActionOutcomeVerifier(app),
  private val awaitVerification: suspend (PhoneCommand, DeviceReading?, PhoneActionResult, Observation) -> Observation = verifier::settle,
  private val recordLatency: (VoiceLatencyStage, Long) -> Unit = { _, _ -> },
  /**
   * 1.59.0: sends the same command again, on the main thread, for the one automatic recovery of an idempotent action
   * ([ActionAssurance.recovery]); null: no automatic recovery.
   */
  private val redispatch: ((PhoneCommand, ActionResources.Reservation?) -> PhoneActionResult)? = null,
  /** The dispatch record's last state for a command ([com.example.session.ActionExecutionLedger.lastState]). */
  private val lastDispatch: (PhoneCommand) -> com.example.session.DispatchState? = { null },
  /** 1.71.0: the trace of the current session's request, for the tickets issued here ([com.example.phone.ActionTrace.Request]). */
  private val trace: () -> com.example.phone.ActionTrace.Trace? = { null },
) {
  private class Probe(val command: PhoneCommand, val before: DeviceReading?, val capture: InstinctUndoActions.Capture?)
  private class PendingUndo(val command: PhoneCommand, val reversal: PanelReversal, val cardId: Long)

  /** What was read just before the panel ran a command; consumed by the next result of that same command. */
  private var probe: Probe? = null
  /** The «Deshacer» the card offers now: one, for [ResultUndoPolicy.WINDOW_MILLIS]. */
  private var pendingUndo: PendingUndo? = null
  private var checking: Job? = null
  private var nextId = 0L
  /** Cards that may be read aloud (1.39.0): never one that carries a message, a file or Instinct. Main thread only. */
  private val speakable = HashSet<Long>()

  fun speakable(id: Long): Boolean = id in speakable

  data class Presentation(val card: ActionResultCard?, val historyId: String?)

  /**
   * Read before running, once: the state before is what the verifier compares, what tells whether anything changed
   * and what «Deshacer» puts back ([InstinctUndoActions.captureFrom]). A second read happens only where the undo needs
   * something the verifier does not read.
   */
  fun probe(command: PhoneCommand) {
    val before = runCatching { verifier.read(command) }.getOrNull()
    probe = Probe(command, before,
      if (ResultUndoPolicy.kind(command) != null) InstinctUndoActions.captureFrom(command, before) ?: InstinctUndoActions.capture(app, command) else null)
  }

  /** A read-only answer (SMN, agenda) that ended: recorded like any action, off the main thread. */
  fun recordAnswered(command: PhoneCommand, observation: Observation) {
    val ticket = PanelHistory.ticket(command, trace = trace()) ?: return
    history.launch { PanelHistory.record(app, ticket, observation) }
  }

  /**
   * The card of a finished action, worded by what was observed (a handoff is never «Hecho»), or «Comprobando…» while
   * Android has not reported it yet. Null while the action still waits for the person.
   */
  fun present(command: PhoneCommand, result: PhoneActionResult, record: Boolean = true,
    reservation: ActionResources.Reservation? = null,
    afterVerification: ((Observation) -> Unit)? = null,
    /** A voice correction (1.38.0): the card shows the change, its remark and a «Deshacer» to the value before it. */
    correction: com.example.phone.ActionCorrection? = null): Presentation {
    val probe = probe?.takeIf { it.command == command }
    this.probe = null
    forget()
    if (result.outcome == PhoneActionOutcome.NEEDS_INPUT || result.confirmation != null ||
      result.needsCamera || result.needsContacts || result.needsNotifications || result.appOptions.isNotEmpty() ||
      result.contactOptions.isNotEmpty()) {
      reservation?.close()
      return Presentation(null, null)
    }
    val id = ++nextId
    if (com.example.speech.AnswerSpeechContent.speakable(command)) {
      speakable += id
      if (speakable.size > 32) speakable.remove(speakable.min())
    }
    followUps(id, command)
    val ticket = if (record) PanelHistory.ticket(command, trace = trace()) else null
    val verificationStarted = SystemClock.elapsedRealtime()
    val first = runCatching { verifier.reread(command, probe?.before, result) }.getOrElse { Observation(OutcomeVerdict.INDETERMINATE) }
    if (OutcomeSettling.conclusive(first) || OutcomeSettling.timeoutMillis(command, result) <= 0 && !mayRecover(command, result, first)) {
      reservation?.close()
      recordLatency(VoiceLatencyStage.VERIFY, SystemClock.elapsedRealtime() - verificationStarted)
      com.example.phone.ActionAssurance.count(first.verdict)
      com.example.phone.CapabilityHealthRuntime.current()?.verdict(command, result, first.verdict, generation())
      if (ticket != null || afterVerification != null) history.launch {
        ticket?.let { PanelHistory.record(app, it, first) }
        afterVerification?.invoke(first)
      }
      return Presentation(finalCard(id, command, result, probe, first, correction), ticket?.id)
    }
    val request = generation()
    val settled = history.async {
      val observation = try {
        // Still being checked: «en curso» in the activity, like the card's «Comprobando», never «sin verificar» yet.
        ticket?.let { PanelHistory.recordVerifying(app, it) }
        val waited = withContext(io) { awaitVerification(command, probe?.before, result, first) }
        // Inside the same reservation: no other order on this resource can start between the try and its retry.
        recover(command, probe?.before, result, waited, request, reservation)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        first
      } finally {
        reservation?.close()
      }
      val took = SystemClock.elapsedRealtime() - verificationStarted
      recordLatency(VoiceLatencyStage.VERIFY, took)
      com.example.phone.ActionAssurance.count(observation.verdict, took)
      com.example.phone.CapabilityHealthRuntime.current()?.verdict(command, result, observation.verdict, request, took)
      ticket?.let { PanelHistory.settle(app, it, observation) }
      afterVerification?.invoke(observation)
      observation
    }
    settled.invokeOnCompletion { reservation?.close() }
    checking = scope.launch {
      // 1.56.0: Spotify's intermediate states replace the card's line while it is still this request's checking card.
      val steps = com.example.phone.PlaybackDispatch.of(result.executionData)
        ?.takeIf { it.mechanism == com.example.phone.PlaybackMechanism.SPOTIFY_API }
        ?.let { com.example.phone.SpotifyPlaybackResults.progressOf(it.id) }
      val progress = steps?.let { flow ->
        launch {
          flow.collect { text ->
            val shown = card()
            if (text != null && PanelResultGuard.applies(request, generation(), id, shown) && shown!!.verifying &&
              shown.line != text) show(shown.copy(line = text))
          }
        }
      }
      val observation = try { settled.await() } finally { progress?.cancel() }
      val shown = card()
      if (PanelResultGuard.applies(request, generation(), id, shown)) {
        val completed = finalCard(id, command, result, probe, observation, correction)
        show(completed.copy(actions = completed.actions + shown!!.actions))
      } else com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ASSURANCE_LATE_RESULT)
    }
    return Presentation(ResultCardText.checking(command, correction?.summary ?: result.message, id), ticket?.id)
  }

  /** Whether an automatic recovery could follow [first] (decided for real in [recover], with fresh readings). */
  private fun mayRecover(command: PhoneCommand, result: PhoneActionResult, first: Observation): Boolean =
    redispatch != null && first.verdict == OutcomeVerdict.NOT_ACHIEVED && result.outcome == PhoneActionOutcome.COMPLETED &&
      com.example.phone.OutcomeSettling.policy(command).retry == com.example.phone.OutcomeSettling.Retry.AUTOMATIC_ONCE

  /**
   * 1.59.0, recovery (#212's rule, generalised): one more send of the same command with the same target, only for an
   * idempotent action that observably did not take (the state did not move at all), and only while it is still the
   * current request. Never for anything that may already have happened. Its result is checked like the first.
   */
  private suspend fun recover(command: PhoneCommand, before: DeviceReading?, result: PhoneActionResult, observation: Observation,
    request: Long, reservation: ActionResources.Reservation?): Observation {
    val send = redispatch ?: return observation
    if (!mayRecover(command, result, observation)) {
      if (observation.verdict != OutcomeVerdict.VERIFIED && com.example.phone.ActionAssurance.recovery(command, result, observation, 0,
          lastDispatch(command), true, false).let { it is com.example.phone.ActionAssurance.Recovery.None && it.avoidedDuplicate })
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ASSURANCE_RETRY_AVOIDED)
      return observation
    }
    val now = withContext(io) { runCatching { verifier.read(command) }.getOrNull() }
    val decision = com.example.phone.ActionAssurance.recovery(command, result, observation, attempts = 0,
      lastState = lastDispatch(command), current = generation() == request,
      untouched = com.example.phone.ActionAssurance.untouched(command, before, now))
    if (decision !is com.example.phone.ActionAssurance.Recovery.RetryOnce) return observation
    val again = withContext(Dispatchers.Main) {
      // Read on the main thread, where a new request changes it: a newer order cancels the pending recovery.
      if (generation() != request) null else runCatching { send(command, reservation) }.getOrNull()
    } ?: return observation
    val retried = runCatching { verifier.reread(command, before, again) }.getOrElse { Observation(OutcomeVerdict.INDETERMINATE) }
    val settled = if (com.example.phone.OutcomeSettling.conclusive(retried) || com.example.phone.OutcomeSettling.timeoutMillis(command, again) <= 0)
      retried else withContext(io) { awaitVerification(command, before, again, retried) }
    com.example.phone.LocalCounters.add(if (settled.verdict == OutcomeVerdict.VERIFIED)
      com.example.phone.LocalCounters.Key.ASSURANCE_RETRY_RECOVERED else com.example.phone.LocalCounters.Key.ASSURANCE_RETRY_EXHAUSTED)
    return settled
  }

  private fun finalCard(id: Long, command: PhoneCommand, result: PhoneActionResult, probe: Probe?, observation: Observation,
    correction: com.example.phone.ActionCorrection? = null): ActionResultCard {
    val kind = ResultUndoPolicy.kind(command, result.executionData)
    val previous = correction?.previous as? PhoneCommand.Platform
    val state: PanelReversal? = if (!ResultUndoPolicy.offered(kind, observation.verdict)) {
      // A corrected brightness: Android does not report it back, so «Deshacer» sets the value before the correction.
      if (previous != null && result.outcome == PhoneActionOutcome.COMPLETED && observation.verdict != OutcomeVerdict.NOT_ACHIEVED)
        PanelReversal.Reapply(previous) else null
    }
      else if (kind == UndoKind.CALENDAR_EVENT) result.executionData?.let { PanelReversal.Calendar(it) }
      else probe?.capture?.let { InstinctUndoActions.complete(it, result, observation) }?.let { PanelReversal.State(it) }
    val reversal = state ?: runAgainst(command, result, observation)
    val until = reversal?.let { SystemClock.elapsedRealtime() + ResultUndoPolicy.WINDOW_MILLIS }
    if (reversal != null) pendingUndo = PendingUndo(command, reversal, id)
    val card = ResultCardText.of(observation.verdict, command, result.message, observation.detail, until).copy(id = id)
    val spotify = com.example.phone.PlaybackDispatch.of(result.executionData)?.mechanism ==
      com.example.phone.PlaybackMechanism.SPOTIFY_API
    val decorated = if (spotify) {
      val failed = observation.verdict != OutcomeVerdict.VERIFIED
      val spotifyCard = if (observation.verdict == OutcomeVerdict.NOT_ACHIEVED) card
        else card.copy(title = if (failed) "Resultado sin confirmar" else card.title, line = observation.detail)
      spotifyCard.copy(
        actions = buildList {
          if (failed && command is PhoneCommand.MusicSearch && observation.verdict != OutcomeVerdict.INDETERMINATE)
            add(com.example.phone.InfoAction.Run("Abrir búsqueda en Spotify", PhoneCommand.SpotifySearch(command.query)))
          if (observation.verdict == OutcomeVerdict.NOT_ACHIEVED &&
            com.example.phone.SpotifyProblem.of(observation.detail)?.canRetry == true) {
            val retry = if (command is PhoneCommand.MusicSearch) command.copy(app = com.example.phone.MediaApp.SPOTIFY) else command
            add(com.example.phone.InfoAction.Run("Reintentar", retry))
          }
          // 1.54.0: lo que sonó no era: el pedido vuelve al campo para corregir el nombre o pedir otra opción.
          if (command is PhoneCommand.MusicSearch && observation.verdict != OutcomeVerdict.NOT_ACHIEVED)
            add(com.example.phone.InfoAction.Prefill("No era esto", com.example.phone.MusicRequestText.phrase(command)))
        },
        fixError = observation.detail.takeIf { failed },
      )
    } else decorate(command, result, observation, card)
    return if (correction == null || observation.verdict == OutcomeVerdict.NOT_ACHIEVED) decorated
      else decorated.copy(line = correction.summary, note = correction.note ?: (correction.previous as? PhoneCommand.Timer)
        ?.takeIf { result.previousTimerGone }?.let(com.example.phone.ActionCorrectionParser::timerGone))
  }

  /**
   * 1.45.0: «Deshacer» for what Android does not read back the usual way: play after a pause and the other way round
   * (on the same app), and the end of a scene, which puts back its photo. Never after a failure.
   */
  private fun runAgainst(command: PhoneCommand, result: PhoneActionResult, observation: Observation): PanelReversal? {
    if (observation.verdict == OutcomeVerdict.NOT_ACHIEVED) return null
    if (com.example.phone.PlaybackDispatch.of(result.executionData)?.mechanism == com.example.phone.PlaybackMechanism.SPOTIFY_API)
      return null
    return when (command) {
      is PhoneCommand.Media -> com.example.phone.MediaCommandParser.opposite(command.operation)?.let { op ->
        PanelReversal.Run(PhoneCommand.Media(op, com.example.phone.MediaNow.packageOf(result.executionData) ?: command.packageName))
      }
      is PhoneCommand.Scene -> if (!command.end && result.outcome == PhoneActionOutcome.COMPLETED)
        PanelReversal.Run(PhoneCommand.Scene(command.name, end = true)) else null
      else -> null
    }
  }

  /** 1.45.0: the live media card (what plays, its buttons) and a scene's card (its steps, countdown and fix). */
  private fun decorate(command: PhoneCommand, result: PhoneActionResult, observation: Observation, card: ActionResultCard): ActionResultCard =
    when (command) {
      // 1.50.0: a confirmed playback shows the live media card of the app that plays it.
      is PhoneCommand.MusicSearch -> {
        val pkg = com.example.phone.MediaNow.packageOf(result.executionData)
        val media = pkg?.takeIf { observation.verdict == OutcomeVerdict.VERIFIED }
          ?.let { runCatching { com.example.phone.MediaNow.snapshot(app, it) }.getOrNull() }
        if (media == null) card else card.copy(media = media)
      }
      is PhoneCommand.Media -> {
        val pkg = com.example.phone.MediaNow.packageOf(result.executionData)
        val media = pkg?.let { runCatching { com.example.phone.MediaNow.snapshot(app, it) }.getOrNull() }
        if (media == null || observation.verdict == OutcomeVerdict.NOT_ACHIEVED) card else card.copy(media = media)
      }
      is PhoneCommand.Scene -> if (command.end) card else card.copy(
        title = if (observation.verdict == OutcomeVerdict.NOT_ACHIEVED) card.title else com.example.phone.SceneText.title(command.name),
        line = result.message.substringAfter(": ", result.message),
        endsAt = com.example.phone.SceneRestore.endsAt(result.executionData)?.takeIf { it > 0 },
        fixError = com.example.phone.SceneRestore.fix(result.executionData))
      // 1.55.0: the timer's card follows it: its time and its thread ([com.example.ui.components.TimerDigits]).
      is PhoneCommand.Timer -> result.timerId?.takeIf { observation.verdict != OutcomeVerdict.NOT_ACHIEVED }
        ?.let { card.copy(timerId = it) } ?: card
      is PhoneCommand.TimerControl -> command.id.takeIf { it.isNotBlank() && command.operation != com.example.phone.TimerOp.CANCEL &&
        observation.verdict != OutcomeVerdict.NOT_ACHIEVED }?.let { card.copy(timerId = it) } ?: card
      // 1.79.0: a direct reply that may not have left offers the usual WhatsApp send, one touch and confirmed again.
      is PhoneCommand.Platform -> com.example.phone.WhatsAppReplyExecution.recovery(command, result)
        ?.let { card.copy(actions = listOf(it)) } ?: card
      else -> card
    }

  /**
   * After an Omniremote order: actions on the same device, from the controls Omniremote declared for it (its cached
   * metadata, read off the main thread; no new call to the device). Added to the card only while it is still this one.
   */
  private fun followUps(id: Long, command: PhoneCommand) {
    if (!com.example.phone.InstinctCapabilities.isOmniremote(command)) return
    val request = generation()
    scope.launch {
      val actions = withContext(io) {
        val device = runCatching { org.json.JSONObject((command as PhoneCommand.Platform).content.orEmpty()).optString("device") }.getOrNull()
        val controls = runCatching {
          com.example.phone.InstinctDeviceCapabilities.omniremoteProvider.recentDevices(app)?.firstOrNull { it.id == device }?.controls
        }.getOrNull()
        val installed = runCatching { app.packageManager.getPackageInfo(com.example.phone.OmniremoteBinding.PACKAGE, 0) }.isSuccess
        com.example.phone.InfoActions.omniremote(command, controls, com.example.phone.OmniremoteBinding.PACKAGE.takeIf { installed })
      }
      val shown = card()
      if (actions.isNotEmpty() && PanelResultGuard.applies(request, generation(), id, shown)) show(shown!!.copy(actions = actions))
    }
  }

  /** A new request releases the visual observer and the pending undo. */
  fun forget() {
    checking?.cancel()
    checking = null
    pendingUndo = null
  }

  /**
   * «Deshacer» on the card: once, within its window, through the journal and the same verifier. It runs in [history]:
   * closing the panel or starting another request does not stop it halfway, and its journal row always ends. Its card
   * replaces only its own card in the same request.
   */
  fun undo() {
    val undo = pendingUndo ?: return
    pendingUndo = null
    val shown = card()?.takeIf { it.id == undo.cardId } ?: return
    show(shown.copy(undoUntil = null, actions = emptyList()))
    if (!ResultUndoPolicy.open(shown, SystemClock.elapsedRealtime())) return
    val request = generation()
    val running = history.async { PanelUndo.run(app, undo.command, undo.reversal) }
    scope.launch {
      val done = running.await().copy(id = shown.id)
      // Finished after a new request started: the journal has it, the new request's panel is left alone.
      if (PanelResultGuard.applies(request, generation(), shown.id, card())) show(done)
    }
  }
}

/** Whether a late check or undo may still replace the card: same request, and the card on screen is its own. */
internal object PanelResultGuard {
  fun applies(request: Long, current: Long, cardId: Long, shown: ActionResultCard?): Boolean =
    request == current && shown != null && shown.id == cardId
}
