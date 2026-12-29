package com.example.ui

import android.app.Application
import com.example.phone.AndroidCalendarRows
import com.example.phone.DeviceCalendar
import com.example.phone.EventLocator
import com.example.phone.EventReminderDraft
import com.example.phone.EventReminders
import com.example.phone.ReminderDraft
import com.example.phone.ReminderOrder
import com.example.phone.TimeReminderDraft
import com.example.phone.TimeReminderParser
import com.example.phone.TimeReminderQuestion
import com.example.phone.TimeReminderRequest
import com.example.phone.TimeReminders
import java.util.Calendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The panel's reminders («Recordame … cuando …», 1.38.0; at a time, 1.94.0): the draft waiting for «Guardar», the
 * question for what is missing, its answer and the list, extracted from [MainViewModel] without changing behaviour. Launches in [viewModelScope], writes the view model's own
 * [floatingState] and reads the current request from [floatingSession].
 */
internal class ReminderPanel(
  private val application: Application,
  private val viewModelScope: CoroutineScope,
  private val floatingSession: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
) {
  private val sessions get() = floatingSession.lifecycle
  private val floatingGeneration: Long get() = floatingSession.generation
  private val floatingPaused: Boolean get() = floatingSession.paused

  /** «Recordame … cuando …» waiting for «Guardar» (1.38.0); in memory only, gone with the request. */
  var pendingReminder: ReminderDraft? = null

  /** «¿A qué hora te lo recuerdo?» (1.94.0): what was said so far, for the next turn only; in memory. */
  private var question: TimeReminderQuestion? = null
  /** «¿Cuál?» (1.106.0): the events that fit the order, for the next turn only; in memory. */
  private var events: Pair<ReminderOrder.Event, List<DeviceCalendar.Occurrence>>? = null
  val asking: Boolean get() = question != null || events != null

  /**
   * Shows the reminder to confirm: what it will say, when, until when; and what blocks it, with how to fix it. [done]:
   * what the same request already did («Anoté pan…»), said first.
   */
  fun offerReminder(asked: ReminderDraft, done: String? = null) {
    val generation = floatingGeneration
    val app = application
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    viewModelScope.launch {
      val (draft, blocker, warning) = withContext(Dispatchers.IO) {
        when (asked) {
          is com.example.phone.UserReminderDraft -> Triple(com.example.phone.UserReminders.withSources(app, asked),
            asked.spec()?.let { com.example.phone.UserReminders.blocker(app, it) } ?: com.example.phone.UserReminderParser.UNCLEAR, null)
          else -> Triple(asked, TimeReminders.blocker(app), TimeReminders.warning(app))
        }
      }
      if (generation != floatingGeneration || floatingPaused) return@launch
      pendingReminder = draft
      sessions.transition(generation, com.example.session.SessionState.AWAITING_CONFIRMATION)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null,
        status = listOfNotNull(done, draft.confirmation(System.currentTimeMillis()), warning).joinToString(" "),
        error = blocker?.let { listOfNotNull(done, draft.confirmation(System.currentTimeMillis()), it).joinToString(" ") }, needsConfirmation = true, confirmHold = false,
        reminderPreview = true, reminderBlocked = blocker != null)
    }
  }

  /** «Guardar» or «Cancelar» on a reminder. Saved off the main thread; nothing is saved without «Guardar». */
  fun resolveReminder(draft: ReminderDraft, accept: Boolean) {
    val blocked = floatingState.value.reminderBlocked
    dropReminder()
    if (!accept || blocked) {
      sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = "No guardé el recordatorio.", error = null)
      return
    }
    val generation = floatingGeneration
    val app = application
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    viewModelScope.launch {
      val failure = withContext(Dispatchers.IO) { runCatching {
        when (draft) {
          is com.example.phone.UserReminderDraft -> com.example.phone.UserReminders.save(app, draft)
          is TimeReminderDraft -> TimeReminders.save(app, draft)
          is EventReminderDraft -> TimeReminders.save(app, draft)
          else -> error("unknown reminder")
        }
      }.getOrElse { "No se pudo guardar el recordatorio." } }
      if (generation != floatingGeneration) return@launch
      sessions.transition(generation, if (failure == null) com.example.session.SessionState.COMPLETED else com.example.session.SessionState.FAILED)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE,
        status = if (failure == null) "Listo, guardé el recordatorio. Lo ves en Ajustes → Recordatorios." else null, error = failure)
    }
  }

  /** Shows what [TimeReminderParser] read: the confirmation, the question for what is missing or why it cannot be. */
  fun timeReminder(request: TimeReminderRequest, retain: (String) -> Unit) {
    question = null
    events = null
    when (request) {
      is TimeReminderRequest.Offer -> offerReminder(request.draft)
      is TimeReminderRequest.Create -> offerReminder(request.draft)
      is TimeReminderRequest.Ask -> {
        question = request.question
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CLARIFICATION)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null,
          status = request.question.prompt, error = null)
      }
      is TimeReminderRequest.Unclear -> retain(request.message)
      is TimeReminderRequest.Refused -> {
        com.example.phone.GeminiDiagnostics.routerResult(com.example.phone.InterpretationResult.Rejected(request.message, request.reason))
        retain(request.message)
      }
      // Only an answer is routed again, and [answer]'s caller does it.
      is TimeReminderRequest.Reroute -> Unit
    }
  }

  /**
   * 1.106.0: looks for the event [order] names and shows its reminder to confirm, asks which one it is, or says why not.
   * The calendar may already be read here.
   */
  fun eventReminder(order: ReminderOrder.Event, retain: (String) -> Unit) {
    question = null
    events = null
    val generation = floatingGeneration
    val app = application
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Buscando el evento…", error = null)
    viewModelScope.launch {
      val now = Calendar.getInstance()
      val choice = withContext(Dispatchers.IO) { com.example.runCatchingCancellable {
        EventReminders.choose(order, DeviceCalendar(app.contentResolver, now).find(EventReminders.selection(order, now), limit = 500), now.timeInMillis, now.timeZone).let {
          if (it is EventReminders.Choice.One) it to draft(app, order, it.event) else it to null
        }
      }.getOrNull() }
      if (generation != floatingGeneration || floatingPaused) return@launch
      when (val found = choice?.first) {
        null -> retain("No pude consultar el calendario. Revisá el permiso y volvé a intentarlo. No guardé nada.")
        is EventReminders.Choice.None -> retain(found.message)
        is EventReminders.Choice.One -> offerReminder(choice.second!!)
        is EventReminders.Choice.Several -> {
          events = order to found.events
          sessions.transition(generation, com.example.session.SessionState.AWAITING_CLARIFICATION)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null,
            status = EventReminders.question(found.events, now.timeInMillis, now.timeZone), error = null)
        }
      }
    }
  }

  private fun draft(app: Application, order: ReminderOrder.Event, event: DeviceCalendar.Occurrence) =
    EventReminderDraft(order.text.ifEmpty { event.title.trim().take(com.example.phone.UserReminderParser.MAX_TEXT).ifEmpty { "Evento" } },
      EventLocator.anchor(event, order.fromEnd, order.minutes, AndroidCalendarRows(app.contentResolver)))

  /**
   * [text] as the answer to the question that waits. Null when nothing waits or it answers something else: then it is a
   * new request and the question is gone. [TimeReminderRequest.Reroute] carries the words to route instead.
   */
  suspend fun answer(text: String, normalized: String): TimeReminderRequest? {
    events?.let { (order, options) ->
      events = null
      if (com.example.phone.ReplyLexicon.classify(normalized) == com.example.phone.ReplyLexicon.Reply.NO)
        return TimeReminderRequest.Unclear("No guardé el recordatorio.")
      val event = EventReminders.reply(options, text, java.util.TimeZone.getDefault()) ?: return null
      return when (val choice = EventReminders.one(event, order, System.currentTimeMillis(), java.util.TimeZone.getDefault())) {
        is EventReminders.Choice.None -> TimeReminderRequest.Unclear(choice.message)
        else -> TimeReminderRequest.Offer(withContext(Dispatchers.IO) { draft(application, order, event) })
      }
    }
    val waiting = question ?: return null
    question = null
    if (com.example.phone.ReplyLexicon.classify(normalized) == com.example.phone.ReplyLexicon.Reply.NO)
      return TimeReminderRequest.Unclear("No guardé el recordatorio.")
    return TimeReminderParser().reply(waiting, text)
  }

  fun dropReminder() {
    question = null
    events = null
    if (pendingReminder == null && !floatingState.value.reminderPreview) return
    pendingReminder = null
    floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false, reminderPreview = false, reminderBlocked = false)
  }

  /** «¿Qué recordatorios tengo?», «borrá el recordatorio de la ropa»: answered on the panel, read off the main thread. */
  fun answerReminders(read: (Application) -> String) {
    val generation = floatingGeneration
    val app = application
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    viewModelScope.launch {
      val reply = withContext(Dispatchers.IO) { runCatching { read(app) }.getOrElse { "No pude leer los recordatorios." } }
      if (generation != floatingGeneration || floatingPaused) return@launch
      sessions.transition(generation, com.example.session.SessionState.COMPLETED)
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, status = reply,
        answer = com.example.phone.InfoAnswer.text("Recordatorios", reply), error = null)
    }
  }
}
