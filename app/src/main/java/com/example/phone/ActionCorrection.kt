package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Correcting the panel's last action with the voice (1.38.0): «Poneme una alarma a las 7» → «no, mejor a las 7:30».
 * The pure part. Nothing here touches Android, a model or the network: [ActionCorrectionParser] reads the phrase with
 * the existing parsers (clock times, [CommandDuration], numbers, calendar dates) and builds the new command with
 * [CommandEditor], which validates it as any stored command. Anything that is not clearly a correction of the kind of
 * the last action gives null and the request follows the usual circuit. It never guesses.
 */
object ActionCorrectionPolicy {
  /** How long the last action stays correctable: the same window as [OperationalContext]. */
  const val TTL_MILLIS = OperationalContext.TTL_MILLIS

  /**
   * Only panel actions that ended «Hecho» or «Se lo pasé a la app», of a kind whose parameters can be changed
   * locally. Never a call, a message, Instinct, Omniremote or a plan of several steps (the caller passes none).
   */
  fun correctable(command: PhoneCommand, outcome: PhoneActionOutcome): Boolean {
    if (outcome != PhoneActionOutcome.COMPLETED && outcome != PhoneActionOutcome.HANDOFF) return false
    return when (command) {
      is PhoneCommand.Alarm -> true
      is PhoneCommand.Timer -> command.seconds > 0
      is PhoneCommand.Volume -> command.operation == VolumeOp.SET
      is PhoneCommand.Platform -> command.action == PlatformAction.BRIGHTNESS && command.percent != null
      // A mode that ends at a fixed time is edited from the history; by voice only its duration changes.
      is PhoneCommand.TemporaryMode -> command.deadlineMillis == null
      is PhoneCommand.CalendarEvent -> true
      // 1.54.0: «no, mejor Radiohead» después de un pedido de música: otro nombre, y lo oído antes se aprende como alias.
      is PhoneCommand.MusicSearch -> true
      else -> false
    }
  }

  /** How a correction runs on the phone. */
  enum class Mode {
    /**
     * The value changes in place: volume, brightness, temporary mode and (1.54.0) Insto's own timers, whose previous
     * timer is cancelled by its id when the corrected one starts ([ActionCorrection.timerEdit]).
     */
    IN_PLACE,
    /** The Reloj's alarms cannot be edited reliably: a new one is created and the previous one is left as it is. */
    NEW_CLOCK,
    /** The calendar opens the corrected event for review, as the editor does. */
    CALENDAR_REVIEW,
  }

  fun mode(command: PhoneCommand): Mode = when (command) {
    is PhoneCommand.Alarm -> Mode.NEW_CLOCK
    is PhoneCommand.CalendarEvent -> Mode.CALENDAR_REVIEW
    else -> Mode.IN_PLACE
  }
}

/** The new command, what it replaces and the card's wording («Alarma cambiada: 7:00 → 7:30»). */
data class ActionCorrection(
  val previous: PhoneCommand,
  val command: PhoneCommand,
  val summary: String,
  /** What the card adds: the previous alarm still exists in the Reloj, the calendar asks for review. */
  val note: String?,
  val mode: ActionCorrectionPolicy.Mode,
  /** The temporary mode's lease the corrected action created: it is changed in place (1.38.1). */
  val leaseId: String? = null,
  /** 1.54.0: the Insto timer the corrected action started: it is replaced by the corrected one. */
  val timerId: String? = null,
) {
  /** How a correction of the temporary mode runs: on its lease, or rejected when that lease is unknown. */
  fun temporaryEdit(): TemporaryModeEdit? {
    val before = previous as? PhoneCommand.TemporaryMode ?: return null
    if (command !is PhoneCommand.TemporaryMode || mode != ActionCorrectionPolicy.Mode.IN_PLACE) return null
    return TemporaryModeEdit(leaseId, before)
  }

  /** 1.54.0: how a correction of a timer runs: the timer [timerId] goes and the corrected one starts. */
  fun timerEdit(): TimerEdit? {
    if (previous !is PhoneCommand.Timer || command !is PhoneCommand.Timer || mode != ActionCorrectionPolicy.Mode.IN_PLACE) return null
    return TimerEdit(timerId)
  }
}

/** 1.54.0: a voice correction of an Insto timer: the timer to replace, null when it is unknown. */
data class TimerEdit(val timerId: String?)

/** A voice correction of the active temporary mode: the lease to change and the command it was created with. */
data class TemporaryModeEdit(val leaseId: String?, val previous: PhoneCommand.TemporaryMode)

/**
 * The last correctable action, in memory only: never persisted. It ends after [ttlMillis], when the user cancels or
 * closes the assistant, and when a new request that is not a correction arrives ([newRequest]). The clock is
 * monotonic and injectable.
 */
class CorrectableAction(
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val ttlMillis: Long = ActionCorrectionPolicy.TTL_MILLIS,
) {
  /** [historyId]: the history row of the action, to link the correction to it; null when it has none. */
  data class Entry(val command: PhoneCommand, val at: Long, val historyId: String?, val leaseId: String? = null,
    val timerId: String? = null)

  private var entry: Entry? = null

  /**
   * [leaseId]: the temporary mode's lease the action created, so a correction changes that one. [timerId] (1.54.0):
   * the Insto timer it started, so a correction replaces that one.
   */
  @Synchronized fun remember(command: PhoneCommand, historyId: String?, leaseId: String? = null, timerId: String? = null) {
    entry = Entry(command, clock(), historyId, leaseId, timerId)
  }

  @Synchronized fun current(): Entry? {
    val last = entry ?: return null
    if (clock() - last.at >= ttlMillis) { entry = null; return null }
    return last
  }

  /** Milliseconds since the action ran (a timer's elapsed time); null when nothing is correctable. */
  @Synchronized fun elapsed(): Long? = current()?.let { clock() - it.at }

  /** The entry as it is now, without its time check: what a turn starts with ([newRequest]'s [seen]). */
  @Synchronized fun snapshot(): Entry? = entry

  /**
   * A request ended: a correction keeps the entry, any other request ends it. With [seen] (the entry when the request
   * began), an entry remembered during the request is a new action and stays.
   */
  @Synchronized fun newRequest(isCorrection: Boolean, seen: Entry? = entry) {
    if (!isCorrection && entry === seen) entry = null
  }

  @Synchronized fun clear() { entry = null }

  companion object {
    /** Process-wide, like [OperationalContext.shared]: the panel closes after each handoff. Gone with the process. */
    val shared = CorrectableAction()
  }
}

/** Reads a correction phrase against the last action. Deterministic and local. */
class ActionCorrectionParser(private val now: () -> Calendar = { Calendar.getInstance() }) {
  private val lead = Regex("^(?:(?:che|bueno|ah|uy|eh|perdon|ay) )*")
  private val no = Regex("^no ")
  private val marker = Regex("^(?:mejor|en realidad|quise decir|digo|que sean?|cambia(?:lo|la)? (?:a|para|en)|" +
    "pasa(?:lo|la)? (?:a|para)|move(?:lo|la)? (?:a|para)|pone(?:lo|la)? (?:a|en)|deja(?:lo|la)? (?:a|en))(?: |$)")
  private val clockDelta = Regex("^(suma(?:le)?|agrega(?:le)?|saca(?:le)?|resta(?:le)?|quita(?:le)?) (.+?) (minutos?|segundos?|horas?)(?: mas)?$")
  private val levelDelta = Regex("^(un poco )?(mas|menos)(?: (alto|fuerte|bajo|despacio|claro|oscuro))?$")
  private val levelValue = Regex("^(?:(?:al?|en) )?([a-z0-9]+(?: y [a-z]+)?)(?: ?%| por ciento)?$")
  private val prepositionalLevel = Regex("^(?:al?|en) ")
  private val clockValue = Regex("^(?:(?:a|para) )?(?:las? )?(${ClockTime.PATTERN})$")
  private val prepositionalClock = Regex("^(?:(?:a|para) )?las? ")
  private val durationValue = Regex("^(?:(?:por|durante) )?(.+)$")
  private val calendarParser = CalendarSelectionParser(now)
  private val dateValue = Regex("^(?:(?:a|para) )?(${calendarParser.datePattern})(?: (?:a|para) las? (${ClockTime.PATTERN}))?$")

  /**
   * The correction of [last] that [text] asks for, or null when it is not clearly one. [elapsedMillis]: time since
   * [last] ran (a timer's remaining time for «sumale cinco minutos»).
   */
  fun parse(text: String, last: PhoneCommand, elapsedMillis: Long = 0, zone: TimeZone = TimeZone.getDefault()): ActionCorrection? {
    // Not [RequestSafetyPolicy.isQuestion]: «que sean quince» starts like «¿qué…?» but is a correction.
    if ('?' in text || '¿' in text) return null
    var body = PhoneCommandParser.normalizeForClock(RequestSafetyPolicy.withoutQuotedText(text)).replace(lead, "")
    if (body.contains('"') || body.contains('«')) return null
    var marked = false
    no.find(body)?.let { body = body.substring(it.range.last + 1).trim(); marked = true }
    // Conditions, hypotheses and prohibitions are refused as always; a lone «no» corrects nothing.
    if (body.isBlank() || RequestSafetyPolicy.refusal(body) != null || RequestSafetyPolicy.hasJoinedActions(body)) return null
    while (true) {
      val found = marker.find(body) ?: break
      body = body.substring(found.range.last + 1).trim()
      marked = true
    }
    if (body.isBlank() || body.length > 60) return null
    val edited = when (last) {
      is PhoneCommand.Alarm -> alarm(body, marked, last, zone)
      is PhoneCommand.Timer -> timer(body, marked, last, elapsedMillis)
      is PhoneCommand.Volume -> if (last.operation != VolumeOp.SET) null
        else level(body, last.percent)?.takeIf { it != last.percent }?.let { last.copy(percent = it) }
      is PhoneCommand.Platform -> if (last.action != PlatformAction.BRIGHTNESS || last.percent == null) null
        else level(body, last.percent)?.takeIf { it != last.percent }?.let { last.copy(percent = it) }
      is PhoneCommand.TemporaryMode -> mode(body, marked, last, zone)
      is PhoneCommand.CalendarEvent -> event(body, marked, last, zone)
      is PhoneCommand.MusicSearch -> music(text, body, marked, last)
      else -> null
    } ?: return null
    if (edited == last) return null
    return ActionCorrection(last, edited, summary(last, edited, zone, now().timeInMillis), note(last), ActionCorrectionPolicy.mode(edited))
  }

  private fun alarm(body: String, marked: Boolean, last: PhoneCommand.Alarm, zone: TimeZone): PhoneCommand? {
    clockDelta.matchEntire(body)?.let { delta ->
      val shift = deltaSeconds(delta) ?: return null
      if (shift % 60 != 0) return null
      val total = Math.floorMod(last.hour * 60 + last.minute + shift / 60, 24 * 60)
      return edit(last, mapOf("time" to "%02d:%02d".format(Locale.ROOT, total / 60, total % 60)), zone)
    }
    if (!marked && !prepositionalClock.containsMatchIn(body)) return null
    val (hour, minute) = clock(clockValue.matchEntire(body)?.groupValues?.get(1) ?: return null, last.hour) ?: return null
    return edit(last, mapOf("time" to "%02d:%02d".format(Locale.ROOT, hour, minute)), zone)
  }

  private val notAName = Regex("^(?:a|al|para|por|durante|en|que|y|pero|lo|le|eso|esto|nada|otra|otro|mas|menos|" +
    "volumen|pausa|pone|poneme|reproduci|escucha|subi|baja|apaga|prende|abri|cerra|llama|manda|busca|pasa|segui|frena|" +
    "saca|cambia|deja|dejalo|cancela|cancelalo|olvidate|basta|listo|gracias|ok|chau|siguiente|anterior)(?: |$)|^\\d")

  /**
   * «No, mejor Radiohead», «no, quise decir Los Redondos»: el nombre de la última orden de música cambia por el dicho,
   * con su escritura original. Solo con la marca de corrección y un nombre corto que no empieza como otra orden.
   */
  private fun music(text: String, body: String, marked: Boolean, last: PhoneCommand.MusicSearch): PhoneCommand? {
    if (!marked || notAName.containsMatchIn(body) || body.split(' ').size > 8) return null
    val folded = FoldedRequest.of(text)
    val at = folded.text.lastIndexOf(body)
    val name = (if (at >= 0) folded.capture(at until at + body.length) else body).trim().trimEnd('.', '!').trim()
    if (name.isEmpty() || MusicSimilarity.exact(name, MusicNameResolver.heardName(last))) return null
    return MusicNameResolver.withName(last, name)
  }

  private fun timer(body: String, marked: Boolean, last: PhoneCommand.Timer, elapsedMillis: Long): PhoneCommand? {
    clockDelta.matchEntire(body)?.let { delta ->
      val shift = deltaSeconds(delta) ?: return null
      // «Sumale cinco minutos»: on what is left of the running timer, not on a new full one.
      val remaining = last.seconds - (elapsedMillis / 1000).toInt().coerceAtLeast(0)
      return timerOf(last, remaining + shift)
    }
    if (!marked) return null
    // «No, de 15», «que sea de 20 minutos» (1.54.0): the «de» of the timer's length.
    val length = body.removePrefix("de ")
    return timerOf(last, duration(length) ?: bareAmount(length, last.seconds) ?: return null)
  }

  private fun timerOf(last: PhoneCommand.Timer, seconds: Int): PhoneCommand? =
    if (seconds !in 1..24 * 3600) null
    else edit(last, mapOf("minutes" to (seconds / 60).toString(), "seconds" to (seconds % 60).toString()), TimeZone.getDefault())

  private fun mode(body: String, marked: Boolean, last: PhoneCommand.TemporaryMode, zone: TimeZone): PhoneCommand? {
    if (!marked) return null
    val seconds = durationValue.matchEntire(body)?.groupValues?.get(1)?.let(CommandDuration::seconds)
    if (seconds != null) {
      if (seconds % 60 != 0) return null
      return edit(last, mapOf("minutes" to (seconds / 60).toString()), zone)
    }
    if (last.kind != ModeKind.MEDIA_VOLUME || !prepositionalLevel.containsMatchIn(body)) return null
    val percent = level(body, last.percent) ?: return null
    return edit(last, mapOf("percent" to percent.toString()), zone)
  }

  private fun event(body: String, marked: Boolean, last: PhoneCommand.CalendarEvent, zone: TimeZone): PhoneCommand? {
    if (last.days.isEmpty() && marked) {
      // «No, todo el día» for one with its hour: the same day, whole.
      if (!last.allDay && EventDays.wholeDay(body)?.value == body)
        return java.time.Instant.ofEpochMilli(last.beginMillis).atZone(zone.toZoneId()).toLocalDate().let { AllDay.event(last.title, it, it, last.description) }
      if (last.allDay) return days(body, last, zone)
    }
    // Whole days have no hour to change: «a las 9» is a new request.
    if (last.allDay) return null
    val original = Calendar.getInstance(zone).apply { timeInMillis = last.beginMillis }
    // «No, mejor los jueves»: other days for one that repeats. A single date is never taken for it ([CommandEditor]).
    if (marked && last.days.isNotEmpty()) WeekdayRepetition.days(body.removePrefix("para "))?.let { days ->
      return EventRepetition.next(last.copy(days = EventRepetition.sorted(days)), now().timeInMillis, zone)
    }
    dateValue.matchEntire(body)?.let { match ->
      if (!marked) return null
      val day = calendarParser.date(match.groupValues[1], now().apply { timeZone = zone }) ?: return null
      val values = mutableMapOf("date" to "%04d-%02d-%02d".format(Locale.ROOT, day.get(Calendar.YEAR), day.get(Calendar.MONTH) + 1,
        day.get(Calendar.DAY_OF_MONTH)))
      match.groupValues[2].takeIf { it.isNotEmpty() }?.let { time ->
        val (hour, minute) = clock(time, original.get(Calendar.HOUR_OF_DAY)) ?: return null
        values["time"] = "%02d:%02d".format(Locale.ROOT, hour, minute)
      }
      return edit(last, values, zone)
    }
    if (!marked && !prepositionalClock.containsMatchIn(body)) return null
    val (hour, minute) = clock(clockValue.matchEntire(body)?.groupValues?.get(1) ?: return null,
      original.get(Calendar.HOUR_OF_DAY)) ?: return null
    return edit(last, mapOf("time" to "%02d:%02d".format(Locale.ROOT, hour, minute)), zone)
  }

  /** «No, el 4» moves the event, as long as it is; «no, del 10 al 15» gives it other days. A bare day is of the same month. */
  private fun days(body: String, last: PhoneCommand.CalendarEvent, zone: TimeZone): PhoneCommand? {
    val days = EventDays { now().apply { timeZone = zone } }
    val begin = AllDay.first(last)
    val month = " de ${ofMonth[begin.monthValue - 1]}"
    fun range(text: String) = days.range(text)?.takeIf { it.range == text.indices }
    range(body)?.let { said ->
      val range = if (said.problem == EventDays.ASK_MONTH) range(body + month) else said
      if (range == null || range.problem != null) return null
      return AllDay.event(last.title, range.first!!, range.last!!, last.description)
    }
    val said = body.removePrefix("para ")
    val first = (if (Regex("el [0-9]{1,2}").matches(said)) days.day(said + month) else dateValue.matchEntire(body)
      ?.takeIf { it.groupValues[2].isEmpty() }?.let { days.day(it.groupValues[1]) }) ?: return null
    return AllDay.event(last.title, first, first.plusDays(java.time.temporal.ChronoUnit.DAYS.between(begin, AllDay.last(last))), last.description)
  }
  private val ofMonth = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")

  /** A new level for a percentage: «al 8», «un poco más», «más bajo». Null when it is none. */
  private fun level(body: String, current: Int): Int? {
    levelDelta.matchEntire(body)?.let { delta ->
      val (little, direction, quality) = delta.destructured
      val up = when (quality) {
        "alto", "fuerte", "claro" -> direction == "mas"
        "bajo", "despacio", "oscuro" -> direction == "menos"
        else -> direction == "mas"
      }
      val step = if (little.isNotEmpty() || quality.isEmpty()) 10 else 20
      return (current + if (up) step else -step).coerceIn(0, 100)
    }
    // A bare number («que sean quince») is not a level: «al 8», «en 8» or «8 por ciento».
    if (!prepositionalLevel.containsMatchIn(body) && !Regex("(?: ?%| por ciento)$").containsMatchIn(body)) return null
    val value = levelValue.matchEntire(body)?.groupValues?.get(1)?.let(PhoneCommandParser::number) ?: return null
    return value.takeIf { it in 0..100 }
  }

  /**
   * A spoken clock time. Without «de la mañana/tarde/noche» an hour from 1 to 11 keeps the half of the day of
   * [reference]: «7 y media» after an alarm at 19 h is 19:30.
   */
  private fun clock(text: String, reference: Int): Pair<Int, Int>? {
    val (hour, minute) = when (val time = ClockTime.parse(text)) {
      is ClockTime.Exact -> time.hour to time.minute
      ClockTime.Ambiguous -> ClockTime.shown(text) ?: return null
      ClockTime.Invalid -> return null
    }
    if (hour !in 0..23 || minute !in 0..59) return null
    val afternoon = ClockTime.periodOf(text) == null && reference >= 12 && hour in 1..11
    return (if (afternoon) hour + 12 else hour) to minute
  }

  private fun duration(body: String): Int? = durationValue.matchEntire(body)?.groupValues?.get(1)?.let(CommandDuration::seconds)

  /** «Que sean quince» after a timer: the number in the unit of the original (minutes, or hours, or seconds). */
  private fun bareAmount(body: String, original: Int): Int? {
    val amount = PhoneCommandParser.number(body) ?: return null
    val unit = when {
      original % 3600 == 0 -> 3600
      original % 60 == 0 -> 60
      original < 60 -> 1
      else -> return null
    }
    return amount * unit
  }

  private fun deltaSeconds(match: MatchResult): Int? {
    val (verb, amountText, unit) = match.destructured
    val amount = PhoneCommandParser.number(amountText)?.takeIf { it in 1..1440 } ?: return null
    val seconds = amount * when {
      unit.startsWith("hora") -> 3600
      unit.startsWith("minuto") -> 60
      else -> 1
    }
    return if (verb.startsWith("suma") || verb.startsWith("agrega")) seconds else -seconds
  }

  private fun edit(command: PhoneCommand, values: Map<String, String>, zone: TimeZone): PhoneCommand? =
    (CommandEditor.apply(command, values, zone) as? CommandEditor.Edit.Ok)?.command

  companion object {
    /** «Alarma cambiada: 7:00 → 7:30». */
    fun summary(previous: PhoneCommand, command: PhoneCommand, zone: TimeZone = TimeZone.getDefault(),
      now: Long = System.currentTimeMillis()): String = when {
      previous is PhoneCommand.Alarm && command is PhoneCommand.Alarm ->
        "Alarma cambiada: ${clock(previous.hour, previous.minute)} → ${clock(command.hour, command.minute)}"
      previous is PhoneCommand.Timer && command is PhoneCommand.Timer ->
        "Temporizador cambiado: ${duration(previous.seconds)} → ${duration(command.seconds)}"
      previous is PhoneCommand.Volume && command is PhoneCommand.Volume ->
        "Volumen cambiado: ${previous.percent} % → ${command.percent} %"
      previous is PhoneCommand.Platform && command is PhoneCommand.Platform ->
        "Brillo cambiado: ${previous.percent} % → ${command.percent} %"
      previous is PhoneCommand.TemporaryMode && command is PhoneCommand.TemporaryMode ->
        if (previous.seconds != command.seconds) "Modo temporal cambiado: ${duration(previous.seconds)} → ${duration(command.seconds)}"
        else "Modo temporal cambiado: ${previous.percent} % → ${command.percent} %"
      previous is PhoneCommand.CalendarEvent && command is PhoneCommand.CalendarEvent ->
        if (previous.allDay || command.allDay) "Evento cambiado: ${event(previous, zone, now)} → ${event(command, zone, now)}"
        else if (previous.days == command.days && previous.days.isEmpty())
          "Evento cambiado: ${moment(previous.beginMillis, zone, now)} → ${moment(command.beginMillis, zone, now)}"
        else "Evento cambiado: ${PhoneCommandCodec.eventRepetition(previous, zone)} → ${PhoneCommandCodec.eventRepetition(command, zone)} · " +
          "empieza el ${UserReminderParser.day(command.beginMillis, zone)}"
      previous is PhoneCommand.MusicSearch && command is PhoneCommand.MusicSearch ->
        "Corregido: «${MusicNameResolver.heardName(previous)}» → «${MusicNameResolver.heardName(command)}»"
      else -> "Acción corregida"
    }

    /**
     * What the card says besides the change: the Reloj keeps the previous alarm, the calendar asks for review. A timer
     * is Insto's own (1.54.0): the corrected one replaces it, so nothing is left to say ([timerGone] when it was gone).
     */
    fun note(previous: PhoneCommand): String? = when (previous) {
      is PhoneCommand.Alarm -> "La de las ${clock(previous.hour, previous.minute)} sigue: borrala desde el Reloj."
      is PhoneCommand.CalendarEvent -> "Revisalo y guardalo en el calendario. Si guardaste el anterior, borralo desde ahí."
      else -> null
    }

    /** 1.54.0: the timer a correction was going to replace had already ended or been cancelled. */
    fun timerGone(previous: PhoneCommand.Timer): String =
      "El de ${com.example.clock.ClockSpeech.duration(previous.seconds * 1000L)} ya no estaba, así que este es uno nuevo."

    fun clock(hour: Int, minute: Int): String = "%d:%02d".format(Locale.ROOT, hour, minute)

    fun duration(seconds: Int): String {
      val hours = seconds / 3600
      val minutes = seconds % 3600 / 60
      val rest = seconds % 60
      return listOfNotNull(hours.takeIf { it > 0 }?.let { "$it h" }, minutes.takeIf { it > 0 }?.let { "$it min" },
        rest.takeIf { it > 0 }?.let { "$it s" }).joinToString(" ").ifEmpty { "0 s" }
    }

    private val weekdays = listOf("dom", "lun", "mar", "mié", "jue", "vie", "sáb")

    private fun event(event: PhoneCommand.CalendarEvent, zone: TimeZone, now: Long): String = if (event.allDay)
      AllDay.shown(event, java.time.Instant.ofEpochMilli(now).atZone(zone.toZoneId()).toLocalDate()) else moment(event.beginMillis, zone, now)

    /** «vie 15/1 9:00», with the year only when it is not the current one. */
    private fun moment(millis: Long, zone: TimeZone, now: Long): String {
      val day = Calendar.getInstance(zone).apply { timeInMillis = millis }
      val year = day.get(Calendar.YEAR)
      val shownYear = if (year == Calendar.getInstance(zone).apply { timeInMillis = now }.get(Calendar.YEAR)) "" else "/$year"
      return "${weekdays[day.get(Calendar.DAY_OF_WEEK) - 1]} ${day.get(Calendar.DAY_OF_MONTH)}/${day.get(Calendar.MONTH) + 1}$shownYear " +
        clock(day.get(Calendar.HOUR_OF_DAY), day.get(Calendar.MINUTE))
    }
  }
}
