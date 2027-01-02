package com.example.ui

import android.Manifest
import android.app.Application
import com.example.phone.InstinctProposalCenter
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The panel's information queries (the agenda, the SMN) and the actions of their answer cards, extracted from
 * [MainViewModel] without changing behaviour. What stays in the view model (the retained request, the lock screen,
 * the history, a structured run) is reached through [Host]. Launches in [viewModelScope], writes the view model's own
 * [floatingState] and reads the current request from [floatingSession].
 */
internal class PanelInfoQueries(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val floatingSession: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val weather: com.example.phone.weather.WeatherQueries,
  private val proposals: ProposalCoordinator,
  private val host: Host,
) {
  interface Host {
    var retainLocalAudio: Boolean
    val offlinePipeline: Boolean
    fun retainDecisionRequest(message: String)
    fun holdForUnlock(message: String, resume: () -> Unit)
    fun needsInternet()
    fun recordAnswered(command: PhoneCommand)
    fun runStructured(command: PhoneCommand, refreshWeather: Boolean): Boolean
    fun answerReminders(read: (Application) -> String)
    /** «Cómo llegar» (1.45.0): its time, for the health center. */
    fun recordLatency(stage: com.example.audio.VoiceLatencyStage, millis: Long) {}
    /** «Otro…» on the arrival card (1.46.0): the text goes to the field, as typed; nothing runs. */
    fun prefill(text: String) {}
  }

  private val floatingGeneration: Long get() = floatingSession.generation
  private var retainLocalAudio by host::retainLocalAudio
  private val offlinePipeline get() = host.offlinePipeline
  private fun retainDecisionRequest(message: String) = host.retainDecisionRequest(message)
  private fun holdForUnlock(message: String, resume: () -> Unit) = host.holdForUnlock(message, resume)
  private fun needsInternet() = host.needsInternet()
  private fun recordAnswered(command: PhoneCommand) = host.recordAnswered(command)
  private fun runStructured(command: PhoneCommand, refreshWeather: Boolean) = host.runStructured(command, refreshWeather)
  private fun answerReminders(read: (Application) -> String) = host.answerReminders(read)

  var calendarQuery: Pair<PhoneCommand.Platform, Long>? = null

  /** 1.106.0: a reminder on an event, waiting for the permission to read the calendar. */
  private var calendarUse: Pair<() -> Unit, Long>? = null

  /** Runs [use] when the calendar may be read, with the same permission and lock rules as a query to the agenda. */
  fun withCalendar(use: () -> Unit) {
    if (application.checkSelfPermission(Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      calendarQuery = null
      calendarUse = use to floatingGeneration
      retainLocalAudio = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsCalendarRead = true,
        status = "Permití el acceso al calendario para buscar el evento.", error = null)
      return
    }
    if (application.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) {
      retainDecisionRequest("Desbloqueá el teléfono para consultar tu calendario.")
      holdForUnlock("Desbloqueá el teléfono para consultar tu calendario.") { withCalendar(use) }
      return
    }
    use()
  }

  fun onFloatingCalendarPermission(granted: Boolean) {
    calendarUse?.let { (use, generation) ->
      calendarUse = null
      if (generation == floatingGeneration) {
        floatingState.value = floatingState.value.copy(needsCalendarRead = false)
        if (granted) withCalendar(use) else retainDecisionRequest("Sin el permiso de lectura no pude buscar el evento. No guardé el recordatorio.")
        return
      }
    }
    val (command, generation) = calendarQuery ?: return
    calendarQuery = null
    if (generation != floatingGeneration) return
    floatingState.value = floatingState.value.copy(needsCalendarRead = false)
    if (granted) queryFloatingCalendar(command)
    else retainDecisionRequest("Sin el permiso de lectura no pude consultar tu calendario.")
  }

  fun queryFloatingCalendar(command: PhoneCommand.Platform) {
    val app = application
    val generation = floatingGeneration
    if (app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      calendarUse = null
      calendarQuery = command to generation
      retainLocalAudio = true
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsCalendarRead = true,
        status = "Permití el acceso para consultar tu agenda.", error = null)
      return
    }
    if (app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) {
      retainDecisionRequest("Desbloqueá el teléfono para consultar tu calendario.")
      holdForUnlock("Desbloqueá el teléfono para consultar tu calendario.") { queryFloatingCalendar(command) }
      return
    }
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Consultando tu calendario…", error = null)
    viewModelScope.launch {
      val agenda = try {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
          val selection = com.example.phone.CalendarSelection.decode(command)
          com.example.phone.DeviceCalendar(app.contentResolver).agendaAnswer(selection)
        }
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (_: Exception) {
        null
      }
      if (generation != floatingGeneration) return@launch
      if (agenda == null) {
        retainDecisionRequest("No pude consultar el calendario. Revisá el permiso y volvé a intentarlo.")
      } else {
        retainLocalAudio = false
        floatingSession.discardPending()
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = agenda.spoken,
          answer = agenda, error = null)
        recordAnswered(command)
      }
    }
  }

  private var weatherPermissionRequest: Pair<Long, PhoneCommand.Platform>? = null
  private var weatherJob: kotlinx.coroutines.Job? = null

  fun cancelWeatherRequest() {
    weatherJob?.cancel()
    weatherJob = null
    weatherPermissionRequest = null
  }

  fun onFloatingWeatherPermission() {
    val request = weatherPermissionRequest
    weatherPermissionRequest = null
    floatingState.value = floatingState.value.copy(needsWeatherLocation = false)
    if (request != null && request.first == floatingGeneration) queryFloatingWeather(request.second, allowPermissionPrompt = false)
  }

  /** The generation guards late answers. Location permissions are requested only for explicit location controls. */
  fun queryFloatingWeather(command: PhoneCommand.Platform, refresh: Boolean = false, allowPermissionPrompt: Boolean = true) {
    if (offlinePipeline && !weather.supportsOffline()) { needsInternet(); return }
    if (allowPermissionPrompt && weather.needsLocationPermission(command)) {
      weatherPermissionRequest = floatingGeneration to command
      floatingState.value = floatingState.value.copy(needsWeatherLocation = true, mode = FloatingMode.SENDING)
      return
    }
    val generation = floatingGeneration
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Consultando el SMN…", error = null)
    weatherJob?.cancel()
    weatherJob = viewModelScope.launch {
      // 1.105.0: the first card answers; a later one is the same card completed, over it and for the same request only.
      var shown: com.example.phone.InfoAnswer? = null
      try {
        weather.cards(command, refresh).collect { reply ->
          val card = shown
          if (card == null) shown = showWeather(command, generation, reply)
          else if (generation == floatingGeneration && floatingState.value.answer === card && reply.display != null) {
            val completed = weatherAnswer(command, reply).copy(completes = card.card)
            shown = completed
            floatingState.value = floatingState.value.let { it.copy(answer = completed, status = if (it.status == card.spoken) completed.spoken else it.status) }
          }
        }
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (_: Exception) {
        if (shown == null) showWeather(command, generation, null)
      }
    }
  }

  private fun weatherAnswer(command: PhoneCommand.Platform, reply: com.example.phone.weather.SmnWeatherReply) =
    (reply.display ?: com.example.phone.InfoAnswer.text("Clima", reply.text, source = "SMN"))
      .copy(actions = com.example.phone.InfoActions.weather(command),
        openAction = com.example.phone.InfoActions.weatherApp(command))

  /** The answer of a weather query, or its failure with the request kept to retry; the card it left on the panel. */
  private fun showWeather(
    command: PhoneCommand.Platform, generation: Long, reply: com.example.phone.weather.SmnWeatherReply?,
  ): com.example.phone.InfoAnswer? {
    if (generation != floatingGeneration) return null
    proposals.runningProposal?.takeIf { command == proposals.proposalCommand }?.let { proposal ->
      // The weather card stays on-device. The acknowledgment contains only execution status.
      val completed = reply?.answered == true
      InstinctProposalCenter.report(application, proposal, PhoneActionResult(
        if (completed) "Acción meteorológica completada en Insto." else "Consulta meteorológica sin datos disponibles.",
        outcome = if (completed) PhoneActionOutcome.COMPLETED else PhoneActionOutcome.REJECTED,
      ), com.example.phone.Observation(com.example.phone.OutcomeVerdict.VERIFIED, detail = "acción meteorológica completada"))
      proposals.runningProposal = null
    }
    if (reply == null || !reply.answered && reply.display == null) {
      retainDecisionRequest(reply?.text ?: "No pude consultar el SMN. Volvé a intentarlo.")
      return null
    }
    retainLocalAudio = false
    floatingSession.discardPending()
    val answer = weatherAnswer(command, reply)
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = answer.spoken,
      answer = answer, error = null)
    if (reply.answered) recordAnswered(command)
    return answer
  }

  private var routeJob: kotlinx.coroutines.Job? = null

  /**
   * «¿Cuánto tardo a X?» (1.45.0): the travel time on an answer card, like the weather: off the main thread, for this
   * request only. A failure with a fix (the location permission) keeps the request so it resumes after the fix.
   */
  fun queryRoute(command: PhoneCommand.Route) {
    if (offlinePipeline) { needsInternet(); return }
    val generation = floatingGeneration
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Calculando el viaje…", error = null)
    routeJob?.cancel()
    routeJob = viewModelScope.launch {
      val started = android.os.SystemClock.elapsedRealtime()
      val reply = try {
        withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.phone.RouteQueries(application).answer(command) }
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (_: Exception) {
        com.example.phone.RouteQueries.Reply.Failed("No pude calcular el viaje. Volvé a intentarlo.")
      }
      host.recordLatency(com.example.audio.VoiceLatencyStage.ROUTE, android.os.SystemClock.elapsedRealtime() - started)
      if (generation != floatingGeneration) return@launch
      when (reply) {
        is com.example.phone.RouteQueries.Reply.Failed -> retainDecisionRequest(reply.message)
        is com.example.phone.RouteQueries.Reply.Answer -> {
          retainLocalAudio = false
          floatingSession.discardPending()
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = reply.answer.spoken,
            answer = reply.answer, error = null)
          if (reply.answer.headline != null) recordAnswered(command)
        }
      }
    }
  }

  private var arrivalJob: kotlinx.coroutines.Job? = null

  /**
   * «Avisale a X que llego» (1.46.0): the contact, the destination and the travel time on a card with the draft to
   * review, like the route's card: off the main thread, for this request only. Nothing is sent from here.
   */
  fun queryArrival(command: PhoneCommand.Arrival) {
    if (offlinePipeline && !command.withoutTime) { needsInternet(); return }
    val generation = floatingGeneration
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Calculando cuándo llegás…", error = null)
    arrivalJob?.cancel()
    arrivalJob = viewModelScope.launch {
      val started = android.os.SystemClock.elapsedRealtime()
      val reply = try {
        withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.phone.ArrivalQueries(application).answer(command) }
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (_: Exception) {
        com.example.phone.RouteQueries.Reply.Failed("No pude preparar el aviso. Volvé a intentarlo.")
      }
      host.recordLatency(com.example.audio.VoiceLatencyStage.ARRIVAL, android.os.SystemClock.elapsedRealtime() - started)
      if (generation != floatingGeneration) return@launch
      when (reply) {
        is com.example.phone.RouteQueries.Reply.Failed -> retainDecisionRequest(reply.message)
        is com.example.phone.RouteQueries.Reply.Answer -> {
          retainLocalAudio = false
          floatingSession.discardPending()
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", status = reply.answer.spoken,
            answer = reply.answer, error = null)
        }
      }
    }
  }

  /**
   * An action of the answer or result card on screen ([com.example.phone.InfoActions]). Only one that card offers, so
   * nothing stale or ambiguous runs; deterministic, without any AI call.
   */
  fun runInfoAction(action: com.example.phone.InfoAction) {
    val state = floatingState.value
    val answer = com.example.ui.screens.shownAnswer(state)
    val offered = answer?.let { shown -> action in shown.actions || action == shown.openAction || shown.rows.any { it.action == action } ||
      (action is com.example.phone.InfoAction.SendDraft && shown.draftAction?.let { it.command == action.command.copy(message = null) } == true) ||
      shown.weatherLocation?.let { action == it.refresh || action in it.modes } == true } == true ||
      state.resultCard?.takeIf { com.example.ui.screens.showsResult(state) }?.actions?.contains(action) == true
    if (!offered || state.mode == FloatingMode.SENDING) return
    when (action) {
      is com.example.phone.InfoAction.OpenEvent -> openCalendarEvent(action)
      is com.example.phone.InfoAction.Run -> runStructured(action.command, action.refreshWeather)
      is com.example.phone.InfoAction.ShowReminders -> answerReminders { com.example.phone.UserReminders.list(it) }
      is com.example.phone.InfoAction.SendDraft -> if (!action.command.message.isNullOrBlank()) runStructured(action.command, false)
      is com.example.phone.InfoAction.Prefill -> host.prefill(action.text)
    }
  }

  /** One event by its real id, handed to the calendar app: «Se lo pasé a la app», never «Hecho». */
  internal fun openCalendarEvent(action: com.example.phone.InfoAction.OpenEvent) {
    val app = application
    if (app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) {
      retainDecisionRequest("Desbloqueá el teléfono para abrir el evento.")
      holdForUnlock("Desbloqueá el teléfono para abrir el evento.") { openCalendarEvent(action) }
      return
    }
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
      android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Events.CONTENT_URI, action.eventId))
      .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, action.beginMillis)
      .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, action.endMillis)
      .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { app.startActivity(intent) }.isFailure) {
      floatingState.value = floatingState.value.copy(error = "No encontré una app de calendario para abrir el evento.", status = null)
      return
    }
    val line = "Evento abierto en el calendario."
    floatingState.value = floatingState.value.copy(answer = null, status = line, error = null, phoneActionCompletion = line,
      resultCard = com.example.phone.ResultCardText.of(com.example.phone.OutcomeVerdict.NOT_OBSERVABLE,
        PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA), line, com.example.phone.ActionOutcomeRules.HANDED_OFF))
  }
}
