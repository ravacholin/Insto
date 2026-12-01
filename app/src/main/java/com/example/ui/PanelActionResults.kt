package com.example.ui

import android.os.SystemClock
import android.app.Application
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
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
 * the check runs. The check then settles that same row, even if the card went away: a new request or the panel
 * closing cancels the visual check, which takes one last reading of the real state for the record (never running the
 * action again). Undo also runs in [history], so its journal row ends even if the panel closes meanwhile.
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
) {
  private class Probe(val command: PhoneCommand, val before: DeviceReading?, val capture: InstinctUndoActions.Capture?)
  private class PendingUndo(val command: PhoneCommand, val reversal: PanelReversal, val cardId: Long)

  /** What was read just before the panel ran a command; consumed by the next result of that same command. */
  private var probe: Probe? = null
  /** The «Deshacer» the card offers now: one, for [ResultUndoPolicy.WINDOW_MILLIS]. */
  private var pendingUndo: PendingUndo? = null
  private var checking: Job? = null
  private var nextId = 0L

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
    val ticket = PanelHistory.ticket(command) ?: return
    history.launch { PanelHistory.record(app, ticket, observation) }
  }

  /**
   * The card of a finished action, worded by what was observed (a handoff is never «Hecho»), or «Comprobando…» while
   * Android has not reported it yet. Null while the action still waits for the person.
   */
  fun cardFor(command: PhoneCommand, result: PhoneActionResult, record: Boolean = true): ActionResultCard? {
    val probe = probe?.takeIf { it.command == command }
    this.probe = null
    forget()
    if (result.outcome == PhoneActionOutcome.NEEDS_INPUT || result.confirmation != null || result.stopwatchAutomation != null ||
      result.needsCamera || result.needsContacts || result.needsNotifications || result.appOptions.isNotEmpty() ||
      result.contactOptions.isNotEmpty()) return null
    val id = ++nextId
    followUps(id, command)
    val ticket = if (record) PanelHistory.ticket(command) else null
    val first = runCatching { verifier.verify(command, probe?.before, result) }.getOrElse { Observation(OutcomeVerdict.INDETERMINATE) }
    if (OutcomeSettling.conclusive(first) || OutcomeSettling.timeoutMillis(command, result) <= 0) {
      ticket?.let { history.launch { PanelHistory.record(app, it, first) } }
      return finalCard(id, command, result, probe, first)
    }
    // Recorded now as unconfirmed; the check below settles the same row whatever happens to the card.
    val settled = CompletableDeferred<Observation>()
    ticket?.let {
      history.launch {
        PanelHistory.record(app, it, Observation(OutcomeVerdict.INDETERMINATE, detail = first.detail))
        val last = settled.await()
        PanelHistory.settle(app, it, last)
      }
    }
    val request = generation()
    checking = scope.launch {
      var observation = first
      try {
        observation = withContext(io) { verifier.settle(command, probe?.before, result, first) }
      } catch (cancelled: CancellationException) {
        // A new request or the panel closing: the card is not updated, but the record gets one last reading.
        observation = withContext(NonCancellable + io) {
          runCatching { verifier.reread(command, probe?.before, result) }.getOrDefault(first)
        }
        throw cancelled
      } catch (_: Exception) {
        observation = first
      } finally {
        settled.complete(observation)
      }
      val shown = card()
      if (!PanelResultGuard.applies(request, generation(), id, shown)) return@launch
      show(finalCard(id, command, result, probe, observation).copy(actions = shown!!.actions))
    }
    // A check that never ran (its scope was already gone) still lets the record end, with what was seen first.
    checking?.invokeOnCompletion { settled.complete(first) }
    return ResultCardText.checking(command, result.message, id)
  }

  private fun finalCard(id: Long, command: PhoneCommand, result: PhoneActionResult, probe: Probe?, observation: Observation): ActionResultCard {
    val kind = ResultUndoPolicy.kind(command, result.executionData)
    val reversal: PanelReversal? = if (!ResultUndoPolicy.offered(kind, observation.verdict)) null
      else if (kind == UndoKind.CALENDAR_EVENT) result.executionData?.let { PanelReversal.Calendar(it) }
      else probe?.capture?.let { InstinctUndoActions.complete(it, result, observation) }?.let { PanelReversal.State(it) }
    val until = reversal?.let { SystemClock.elapsedRealtime() + ResultUndoPolicy.WINDOW_MILLIS }
    if (reversal != null) pendingUndo = PendingUndo(command, reversal, id)
    return ResultCardText.of(observation.verdict, command, result.message, observation.detail, until).copy(id = id)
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

  /** A new request: the pending check and «Deshacer» go with the card. */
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
