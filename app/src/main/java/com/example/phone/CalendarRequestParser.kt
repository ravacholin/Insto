package com.example.phone

import java.util.Calendar

internal class CalendarRequestParser(private val now: () -> Calendar) {
  /**
   * What an order for an event says, still as text. [end]: the end of a range («de 15 a 17»), null without one; an
   * empty [begin] or [end] is the half of the range that was not said, always asked and never filled in.
   */
  data class Reading(val title: String, val date: String, val begin: String, val end: String?, val durationSeconds: Int, val description: String?)

  /** «Título, fecha a las hora [durante…]», in that order and nothing else. */
  private class InOrder(val title: String, val date: String, val time: String, val durationSeconds: Int?, val description: String?)

  /**
   * 1.114.0: an event said by its days: a range, «todo el día», or a day without its hour. [first] is null when no day was
   * said and [problem] is what to ask when the days cannot be used. [clock]: the hour said together with whole days.
   */
  data class DaysReading(val title: String, val first: java.time.LocalDate?, val last: java.time.LocalDate?, val whole: Boolean,
    val clock: Clock?, val durationSeconds: Int, val description: String?, val problem: String?) {
    val listed: Boolean get() = EventDays.listed(title)
    /** Whole days, with nothing left to ask. */
    val complete: Boolean get() = problem == null && first != null && clock == null && (whole || last != null || listed)
  }

  /** An hour as said, with the end of its range («de 9 a 17») if any. */
  data class Clock(val begin: String, val end: String?)

  private sealed interface Hours {
    data object None : Hours
    /** More hours than an event has, or halves that do not match. */
    data object Unclear : Hours
    data class At(val clock: Clock) : Hours
  }

  private val eventDays = EventDays(now)

  private fun dates(text: String) = Regex("(?<![a-z0-9]|\\bla |\\blos |\\bcada )(?:(?:para|del?) )?(${CalendarSelectionParser(now).datePattern})(?![a-z0-9/])").findAll(text)

  /** Quoted text and the description are never part of when it is. */
  private fun syntax(text: String): String = quoted.replace(descriptionClause.replace(text, "")) { "$QUOTED".repeat(it.value.length) }

  /**
   * The days the event repeats on, said instead of a date (1.97.0). In «reunión de los lunes mañana a las 18» they name
   * the event, which has its own date.
   */
  fun repetition(text: String): MatchResult? {
    val syntax = syntax(text)
    return EventRepetition.find(syntax)?.takeUnless {
      syntax.substring(0, it.range.first).endsWith(" de ") && dates(syntax.replaceRange(it.range, "$HIDDEN")).any()
    }
  }

  /** Why this event cannot be prepared: it repeats in a way Insto does not keep. A single event never takes its place. */
  fun unsupportedRepetition(request: FoldedRequest): String? =
    if (orderHead.containsMatchIn(request.text)) refusedRepetition(request.text) else null

  /** What to say of a repetition that prepares nothing: one Insto does not keep, or one said together with a single date. */
  fun refusedRepetition(text: String): String? = when {
    unsupported(text) -> EventRepetition.UNSUPPORTED
    repetition(text)?.let { dates(syntax(text).replaceRange(it.range, "$HIDDEN")).any() } == true -> EventRepetition.WITH_DATE
    else -> null
  }

  /** Outside quotes and the description, whether [text] repeats in a way Insto does not keep. */
  fun unsupported(text: String): Boolean = EventRepetition.unsupported(syntax(text))

  /**
   * The event of [request] when its days are what says when it is; null when it has its hour as always, when it repeats or
   * when a word would be left without a meaning. Read before anything else: «rodaje del 10 al 14 de enero a las 9» is not
   * «rodaje del 10 al», one hour on the 14th.
   */
  fun days(request: FoldedRequest): DaysReading? {
    val own = orderHead.find(request.text)
    val head = own ?: anyHead.find(request.text) ?: return null
    if (repetition(request.text) != null || unsupported(request.text)) return null
    val scan = Scan(request, head.range)
    val range = eventDays.range(scan.text())?.also { scan.hide(it.range) }
    val whole = EventDays.wholeDay(scan.text())?.also { scan.hide(it.range) } != null
    val clock = when (val said = scan.clock()) { Hours.Unclear -> return null; is Hours.At -> said.clock; Hours.None -> null }
    if (range == null && !whole && clock != null) return null
    val seconds = scan.seconds() ?: return null
    val days = dates(scan.text()).toList()
    if (days.size > (if (range == null) 1 else 0) || days.isEmpty() && range == null && !whole) return null
    days.forEach { scan.hide(it.range) }
    // «Por 5 días» may not agree with the days said, and it is no part of the title.
    if (lasting.containsMatchIn(scan.text())) return null
    val said = scan.title() ?: return null
    // «Un evento feria» is «feria».
    val title = FoldedRequest.of(said).let { folded -> eventName.find(folded.text)?.let { folded.capture(it.range.last + 1..folded.text.lastIndex) } }
      ?.takeIf(String::isNotEmpty) ?: said
    // «Programá apagar el wifi mañana» is no event; «programá rodaje del 10 al 14» is.
    if (own == null && !EventDays.listed(title)) return null
    // «Durante 2 horas» is of an event with its hour.
    if (seconds != DEFAULT_SECONDS && (range != null || whole || EventDays.listed(title))) return null
    val date = days.singleOrNull()?.groupValues?.get(1)
    val day = date?.let(eventDays::day)
    val problem = range?.problem ?: date?.takeIf { day == null }?.let { CalendarSelectionParser(now).mismatch(it, now()) ?: NO_SUCH_DATE }
    val clean = if (EventDays.listed(title)) title.replaceFirst(article, "") else title
    return DaysReading(clean, range?.first ?: day, range?.last, whole, clock, seconds, scan.description, problem)
  }

  /** Whether several days or a whole one are said in [text]. */
  fun saysDays(text: String): Boolean = syntax(text).let { eventDays.range(it) != null || EventDays.wholeDay(it) != null }

  /** What an event said by its days is, or the only thing it lacks. */
  private fun route(said: DaysReading): PhoneRoute = when {
    said.problem != null -> PhoneRoute.Clarify(said.problem, "calendar")
    said.first == null -> PhoneRoute.Clarify(ASK_DAY, "calendar")
    said.complete -> createAllDay(said.title, said.first, said.last ?: said.first, said.description)
    said.clock != null -> PhoneRoute.Clarify(whichPrompt(said.first, said.last, said.clock.begin, said.clock.end), "calendar")
    else -> PhoneRoute.Clarify(HOUR_PROMPT, "calendar")
  }

  /** Whole days from [first] to [last], included. Valid while its last day has not passed. */
  fun createAllDay(title: String, first: java.time.LocalDate, last: java.time.LocalDate, description: String?): PhoneRoute = when {
    title.isBlank() -> PhoneRoute.Clarify("¿Qué título le pongo al evento?", "calendar")
    last.isBefore(first) -> PhoneRoute.Clarify(EventDays.BACKWARDS, "calendar")
    last.isBefore(eventDays.today()) -> PhoneRoute.Unsupported("Esa fecha ya pasó. Indicá un día futuro para el evento.")
    else -> PhoneRoute.Local(AllDay.event(title, first, last, description))
  }

  /** «Todo el día» on days that repeat, which Insto does not keep. */
  private fun repeatsWholeDays(request: FoldedRequest): Boolean = orderHead.containsMatchIn(request.text) && wholeDayRepeated(request.text)
  fun wholeDayRepeated(text: String): Boolean = repetition(text) != null && EventDays.wholeDay(syntax(text)) != null

  /** «Programá apagar el wifi todos los días» repeats something that is no event: never a title in the calendar. */
  fun repeatsSomethingElse(request: FoldedRequest): Boolean =
    !orderHead.containsMatchIn(request.text) && (repetition(request.text) != null || unsupported(request.text))

  private fun inOrder(request: FoldedRequest): InOrder? {
    if (repetition(request.text) != null || unsupported(request.text)) return null
    // Several days, or a whole one, never lose that to become an hour.
    if (saysDays(request.text)) return null
    val description = descriptionClause.find(request.text)
    val syntax = description?.let { request.text.substring(0, it.range.first).trimEnd(',', ' ') } ?: request.text
    val m = Regex("^(?:agenda|programa|crea|agrega)\\s+(.+?)\\s+(?:(?:para|del?)\\s+)?(?<!\\blos |\\bcada )(${CalendarSelectionParser(now).datePattern})\\s+a\\s+las?\\s+(.+)$")
      .matchEntire(syntax)?.takeUnless { it.groupValues[1] == "para" || unfinished.containsMatchIn(quoted.replace(it.groupValues[1], "$QUOTED")) } ?: return null
    val timeAndDuration = m.groupValues[3].split(" durante ", limit = 2)
    return InOrder(unquoted(request.capture(m, 1)), m.groupValues[2], timeAndDuration[0],
      if (timeAndDuration.size == 1) DEFAULT_SECONDS else CommandDuration.seconds(timeAndDuration[1]),
      description?.let { request.capture(it, 1) })
  }

  private fun InOrder.isComplete() = durationSeconds != null && clock(time) != ClockTime.Invalid

  fun readsInOrder(request: FoldedRequest): Boolean = inOrder(request)?.isComplete() == true

  fun parse(request: FoldedRequest): PhoneRoute? {
    unsupportedRepetition(request)?.let { return PhoneRoute.Unsupported(it) }
    if (repeatsWholeDays(request)) return PhoneRoute.Unsupported(ALL_DAY_REPEATS)
    days(request)?.let { return route(it) }
    val said = inOrder(request)
    // Any other order, a range or a place after the time.
    if (said?.isComplete() != true) read(request)?.let { return create(it) }
    if (said == null) return if (Regex("^(?:agenda|(?:crea|agrega) (?:un |una )?(?:evento|reunion|clase|turno|cita))\\b").containsMatchIn(request.text))
      PhoneRoute.Clarify(if (saysDays(request.text)) DAYS_UNCLEAR else "Indicá título, fecha y hora: agendá reunión mañana a las 17:00.", "calendar") else null
    val seconds = said.durationSeconds
      ?: return PhoneRoute.Unsupported("Indicá una duración válida para el evento; no se preparó el calendario.")
    return create(said.title, said.date, said.time, seconds, said.description)
  }

  /**
   * The date and the time wherever they were said, and what is left as the title: «mañana a las 15 reunión con Juan»,
   * «reunión mañana a las 15 en Expanish» (the place stays in the title), «reunión mañana de 15 a 17». Null when they
   * are not there exactly once or when a word would be left without a meaning: the usual question follows.
   */
  fun read(request: FoldedRequest): Reading? {
    val head = orderHead.find(request.text) ?: return null
    if (saysDays(request.text)) return null
    val scan = Scan(request, head.range)
    val repeats = repetition(request.text)?.also {
      // «Reunión de los lunes a las 18» is «reunión», on Mondays.
      val of = scan.text().substring(0, it.range.first).endsWith(" de ")
      scan.hide(if (of) it.range.first - 3..it.range.last else it.range)
    }
    val clock = (scan.clock() as? Hours.At)?.clock ?: return null
    if (clock.end != null && scan.lengths().isNotEmpty()) return null
    val seconds = scan.seconds() ?: return null
    val said = dates(scan.text()).toList()
    // The days that repeat take the place of the date: «los martes» and «el 5/1» together are asked.
    if (said.size != if (repeats == null) 1 else 0) return null
    said.forEach { scan.hide(it.range) }
    val date = repeats?.value ?: said.single().groupValues[1]
    return Reading(scan.title() ?: return null, date, clock.begin, clock.end, seconds, scan.description)
  }

  /** The words of an order, where each datum found is hidden so that what is left is the title. */
  private inner class Scan(private val request: FoldedRequest, head: IntRange) {
    private val clause = descriptionClause.find(request.text)
    val description: String? = clause?.let { request.capture(it, 1) }
    private val masked = StringBuilder(request.text.substring(0, clause?.range?.first ?: request.text.length).trimEnd('.', '!', '?', ',', ' '))

    init {
      hide(head)
      quoted.findAll(masked.toString()).forEach { match -> match.range.forEach { masked[it] = QUOTED } }
    }

    fun hide(range: IntRange) = range.forEach { if (it in masked.indices) masked[it] = HIDDEN }
    fun text() = masked.toString()
    fun lengths() = length.findAll(text()).toList()

    /** The hour or the hours said, hidden; [Hours.Unclear] when there are more than an event has. */
    fun clock(): Hours {
      val range = ClockRange.find(text())?.also { hide(it.range) }
      val single = singleTime.findAll(text()).toList()
      if (single.size > 1) return Hours.Unclear
      val alone = single.singleOrNull()?.also { hide(it.range) }?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
      if (range == null && alone == null) return Hours.None
      // «A las 15 reunión con Juan hasta las 17»: the end was said apart.
      if (range != null && alone != null && (range.begin.isNotEmpty() || range.end.isEmpty())) return Hours.Unclear
      return Hours.At(Clock(alone ?: range?.begin.orEmpty(), range?.end))
    }

    /** How long, hidden; an hour when it was not said and null when it cannot be read. */
    fun seconds(): Int? {
      val said = lengths()
      if (said.size > 1) return null
      return said.singleOrNull()?.let { hide(it.range); CommandDuration.seconds(it.groupValues[1]) ?: return null } ?: DEFAULT_SECONDS
    }

    fun title(): String? {
      val pieces = piece.findAll(text()).map { match ->
        val first = match.range.first + match.value.length - match.value.trimStart(' ', ',').length
        val last = match.range.first + match.value.trimEnd(' ', ',').length - 1
        first..last
      }.filterNot { it.isEmpty() }.toList()
      val texts = pieces.map { masked.substring(it.first, it.last + 1) }
      // The first piece names the event; what follows only completes it («en Expanish», «con Juan»).
      if (texts.isEmpty() || completes.containsMatchIn(texts.first()) || texts.drop(1).any { !completes.containsMatchIn(it) } ||
        texts.any(leftover::containsMatchIn)) return null
      return if (pieces.size == 1) unquoted(request.capture(pieces.single())) else pieces.joinToString(" ") { request.capture(it) }
    }
  }

  private fun unquoted(title: String) = title.removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("«", "»")

  private fun clock(text: String): ClockTime = ClockTime.parse(FoldedRequest.of(text).text.trimEnd('.', '!', '?', ' '))

  fun create(reading: Reading): PhoneRoute = create(reading.title, reading.date, reading.begin, reading.durationSeconds, reading.description, reading.end)

  fun create(title: String, dateText: String, timeText: String, durationSeconds: Int, description: String?, endText: String? = null,
    repeats: List<Int> = emptyList()): PhoneRoute {
    if (durationSeconds <= 0) return PhoneRoute.Unsupported("Indicá una duración válida para el evento.")
    val times = if (endText != null) when (val range = ClockRange.resolve(timeText, endText)) {
      is ClockRange.Resolved.Times -> range.begin to range.end
      ClockRange.Resolved.Ambiguous -> return PhoneRoute.Clarify(PERIOD_PROMPT, "calendar")
      ClockRange.Resolved.Incomplete -> return PhoneRoute.Clarify(ClockRange.PROMPT, "calendar")
      ClockRange.Resolved.Backwards -> return PhoneRoute.Clarify(ClockRange.BACKWARDS_PROMPT, "calendar")
    } else when (val value = clock(timeText)) {
      is ClockTime.Exact -> value to null
      ClockTime.Ambiguous -> return PhoneRoute.Clarify(PERIOD_PROMPT, "calendar")
      ClockTime.Invalid -> return PhoneRoute.Unsupported("La hora del evento no es válida. Usá, por ejemplo, 17:30.")
    }
    val (time, until) = times
    val current = now()
    val dates = CalendarSelectionParser(now)
    val spokenDate = FoldedRequest.of(dateText).text
    dates.mismatch(spokenDate, current)?.let { return PhoneRoute.Clarify(it, "calendar") }
    val saidDays = WeekdayRepetition.days(spokenDate)
    val days = EventRepetition.sorted(saidDays ?: repeats)
    val date = (if (saidDays == null) dates.date(spokenDate, current)?.takeIf { days.isEmpty() || it.get(Calendar.DAY_OF_WEEK) in days &&
      (time.onDate(it) ?: 0) > current.timeInMillis } else null)
      ?: days.takeIf { it.isNotEmpty() }?.let { EventRepetition.first(it, time, current) }
      ?: return PhoneRoute.Unsupported("Esa fecha no existe en la zona horaria del teléfono.")
    var begin = time.onDate(date)
    // «El martes», said on a Tuesday after that time, is next week's.
    if (begin != null && begin <= current.timeInMillis && dates.isTodayByName(spokenDate, current)) {
      date.add(Calendar.DATE, 7)
      begin = time.onDate(date)
    }
    begin ?: return PhoneRoute.Unsupported("Esa hora no existe o se repite por un cambio de horario. Indicá otra hora.")
    if (begin <= current.timeInMillis) return PhoneRoute.Unsupported("Ese horario ya pasó. Indicá una fecha y hora futuras para el evento.")
    val end = if (until == null) Math.addExact(begin, durationSeconds.toLong() * 1000)
      // «De 22 a medianoche» ends as the next day begins.
      else until.onDate(if (until == ClockRange.MIDNIGHT) (date.clone() as Calendar).apply { add(Calendar.DATE, 1) } else date)
      ?: return PhoneRoute.Unsupported("Esa hora no existe o se repite por un cambio de horario. Indicá otra hora.")
    return PhoneRoute.Local(PhoneCommand.CalendarEvent(title, begin, end, description, days))
  }

  companion object {
    const val DEFAULT_SECONDS = 3600
    const val PERIOD_PROMPT = "¿De la mañana o de la tarde? Indicá el período o una hora como 17:30."
    /** 1.114.0: the only thing a day without an hour lacks. */
    const val HOUR_PROMPT = "¿A qué hora? También podés decir \"todo el día\""
    const val DAYS_UNCLEAR = "No entendí todo el pedido. Decime el título y los días: agendá rodaje del 10 al 14 de enero."
    const val ASK_DAY = "¿Qué día? Podés decir mañana o una fecha completa."
    const val NO_SUCH_DATE = "Esa fecha no existe. ¿Qué día es?"
    const val ALL_DAY_REPEATS = "Insto todavía no prepara eventos de todo el día que se repiten. No preparé nada. " +
      "Podés pedirlo para una fecha, o con su hora («todos los lunes a las 17»)."

    /** Whole days and an hour cannot both be: «¿Es de todo el día del 10 al 14, o solo el 10 a las 9:00?» */
    fun whichPrompt(first: java.time.LocalDate, last: java.time.LocalDate?, begin: String, end: String?): String {
      fun shown(text: String) = when (val clock = ClockTime.parse(text)) {
        is ClockTime.Exact -> "${clock.hour}:%02d".format(java.util.Locale.ROOT, clock.minute)
        else -> text
      }
      val hour = if (end == null) "a las ${shown(begin)}" else listOfNotNull(begin.takeIf(String::isNotEmpty)?.let { "de ${shown(it)}" },
        end.takeIf(String::isNotEmpty)?.let { "a ${shown(it)}" }).joinToString(" ").ifEmpty { "a una hora" }
      if (last == null || last == first) return "¿Es de todo el día o $hour?"
      val from = if (first.month == last.month) "${first.dayOfMonth}" else "${first.dayOfMonth}/${first.monthValue}"
      val to = if (first.month == last.month) "${last.dayOfMonth}" else "${last.dayOfMonth}/${last.monthValue}"
      return "¿Es de todo el día del $from al $to, o solo el $from $hour?"
    }

    private const val HIDDEN = '\uE000'
    private const val QUOTED = '_'
    private val orderHead = Regex("^(?:agenda|(?:programa|crea|agrega)(?= (?:un |una )?(?:evento|reunion|clase|turno|cita)\\b)) ")
    private val lasting = Regex("(?<![a-z0-9])(?:por|durante) [a-z0-9]+ (?:dias?|noches?|semanas?|mes(?:es)?)(?![a-z0-9])")
    private val anyHead = Regex("^(?:programa|crea|agrega) ")
    private val eventName = Regex("^(?:(?:un|el) )?evento (?:llamado |de )?")
    private val article = Regex("^(?:el|la|las|los|una?s?) ", RegexOption.IGNORE_CASE)
    /** A title that ends like this still holds a word of when it is («clase el lunes y», «reunión este»). */
    private val unfinished = Regex("(?:^| )(?:${WeekdayRepetition.WEEKDAY}(?:,? y|,)|el|este|los|cada|(?:todos|todas) (?:los|las))$")
    private val descriptionClause = Regex(" (?:con descripcion|descripcion)[: ]+(.+)$")
    private val quoted = Regex("\"[^\"]+\"|“[^”]+”|«[^»]+»")
    private val singleTime = Regex("(?<![a-z0-9])(?:a las? (${ClockTime.EMBEDDED})|(?:al|a|a la) (?=mediodia|medianoche)(${ClockTime.EMBEDDED}))(?: en punto\\b)?")
    private val length = Regex("(?<![a-z0-9])(?:durante|por) (${CommandDuration.PATTERN})(?![a-z0-9])")
    private val piece = Regex("[^$HIDDEN]+")
    private val completes = Regex("^(?:con|en|de|del|por|para|sobre|sin|a|al) \\S")
    /** What is no part of a title here: a stray time or date word, a repetition or another clause. */
    private val leftover = Regex("(?<![a-z0-9])(?:hasta|desde|durante|(?:de|a|por|en) la (?:manana|tarde|noche|madrugada)|del? mediodia|[ap]\\.? ?m|hs|horas?|" +
      "que viene|(?:todos|todas) (?:los|las)|cada|repeticion|diari[ao]|semanal|mensual|anual|con (?:un )?(?:aviso|recordatorio|alarma)|en punto)(?![a-z0-9])|^y |(?:^| )(?:y|para|del?|a|al|el|las?|(?:de|a|a las?) [0-9]{1,2}(?:[:.][0-9]{2})?)$")
  }
}
