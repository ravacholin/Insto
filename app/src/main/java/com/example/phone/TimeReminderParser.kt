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
) : ReminderDraft {
  /** «Te aviso «sacar la basura» mañana, mié 23/12, a las 20:00.» */
  override fun confirmation(now: Long, zone: java.util.TimeZone): String {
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
  data class Unclear(val message: String) : TimeReminderRequest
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
  data class Moment(val date: String? = null, val repetition: String? = null, val time: String? = null, val period: String? = null) {
    val hasDay get() = date != null || repetition != null
    val isEmpty get() = !hasDay && time == null && period == null

    /** [other]'s words over these; null when both say the same thing. */
    fun plus(other: Moment): Moment? {
      if (hasDay && other.hasDay || time != null && other.time != null || period != null && other.period != null) return null
      return Moment(date ?: other.date, repetition ?: other.repetition, time ?: other.time, period ?: other.period)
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
    val range = start until end
    val folded = source.substring(range).trim(' ', ',')
    val asksForNews = verb.groupValues[1] == "avisame"
    // «Avisame a las 8 cómo salió Boca» asks for information: only «que…» or «de…» name what to be told.
    if (asksForNews && (link == null || said.isEmpty)) return null
    if (isQuestion(folded, link?.let { request.capture(it.range) }.orEmpty())) return null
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
    val said = whole(source.replace(replyLead, "")) ?: ClockTime.reply(source).let { clock ->
      when {
        ClockTime.isPeriod(clock) -> Moment(period = clock)
        ClockTime.shape(clock) && ClockTime.shown(clock) != null -> Moment(time = clock)
        else -> return null
      }
    }
    val before = question.moment
    val day = if (said.hasDay) said else before
    // A period completes the hour already said; a new hour keeps the period («mañana a la noche» … «a las 9»).
    return resolve(question.text, Moment(day.date, day.repetition, said.time ?: before.time, said.period ?: before.period))
  }

  private fun resolve(text: String, moment: Moment): TimeReminderRequest {
    val current = now()
    fun ask(prompt: String, kept: Moment) = TimeReminderRequest.Ask(TimeReminderQuestion(text, kept, prompt))
    val day = moment.date?.let { dates.date(it, current) ?: return TimeReminderRequest.Unclear(
      dates.mismatch(it, current)?.let { question -> "$question No guardé nada." } ?: "Esa fecha no existe. No guardé nada.") }
    val spoken = moment.time ?: return ask(if (moment.hasDay || moment.period != null) ASK_HOUR else ASK_WHEN, moment)
    val time = when (val read = ClockTime.parse(spoken).let {
      if (it == ClockTime.Ambiguous && moment.period != null) ClockTime.parse(ClockTime.replacePeriod(spoken, moment.period)) else it
    }) {
      is ClockTime.Exact -> read
      ClockTime.Ambiguous -> return ask(CalendarRequestParser.PERIOD_PROMPT, moment)
      ClockTime.Invalid -> return ask("Esa hora no es válida. $ASK_HOUR", moment.copy(time = null, period = null))
    }
    val zone = current.timeZone.toZoneId()
    if (moment.repetition != null) {
      val days = WeekdayRepetition.days(moment.repetition) ?: return TimeReminderRequest.Unclear(UNSUPPORTED)
      val first = TimeReminder("", text, LocalDate.MIN, time, days).nextDate(current.timeInMillis, zone)
      return TimeReminderRequest.Create(TimeReminderDraft(text, first, time, days))
    }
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
    time.matchAt(text, at)?.let { return Moment(time = it.groupValues[1].ifEmpty { it.groupValues[2] }) to it.range.last + 1 }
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
    const val NO_TEXT = "¿Qué querés que te recuerde? Decilo completo, por ejemplo «recordame a las 8 de la noche sacar la basura»."
    const val ONE_MOMENT = "Decime un solo día y una sola hora por recordatorio. No guardé nada."
    const val UNSUPPORTED = "No entendí cuándo avisarte y no guardé nada. Probá con «mañana a las 20:00», «el 15 de enero a las 10 de la mañana», " +
      "«todos los días a las 9 de la mañana» o «de lunes a viernes a las 9 de la mañana»."
    private const val NO_SUCH_HOUR = "Esa hora no existe o se repite por un cambio de horario. Indicá otra hora."
    private const val BOUNDARY = "(?![a-z0-9/])"

    private val verbs = Regex("(?<![a-z0-9])(recordame|acordame|avisame|hace(?:me)? (?:acordar|recordar)(?:me)?)(?![a-z0-9])")
    private val leadFiller = Regex("(?:^|(?<= |,))(?:por favor|che|bueno)(?= |,|$)")
    private val separator = Regex("[ ,]*")
    private val connector = Regex("[ ,]*(?:de que|que|de)(?= )")
    private val time = Regex("(?:a las? (${ClockTime.EMBEDDED})|(?:al|a|a la) (?=mediodia|medianoche)(${ClockTime.EMBEDDED}))(?: hs?$BOUNDARY)?(?: en punto$BOUNDARY)?")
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
