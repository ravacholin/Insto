package com.example.ui

import android.app.Application
import com.example.phone.CompleteReading
import com.example.phone.CompoundRequestParser
import com.example.phone.FollowUp
import com.example.phone.GeminiDiagnostics
import com.example.phone.NoteWithReminder
import com.example.phone.InterpretationResult
import com.example.phone.NotesCommandParser
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.ReminderDraft
import com.example.phone.ReminderOrder
import com.example.phone.StoreCommands
import com.example.phone.TimeReminderParser
import com.example.phone.TimeReminderRequest
import com.example.phone.UserReminderParser
import com.example.phone.UserReminderRequest
import com.example.phone.UserReminders
import java.util.Calendar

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
    /** 1.106.0: looks for the event of the calendar and shows the exact hour to confirm. */
    fun eventReminder(order: ReminderOrder.Event)
    val interpreter: PanelInterpreter
    /** Shows [plan] to confirm. */
    fun review(plan: InterpretationResult.Plan)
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

  /**
   * What answered [text], or null when no local extra applies and the turn goes on. With a model to ask, a grammar that
   * did not read the whole request ends nothing: the turn goes on to the interpretation (docs/INTERPRETACION-HIBRIDA.md).
   * [grammar]: no model answered, so what these grammars read is what there is.
   */
  suspend fun route(text: String, grammar: Boolean = false): Result? {
    val waits = !grammar && host.interpreter.modelFirstNow(text)
    val joined = CompoundRequestParser.split(text) != null
    // «¿Y mañana?» after the weather or the agenda (1.40.0): with a context of the last 2 minutes, in memory only.
    when (val next = host.followUps.resolve(text)) {
      is FollowUp.Weather -> { host.runPhoneCommand(next.command); return Result.Handled }
      is FollowUp.Request -> return Result.Reroute(next.text)
      null -> Unit
    }
    // «Respondele a Juan que sí» (1.79.0): only with its setting on; off, today's WhatsApp send reads it.
    if (!waits || !joined) when (host.dictation.reply(text)) {
      PanelDictationDelivery.Reply.PASS -> Unit
      PanelDictationDelivery.Reply.HANDLED -> return Result.Handled
      PanelDictationDelivery.Reply.RECORDING -> { host.releaseLocalAudio(); return Result.Handled }
    }
    // «Guardá eso como modo cine», «borrá la rutina modo cine» (1.48.0): the whole phrase, on the phone.
    if ((!waits || !joined) && host.routines.handle(text)) return Result.Handled
    // «¿Qué podés hacer?» and «¿qué tengo puesto?» (1.44.0): the whole phrase only, on the phone.
    if (host.local.catalog(text)) return Result.Handled
    if (NowStrip.parseVoice(text)) { host.now.answer(); return Result.Handled }
    // «¿Cómo viene el día?» (1.39.0): the whole phrase only; «¿qué tengo hoy?» stays the agenda query.
    com.example.phone.DayBriefingParser.parse(text)?.let { host.briefings.answer(it); return Result.Handled }
    // Feriados (1.58.0): the whole phrase only, answered from the cached list of ArgentinaDatos.
    com.example.phone.HolidayQuestion.parse(text)?.let { host.holidays.answer(it); return Result.Handled }
    // «Abrí los ajustes del clima», «configurá los lugares» (1.40.0): Insto's own Ajustes, on the phone.
    if (host.local.settings(text)) return Result.Handled
    if ((!waits || !joined) && host.contacts.handle(text)) return Result.Handled
    return stored(text, waits)
  }

  /** Notes, lists, reminders and chains: the grammars that carry a free text. */
  private suspend fun stored(text: String, waits: Boolean): Result? {
    // «Anotá pan y recordame mañana a las 9 de la mañana comprarlo» (1.97.0): both parts, or nothing is saved.
    when (val both = NoteWithReminder.parse(text)) {
      null -> Unit
      is NoteWithReminder.Unclear -> if (!waits) { host.retainDecisionRequest(both.message); return Result.Handled }
      is NoteWithReminder.Both -> {
        val whole = CompleteReading.notes(both.note) && CompleteReading.reminder(both.reminder)
        if (whole || !waits) {
          val done = host.notes.addQuietly(both.note) ?: return Result.Handled
          host.offerReminder(both.reminder, listOfNotNull(done, notice(whole)).joinToString(" "))
          return Result.Handled
        }
      }
      is NoteWithReminder.WithTimer -> if (CompleteReading.notes(both.note) && !CompleteReading.hides(both.timer) || !waits && !host.interpreter.prefersModel) {
        host.notes.addThenRun(both.note, both.timer); return Result.Handled
      } else if (!waits) return confirm(listOf(PhoneCommand.Notes(both.note), both.timer))
    }
    // Notas y listas (1.40.0).
    val chained = CompoundRequestParser.split(text) == null || CompleteReading.chain(text, Calendar.getInstance())
    // No model to ask and a part that may hold more than it says: the whole chain is shown before anything runs.
    if (!chained && !waits && host.interpreter.prefersModel) steps(text)?.let { return confirm(it) }
    if ((chained || !waits) && host.notes.tryChain(text)) return Result.Handled
    host.notes.read(text)?.let { note ->
      if (CompleteReading.notes(note) || !waits && !host.interpreter.prefersModel) { host.notes.run(note); return Result.Handled }
      if (!waits) return confirm(listOf(PhoneCommand.Notes(note)))
    }
    // «Recordame mandar la tarea 15 minutos antes de la clase con Juliana» (1.106.0): before those by state.
    when (val event = com.example.phone.EventReminderParser.parse(text)) {
      null -> Unit
      is com.example.phone.EventReminderRequest.Unavailable -> { host.retainDecisionRequest(event.message); return Result.Handled }
      is com.example.phone.EventReminderRequest.Create -> if (!waits || com.example.phone.EventReminderParser.whole(event.order)) {
        host.eventReminder(event.order); return Result.Handled
      }
    }
    when (val reminder = UserReminderParser.parse(text)) {
      null -> Unit
      is UserReminderRequest.Create -> CompleteReading.reminder(reminder.draft).let { whole ->
        if (whole || !waits) { host.offerReminder(reminder.draft, notice(whole)); return Result.Handled }
      }
      is UserReminderRequest.Unclear -> if (!waits) { host.retainDecisionRequest(reminder.message); return Result.Handled }
      is UserReminderRequest.Refused -> if (!waits || reminder.reason in FINAL) {
        GeminiDiagnostics.routerResult(InterpretationResult.Rejected(reminder.message, reminder.reason))
        host.retainDecisionRequest(reminder.message); return Result.Handled
      }
      UserReminderRequest.List -> { host.answerReminders { UserReminders.list(it) }; return Result.Handled }
      is UserReminderRequest.Delete -> if (!waits || CompleteReading.text(reminder.query)) {
        host.answerReminders { UserReminders.delete(it, reminder.query) }; return Result.Handled
      }
    }
    // «Recordame a las 8 de la noche sacar la basura» (1.94.0): after those by state, before any chain.
    TimeReminderParser().parse(text)?.let { reminder ->
      val aboutTheEvent = reminder is TimeReminderRequest.Ask && reminder.question.moment.isEmpty && host.eventInView()
      val whole = reminder is TimeReminderRequest.Create && CompleteReading.reminder(reminder.draft)
      val final = whole || reminder is TimeReminderRequest.Unclear && reminder.final || reminder is TimeReminderRequest.Refused && reminder.reason in FINAL ||
        reminder is TimeReminderRequest.Ask && com.example.phone.PeriodQuestion.only(text, reminder.question)
      if (!aboutTheEvent && (final || !waits)) {
        if (reminder is TimeReminderRequest.Create) host.offerReminder(reminder.draft, notice(whole)) else host.timeReminder(reminder)
        return Result.Handled
      }
    }
    // «Poné una alarma a las 7 y activá No molestar» (1.39.0): every part local, or today's path unchanged.
    if ((chained || !waits) && host.chains.tryChain(text)) return Result.Handled
    return null
  }

  /** Every part of a chain as the grammars read it, or null when one of them is not a local order. */
  private fun steps(text: String): List<PhoneCommand>? = CompoundRequestParser.split(text)?.map { part ->
    NotesCommandParser.parse(part)?.let(PhoneCommand::Notes) ?: (PhoneCommandParser().parse(part) as? PhoneRoute.Local)?.command ?: return null
  }?.takeIf { it.size in 2..10 }

  /**
   * An order the interpretation read that has a card of its own here: notes, lists and reminders. False: any other one.
   */
  fun take(command: PhoneCommand): Boolean {
    when (command) {
      is PhoneCommand.Notes -> host.notes.run(command.command)
      is PhoneCommand.Reminder -> when (val order = command.order) {
        is ReminderOrder.At -> host.offerReminder(StoreCommands.timeDraft(order, Calendar.getInstance()))
        is ReminderOrder.When -> host.offerReminder(StoreCommands.stateDraft(order) ?: return false)
        is ReminderOrder.Event -> host.eventReminder(order)
        ReminderOrder.Show -> host.answerReminders { UserReminders.list(it) }
        is ReminderOrder.Delete -> return false
      }
      else -> return false
    }
    return true
  }

  /** No model answered [text]: the grammars that let it pass read it after all. True when one of them answered. */
  suspend fun recovers(text: String): Boolean = host.interpreter.fellBack && stored(text, waits = false) != null

  private fun confirm(commands: List<PhoneCommand>): Result {
    host.review(InterpretationResult.Plan(commands, partial = true))
    return Result.Handled
  }

  /** With «IA primero» chosen and no model to ask, what was read in part says so. */
  private fun notice(whole: Boolean): String? = PARTIAL.takeIf { !whole && host.interpreter.prefersModel }

  private companion object {
    const val PARTIAL = "Puede faltar una parte del pedido: revisalo."
    /** What the person forbade or took back ends here whoever reads. */
    val FINAL = setOf(com.example.phone.RejectionReason.PROHIBITED, com.example.phone.RejectionReason.CANCELLED)
  }
}
