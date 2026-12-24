package com.example.ui

import android.app.Application
import com.example.audio.RecordedAudio
import com.example.data.LearnedPhraseStore
import com.example.data.RoutingLearningCoordinator
import com.example.phone.AgentDelivery
import com.example.phone.AgentIdentity
import com.example.phone.ActionRepeatMemory
import com.example.phone.ChosenDestination
import com.example.phone.DeliveryMode
import com.example.phone.DestinationCues
import com.example.phone.Destination
import com.example.phone.DestinationBasis
import com.example.phone.GeminiDiagnostics
import com.example.phone.HealthCode
import com.example.phone.InterpretationResult
import com.example.phone.LearningTarget
import com.example.phone.LocalCounters
import com.example.phone.RouteActivity
import com.example.phone.RouteFollowUp
import com.example.phone.RouteFollowUpPolicy
import com.example.phone.RouteRef
import com.example.phone.RouteState
import com.example.phone.RoutedRequest
import com.example.phone.RoutedRequests
import com.example.session.SessionState
import com.example.ui.MainViewModel.InstinctChoice
import com.example.ui.RequestRoutingCoordinator.Outcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where a request that is not a phone action goes (docs/ENRUTAMIENTO-SEMANTICO.md): the automatic delivery decided by
 * [ExternalDelivery], the destination card ([PanelDestinationChoice]) and its answers, the activity's record of each
 * attempt ([RoutedRequests]), the ChatGPT launch, the agent's send and the follow-ups about the latest routed request
 * («¿ya respondió?», «eso era para ChatGPT»).
 *
 * Moved out of [MainViewModel] as a unit: the record, the card and the send of one request were spread across a dozen
 * of its methods. The view model keeps the turn ([RequestRoutingCoordinator]) and the panel's lifecycle; [Host] is
 * the little it needs from them. Every write to the record names its attempt ([RouteRef]): a late report of an
 * earlier attempt never moves a later one, and a request that may have left is never reopened as a card.
 */
internal class PanelExternalRouting(
  private val app: Application,
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val choice: () -> PanelDestinationChoice,
  private val routingSettings: com.example.data.AssistantRoutingSettings,
  private val missed: MissedRequestsRecorder,
  private val panelLocal: PanelLocalAnswers,
  private val learnedPhrases: LearnedPhraseStore,
  /** The lock check, before anything is recorded, queued or opened. */
  private val gate: OutboundGate,
  private val host: Host,
) {
  /** What the routing needs from the panel's request in progress; the view model answers. */
  interface Host {
    /** The request came from the local recognizer without Internet: nothing remote is tried. */
    fun offline(): Boolean
    fun needsInternet()
    /** The request came from the local recognizer (its confidence rules apply to an automatic delivery). */
    fun localTranscription(): Boolean
    fun dictationActive(): Boolean
    /** The request's audio stays for a later choice (the card may still send it to the agent). */
    fun keepLocalAudio()
    fun retainDecisionRequest(message: String)
    fun clearResultCard()
    /** «¿Por qué?»: a follow-up is not a new phone request, its trace ends here. */
    fun clearTrace()
    suspend fun dispatchToAgent(request: InstinctChatPanel.Request, onDispatched: () -> Unit): AgentDelivery?
    suspend fun deliverInThread(text: String, threadTs: String): InstinctChatPanel.Handoff
    /** Another app took the request: it is finished here. */
    fun finishHandoff(onDispatched: () -> Unit)
  }

  /** The record of what was routed, off the main thread and in order ([com.example.phone.RouteRecords]). */
  private val records get() = com.example.phone.RouteRecords.of(app)
  private val generation get() = session.generation

  /** A new, independent request: «lo anterior» no longer refers to the last routed one. */
  fun endContext() {
    val at = System.currentTimeMillis()
    records.post { endContext(at) }
  }

  /** Still the request [generation], and the coroutine that runs it alive: checked after every wait. */
  private fun ongoing(generation: Long) = session.lifecycle.isCurrent(generation)

  /** The request ended before its delivery could start: its record says that nothing left the phone. */
  private fun RoutedRequests.endUnsent(id: String, attempt: Int? = null) {
    if (get(id)?.state == RouteState.ASKING)
      update(id, RouteState.CANCELLED, failure = PanelDestinationChoice.Drop.CLOSED.note, attempt = attempt)
    else update(id, RouteState.FAILED, failure = NOT_SENT, attempt = attempt)
  }

  /** The request edited from the destination card, by the session that edits it: the next record continues it. */
  private var editedRoute: Pair<Long, String>? = null

  /** ChatGPT, the agent or the destination card: [ExternalDelivery] decides. */
  suspend fun route(text: String, result: InterpretationResult.External, onDispatched: () -> Unit) {
    ExternalDelivery.record(result)
    if (host.offline()) { host.needsInternet(); return }
    val decision = ExternalDelivery.decide(result, ExternalDelivery.Context(
      allowsAuto = routingSettings::allowsAuto,
      chatGptInstalled = { com.example.assist.ChatGptTextDispatcher.available(app) },
      localTranscription = host.localTranscription(),
      dictation = host.dictationActive(),
    ))
    when (decision) {
      is ExternalDelivery.Decision.Deliver -> {
        LocalCounters.add(LocalCounters.Key.ROUTE_AUTO)
        val edited = editedRoute?.takeIf { it.first == generation }?.second
        gate.send(decision.destination) {
          // Resumed after an unlock it is a new generation: the record still continues the request it edits.
          editedRoute = edited?.let { generation to it }
          noteRoute(text, decision.destination, result.basis, RouteState.QUEUED)?.let { route ->
            deliver(text, decision.destination, onDispatched, route, retain = { error ->
              offer(text, result, error = error, route = route)
            })
          }
        }
      }
      is ExternalDelivery.Decision.Ask -> offer(text, result, reason = decision.reason)
    }
  }

  /** Shows the destination card for [text]; [route] is the attempt that failed, when it never left the phone. */
  suspend fun offer(text: String, result: InterpretationResult.External, reason: String? = null, error: String? = null,
    route: RouteRef? = null) {
    if (host.offline()) { host.needsInternet(); return }
    host.keepLocalAudio()
    val remember = routingSettings.destinationPreferences.offer(text)
    // Back to the card only while the request did not leave: a delivery that may have arrived is never reopened as one.
    val generation = generation
    val reopened = route != null && (records.runWhile({ ongoing(generation) }, { endUnsent(route.id, route.attempt) }) {
      val entry = get(route.id)
      (entry?.destination == Destination.CHATGPT && entry.state == RouteState.FAILED && entry.attempt == route.attempt) ||
        update(route.id, RouteState.ASKING, attempt = route.attempt)
    } ?: return)
    val id = route?.id?.takeIf { reopened }
      ?: noteRoute(text, result.destination.takeIf { result.mode != DeliveryMode.CHOOSE }, result.basis, RouteState.ASKING)?.id
      ?: return
    choice().show(text, result, reason ?: result.failure?.message, remember, id)
    showDestination(null)
    error?.let { floatingState.value = floatingState.value.copy(error = it) }
  }

  /**
   * The activity's record of [text] going to [destination] ([RoutedRequests]): the whole request (1.85.0, never cut),
   * whether a shared text went with it, and the request it edits when the person edited one on the destination card in
   * this session. Returns its reference (first attempt) once it is stored; null when the request ended meanwhile, and
   * then nothing may be sent nor shown.
   */
  private suspend fun noteRoute(text: String, destination: Destination?, basis: DestinationBasis, state: RouteState,
    parentId: String? = null): RouteRef? {
    val generation = generation
    val id = java.util.UUID.randomUUID().toString()
    val agent = AgentIdentity.name(app)
    val edited = editedRoute?.takeIf { it.first == generation }?.second
    editedRoute = null
    val entry = RoutedRequest.of(id, text, destination, basis, System.currentTimeMillis(), state,
      why = RoutedRequest.why(basis, destination, agent), parentId = parentId ?: edited,
      sharedContext = floatingState.value.sourceContext != null)
    return records.runWhile({ ongoing(generation) }, { endUnsent(id) }) { record(entry); RouteRef(id) }
  }

  /** The discreet destination line of the pill (LOCAL, CHATGPT or the agent's name); null clears it. */
  fun showDestination(destination: Destination?, local: Boolean = false) {
    val label = when {
      local -> DestinationStatus.LOCAL
      destination == Destination.CHATGPT -> DestinationStatus.CHATGPT
      destination == Destination.DOT -> AgentIdentity.name(app).uppercase()
      else -> null
    }
    floatingState.value = floatingState.value.copy(destinationLabel = label)
  }

  /**
   * The destination card goes away without a choice (1.85.0): its record ends with why ([PanelDestinationChoice.Drop]),
   * so a dismissed card never stays «pendiente» in the activity. A request that already left is not touched.
   */
  fun dropCard(why: PanelDestinationChoice.Drop = PanelDestinationChoice.Drop.REPLACED) {
    val dropped = choice().cancel() ?: return
    dropped.routeId?.let { records.post { update(it, RouteState.CANCELLED, failure = why.note) } }
  }

  /** Sends [text] to [destination] by the existing channels: the ChatGPT app, or the agent's outbox by Slack. */
  private suspend fun deliver(text: String, destination: Destination, onDispatched: () -> Unit, route: RouteRef?,
    retain: suspend (String) -> Unit) {
    missed.forgetMissed(text)
    ActionRepeatMemory.markOther()
    showDestination(destination)
    when (destination) {
      Destination.CHATGPT -> openChatGpt(text, onDispatched, route, retain)
      Destination.DOT -> {
        val generation = generation
        val delivery = toAgent(route) { host.dispatchToAgent(InstinctChatPanel.Request.Text(text), onDispatched) }
        route?.let { noteAgentDelivery(it, delivery) }
        if (session.lifecycle.isCurrent(generation) && currentCoroutineContext().isActive) floatingState.value.error?.let { retain(it) }
      }
    }
  }

  /**
   * Runs one send to the agent for [route] (1.85.0): the outbox's id reaches the record as soon as the send is stored,
   * from the transport's background scope ([com.example.phone.OutboxAcceptance]), so a pill that closed or a session
   * that moved on still leaves the activity linked to the agent's follow-up. Only this attempt is touched.
   */
  private suspend fun <T> toAgent(route: RouteRef?, send: suspend () -> T): T {
    route ?: return send()
    // Already off the main thread, and with the record stored: written there and then, whatever happens to the panel.
    val log = RoutedRequests.of(app)
    return withContext(com.example.phone.OutboxAcceptance { id ->
      log.update(route.id, RouteState.QUEUED, dotRequestId = id, attempt = route.attempt)
    }) { send() }
  }

  /**
   * What the outbox said about a routed request's send, from the result returned to the code that sent it (never a
   * shared «last delivery»): its id links the activity to the agent's follow-up. Null: nothing left the phone.
   */
  private fun noteAgentDelivery(route: RouteRef, delivery: AgentDelivery?) = records.post {
    val id = route.id
    val attempt = route.attempt
    when (delivery) {
      is AgentDelivery.Sent -> update(id, RouteState.DELIVERED, dotRequestId = delivery.requestId, attempt = attempt)
      is AgentDelivery.Queued -> update(id, RouteState.QUEUED, dotRequestId = delivery.requestId, attempt = attempt)
      is AgentDelivery.Failed -> update(id, RouteState.FAILED, failure = delivery.reason, attempt = attempt)
      is AgentDelivery.NotConfigured -> update(id, RouteState.FAILED, failure = AgentDelivery.NOT_CONFIGURED,
        attempt = attempt)
      null -> update(id, RouteState.FAILED, failure = NOT_SENT, attempt = attempt)
    }
  }

  /** Hands the whole query to Android and records the launch result before closing the pill. */
  private suspend fun openChatGpt(text: String, onDispatched: () -> Unit, route: RouteRef?, retain: suspend (String) -> Unit) {
    if (host.offline()) { host.needsInternet(); return }
    val generation = generation
    val query = floatingState.value.sourceContext?.query(text) ?: text
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = DestinationStatus.OPENING_CHATGPT)
    val autoSend = com.example.assist.ChatGptSettings(app).autoSendText()
    val began = System.nanoTime()
    val launch = com.example.assist.ChatGptTextDispatcher.open(app, query, autoSend)
    val failure = when (launch) {
      com.example.assist.ChatGptDelivery.Launch.HANDED_OFF -> null
      com.example.assist.ChatGptDelivery.Launch.NOT_INSTALLED -> DestinationStatus.CHATGPT_MISSING
      com.example.assist.ChatGptDelivery.Launch.FAILED -> DestinationStatus.CHATGPT_FAILED
    }
    GeminiDiagnostics.observe("route.chatgpt_open", if (failure == null) HealthCode.HANDOFF else HealthCode.LIMITED,
      (System.nanoTime() - began) / 1_000_000L)
    if (failure == null) {
      LocalCounters.add(LocalCounters.Key.CHATGPT_HANDED_OFF)
      route?.let { records.await { update(it.id, RouteState.HANDED_OFF, attempt = it.attempt) } }
      if (ongoing(generation)) host.finishHandoff(onDispatched)
    } else {
      LocalCounters.add(LocalCounters.Key.CHATGPT_FAILED)
      route?.let { records.await { update(it.id, RouteState.FAILED, failure = failure, attempt = it.attempt) } }
      if (ongoing(generation)) retain(failure)
    }
  }

  /** The policy's answer about the latest routed request, read from the phone's own record (times in the phone's format). */
  private fun decide(followUp: RouteFollowUp, context: RouteActivity.Effective?, latest: RouteActivity.Effective?,
    thread: String?, agent: String): RouteFollowUpPolicy.Action {
    val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
    return RouteFollowUpPolicy.decide(followUp, context?.entry, latest?.entry, thread, agent) {
      format.format(java.util.Date(it))
    }
  }

  /**
   * «Decile también que revise las pruebas», «¿ya respondió?», «eso era para ChatGPT», «la próxima vez mandalo al
   * Dot» (1.84.0, docs/ENRUTAMIENTO-SEMANTICO.md «Continuidad» and «Correcciones»): decided by [RouteFollowUpPolicy]
   * over the phone's record of the latest routed request. Null when the turn is not one: it goes on as a new request.
   * Nothing is resent silently and nothing is added to a provider's input.
   */
  suspend fun followUp(text: String, onDispatched: () -> Unit, chosen: ChosenDestination = ChosenDestination.AUTO): Outcome? {
    val agent = AgentIdentity.name(app)
    val followUp = RouteFollowUp.parse(text, agent) ?: return null
    val generation = generation
    val (context, latest) = records.await {
      context()?.let { RouteActivity.effective(app, it) } to latest()?.let { RouteActivity.effective(app, it) }
    }
    if (!ongoing(generation)) return Outcome.Handled
    // A bare destination with nothing routed before is not a correction: the turn goes on (it may be a new request).
    if (latest == null && (followUp is RouteFollowUp.Continue)) return null
    val action = decide(followUp, context, latest, context?.thread, agent)
    host.clearTrace()
    // Chosen for Insto (1.85.0): a follow-up may answer on the phone, never send anything out.
    if (chosen == ChosenDestination.INSTO && (action is RouteFollowUpPolicy.Action.Deliver ||
        action is RouteFollowUpPolicy.Action.ContinueInThread || action is RouteFollowUpPolicy.Action.Confirm)) {
      host.retainDecisionRequest(ChosenDestination.INSTO_ONLY)
      return Outcome.Handled
    }
    val held = when (action) {
      is RouteFollowUpPolicy.Action.Deliver -> gate.held(action.destination) { perform(action, followUp, context, onDispatched) }
      is RouteFollowUpPolicy.Action.ContinueInThread -> gate.held(Destination.DOT) { perform(action, followUp, context, onDispatched) }
      RouteFollowUpPolicy.Action.Pass, RouteFollowUpPolicy.Action.Reinterpret -> false
      // Locked, the state of the latest request is still answered; what it said is not.
      is RouteFollowUpPolicy.Action.Answer -> action.quotes && heldAnswer(action, followUp, context, onDispatched)
      is RouteFollowUpPolicy.Action.Learn -> heldAnswer(action, followUp, context, onDispatched)
      is RouteFollowUpPolicy.Action.Rewrite, is RouteFollowUpPolicy.Action.Confirm ->
        gate.heldPrivate { perform(action, followUp, context, onDispatched) }
    }
    return if (held) Outcome.Handled else perform(action, followUp, context, onDispatched)
  }

  /** An answer that ends the turn, after the unlock: the question's own recording goes, as when it is answered at once. */
  private fun heldAnswer(action: RouteFollowUpPolicy.Action, followUp: RouteFollowUp, context: RouteActivity.Effective?,
    onDispatched: () -> Unit): Boolean = gate.heldPrivate {
    session.discardPending()
    perform(action, followUp, context, onDispatched)
  }

  /** Does what the policy decided about the latest routed request; null: the turn goes on as a new request. */
  private suspend fun perform(action: RouteFollowUpPolicy.Action, followUp: RouteFollowUp, context: RouteActivity.Effective?,
    onDispatched: () -> Unit): Outcome? {
    when (action) {
      RouteFollowUpPolicy.Action.Pass -> return null
      is RouteFollowUpPolicy.Action.Answer -> {
        LocalCounters.add(LocalCounters.Key.ROUTE_FOLLOW_UP_ANSWERED)
        panelLocal.routed(action.message, action.display)
      }
      // 1.85.0 (docs/APRENDIZAJE.md): saved through the learning coordinator, so it is checked against what was
      // already taught and can be seen, edited and revoked in «Lo aprendido». Nothing is resent.
      is RouteFollowUpPolicy.Action.Learn -> panelLocal.routed(learn(action))
      RouteFollowUpPolicy.Action.Reinterpret -> correctInterpretation(onDispatched)
      // 1.85.0: only the start of the request is left; it opens for the person to complete, nothing is sent.
      is RouteFollowUpPolicy.Action.Rewrite -> {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = action.preview, transcript = null,
          error = null, status = action.message)
      }
      is RouteFollowUpPolicy.Action.Confirm -> {
        LocalCounters.add(LocalCounters.Key.ROUTE_DUPLICATE_AVOIDED)
        offer(action.text, InterpretationResult.External(action.destination, DeliveryMode.CONFIRM, DestinationBasis.NONE),
          reason = action.reason)
      }
      is RouteFollowUpPolicy.Action.Deliver -> {
        LocalCounters.add(if (followUp is RouteFollowUp.Continue) LocalCounters.Key.ROUTE_CONTINUED
          else LocalCounters.Key.ROUTE_POST_CORRECTION)
        if (followUp is RouteFollowUp.Redirect && !followUp.repeat) {
          routingSettings.destinationPreferences.noteCorrection(action.text, action.destination)
          context?.entry?.destination?.takeIf { it != action.destination }?.let { missed.noteMisrouted(action.text, it) }
        }
        val route = noteRoute(action.text, action.destination, DestinationBasis.EXPLICIT, RouteState.QUEUED,
          parentId = action.parentId) ?: return Outcome.Handled
        host.clearResultCard()
        deliver(action.text, action.destination, onDispatched, route) { error ->
          offer(action.text, InterpretationResult.External.recognized(action.destination, DestinationBasis.EXPLICIT),
            error = error, route = route)
        }
        action.note?.let { note -> android.widget.Toast.makeText(app, note, android.widget.Toast.LENGTH_LONG).show() }
      }
      is RouteFollowUpPolicy.Action.ContinueInThread -> {
        LocalCounters.add(LocalCounters.Key.ROUTE_CONTINUED)
        val route = noteRoute(action.text, Destination.DOT, DestinationBasis.EXPLICIT, RouteState.QUEUED,
          parentId = action.parentId) ?: return Outcome.Handled
        showDestination(Destination.DOT)
        host.clearResultCard()
        val handoff = toAgent(route) { host.deliverInThread(action.text, action.threadTs) }
        noteAgentDelivery(route, handoff.delivery)
        if (handoff.left) {
          ActionRepeatMemory.markOther()
          host.finishHandoff(onDispatched)
        }
      }
    }
    return Outcome.Handled
  }

  /** «La próxima vez mandalo al Dot»: saved by the learning coordinator off the main thread; returns what to show. */
  private suspend fun learn(action: RouteFollowUpPolicy.Action.Learn): String {
    val coordinator = RoutingLearningAccess.coordinator(app, learnedPhrases)
    val target = LearningTarget.of(action.destination)
    val scope = if (action.pattern) RoutingLearningCoordinator.Scope.STRUCTURE else RoutingLearningCoordinator.Scope.EXACT
    return withContext(Dispatchers.IO) {
      var outcome = coordinator.save(RoutingLearningCoordinator.Draft(action.text, target, scope = scope))
      // A request with no general shape is kept as the exact phrase, saying so.
      if (action.pattern && outcome is RoutingLearningCoordinator.Outcome.Failed &&
        coordinator.preview(RoutingLearningCoordinator.Draft(action.text, target, scope = scope))
          is RoutingLearningCoordinator.Preview.Invalid) {
        outcome = coordinator.save(RoutingLearningCoordinator.Draft(action.text, target))
        if (outcome is RoutingLearningCoordinator.Outcome.Saved)
          return@withContext "Ese pedido no tiene una forma general que pueda guardar sin sus datos; guardé el pedido exacto. " +
            outcome.message
      }
      when (outcome) {
        is RoutingLearningCoordinator.Outcome.Saved -> {
          LocalCounters.add(if (action.pattern) LocalCounters.Key.ROUTE_PATTERN_SAVED else LocalCounters.Key.ROUTE_LEARNED_SAVED)
          outcome.message
        }
        is RoutingLearningCoordinator.Outcome.Failed -> outcome.message
      }
    }
  }

  /**
   * A long press on the pill's destination tag (1.84.0): why the request went there, its state and how to correct it.
   * Read from the phone's own record; nothing is sent.
   */
  fun explain() {
    val label = floatingState.value.destinationLabel ?: return
    if (label == DestinationStatus.LOCAL) {
      panelLocal.routed("Se resolvió en el teléfono: es una orden que Insto ejecuta sin mandarla a ChatGPT ni al agente.")
      return
    }
    val generation = generation
    scope.launch {
      val latest = records.await { latest()?.let { RouteActivity.effective(app, it) } }
      if (!ongoing(generation) || floatingState.value.destinationLabel != label) return@launch
      // Explain reads the latest entry alone: no thread is offered.
      val action = decide(RouteFollowUp.Explain, latest, latest, null, AgentIdentity.name(app))
      val answer = action as? RouteFollowUpPolicy.Action.Answer ?: return@launch
      if (!answer.quotes || !gate.heldPrivate { panelLocal.routed(answer.message, answer.display) })
        panelLocal.routed(answer.message, answer.display)
    }
  }

  /**
   * «Corregir interpretación» (1.85.0, docs/APRENDIZAJE.md): opens the learning editor with the latest request Insto
   * interpreted, from the pill's tag menu or by voice. Nothing runs or is resent; cancelling keeps the case for later.
   */
  fun correctInterpretation(onDispatched: () -> Unit = {}) {
    scope.launch {
      val latest = withContext(Dispatchers.IO) { RoutingLearningAccess.latest(app) }
      if (latest == null) {
        panelLocal.routed("No hay un pedido reciente para corregir. Podés enseñar uno desde Aprendizaje, en Insto Main.")
        return@launch
      }
      val intent = RoutingLearningAccess.intent(app, latest, AgentIdentity.name(app))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
      runCatching { app.startActivity(intent) }
        .onSuccess { host.finishHandoff(onDispatched) }
        .onFailure { panelLocal.routed("No pude abrir el editor. Corregilo desde Aprendizaje, en Insto Main.") }
    }
  }

  /**
   * «Corregir interpretación» on a log entry (1.85.0): the learning editor with the words that asked for that action,
   * when the phone kept them ([com.example.phone.ActionTrace]). Nothing runs again.
   */
  fun correctRecentAction(id: String) {
    scope.launch {
      val found = withContext(Dispatchers.IO) {
        val heard = runCatching { com.example.phone.ActionTrace.read(app, id)?.heard }.getOrNull()
        val summary = runCatching { com.example.phone.PanelHistory.recent(app, 50).firstOrNull { it.id == id }?.summary }.getOrNull()
        heard?.takeIf { it.isNotBlank() }?.let { it to summary }
      }
      if (found == null) {
        android.widget.Toast.makeText(app, "No guardé las palabras de ese pedido. Enseñalo desde Aprendizaje.",
          android.widget.Toast.LENGTH_LONG).show()
        return@launch
      }
      runCatching {
        app.startActivity(RoutingLearningAccess.intent(app, found.first, found.second, LearningTarget.INSTO,
          review = true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
      }
    }
  }

  /** «Mandáselo al Dot», «preguntale a ChatGPT», «es una orden del teléfono», «no, dejalo», «mejor te explico». */
  fun answerCard(reply: DestinationCues.Reply, onDispatched: () -> Unit) {
    val choice = when (reply) {
      DestinationCues.Reply.CHATGPT -> InstinctChoice.CHATGPT
      DestinationCues.Reply.DOT -> InstinctChoice.TEXT
      DestinationCues.Reply.CANCEL -> InstinctChoice.CANCEL
      DestinationCues.Reply.EDIT, DestinationCues.Reply.PHONE -> InstinctChoice.EDIT
      // A prohibition never chooses: nothing goes there and the card stays for another destination.
      DestinationCues.Reply.NOT_CHATGPT, DestinationCues.Reply.NOT_DOT -> {
        val name = if (reply == DestinationCues.Reply.NOT_CHATGPT) "ChatGPT" else AgentIdentity.name(app)
        floatingState.value = floatingState.value.copy(error = null, status = "No se envía a $name. Elegí otro destino o cancelá.")
        return
      }
    }
    choose(choice, onDispatched, spoken = true, prompt = if (reply == DestinationCues.Reply.PHONE) MainViewModel.PHONE_ORDER_PROMPT else null)
  }

  /** The card's buttons: see [InstinctChoice]. */
  fun choose(choice: InstinctChoice, onDispatched: () -> Unit) =
    if (choice == InstinctChoice.PHONE) choose(InstinctChoice.EDIT, onDispatched, false, MainViewModel.PHONE_ORDER_PROMPT)
    else choose(choice, onDispatched, false, null)

  private fun choose(choice: InstinctChoice, onDispatched: () -> Unit, spoken: Boolean, prompt: String?) {
    val destinations = this.choice()
    val shown = destinations.current(spoken) ?: return
    val destination = when (choice) {
      InstinctChoice.EDIT, InstinctChoice.CANCEL, InstinctChoice.PHONE -> null
      InstinctChoice.CHATGPT -> Destination.CHATGPT
      InstinctChoice.REMEMBER -> shown.remember ?: return
      InstinctChoice.TEXT, InstinctChoice.AUDIO -> Destination.DOT
    }
    // Editing or cancelling sends nothing: it works on a locked phone and ends a choice that waited for the unlock.
    if (destination == null) gate.drop()
    else if (gate.held(destination, cancelled = { message -> destinations.current(spoken = true)?.let { destinations.retain(it, message) } }) {
        destinations.carry(shown.generation, generation)
        chooseNow(choice, destination, onDispatched, spoken = true, prompt)
      }) return
    chooseNow(choice, destination, onDispatched, spoken, prompt)
  }

  private fun chooseNow(choice: InstinctChoice, destination: Destination?, onDispatched: () -> Unit, spoken: Boolean, prompt: String?) {
    val destinations = this.choice()
    val card = destinations.take(spoken) ?: return
    val text = card.text
    when (choice) {
      InstinctChoice.EDIT -> {
        // 1.85.0: the card's request ends as edited; the edited one, once it leaves, continues it (noteRoute).
        card.routeId?.let { records.post { update(it, RouteState.CANCELLED, failure = MainViewModel.EDITED_NOTE) } }
        session.discardPending()
        session.lifecycle.begin(SessionState.CAPTURING)
        editedRoute = card.routeId?.let { generation to it }
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, text = text, transcript = null,
          status = prompt ?: "Corregí el pedido y envialo.")
        return
      }
      InstinctChoice.CANCEL -> {
        card.routeId?.let { records.post { update(it, RouteState.CANCELLED, failure = "Lo cancelaste en la tarjeta: no se envió nada.") } }
        session.discardPending()
        session.lifecycle.transition(generation, SessionState.CANCELLED)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, transcript = null, error = null,
          status = "Pedido cancelado. No se envió nada.")
        return
      }
      else -> destination ?: return
    }
    destination ?: return
    ExternalDelivery.chosen(card, destination)
    if (choice == InstinctChoice.REMEMBER) {
      if (routingSettings.destinationPreferences.remember(text, destination, System.currentTimeMillis()))
        LocalCounters.add(LocalCounters.Key.ROUTE_LEARNED_SAVED)
    } else if (card.suggested != destination) {
      routingSettings.destinationPreferences.noteCorrection(text, destination)
      // 1.85.0: the person corrected where it went; the case waits in «Aprendizaje» to be taught on purpose.
      card.suggested?.let { missed.noteMisrouted(text, it) }
    }
    val generation = generation
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING)
    session.job = scope.launch {
      // Stored before anything leaves; the panel may close meanwhile, and then nothing does.
      val route = noteChoice(card, destination, generation) ?: return@launch
      if (choice == InstinctChoice.AUDIO) {
        val recording: RecordedAudio? = session.pendingAudio
        if (recording == null) { destinations.missingAudio(card); return@launch }
        session.pendingTranscript = null
        missed.forgetMissed(text)
        ActionRepeatMemory.markOther()
        val delivery = toAgent(route) { host.dispatchToAgent(InstinctChatPanel.Request.Audio(recording), onDispatched) }
        noteAgentDelivery(route, delivery)
        if (session.lifecycle.isCurrent(generation) && isActive) floatingState.value.error?.let { destinations.retain(card, it) }
        return@launch
      }
      deliver(text, destination, onDispatched, route) { error ->
        if (session.lifecycle.isCurrent(generation)) destinations.retain(card, error)
      }
    }
  }

  /**
   * The record follows the person's choice on [card]: the destination and why (a correction is the person's own
   * decision), as a new attempt (1.85.0): a late report of an earlier attempt never moves this one. Null when the
   * request ended while it was stored.
   */
  private suspend fun noteChoice(card: PanelDestinationChoice.Pending, destination: Destination, generation: Long): RouteRef? {
    val id = card.routeId
    if (id != null) {
      val agent = AgentIdentity.name(app)
      val attempt = records.runWhile({ ongoing(generation) }, { endUnsent(id) }) {
        get(id)?.let { previous ->
          val basis = if (previous.destination == destination) previous.basis else DestinationBasis.NONE
          reattempt(id, destination, basis, RoutedRequest.why(basis, destination, agent))
        } ?: NO_ATTEMPT
      } ?: return null
      if (attempt != NO_ATTEMPT) return RouteRef(id, attempt)
    }
    return noteRoute(card.text, destination, DestinationBasis.NONE, RouteState.QUEUED)
  }

  private companion object {
    const val NOT_SENT = "No salió del teléfono."
    const val NO_ATTEMPT = -1
  }
}
