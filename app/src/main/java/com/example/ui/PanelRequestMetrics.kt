package com.example.ui

import com.example.phone.GeminiCoordinator
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommandParser
import com.example.phone.ReplyLexicon
import com.example.phone.RequestOutcomeTracker
import com.example.phone.RequestOutcomeTracker.Stage
import com.example.phone.RequestSample
import com.example.phone.RequestSolver
import com.example.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * «Bien al primer intento» for the panel, the pill and Inicio: follows each request from its words to what the panel
 * ends up showing, by reading the panel's own [state] and session, and hands the ending to [RequestOutcomeTracker].
 * It decides nothing about the request. [waiting] says whether something of the panel still waits for the person.
 */
internal class PanelRequestMetrics(
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val state: MutableStateFlow<FloatingAssistantState>,
  private val waiting: () -> Boolean,
  clock: () -> Long,
  keep: (RequestSample) -> Unit,
  failed: (String, com.example.phone.MissedRequests.Ending) -> Unit,
  private val wall: () -> Long = System::currentTimeMillis,
) {
  private val tracker = RequestOutcomeTracker(clock, keep, failed)
  private var watching: Job? = null
  private var routing = false
  private var technical = false

  /** One turn of the panel. Something that waited makes it an answer, until [fresh] says it was a new request. */
  suspend fun <T> turn(text: String, voice: Boolean, body: suspend () -> T): T {
    begun = false
    turnText = text
    turnElapsed = if (voice) state.value.voiceLatency?.copy(interpretationMs = null)?.totalMs ?: 0 else 0
    if (tracker.waiting && waiting()) {
      ReplyLexicon.classify(PhoneCommandParser.normalize(text), extraYes = setOf("guardar", "guarda", "guardalo", "ejecutar"))
        ?.let { answered(it == ReplyLexicon.Reply.YES) }
    } else fresh()
    routing = true
    try { return body() } finally { routing = false; watch() }
  }

  private var turnText = ""
  private var turnElapsed = 0L
  private var begun = false

  /** The turn is a new request, whatever waited before it. Once per turn. */
  fun fresh() {
    if (begun) return
    begun = true
    technical = false
    tracker.begin(turnText, wall(), turnElapsed)
  }

  fun answered(yes: Boolean) { tracker.answered(yes); if (yes) watch() }

  /** «No, a las 9» on this turn: the turn is the correction, not a request of its own. */
  fun corrected() = tracker.corrected()
  fun cancelled() { watching?.cancel(); tracker.cancelled() }

  /** The panel closes: a hand-off that already finished counts; a request left halfway does not. */
  fun closed() {
    watching?.cancel()
    if (session.lifecycle.state == SessionState.COMPLETED) tracker.settle(Stage.DONE) else tracker.cancelled()
  }

  /** What the interpretation decided, and whether a model was asked ([usedAi]). */
  fun interpreted(result: InterpretationResult, usedAi: Boolean) {
    technical = result is InterpretationResult.Failure
    tracker.solvedBy(when {
      result is InterpretationResult.External -> RequestSolver.EXTERNAL
      result is InterpretationResult.Direct && result.learned -> RequestSolver.TAUGHT
      usedAi -> RequestSolver.MODEL
      else -> RequestSolver.PHONE
    })
    if (result is InterpretationResult.Incomplete && result.missingData) tracker.asksMissingData()
  }

  /** An action ran: what failed on the phone was understood. */
  fun executed(result: SessionState) { technical = result == SessionState.FAILED }

  private fun watch() {
    watching?.cancel()
    if (!tracker.waiting) return
    watching = scope.launch {
      state.collectLatest {
        // The panel passes through short states between a dispatch and its card: only one that stays is an ending.
        delay(SETTLE_MILLIS)
        val stage = stage(it) ?: return@collectLatest
        tracker.settle(stage)
        watching?.cancel()
      }
    }
  }

  private fun stage(now: FloatingAssistantState): Stage? = when {
    routing || session.deciding || session.transcribing || now.mode == FloatingMode.SENDING ||
      session.lifecycle.state == SessionState.EXECUTING -> null
    now.needsConfirmation -> Stage.CONFIRM
    now.needsCamera || now.needsContacts || now.needsNotifications || now.needsCalendarRead || now.needsWeatherLocation ||
      now.needsGroqKey -> Stage.TECHNICAL
    now.contactOptions.isNotEmpty() || now.appOptions.isNotEmpty() || now.repeatOptions.isNotEmpty() -> Stage.CHOICE
    now.error != null -> if (technical || now.error == GeminiCoordinator.OFFLINE_MESSAGE) Stage.TECHNICAL else Stage.REJECTED
    waiting() || now.instinctChoice != null -> Stage.QUESTION
    else -> Stage.DONE
  }

  companion object { const val SETTLE_MILLIS = 150L }
}
