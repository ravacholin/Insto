package com.example.phone

import java.time.LocalDate
import java.util.Calendar

/** What the panel shows before «Guardar», whichever the kind of reminder. */
internal interface ReminderDraft {
  val text: String
  fun confirmation(now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String
}

/** A reminder at a time, before it is saved: [date] is its day or, with [days], the first one. */
internal data class TimeReminderDraft(
  override val text: String,
  val date: LocalDate,
  val time: ClockTime.Exact,
  /** The days it repeats on, as the Reloj numbers them (1 is Sunday); empty for a single time. */
  val days: Set<Int> = emptySet(),
  /** 1.114.0: the day of every month it repeats on; 31 is the last one. */
  val monthDay: Int? = null,
  /**
   * Its hours when there are several. Of one that repeats, all of them as they were said. Otherwise each is a single
   * notice: [time] on [date] and the others later that day or, already past by then, the next one.
   */
  val times: List<ClockTime.Exact> = emptyList(),
) : ReminderDraft {
  private val repeats get() = days.isNotEmpty() || monthDay != null

  /** What is saved with one «Guardar»: one reminder or, for single notices, one for each. */
  fun reminders(id: () -> String): List<TimeReminder> =
    if (repeats) listOf(TimeReminder(id(), text, date, time, days, monthDay = monthDay, times = times))
    else singles().map { (day, hour) -> TimeReminder(id(), text, day, hour) }

  private fun singles(): List<Pair<LocalDate, ClockTime.Exact>> = listOf(date to time) + (times - time).map { hour ->
    (if (hour.canonical() > time.canonical()) date else date.plusDays(1)) to hour }

  fun order() = ReminderOrder.At(text, date.toString().takeIf { !repeats }, time.hour, time.minute, days.toList(), monthDay, times.map { it.canonical() })

  /** «Te aviso «sacar la basura» mañana, mié 23/12, a las 20:00.» */
  override fun confirmation(now: Long, zone: java.util.TimeZone): String {
    if (monthDay != null || times.isNotEmpty()) return if (repeats)
      "Te aviso «$text» ${TimeReminderText.rule(days, monthDay, times.ifEmpty { listOf(time) })}. El primero es ${TimeReminderText.moment(date, time, now, zone)}."
      else "Te aviso «$text» " + singles().map { (on, hour) -> TimeReminderText.moment(on, hour, now, zone) }.let { it.dropLast(1).joinToString(", ") + " y " + it.last() } + "."
    val day = TimeReminderText.day(date, now, zone)
    if (days.isEmpty()) return "Te aviso «$text» $day a las ${time.canonical()}."
    return "Te aviso «$text» ${TimeReminderText.repetition(days)} a las ${time.canonical()}. El primero es ${day.trimEnd(',')}."
  }
}

/** What is still missing of a reminder. The rest stays as it was said, so the answer completes it. */
internal data class TimeReminderQuestion(val text: String, val moment: TimeReminderParser.Moment, val prompt: String)

internal sealed interface TimeReminderRequest {
  /** A reminder to confirm before saving. */
  data class Create(val draft: TimeReminderDraft) : TimeReminderRequest
  /** 1.106.0: one on an event, whole, to confirm: the answer to which event it is. */
  data class Offer(val draft: ReminderDraft) : TimeReminderRequest
  /** Only the missing part is asked. */
  data class Ask(val question: TimeReminderQuestion) : TimeReminderRequest
  /** It is a reminder with a moment Insto cannot keep. Nothing is saved nor sent to a model. */
  data class Unclear(
    val message: String,
    /** 1.114.0: it names what Insto does not keep, read whole on the phone: no model could keep it either. */
    val final: Boolean = false,
  ) : TimeReminderRequest
  data class Refused(val message: String, val reason: RejectionReason) : TimeReminderRequest
  /** The answer was not a time but something another local reading completes («en 10 minutos», «cuando llegue a casa»). */
  data class Reroute(val text: String) : TimeReminderRequest
}

/**
 * 1.94.0: «recordame a las 8 de la noche sacar la basura», «haceme acordar mañana a las 9 de la mañana de llamar a Juan»,
 * «recordame todos los días a las 9 de la mañana tomar agua». Hours are read by [ClockTime], dates by
 * [CalendarSelectionParser] and repetitions by [WeekdayRepetition]; here is only where they stand in the sentence: next
 * to the verb or at the end. Anything in the middle belongs to the text. The text is only shown, never run as an order.
 * Pure: no model and no network.
 */
internal class TimeReminderParser(private val now: () -> Calendar = { Calendar.getInstance() }) {
  /** The words that say when, as they were said (folded); null for what was not said. */
  data class Moment(
    val date: String? = null, val repetition: String? = null, val time: String? = null, val period: String? = null,
    /** 1.114.0: the hours after [time] («a las 9 y a las 21»). */
    val more: List<String> = emptyList(),
    /** By month; [monthDay] is null until it is said. */
    val monthly: Boolean = false, val monthDay: Int? = null,
    /** «Cada [every] horas», from [time] to [until]. */
    val every: Int? = null, val until: String? = null,
  ) {
    private val names get() = listOfNotNull(date, repetition).size + if (monthly) 1 else 0
    val hasDay get() = names > 0 || every != null
    val isEmpty get() = !hasDay && time == null && period == null

    /** [other]'s words over these; null when both say the same thing. */
    fun plus(other: Moment): Moment? {
      if (names > 0 && other.names > 0 || time != null && other.time != null || period != null && other.period != null) return null
      // An interval says its own hours, and it is of every day or of some of the week.
      if (every != null && (other.every != null || other.time != null || other.date != null || other.monthly) ||
        other.every != null && (time != null || date != null || monthly)) return null
      return Moment(date ?: other.date, repetition ?: other.repetition, time ?: other.time, period ?: other.period,
        more + other.more, monthly || other.monthly, monthDay ?: other.monthDay, every ?: other.every, until ?: other.until)
    }
  }

  private class Scan(val moment: Moment, val end: Int)

  private val dates = CalendarSelectionParser(now)
  private val date = Regex("(?:este )?(${dates.datePattern})$BOUNDARY")

  fun parse(text: String): TimeReminderRequest? {
    val request = FoldedRequest.of(text)
    // «Recordame en 10 minutos…» is a timer, as always.
    if (TimedNoticeParser.parse(request) != null) return null
    val source = request.text.trimEnd('.', '!', '?', ' ')
    val verb = verbs.find(source) ?: return null
    var said = Moment()
    val before = source.substring(0, verb.range.first).replace(leadFiller, " ").trim(' ', ',')
    if (before.isNotEmpty()) said = whole(before) ?: return null
    // «Recordame que mañana a las 9…» and «recordame mañana a las 9 que…» say the same.
    var start = verb.range.last + 1
    val firstConnector = connector.matchAt(source, start)
    val front = scan(source, start, afterVerb = true) ?: firstConnector?.let { scan(source, it.range.last + 1, afterVerb = true) }
    var link = firstConnector
    if (front != null) {
      said = said.plus(front.moment) ?: return TimeReminderRequest.Unclear(ONE_MOMENT)
      start = front.end
      connector.matchAt(source, start)?.let { link = it; start = it.range.last + 1 }
    } else if (firstConnector != null) start = firstConnector.range.last + 1
    var end = source.length
    trailing(source, start)?.let { (from, moment) ->
      val fits = said.plus(moment)
      // «A las 8 de la noche ver el partido a las 21:00»: the first one is the reminder's, the other is its text.
      if (fits != null) { said = fits; end = from }
      else if (said.time == null && moment.time != null) return TimeReminderRequest.Unclear(ONE_MOMENT)
    }
    // «Cada 2 horas tomar agua de 9 a 21», «a las 9 tomar la pastilla y a las 21».
    if (said.every != null && said.time == null) ReminderRhythm.spanAtEnd(source.substring(start, end).trimEnd(' ', ','))?.let { (at, from, until) ->
      if (at > 0) { said = said.copy(time = from, until = until); end = start + at }
    } else if (said.every == null && said.time != null) laterHour.find(source.substring(start, end))?.let {
      said = said.copy(more = said.more + it.groupValues[1]); end = start + it.range.first
    }
    val range = start until end
    val folded = source.substring(range).trim(' ', ',')
    val asksForNews = verb.groupValues[1] == "avisame"
    // «Avisame a las 8 cómo salió Boca» asks for information: only «que…» or «de…» name what to be told.
    if (asksForNews && (link == null || said.isEmpty)) return null
    if (isQuestion(folded, link?.let { request.capture(it.range) }.orEmpty())) return null
    unkept(request, source, verb.range.last + 1)?.let { return it }
    if (folded.isEmpty()) return if (said.isEmpty) null else TimeReminderRequest.Unclear(NO_TEXT)
    if (said.time == null && duration.containsMatchIn(folded)) return null
    if (unsupported.containsMatchIn(folded) || front != null && stray.containsMatchIn(folded)) return TimeReminderRequest.Unclear(UNSUPPORTED)
    if (said.isEmpty) {
      // «Recordame la dirección de Juan» may ask for something Insto does not know; an action to do is a reminder.
      if (link == null && !action.containsMatchIn(folded) || RequestSafetyPolicy.hasCondition(folded)) return null
    }
    val body = UserReminderParser.clean(request.capture(range)).take(UserReminderParser.MAX_TEXT).trim()
    if (body.isBlank()) return TimeReminderRequest.Unclear(NO_TEXT)
    if (RequestSafetyPolicy.refusal(body)?.reason == RejectionReason.UNSAFE_OR_HYPOTHETICAL)
      return TimeReminderRequest.Refused(UserReminderParser.HYPOTHETICAL, RejectionReason.UNSAFE_OR_HYPOTHETICAL)
    return resolve(body, said)
  }

  /** The answer to [question]; null when it answers something else, which is then a new request. */
  fun reply(question: TimeReminderQuestion, text: String): TimeReminderRequest? {
    val source = FoldedRequest.of(text).text.trimEnd('.', '!', '?', ' ')
    if (stateOrDelay.containsMatchIn(source)) return TimeReminderRequest.Reroute(
      if (source.startsWith("en ") || source.startsWith("dentro ")) "recordame $source ${question.text}" else "recordame ${question.text} $source")
    unkept(FoldedRequest.of(text), source, 0)?.let { return it }
    val before = question.moment
    if (before.monthly && before.monthDay == null) ReminderRhythm.dayReply(source.replace(replyLead, ""))?.let { (day, rest) ->
      val hour = if (rest.isEmpty()) Moment() else whole(rest) ?: return null
      if (!hour.hasDay) return resolve(question.text, before.copy(monthDay = day, time = hour.time ?: before.time,
        more = if (hour.time != null) hour.more else before.more, period = hour.period ?: before.period))
    }
    val said = whole(source.replace(replyLead, "")) ?: ClockTime.reply(source).let { clock ->
      when {
        ClockTime.isPeriod(clock) -> Moment(period = clock)
        ClockTime.shape(clock) && ClockTime.shown(clock) != null -> Moment(time = clock)
        else -> return null
      }
    }
    val day = if (said.hasDay) said else before
    val hour = if (said.time != null) said else before
    // A period completes the hour already said; a new hour keeps the period («mañana a la noche» … «a las 9»).
    return resolve(question.text, Moment(day.date, day.repetition, hour.time, said.period ?: before.period, hour.more, day.monthly, day.monthDay,
      day.every, if (day.every == null) null else said.until ?: before.until))
  }

  private fun resolve(text: String, moment: Moment): TimeReminderRequest {
    val current = now()
    fun ask(prompt: String, kept: Moment) = TimeReminderRequest.Ask(TimeReminderQuestion(text, kept, prompt))
    if (moment.every != null) return every(text, moment, moment.every, current)
    if (moment.monthly && moment.monthDay == null) return ask(ASK_MONTH_DAY, moment)
    val day = moment.date?.let { dates.date(it, current) ?: return TimeReminderRequest.Unclear(
      dates.mismatch(it, current)?.let { question -> "$question No guardé nada." } ?: "Esa fecha no existe. No guardé nada.") }
    if (moment.time == null) return ask(if (moment.hasDay || moment.period != null) ASK_HOUR else ASK_WHEN, moment)
    val read = ReminderRhythm.clocks(listOf(moment.time) + moment.more, moment.period)
    if (ClockTime.Invalid in read) return ask("Esa hora no es válida. $ASK_HOUR", moment.copy(time = null, more = emptyList(), period = null))
    if (ClockTime.Ambiguous in read) return ask(CalendarRequestParser.PERIOD_PROMPT, moment)
    val hours = read.filterIsInstance<ClockTime.Exact>().distinct()
    val time = hours.first()
    val zone = current.timeZone.toZoneId()
    if (moment.repetition != null || moment.monthDay != null) {
      val days = if (moment.repetition == null) emptySet() else WeekdayRepetition.days(moment.repetition) ?: return TimeReminderRequest.Unclear(UNSUPPORTED)
      return TimeReminderRequest.Create(ReminderRhythm.repeating(text, hours, days, moment.monthDay, current.timeInMillis, zone))
    }
    if (hours.size > 1) return singles(text, hours, moment.date, day, current)
    val target = day ?: current.clone() as Calendar
    val instant = time.onDate(target) ?: return TimeReminderRequest.Unclear(NO_SUCH_HOUR)
    if (instant <= current.timeInMillis) {
      when {
        // Nobody said the day: the next time the clock shows that hour.
        moment.date == null -> target.add(Calendar.DATE, 1)
        // «Hoy a las 12 de la noche» is the midnight to come.
        moment.date == "hoy" && time.hour == 0 -> target.add(Calendar.DATE, 1)
        dates.isTodayByName(moment.date, current) -> target.add(Calendar.DATE, 7)
        else -> return TimeReminderRequest.Unclear("Ese horario ya pasó. No guardé nada; decime una fecha y una hora futuras.")
      }
      time.onDate(target) ?: return TimeReminderRequest.Unclear(NO_SUCH_HOUR)
    }
    return TimeReminderRequest.Create(TimeReminderDraft(text, LocalDate.parse(CalendarSelection.iso(target)), time))
  }

  /** Several hours without a repetition: one notice for each, at its next time or on the day that was said. */
  private fun singles(text: String, hours: List<ClockTime.Exact>, date: String?, day: Calendar?, now: Calendar): TimeReminderRequest {
    fun on(hour: ClockTime.Exact, plus: Int) = ((day ?: now).clone() as Calendar).apply { add(Calendar.DATE, plus) }.let { target ->
      hour.onDate(target)?.let { LocalDate.parse(CalendarSelection.iso(target)) to it } }
    val plain = hours.map { on(it, 0) ?: return TimeReminderRequest.Unclear(NO_SUCH_HOUR) }
    // «El martes», said on a Tuesday when one of its hours already passed, is the next one for all of them.
    val week = if (date != null && plain.any { it.second <= now.timeInMillis } && dates.isTodayByName(date, now)) 7 else 0
    val all = hours.zip(plain).map { (hour, today) ->
      val moved = when {
        week > 0 -> on(hour, week)
        today.second > now.timeInMillis -> today
        date == null || date == "hoy" && hour.hour == 0 -> on(hour, 1)
        else -> return TimeReminderRequest.Unclear("Ese horario ya pasó. No guardé nada; decime una fecha y una hora futuras.")
      } ?: return TimeReminderRequest.Unclear(NO_SUCH_HOUR)
      Triple(moved.first, hour, moved.second)
    }.sortedBy { it.third }
    return TimeReminderRequest.Create(TimeReminderDraft(text, all.first().first, all.first().second, times = all.map { it.second }))
  }

  /** «Cada 8 horas»: the fixed hours it means, from the one said or from now. */
  private fun every(text: String, moment: Moment, hours: Int, now: Calendar): TimeReminderRequest {
    if (hours !in ReminderRhythm.INTERVALS) return TimeReminderRequest.Unclear("No puedo repetirlo cada $hours horas. ${ReminderRhythm.EVERY_ALLOWED} No guardé nada.", final = true)
    val days = moment.repetition?.let { WeekdayRepetition.days(it) ?: return TimeReminderRequest.Unclear(UNSUPPORTED) }
    fun askPeriod() = TimeReminderRequest.Ask(TimeReminderQuestion(text, moment, CalendarRequestParser.PERIOD_PROMPT))
    if (moment.until == null) {
      if (days != null && days.size < 7) return TimeReminderRequest.Unclear(EVERY_SOME_DAYS, final = true)
      val start = moment.time?.let { said ->
        when (val read = ReminderRhythm.clocks(listOf(said), moment.period).single()) {
          is ClockTime.Exact -> read
          ClockTime.Ambiguous -> return askPeriod()
          ClockTime.Invalid -> return TimeReminderRequest.Unclear(EVERY_START)
        }
      }
      val from = start ?: (now.clone() as Calendar).apply { add(Calendar.HOUR_OF_DAY, hours) }.let { ClockTime.Exact(it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
      return TimeReminderRequest.Create(ReminderRhythm.everyDay(text, ReminderRhythm.around(from, hours), days, now, from))
    }
    if (moment.time.isNullOrEmpty() || moment.until.isEmpty()) return TimeReminderRequest.Unclear(EVERY_START)
    val (first, last) = if (moment.period == null) moment.time to moment.until else ClockRange.withPeriod(moment.time, moment.until, moment.period)
    val (from, until) = when (val span = ClockRange.resolve(first, last)) {
      is ClockRange.Resolved.Times -> span.begin to span.end
      ClockRange.Resolved.Ambiguous -> return askPeriod()
      ClockRange.Resolved.Incomplete -> return TimeReminderRequest.Unclear(EVERY_START)
      // «De 22:00 a 6:00» goes past midnight, only when both hours leave no doubt.
      ClockRange.Resolved.Backwards -> {
        val begin = ClockTime.parse(first) as? ClockTime.Exact ?: return TimeReminderRequest.Unclear(EVERY_START)
        val end = ClockTime.parse(last) as? ClockTime.Exact ?: return TimeReminderRequest.Unclear(EVERY_START)
        if (days != null && days.size < 7) return TimeReminderRequest.Unclear(EVERY_SOME_DAYS, final = true)
        begin to end
      }
    }
    val all = ReminderRhythm.between(from, until, hours)
    if (all.size < 2) return TimeReminderRequest.Unclear("Entre esas horas entra un solo aviso. $EVERY_START", final = true)
    return TimeReminderRequest.Create(ReminderRhythm.everyDay(text, all, days, now, null))
  }

  /**
   * What the request says of when that Insto does not keep («durante 7 días», «cada dos semanas»), by its name. It is
   * [TimeReminderRequest.Unclear.final] when it stands next to the moment or at the end; in the middle it may be the text's.
   */
  private fun unkept(request: FoldedRequest, source: String, from: Int): TimeReminderRequest.Unclear? {
    val found = ReminderRhythm.unkept(source) ?: return null
    val before = source.substring(minOf(from, found.range.first), found.range.first).trim(' ', ',').removePrefix("que ").removePrefix("de ")
    val after = source.substring(found.range.last + 1).trim(' ', ',')
    val edge = after.isEmpty() || before.isEmpty() || found.range.first < from || whole(before) != null || whole(after) != null
    return TimeReminderRequest.Unclear(found.message(request.capture(found.range)), final = edge)
  }

  /** [text] when it says nothing but a moment. */
  private fun whole(text: String): Moment? = scan(text, 0, afterVerb = true)?.takeIf { it.end == text.length }?.moment

  /** The words of a moment one after the other from [start]; null when there are none or one is said twice. */
  private fun scan(text: String, start: Int, afterVerb: Boolean): Scan? {
    var moment = Moment()
    var end = start
    while (true) {
      var at = separator.matchAt(text, end)!!.range.last + 1
      if (afterVerb && text.startsWith("para ", at) && date.matchAt(text, at + 5) != null) at += 5
      val (next, stop) = word(text, at) ?: break
      moment = moment.plus(next) ?: break
      end = stop
    }
    return Scan(moment, end).takeIf { !moment.isEmpty }
  }

  private fun word(text: String, at: Int): Pair<Moment, Int>? {
    ReminderRhythm.every(text, at)?.let { return Moment(every = it.hours, time = it.from, until = it.until) to it.range.last + 1 }
    ReminderRhythm.monthly(text, at)?.let { return Moment(monthly = true, monthDay = it.day) to it.range.last + 1 }
    time.matchAt(text, at)?.let { first ->
      val more = generateSequence(anotherTime.matchAt(text, first.range.last + 1)) { anotherTime.matchAt(text, it.range.last + 1) }.toList()
      fun hour(match: MatchResult) = match.groupValues.drop(1).first(String::isNotEmpty)
      return Moment(time = hour(first), more = more.map(::hour)) to (more.lastOrNull() ?: first).range.last + 1
    }
    tonight.matchAt(text, at)?.let { return Moment(date = "hoy", period = "de la ${it.groupValues[1]}") to it.range.last + 1 }
    partOfDay.matchAt(text, at)?.let { return Moment(period = "de la ${it.groupValues[1]}") to it.range.last + 1 }
    repetition.matchAt(text, at)?.let { return Moment(repetition = it.value) to it.range.last + 1 }
    date.matchAt(text, at)?.let { return Moment(date = it.groupValues[1]) to it.range.last + 1 }
    return null
  }

  /** The moment that ends the sentence and where it begins: the longest one that is not part of another phrase. */
  private fun trailing(text: String, start: Int): Pair<Int, Moment>? {
    for (at in start until text.length) {
      if (at > start && text[at - 1] !in " ,") continue
      val scan = scan(text, at, afterVerb = false) ?: continue
      if (scan.end != text.length) continue
      // «Preparar la clase del lunes», «reservar para mañana a las 21:00»: the text's own date.
      return if (belongsToText.containsMatchIn(text.substring(start, at))) null else at to scan.moment
    }
    return null
  }

  private fun isQuestion(text: String, connector: String): Boolean =
    connector.contains('é', ignoreCase = true) || question.containsMatchIn(text) ||
      connector.isNotEmpty() && unaccentedQuestion.containsMatchIn(text)

  companion object {
    const val ASK_WHEN = "¿Cuándo te lo recuerdo? Decime el día y la hora, por ejemplo «mañana a las 9 de la mañana»."
    const val ASK_HOUR = "¿A qué hora te lo recuerdo? Por ejemplo «a las 9 de la mañana» o «a las 20:00»."
    const val ASK_MONTH_DAY = "¿Qué día del mes? Por ejemplo «el 5» o «el último día»."
    private const val EVERY_START = "Decime desde qué hora, por ejemplo «cada 8 horas desde las 8 de la mañana» o «cada 2 horas de 9:00 a 21:00». No guardé nada."
    private const val EVERY_SOME_DAYS = "Para repetirlo cada tantas horas solo algunos días, decime de qué hora a qué hora, por ejemplo «de lunes a viernes cada 2 horas de 9:00 a 18:00». No guardé nada."
    const val NO_TEXT = "¿Qué querés que te recuerde? Decilo completo, por ejemplo «recordame a las 8 de la noche sacar la basura»."
    const val ONE_MOMENT = "Decime un solo día y una sola hora por recordatorio. No guardé nada."
    const val UNSUPPORTED = "No entendí cuándo avisarte y no guardé nada. Probá con «mañana a las 20:00», «el 15 de enero a las 10 de la mañana», " +
      "«todos los días a las 9:00 y a las 21:00», «de lunes a viernes a las 9 de la mañana», «el 5 de cada mes a las 10:00» o «cada 8 horas desde las 8 de la mañana»."
    private const val NO_SUCH_HOUR = "Esa hora no existe o se repite por un cambio de horario. Indicá otra hora."
    private const val BOUNDARY = "(?![a-z0-9/])"

    private val verbs = Regex("(?<![a-z0-9])(recordame|acordame|avisame|hace(?:me)? (?:acordar|recordar)(?:me)?)(?![a-z0-9])")
    private val leadFiller = Regex("(?:^|(?<= |,))(?:por favor|che|bueno)(?= |,|$)")
    private val separator = Regex("[ ,]*")
    private val connector = Regex("[ ,]*(?:de que|que|de)(?= )")
    private val time = Regex("(?:a las? (${ClockTime.EMBEDDED})|(?:al|a|a la) (?=mediodia|medianoche)(${ClockTime.EMBEDDED}))(?: hs?$BOUNDARY)?(?: en punto$BOUNDARY)?")
    /** The next hour of a list; without its «a las» only when it can be nothing else («a las 9:00 y 21:00»). */
    private val anotherTime = Regex("(?:, ?y| y|,) (?:(?:a )?las? (${ClockTime.EMBEDDED})|(?:al |a (?:la )?)(?=mediodia|medianoche)(${ClockTime.EMBEDDED})|" +
      "(?=[0-9]{1,2}(?::[0-9]{2}| de la (?:manana|tarde|noche|madrugada)| ?[ap]\\.? ?m\\b))(${ClockTime.EMBEDDED}))(?: hs?$BOUNDARY)?")
    private val laterHour = Regex(",? y (?:de nuevo |otra vez |despues )?a las? (${ClockTime.EMBEDDED})(?: hs?)?[ ,]*$")
    private val tonight = Regex("esta (manana|tarde|noche)$BOUNDARY")
    private val partOfDay = Regex("(?:a|por|de|en) la (manana|tarde|noche|madrugada)$BOUNDARY")
    private val repetition = Regex(WeekdayRepetition.PATTERN)
    private val belongsToText = Regex("(?:^|[ ,])(?:para|del?|desde|hasta|antes|despues|sobre|al|los|las|un|una|cada|y|o|u|entre|menos|excepto|salvo|como|que)[ ,]*$")

    private val question = Regex("^(?:si|cuando|como|cuant[oa]s?|cual(?:es)?|quien(?:es)?|donde|(?:a|en|de|con|por|para|hasta|desde) (?:que|quien|donde|cuando|cual))(?![a-z0-9])")
    private val unaccentedQuestion = Regex("^(?:paso|tal|onda|hora|dia)(?![a-z0-9])|^(?:tengo|hay|habia)$")
    private val duration = Regex("(?:^| )(?:en|dentro de) ${CommandDuration.PATTERN}(?:$|(?= ))")
    /** A repetition or a day Insto does not keep, left over in the text: never saved as a single reminder. */
    private val unsupported = Regex("(?:^| )(?:cada|todos los|todas las) (?:[a-z0-9]+ )?(?:dias?|semanas?|mes(?:es)?|anos?|horas?|minutos?|mananas?|tardes?|noches?|" +
      "${WeekdayRepetition.WEEKDAY})(?![a-z0-9])|^(?:el (?:dia )?[0-9]|a las? [0-9]|a partir de|a fin de|el (?:primer|ultimo|proximo) |la (?:semana|proxima) |este (?:mes|fin) )")
    /** Right after the moment: what changes it instead of naming what to do. */
    private val stray = Regex("^(?:[0-9]|(?:y|o|u|hasta|desde|durante|menos|mas|excepto|salvo|a las?)(?![a-z0-9]))")
    private val action = Regex("^(?:no )?[a-z]*(?:ar|er|ir)(?:me|te|se|nos)?(?:l[eoa]s?)?(?![a-z0-9])")

    private val stateOrDelay = Regex("^(?:(?:cuando|cada vez que|la proxima vez que) |(?:en|dentro de) ${CommandDuration.PATTERN}$)")
    private val replyLead = Regex("^(?:(?:mejor|bueno|que sea|recordamelo|avisame|dale),? )+")
  }
}

/** The words for a reminder's day and repetition. */
internal object TimeReminderText {
  private val names = listOf("domingos", "lunes", "martes", "miércoles", "jueves", "viernes", "sábados")

  /** «hoy, mar 22/12», «mañana, mié 23/12», «el vie 15/1/2027». */
  fun day(date: LocalDate, now: Long, zone: java.util.TimeZone): String {
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone.toZoneId()).toLocalDate()
    val short = UserReminderParser.day(date.atTime(12, 0).atZone(zone.toZoneId()).toInstant().toEpochMilli(), zone) +
      if (date.year != today.year) "/${date.year}" else ""
    return when (date) {
      today -> "hoy, $short,"
      today.plusDays(1) -> "mañana, $short,"
      else -> "el $short"
    }
  }

  /** 1.114.0: «8:00», «8:00 y 20:00» after «a las». */
  fun hours(hours: List<ClockTime.Exact>): String = "a las " + hours.map(::hour).let { if (it.size == 1) it.single() else it.dropLast(1).joinToString(", ") + " y " + it.last() }

  private fun hour(time: ClockTime.Exact) = "%d:%02d".format(java.util.Locale.ROOT, time.hour, time.minute)

  /** «El primero es hoy a las 16:00», «el mar 5/1 a las 10:00». */
  fun moment(date: LocalDate, time: ClockTime.Exact, now: Long, zone: java.util.TimeZone): String =
    day(date, now, zone).let { if (it.endsWith(',')) it.substringBefore(',') else it } + " a las " + hour(time)

  /** «todos los días a las 8:00, 16:00 y 0:00», «el 5 de cada mes a las 10:00», «todos los días cada 2 horas de 9:00 a 21:00». */
  fun rule(days: Set<Int>, monthDay: Int?, hours: List<ClockTime.Exact>): String {
    val on = when (monthDay) {
      null -> repetition(days)
      31 -> "el último día de cada mes"
      29, 30 -> "el $monthDay de cada mes (o el último día, si el mes no lo tiene)"
      else -> "el $monthDay de cada mes"
    }
    // Many hours at the same distance are said by that distance.
    val steps = hours.zipWithNext { a, b -> Math.floorMod((b.hour - a.hour) * 60 + b.minute - a.minute, 1440) }.distinct()
    val step = steps.singleOrNull()?.takeIf { hours.size > 6 && it % 60 == 0 }?.div(60) ?: return "$on ${hours(hours)}"
    return "$on " + (if (step == 1) "cada hora" else "cada $step horas") +
      if (hours.size * step == 24) ", desde las ${hour(hours.first())}" else " de ${hour(hours.first())} a ${hour(hours.last())}"
  }

  fun repetition(days: Set<Int>): String = when (days) {
    (1..7).toSet() -> "todos los días"
    (2..6).toSet() -> "de lunes a viernes"
    setOf(1, 7) -> "los fines de semana"
    // Monday first, as a week is said.
    else -> days.sortedBy { (it + 5) % 7 }.map { names[it - 1] }.let { all ->
      "los " + if (all.size == 1) all.single() else all.dropLast(1).joinToString(", ") + " y " + all.last()
    }
  }
}
