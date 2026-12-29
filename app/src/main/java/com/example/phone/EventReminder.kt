package com.example.phone

import com.example.phone.DeviceCalendar.Occurrence
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONObject

/**
 * 1.106.0: the event a reminder hangs from («15 minutos antes de la clase con Juliana») and how far from it. One
 * occurrence only. The reminder keeps its own instant ([TimeReminder.at]), so it is told even when the calendar cannot
 * be read; this is what moves it when the event moves ([EventLocator]).
 */
internal data class EventAnchor(
  /** The event's row, the series' own one for an occurrence of a series; 0 when it came from another phone. */
  val eventId: Long,
  /** When this occurrence was to begin by its series: with [eventId], what an exception of the series points at. */
  val original: Long,
  val begin: Long,
  val end: Long,
  val title: String,
  /** One occurrence of a series. */
  val series: Boolean = false,
  /** From the end instead of the beginning. */
  val fromEnd: Boolean = false,
  /** Minutes from there: negative before it. */
  val minutes: Int = 0,
) {
  val at: Long get() = (if (fromEnd) end else begin) + minutes * 60_000L

  /** The same event for two copies of a reminder: the row's number is only this phone's. */
  fun unlinked() = copy(eventId = 0, series = false)

  fun encode(): JSONObject = JSONObject().put("id", eventId).put("original", original).put("begin", begin).put("end", end)
    .put("title", title).put("series", series).put("fromEnd", fromEnd).put("minutes", minutes)

  companion object {
    const val MAX_MINUTES = 24 * 60
    const val MAX_TITLE = 200

    fun decode(json: JSONObject) = EventAnchor(json.getLong("id"), json.getLong("original"), json.getLong("begin"), json.getLong("end"),
      json.getString("title"), json.getBoolean("series"), json.getBoolean("fromEnd"), json.getInt("minutes")).also {
      require(it.eventId >= 0 && it.end >= it.begin && it.title.length <= MAX_TITLE && it.minutes in -MAX_MINUTES..MAX_MINUTES)
    }
  }
}

/** Where the event of a reminder is now. */
internal sealed interface EventPlace {
  /** It is there, moved or not: [anchor] with its present data. */
  data class Found(val anchor: EventAnchor) : EventPlace
  /** The calendar was read and the event is not in it. */
  data object Gone : EventPlace
  /** Not known: no permission, the read failed, or a copy from another phone whose event was not found. Never «deleted». */
  data object Unknown : EventPlace
}

/** The calendar rows [EventLocator] needs; every one throws when they cannot be read. */
internal interface CalendarRows {
  data class Event(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val recurring: Boolean,
    /** Deleted, or cancelled as an occurrence of its series. */
    val cancelled: Boolean, val originalId: Long? = null, val originalBegin: Long? = null)
  data class Instance(val eventId: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean)

  fun event(id: Long): Event?
  /** The occurrence of [series] that was to begin at [original], changed or cancelled on its own. */
  fun exception(series: Long, original: Long): Event?
  /** What begins from [from] and before [until]. */
  fun instances(from: Long, until: Long): List<Instance>
}

/** Finds again the occurrence a reminder hangs from. Pure over [CalendarRows]. */
internal object EventLocator {
  fun locate(anchor: EventAnchor, rows: CalendarRows, zone: ZoneId): EventPlace = try { find(anchor, rows, zone) } catch (_: Exception) { EventPlace.Unknown }

  private fun find(anchor: EventAnchor, rows: CalendarRows, zone: ZoneId): EventPlace {
    val linked = anchor.eventId > 0
    val row = if (linked) rows.event(anchor.eventId)?.takeUnless { it.cancelled } else null
    if (row != null) {
      if (!row.recurring) {
        // A series made a single event: this occurrence is that one only when it is still on its day.
        if (!anchor.series || day(row.begin, zone) == day(anchor.original, zone)) return at(anchor, row.title, row.begin, row.end, row.allDay)
      } else {
        rows.exception(row.id, anchor.original)?.let { return if (it.cancelled) EventPlace.Gone else at(anchor, it.title, it.begin, it.end, it.allDay) }
        val own = ofDay(anchor, rows, zone).filter { it.eventId == row.id }
        // The whole series may have changed its hour: the occurrence of the same day.
        (own.firstOrNull { it.begin == anchor.original } ?: own.singleOrNull())
          ?.let { return at(anchor.copy(original = it.begin), it.title, it.begin, it.end, it.allDay) }
      }
    }
    // The row's number changed (the account synced again, another phone): the same title at the same time.
    val named = ofDay(anchor, rows, zone).filter { PhoneCommandParser.normalize(it.title) == PhoneCommandParser.normalize(anchor.title) }
    val again = named.firstOrNull { it.begin == anchor.begin }
      // «Este y los siguientes» splits a series into a newer one; from another phone, the only one of that name that day.
      ?: named.filter { !linked || row != null && it.eventId > anchor.eventId }.singleOrNull()
    if (again != null) return linked(anchor, again, rows)
    return if (linked) EventPlace.Gone else EventPlace.Unknown
  }

  private fun linked(anchor: EventAnchor, found: CalendarRows.Instance, rows: CalendarRows): EventPlace {
    val link = link(found.eventId, found.begin, rows)
    return at(anchor.copy(eventId = link.first, original = link.second, series = link.third), found.title, found.begin, found.end, found.allDay)
  }

  /** The series, the original beginning and whether it is one, for the occurrence of [eventId] at [begin]. */
  private fun link(eventId: Long, begin: Long, rows: CalendarRows): Triple<Long, Long, Boolean> {
    val row = rows.event(eventId) ?: return Triple(eventId, begin, false)
    return if (row.originalId != null && row.originalBegin != null) Triple(row.originalId, row.originalBegin, true) else Triple(eventId, begin, row.recurring)
  }

  /** The anchor for [event], just read from the calendar. */
  fun anchor(event: Occurrence, fromEnd: Boolean, minutes: Int, rows: CalendarRows): EventAnchor {
    val (id, original, series) = runCatching { link(event.id, event.begin, rows) }.getOrDefault(Triple(event.id, event.begin, event.series))
    return EventAnchor(id, original, event.begin, event.end, event.title.take(EventAnchor.MAX_TITLE), series, fromEnd, minutes)
  }

  /** An event turned into one of all day has no hour to follow: the reminder keeps its own. */
  private fun at(anchor: EventAnchor, title: String, begin: Long, end: Long, allDay: Boolean): EventPlace =
    if (allDay) EventPlace.Unknown else EventPlace.Found(anchor.copy(begin = begin, end = maxOf(begin, end), title = title.take(EventAnchor.MAX_TITLE)))

  private fun ofDay(anchor: EventAnchor, rows: CalendarRows, zone: ZoneId): List<CalendarRows.Instance> {
    val date = day(if (anchor.eventId > 0) anchor.original else anchor.begin, zone)
    return rows.instances(date.atStartOfDay(zone).toInstant().toEpochMilli(), date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
  }

  private fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}

/** The reminder with its event, before it is saved. */
internal data class EventReminderDraft(override val text: String, val anchor: EventAnchor) : ReminderDraft {
  /** «Te aviso «mandar la tarea» mañana, mié 23/12, a las 17:45: 15 minutos antes de que empiece «Clase con Juliana» (18:00 a 19:00).» */
  override fun confirmation(now: Long, zone: TimeZone): String {
    val local = local(anchor.at, zone)
    return "Te aviso «$text» ${TimeReminderText.day(local.toLocalDate(), now, zone)} a las ${EventReminders.clock(anchor.at, zone)}: " +
      "${EventReminders.describe(anchor)} (${EventReminders.clock(anchor.begin, zone)} a ${EventReminders.clock(anchor.end, zone)}). Si el evento cambia de hora, el aviso también."
  }

  fun reminder(id: String, zone: ZoneId): TimeReminder = local(anchor.at, TimeZone.getTimeZone(zone)).let {
    TimeReminder(id, text, it.toLocalDate(), ClockTime.Exact(it.hour, it.minute), at = anchor.at, event = anchor)
  }

  private fun local(millis: Long, zone: TimeZone): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), zone.toZoneId())
}

/** Which event an order names, among what the calendar has. Pure. */
internal object EventReminders {
  /** How far ahead the next occurrence is looked for. */
  const val AHEAD_DAYS = 60
  private const val MAX_OPTIONS = 5
  const val EACH = "Todavía no puedo avisarte en cada evento: solo en el próximo. Pedímelo para uno, por ejemplo «avisame 15 minutos antes de la clase con Juliana»."
  const val ALONE = "Ese recordatorio depende de un evento de tu calendario. Pedímelo solo, así te muestro la hora exacta antes de guardarlo."

  sealed interface Choice {
    data class One(val event: Occurrence) : Choice
    data class Several(val events: List<Occurrence>) : Choice
    data class None(val message: String) : Choice
  }

  /** What the calendar is asked for [order]. */
  fun selection(order: ReminderOrder.Event, now: Calendar): CalendarSelection {
    val from = order.date?.let { CalendarSelection.day(it, now) } ?: now
    val until = (from.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, if (order.date == null) AHEAD_DAYS + 1 else 1) }
    return CalendarSelection(title = order.event.takeUnless(EventReminderParser::anyEvent), from = CalendarSelection.iso(from), until = CalendarSelection.iso(until))
  }

  /** The next occurrence of the only event that fits; several with different names are asked. */
  fun choose(order: ReminderOrder.Event, found: List<Occurrence>, now: Long, zone: TimeZone): Choice {
    val wanted = PhoneCommandParser.normalize(order.event)
    val timed = found.filter { !it.allDay }
    val ahead = timed.filter { edge(it, order) > now }.sortedBy { it.begin }
    if (ahead.isEmpty()) return Choice.None(when {
      timed.isEmpty() && found.isNotEmpty() -> "«${found.first().title}» es de todo el día: no tiene una hora para avisarte. No guardé nada."
      order.date != null -> "No encontré «${order.event}» ese día en tu calendario. No guardé nada."
      else -> "No encontré «${order.event}» en tu calendario de los próximos $AHEAD_DAYS días. No guardé nada."
    })
    if (EventReminderParser.anyEvent(order.event)) return one(ahead.first(), order, now, zone)
    val names = ahead.groupBy { PhoneCommandParser.normalize(it.title) }
    // «Reunión con Juan» said whole is that one, although there is also «Reunión con Juan y Ana».
    names[wanted]?.takeIf { ' ' in wanted }?.let { return one(it.first(), order, now, zone) }
    if (names.size > 1) return Choice.Several(names.values.map { it.first() }.take(MAX_OPTIONS))
    return one(ahead.first(), order, now, zone)
  }

  /** [event], unless the moment to tell it already passed. */
  fun one(event: Occurrence, order: ReminderOrder.Event, now: Long, zone: TimeZone): Choice =
    if (edge(event, order) + order.minutes * 60_000L > now) Choice.One(event)
    else Choice.None("Ese momento ya pasó: «${event.title}» ${if (order.fromEnd) "termina" else "empieza"} ${label(edge(event, order), now, zone)}. No guardé nada.")

  private fun edge(event: Occurrence, order: ReminderOrder.Event) = if (order.fromEnd) event.end else event.begin

  fun question(events: List<Occurrence>, now: Long, zone: TimeZone): String = "Hay más de un evento con ese nombre. ¿Cuál?\n" +
    events.withIndex().joinToString("\n") { (i, event) -> "${i + 1}. ${event.title.ifBlank { "Sin título" }} · ${label(event.begin, now, zone)}" }

  /** The answer to [question]: its number, its name or its day; null when it says none or more than one. */
  fun reply(events: List<Occurrence>, text: String, zone: TimeZone): Occurrence? {
    val said = PhoneCommandParser.normalize(text)
    PhoneCommandParser.choiceIndex(said)?.let { return events.getOrNull(it) }
    val words = said.split(' ')
    events.filter { CalendarTitles.matches(it.title, said) }.let { if (it.size == 1) return it.single() }
    return events.filter { WeatherIntentParser.weekdays[Calendar.getInstance(zone).apply { timeInMillis = it.begin }.get(Calendar.DAY_OF_WEEK) - 1] in words }.singleOrNull()
  }

  /** «15 minutos antes de que empiece «Clase con Juliana»». */
  fun describe(anchor: EventAnchor): String {
    val edge = "${if (anchor.fromEnd) "termine" else "empiece"} «${anchor.title.ifBlank { "Sin título" }}»"
    return when {
      anchor.minutes == 0 -> "cuando $edge"
      anchor.minutes < 0 -> "${length(-anchor.minutes)} antes de que $edge"
      else -> "${length(anchor.minutes)} después de que $edge"
    }
  }

  fun length(minutes: Int): String = when {
    minutes == 1 -> "un minuto"
    minutes == 30 -> "media hora"
    minutes == 60 -> "una hora"
    minutes == 90 -> "una hora y media"
    minutes % 60 == 0 -> "${minutes / 60} horas"
    else -> "$minutes minutos"
  }

  fun clock(millis: Long, zone: TimeZone): String = Instant.ofEpochMilli(millis).atZone(zone.toZoneId()).let { ClockTime.Exact(it.hour, it.minute).canonical() }

  private fun label(millis: Long, now: Long, zone: TimeZone) =
    "${TimeReminderText.day(Instant.ofEpochMilli(millis).atZone(zone.toZoneId()).toLocalDate(), now, zone)} a las ${clock(millis, zone)}"
}

internal sealed interface EventReminderRequest {
  data class Create(val order: ReminderOrder.Event) : EventReminderRequest
  /** Asked and not possible: [message] says why. */
  data class Unavailable(val message: String) : EventReminderRequest
}

/**
 * «Recordame mandar la tarea 15 minutos antes de la clase con Juliana», «avisame cuando termine la reunión con Juan».
 * Only the words: the event is looked for later. An event without a name («cuando termine la reunión») stays a reminder
 * by state ([UserReminderParser]); a length before an hour or an action is nobody's here. Pure.
 */
internal object EventReminderParser {
  private const val VERB = "(?:recordame|recordamelo|acordame|avisame|hace(?:me)? (?:acordar|recordar)(?:me)?)"
  private const val START = "empiece|arranque|comience|empezar|arrancar|comenzar"
  private const val END = "termine|se termine|acabe|salga de|terminar|acabar|salir de"
  /** 1 length, 2 before or after, 3 edge, 4 edge after «cuando». */
  private const val WHEN = "(?:(${CommandDuration.PATTERN}) (antes|despues) (?:de que ($START|$END) |de(?=l) ?|de )|(?:cuando|apenas|ni bien|en cuanto|al|cada vez que) ($START|$END) )"
  private val verbThenWhen = Regex("^(?:por favor )?$VERB,? $WHEN(.+?)(?:(?:, (?:que |de )?|: ?| que )(.+))?$")
  private val whenThenVerb = Regex("^$WHEN(.+?),? (?:por favor )?$VERB,? (?:que |de )?(.+)$")
  private val textThenWhen = Regex("^(?:por favor )?$VERB,? (?:que |de )?(.+?),? $WHEN(.+)$")

  private const val NOUN = "(?:reunion|evento|clase|turno|consulta|cita|entrevista|examen|curso|taller|llamada|videollamada|charla|partido|almuerzo|cena|cumpleanos|cumple|ensayo|sesion|parcial|final)"
  private val article = Regex("^(?:l |la |el |mi |una |un )")
  private val each = Regex("^(?:cada |tod[ao]s? l[ao]s |l[ao]s |mis )")
  private val next = Regex("^proxim[oa] | que viene$| proxim[oa]$")
  private val startsWithNoun = Regex("^$NOUN(?![a-z0-9])")
  private val any = Regex("^(?:evento|compromiso)$")

  fun anyEvent(event: String) = any.matches(PhoneCommandParser.normalize(event))

  fun parse(text: String, now: Calendar = Calendar.getInstance()): EventReminderRequest? {
    val folded = FoldedRequest.of(text)
    val source = folded.text.trimEnd('.', '!', '?', ' ')
    fun body(match: MatchResult, group: Int) = match.groups[group]?.let { UserReminderParser.clean(folded.capture(it.range)) }.orEmpty()
    val (match, at, reminder) = verbThenWhen.matchEntire(source)?.let { Triple(it, 1, body(it, 6)) }
      ?: whenThenVerb.matchEntire(source)?.let { Triple(it, 1, body(it, 6)) }
      ?: textThenWhen.matchEntire(source)?.let { Triple(it, 2, body(it, 1)) } ?: return null
    // Its own «cuando termine…» is no condition; one in the rest is.
    if (RequestSafetyPolicy.hasCondition(reminder) || RequestSafetyPolicy.hasCondition(match.groupValues[at + 4]) ||
      RequestSafetyPolicy.refusal(reminder)?.reason == RejectionReason.UNSAFE_OR_HYPOTHETICAL) return null
    fun said(group: Int) = match.groupValues[at + group - 1]
    val timed = said(1).isNotEmpty()
    val seconds = if (timed) CommandDuration.seconds(said(1)) ?: return null else 0
    if (seconds % 60 != 0 || seconds / 60 > EventAnchor.MAX_MINUTES) return null
    val eventRange = match.groups[at + 4]!!.range
    var event = source.substring(eventRange)
    val start = eventRange.first
    val every = each.containsMatchIn(event) || "cada vez que" in source.substring(0, start)
    val determined = article.containsMatchIn(event) || startsWithNoun.containsMatchIn(event) || each.containsMatchIn(event)
    // «Antes de salir», «antes de las 8»: not an event.
    if (!determined || Regex("^(?:las? |l |el )?(?:[0-9]|(?:una|mediodia|medianoche|manana|tarde|noche|madrugada)$)").containsMatchIn(event) || Regex("^l[ao]s (?:${ClockTime.PATTERN})$").matches(event)) return null
    var offset = 0
    fun strip(pattern: Regex) { pattern.find(event)?.takeIf { it.range.first == 0 }?.let { offset += it.value.length; event = event.substring(it.value.length) } }
    strip(each); strip(article)
    val dates = CalendarSelectionParser { now }
    val dated = Regex("^(.+?) (?:del? |el )?(${dates.datePattern})$").matchEntire(event)
    val date = dated?.let { dates.date(it.groupValues[2], now) ?: return null }?.let(CalendarSelection::iso)
    if (dated != null) event = dated.groupValues[1]
    strip(next)
    next.find(event)?.let { event = event.substring(0, it.range.first) }
    event = event.trim(' ', ',')
    if (event.isEmpty()) return null
    val named = event.contains(' ') || date != null
    if (!timed && (!startsWithNoun.containsMatchIn(event) || !named)) return null
    if (every) return EventReminderRequest.Unavailable(EventReminders.EACH)
    // As it was said, with its accents.
    val written = UserReminderParser.clean(folded.capture(start + offset until start + offset + event.length))
    val edge = said(3).ifEmpty { said(4) }
    return EventReminderRequest.Create(ReminderOrder.Event(reminder.take(UserReminderParser.MAX_TEXT), written, Regex(END).matches(edge),
      (seconds / 60).let { if (said(2) == "antes") -it else it }, date))
  }

  /** Whether nothing of the request is left inside the text or the name. */
  fun whole(order: ReminderOrder.Event): Boolean = CompleteReading.text(order.text) && CompleteReading.text(order.event) &&
    (order.text.isEmpty() || CompleteReading.reminder(TimeReminderDraft(order.text, LocalDate.MIN, ClockTime.Exact(0, 0))))
}
