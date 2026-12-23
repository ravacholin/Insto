package com.example.ui

import android.app.Application
import com.example.phone.FollowUp
import com.example.phone.GeminiDiagnostics
import com.example.phone.NoteWithReminder
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommand
import com.example.phone.ReminderDraft
import com.example.phone.TimeReminderParser
import com.example.phone.TimeReminderRequest
import com.example.phone.UserReminderParser
import com.example.phone.UserReminderRequest
import com.example.phone.UserReminders

/**
 * Fase 3: the panel's local extras, in their order of precedence, in one place. Before, [MainViewModel.routeTurn]
 * chained them itself. Each answers on the phone (never a model, Instinct, the log nor the mailbox) and only for a
 * new request: the caller asks only when [RequestRoutingCoordinator.permitsLocalExtras] allows them and no exact
 * correction was taught for the words. The panels stay the ViewModel's (they share its state and lifecycle); this
 * class only decides which one answers.
 */
internal class PanelLocalExtras(private val host: Host) {
  interface Host {
    val followUps: FollowUpListening
    val dictation: PanelDictationDelivery
    val routines: RoutinePanel
    val local: PanelLocalAnswers
    val now: NowPanel
    val briefings: DayBriefingPanel
    val holidays: HolidayPanel
    val contacts: ContactMemoryPanel
    val notes: NotesPanel
    val chains: ChainCoordinator
    fun runPhoneCommand(command: PhoneCommand)
    /** [done]: what the same request already did, shown with the reminder to confirm. */
    fun offerReminder(draft: ReminderDraft, done: String? = null)
    /** 1.94.0: what [TimeReminderParser] read, answered on the panel. */
    fun timeReminder(request: TimeReminderRequest)
    /** An event in view: «recordame llevar los documentos» is about it ([ContextPanel]), not a question of when. */
    fun eventInView(): Boolean
    fun retainDecisionRequest(message: String)
    fun answerReminders(read: (Application) -> String)
    /** A dictated reply started recording: the request's audio is not kept for «Enviar audio». */
    fun releaseLocalAudio()
  }

  sealed interface Result {
    data object Handled : Result
    /** «¿Y mañana?»: the words to route as the same turn (with the same chosen destination). */
    data class Reroute(val text: String) : Result
  }

  /** What answered [text], or null when no local extra applies and the turn goes on. */
  suspend fun route(text: String): Result? {
    // «¿Y mañana?» after the weather or the agenda (1.40.0): with a context of the last 2 minutes, in memory only.
    when (val next = host.followUps.resolve(text)) {
      is FollowUp.Weather -> { host.runPhoneCommand(next.command); return Result.Handled }
      is FollowUp.Request -> return Result.Reroute(next.text)
      null -> Unit
    }
    // «Respondele a Juan que sí» (1.79.0): only with its setting on; off, today's WhatsApp send reads it.
    when (host.dictation.reply(text)) {
      PanelDictationDelivery.Reply.PASS -> Unit
      PanelDictationDelivery.Reply.HANDLED -> return Result.Handled
      PanelDictationDelivery.Reply.RECORDING -> { host.releaseLocalAudio(); return Result.Handled }
    }
    // «Guardá eso como modo cine», «borrá la rutina modo cine» (1.48.0): the whole phrase, on the phone.
    if (host.routines.handle(text)) return Result.Handled
    // «¿Qué podés hacer?» and «¿qué tengo puesto?» (1.44.0): the whole phrase only, on the phone.
    if (host.local.catalog(text)) return Result.Handled
    if (NowStrip.parseVoice(text)) { host.now.answer(); return Result.Handled }
    // «¿Cómo viene el día?» (1.39.0): the whole phrase only; «¿qué tengo hoy?» stays the agenda query.
    com.example.phone.DayBriefingParser.parse(text)?.let { host.briefings.answer(it); return Result.Handled }
    // Feriados (1.58.0): the whole phrase only, answered from the cached list of ArgentinaDatos.
    com.example.phone.HolidayQuestion.parse(text)?.let { host.holidays.answer(it); return Result.Handled }
    // «Abrí los ajustes del clima», «configurá los lugares» (1.40.0): Insto's own Ajustes, on the phone.
    if (host.local.settings(text)) return Result.Handled
    if (host.contacts.handle(text)) return Result.Handled
    // «Anotá pan y recordame mañana a las 9 de la mañana comprarlo» (1.97.0): both parts, or nothing is saved.
    when (val both = NoteWithReminder.parse(text)) {
      null -> Unit
      is NoteWithReminder.Unclear -> { host.retainDecisionRequest(both.message); return Result.Handled }
      is NoteWithReminder.Both -> {
        val done = host.notes.addQuietly(both.note) ?: return Result.Handled
        host.offerReminder(both.reminder, done)
        return Result.Handled
      }
      is NoteWithReminder.WithTimer -> { host.notes.addThenRun(both.note, both.timer); return Result.Handled }
    }
    // Notas y listas (1.40.0).
    if (host.notes.tryChain(text) || host.notes.handle(text)) return Result.Handled
    when (val reminder = UserReminderParser.parse(text)) {
      null -> Unit
      is UserReminderRequest.Create -> { host.offerReminder(reminder.draft); return Result.Handled }
      is UserReminderRequest.Unclear -> { host.retainDecisionRequest(reminder.message); return Result.Handled }
      is UserReminderRequest.Refused -> {
        GeminiDiagnostics.routerResult(InterpretationResult.Rejected(reminder.message, reminder.reason))
        host.retainDecisionRequest(reminder.message); return Result.Handled
      }
      UserReminderRequest.List -> { host.answerReminders { UserReminders.list(it) }; return Result.Handled }
      is UserReminderRequest.Delete -> { host.answerReminders { UserReminders.delete(it, reminder.query) }; return Result.Handled }
    }
    // «Recordame a las 8 de la noche sacar la basura» (1.94.0): after those by state, before any chain.
    TimeReminderParser().parse(text)?.let { reminder ->
      val aboutTheEvent = reminder is TimeReminderRequest.Ask && reminder.question.moment.isEmpty && host.eventInView()
      if (!aboutTheEvent) { host.timeReminder(reminder); return Result.Handled }
    }
    // «Poné una alarma a las 7 y activá No molestar» (1.39.0): every part local, or today's path unchanged.
    if (host.chains.tryChain(text)) return Result.Handled
    return null
  }
}
