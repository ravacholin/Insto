package com.example.lab

import com.example.phone.CompleteReading
import com.example.phone.EventReminderParser
import com.example.phone.EventReminderRequest
import com.example.phone.InterpretationResult
import com.example.phone.NotesCommandParser
import com.example.phone.PeriodQuestion
import com.example.phone.PhoneCommand
import com.example.phone.RejectionReason
import com.example.phone.ReminderOrder
import com.example.phone.TimeReminderDraft
import com.example.phone.TimeReminderParser
import com.example.phone.TimeReminderRequest
import com.example.phone.UserReminderParser
import com.example.phone.UserReminderRequest
import java.util.Calendar

/**
 * What the panel's own grammars (notes, lists and reminders) answer before the interpretation, for a replay: the same
 * parsers and the same [CompleteReading] as the panel, and nothing stored nor shown. [waits]: «IA primero» with a model
 * to ask, so what is not read whole goes on. A reminder by state is told by its words only.
 */
internal object LabPanelGrammars {
  private val final = setOf(RejectionReason.PROHIBITED, RejectionReason.CANCELLED)

  fun read(text: String, now: Calendar, waits: Boolean): InterpretationResult? {
    NotesCommandParser.parse(text)?.let { if (!waits || CompleteReading.notes(it)) return InterpretationResult.Direct(PhoneCommand.Notes(it)) }
    when (val event = EventReminderParser.parse(text, now)) {
      null -> Unit
      is EventReminderRequest.Unavailable -> return InterpretationResult.Rejected(event.message, RejectionReason.UNAVAILABLE)
      is EventReminderRequest.Create -> if (!waits || EventReminderParser.whole(event.order)) return InterpretationResult.Direct(PhoneCommand.Reminder(event.order))
    }
    when (val state = UserReminderParser.parse(text)) {
      is UserReminderRequest.Unclear -> if (!waits) return InterpretationResult.Clarification(state.message, "reminder")
      is UserReminderRequest.Refused -> if (!waits || state.reason in final) return InterpretationResult.Rejected(state.message, state.reason)
      UserReminderRequest.List -> return InterpretationResult.Direct(PhoneCommand.Reminder(ReminderOrder.Show))
      is UserReminderRequest.Delete -> if (!waits || CompleteReading.text(state.query))
        return InterpretationResult.Direct(PhoneCommand.Reminder(ReminderOrder.Delete(state.query)))
      is UserReminderRequest.Create -> if (!waits || CompleteReading.reminder(state.draft)) return InterpretationResult.Direct(PhoneCommand.Reminder(
        ReminderOrder.When(state.draft.text, state.draft.conditions.joinToString(" y ", transform = UserReminderParser::phrase), state.draft.repeat, state.draft.days)))
      null -> Unit
    }
    return when (val timed = TimeReminderParser { now.clone() as Calendar }.parse(text)) {
      is TimeReminderRequest.Create -> (timed.draft as? TimeReminderDraft)?.takeIf { !waits || CompleteReading.reminder(it) }?.let {
        InterpretationResult.Direct(PhoneCommand.Reminder(ReminderOrder.At(it.text, it.date.toString().takeIf { _ -> it.days.isEmpty() }, it.time.hour, it.time.minute, it.days.toList())))
      }
      is TimeReminderRequest.Ask -> if (waits && !PeriodQuestion.only(text, timed.question)) null else InterpretationResult.Clarification(timed.question.prompt, "reminder")
      is TimeReminderRequest.Unclear -> if (waits) null else InterpretationResult.Clarification(timed.message, "reminder")
      is TimeReminderRequest.Refused -> if (waits && timed.reason !in final) null else InterpretationResult.Rejected(timed.message, timed.reason)
      else -> null
    }
  }
}
