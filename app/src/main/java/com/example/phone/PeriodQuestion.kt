package com.example.phone

import java.util.Calendar

/**
 * 1.106.0, «IA primero»: when «¿de la mañana o de la tarde?» is all a request lacks, the phone asks it at once instead
 * of waiting for a model that would ask the same. The request is read with both answers: only when both readings are
 * complete ([CompleteReading]) and say the same but for those twelve hours. Two orders, a condition, a correction or a
 * doubtful text fail that and go to the model as always. It never supposes one of the two.
 *
 * 1.114.0: the same for an event said by its days («rodaje del 10 al 14 de enero a las 9», «reunión mañana»): what it
 * lacks is known, so it is asked here.
 */
internal object PeriodQuestion {
  /** Whether only the half of the day is missing from [text], an event or an alarm. */
  fun only(text: String, now: Calendar): Boolean {
    if (doubtful(text)) return false
    if (eventDays(text, now)) return true
    val folded = FoldedRequest.of(text).text.trimEnd('.', '!', ' ')
    val hour = hours.findAll(folded).filter { ClockTime.parse(it.groupValues[1]) == ClockTime.Ambiguous }.toList().singleOrNull() ?: return false
    if (ClockTime.shown(hour.groupValues[1])?.first == 12) return false
    val (morning, afternoon) = listOf("de la manana", "de la tarde").map { period ->
      val said = folded.replaceRange(hour.range, "${hour.value} $period")
      val command = (PhoneCommandParser { now.clone() as Calendar }.parse(said) as? PhoneRoute.Local)?.command ?: return false
      if (!CompleteReading.of(said, command, now)) return false
      command
    }
    return halfDayApart(morning, afternoon)
  }

  /** Whether [text] is an event read whole by its days that still lacks its hour, its day, or which of the two it is. */
  private fun eventDays(text: String, now: Calendar): Boolean {
    val said = CalendarRequestParser { now.clone() as Calendar }.days(FoldedRequest.of(text).withCommandHead()) ?: return false
    return !said.complete && CompoundRequestParser.split(text) == null &&
      !CompleteReading.hides(PhoneCommand.CalendarEvent(said.title, 0, 0, said.description))
  }

  /**
   * Whether [question] about a reminder at a time lacks only its hour, or only the half of the day: what to remember
   * and the rest of the moment were read whole.
   */
  fun only(text: String, question: TimeReminderQuestion): Boolean {
    val lacks = question.prompt == TimeReminderParser.ASK_MONTH_DAY || if (question.moment.time != null) question.prompt == CalendarRequestParser.PERIOD_PROMPT
      else question.prompt == TimeReminderParser.ASK_HOUR && question.moment.hasDay
    return lacks && !doubtful(text) && CompoundRequestParser.split(text) == null && CompleteReading.reminder(TimeReminderDraft(question.text,
      java.time.LocalDate.MIN, ClockTime.Exact(0, 0)))
  }

  private fun doubtful(text: String) = RequestSafetyPolicy.refusal(text) != null || RequestSafetyPolicy.hasCondition(text) ||
    corrects.containsMatchIn(FoldedRequest.of(text).text)

  private fun halfDayApart(morning: PhoneCommand, afternoon: PhoneCommand): Boolean = when {
    morning is PhoneCommand.Alarm && afternoon is PhoneCommand.Alarm -> morning.copy(hour = morning.hour + 12) == afternoon
    morning is PhoneCommand.CalendarEvent && afternoon is PhoneCommand.CalendarEvent ->
      morning.copy(beginMillis = morning.beginMillis + HALF_DAY, endMillis = morning.endMillis + HALF_DAY) == afternoon
    else -> false
  }

  private const val HALF_DAY = 12 * 3_600_000L
  private val hours = Regex("(?<![a-z0-9])a las? (${ClockTime.EMBEDDED})")
  /** «A las 10, no, mejor a las 11», «el martes, perdón, el miércoles». */
  private val corrects = Regex("(?:^|[ ,.])(?:mejor|perdon|digo|quise decir|en realidad|no,)(?![a-z0-9])")
}
