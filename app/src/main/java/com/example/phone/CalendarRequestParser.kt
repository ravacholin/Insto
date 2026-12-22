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

  private fun inOrder(request: FoldedRequest): InOrder? {
    val description = descriptionClause.find(request.text)
    val syntax = description?.let { request.text.substring(0, it.range.first).trimEnd(',', ' ') } ?: request.text
    val m = Regex("^(?:agenda|programa|crea|agrega)\\s+(.+?)\\s+(?:para\\s+)?(${CalendarSelectionParser(now).datePattern})\\s+a\\s+las?\\s+(.+)$")
      .matchEntire(syntax)?.takeUnless { it.groupValues[1] == "para" } ?: return null
    val timeAndDuration = m.groupValues[3].split(" durante ", limit = 2)
    return InOrder(unquoted(request.capture(m, 1)), m.groupValues[2], timeAndDuration[0],
      if (timeAndDuration.size == 1) DEFAULT_SECONDS else CommandDuration.seconds(timeAndDuration[1]),
      description?.let { request.capture(it, 1) })
  }

  private fun InOrder.isComplete() = durationSeconds != null && clock(time) != ClockTime.Invalid

  fun readsInOrder(request: FoldedRequest): Boolean = inOrder(request)?.isComplete() == true

  fun parse(request: FoldedRequest): PhoneRoute? {
    val said = inOrder(request)
    // Any other order, a range or a place after the time.
    if (said?.isComplete() != true) read(request)?.let { return create(it) }
    if (said == null) return if (Regex("^(?:agenda|(?:crea|agrega) (?:un |una )?(?:evento|reunion|clase|turno|cita))\\b").containsMatchIn(request.text))
      PhoneRoute.Clarify("Indicá título, fecha y hora: agendá reunión mañana a las 17:00.", "calendar") else null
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
    val head = Regex("^(?:agenda|(?:programa|crea|agrega)(?= (?:un |una )?(?:evento|reunion|clase|turno|cita)\\b)) ").find(request.text) ?: return null
    val description = descriptionClause.find(request.text)
    val end = description?.range?.first ?: request.text.length
    val masked = StringBuilder(request.text.substring(0, end).trimEnd('.', '!', '?', ',', ' '))
    fun hide(range: IntRange) = range.forEach { masked[it] = HIDDEN }
    hide(head.range)
    quoted.findAll(masked.toString()).forEach { match -> match.range.forEach { masked[it] = QUOTED } }
    val range = ClockRange.find(masked.toString())?.also { hide(it.range) }
    val single = singleTime.findAll(masked.toString()).toList()
    if (single.size > 1 || range == null && single.isEmpty()) return null
    val alone = single.singleOrNull()?.also { hide(it.range) }?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
    // «A las 15 reunión con Juan hasta las 17»: the end was said apart.
    if (range != null && alone != null && (range.begin.isNotEmpty() || range.end.isEmpty())) return null
    val lengths = length.findAll(masked.toString()).toList()
    if (lengths.size > 1 || lengths.isNotEmpty() && range != null) return null
    val seconds = lengths.singleOrNull()?.let { hide(it.range); CommandDuration.seconds(it.groupValues[1]) ?: return null } ?: DEFAULT_SECONDS
    val date = Regex("(?<![a-z0-9]|\\bla )(?:para )?(${CalendarSelectionParser(now).datePattern})(?![a-z0-9/])").findAll(masked.toString()).toList()
      .singleOrNull() ?: return null
    hide(date.range)
    val pieces = piece.findAll(masked.toString()).map { match ->
      val first = match.range.first + match.value.length - match.value.trimStart(' ', ',').length
      val last = match.range.first + match.value.trimEnd(' ', ',').length - 1
      first..last
    }.filterNot { it.isEmpty() }.toList()
    val texts = pieces.map { masked.substring(it.first, it.last + 1) }
    // The first piece names the event; what follows only completes it («en Expanish», «con Juan»).
    if (texts.isEmpty() || completes.containsMatchIn(texts.first()) || texts.drop(1).any { !completes.containsMatchIn(it) } ||
      texts.any(leftover::containsMatchIn)) return null
    val title = if (pieces.size == 1) unquoted(request.capture(pieces.single())) else pieces.joinToString(" ") { request.capture(it) }
    return Reading(title, date.groupValues[1], alone ?: range?.begin.orEmpty(), range?.end, seconds, description?.let { request.capture(it, 1) })
  }

  private fun unquoted(title: String) = title.removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("«", "»")

  private fun clock(text: String): ClockTime = ClockTime.parse(FoldedRequest.of(text).text.trimEnd('.', '!', '?', ' '))

  fun create(reading: Reading): PhoneRoute = create(reading.title, reading.date, reading.begin, reading.durationSeconds, reading.description, reading.end)

  fun create(title: String, dateText: String, timeText: String, durationSeconds: Int, description: String?, endText: String? = null): PhoneRoute {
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
    val date = dates.date(spokenDate, current)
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
    return PhoneRoute.Local(PhoneCommand.CalendarEvent(title, begin, end, description))
  }

  companion object {
    const val DEFAULT_SECONDS = 3600
    const val PERIOD_PROMPT = "¿De la mañana o de la tarde? Indicá el período o una hora como 17:30."
    private const val HIDDEN = '\uE000'
    private const val QUOTED = '_'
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
