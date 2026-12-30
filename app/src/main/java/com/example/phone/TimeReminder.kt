package com.example.phone

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.94.0: a reminder at a time. It keeps the local date and hour the person chose, never an instant, so a change of
 * zone moves the instant and not the hour. [date] is the occurrence still to be told; with [days] (1 is Sunday) it goes
 * on to the next one. [at] is for «Recordarme en 10 min» (ten minutes are the same in every zone) and, 1.106.0, for one
 * that hangs from an [event] of the calendar, which has its instant too.
 *
 * 1.114.0: it may also repeat on a day of every month and at several hours of its days. [date] and [time] together are the
 * occurrence still to be told, and the rest of the rule says which one comes after it.
 */
internal data class TimeReminder(
  val id: String,
  val text: String,
  val date: LocalDate,
  val time: ClockTime.Exact,
  val days: Set<Int> = emptySet(),
  val at: Long? = null,
  /** Told once, before, at or after this event, and moved with it. */
  val event: EventAnchor? = null,
  /** The day of every month, 1 to 31; a month without it is told on its last day. */
  val monthDay: Int? = null,
  /** All its hours, in the order they were said, when it has more than one; [time] is one of them. */
  val times: List<ClockTime.Exact> = emptyList(),
) {
  val repeats: Boolean get() = days.isNotEmpty() || monthDay != null
  val hours: List<ClockTime.Exact> get() = times.ifEmpty { listOf(time) }

  /** An hour skipped by a clock change is told right after it; a repeated one, the first time. */
  fun instant(zone: ZoneId): Long = at ?: date.atTime(time.hour, time.minute).atZone(zone).toInstant().toEpochMilli()

  fun local(zone: ZoneId): LocalDateTime =
    at?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) } ?: date.atTime(time.hour, time.minute)

  private fun repeatsOn(day: LocalDate): Boolean =
    if (monthDay != null) day.dayOfMonth == minOf(monthDay, day.lengthOfMonth()) else calendarDay(day) in days

  /** Every occurrence of the rule on [day], in the order they are told, whichever is the pending one. */
  private fun on(day: LocalDate, zone: ZoneId): List<TimeReminder> =
    if (!repeatsOn(day)) emptyList() else hours.map { copy(date = day, time = it) }.sortedBy { it.instant(zone) }

  fun occurrencesOf(day: LocalDate, zone: ZoneId): List<Long> = on(day, zone).map { it.instant(zone) }
  /**
   * When it is told on [day]. One that repeats has its occurrences from the pending one on: [date] and [time] are only
   * the next one.
   */
  fun occurrences(day: LocalDate, zone: ZoneId): List<Long> = when {
    repeats -> if (day < date) emptyList() else occurrencesOf(day, zone).filter { it >= instant(zone) }
    else -> listOf(instant(zone)).filter { local(zone).toLocalDate() == day }
  }

  /** This one that repeats at its first occurrence after [after]. */
  fun next(after: Long, zone: ZoneId): TimeReminder {
    val today = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
    return (0L..HORIZON).asSequence().flatMap { on(today.plusDays(it), zone) }.first { it.instant(zone) > after }
  }

  /** At its latest occurrence not after [now], from the pending one on: a phone off for three days tells one, not three. */
  fun lastDue(now: Long, zone: ZoneId): TimeReminder {
    if (!repeats) return this
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val pending = instant(zone)
    return (0L..HORIZON).asSequence().map(today::minusDays).takeWhile { it >= date }.flatMap { on(it, zone).asReversed() }
      .firstOrNull { it.instant(zone) in pending..now } ?: this
  }

  /** The same reminder saved twice; for one that repeats, which occurrence is next does not matter. */
  fun sameAs(other: TimeReminder): Boolean = rule() == other.rule()

  private fun rule(): TimeReminder {
    val sorted = hours.sortedBy { it.canonical() }
    return copy(id = "", date = if (repeats) LocalDate.MIN else date, time = sorted.first(), times = sorted, event = event?.unlinked())
  }

  /** This one on [anchor], where its event is now. */
  fun movedTo(anchor: EventAnchor, zone: ZoneId): TimeReminder = LocalDateTime.ofInstant(Instant.ofEpochMilli(anchor.at), zone).let {
    if (anchor == event) this else copy(date = it.toLocalDate(), time = ClockTime.Exact(it.hour, it.minute), at = anchor.at, event = anchor)
  }

  /** This reminder once the occurrence at [due] was told: null when it was the only time. */
  fun afterTelling(due: Long, zone: ZoneId): TimeReminder? = if (repeats) next(due, zone) else null

  fun encode(): JSONObject = JSONObject().put("id", id).put("text", text).put("date", date.toString()).put("time", time.canonical())
    .put("days", JSONArray(days.sorted())).apply { at?.let { put("at", it) }; event?.let { put("event", it.encode()) }
      // Only with what they say: a reminder without them is written as always.
      monthDay?.let { put("monthDay", it) }; if (times.isNotEmpty()) put("times", JSONArray(times.map { it.canonical() })) }

  companion object {
    /** Days to look ahead or behind: a month has at most 31. */
    private const val HORIZON = 62L
    private val clock = Regex("([01][0-9]|2[0-3]):([0-5][0-9])")
    private fun clock(text: String) = clock.matchEntire(text)!!.let { ClockTime.Exact(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
    private fun calendarDay(date: LocalDate) = date.dayOfWeek.value % 7 + 1

    /** Throws on anything Insto would not have saved. */
    fun decode(json: JSONObject): TimeReminder {
      val days = json.getJSONArray("days").let { array -> List(array.length()) { array.getInt(it) } }
      val reminder = TimeReminder(json.getString("id"), json.getString("text"), LocalDate.parse(json.getString("date")),
        clock(json.getString("time")), days.toSet(),
        if (json.has("at")) json.getLong("at") else null, if (json.has("event")) EventAnchor.decode(json.getJSONObject("event")) else null,
        if (json.has("monthDay")) json.getInt("monthDay") else null,
        if (json.has("times")) json.getJSONArray("times").let { array -> List(array.length()) { clock(array.getString(it)) } } else emptyList())
      require(reminder.id.isNotBlank() && reminder.text.isNotBlank() && reminder.text.length <= UserReminderParser.MAX_TEXT)
      require(reminder.days.all { it in 1..7 } && (reminder.at == null || !reminder.repeats))
      require(reminder.monthDay == null || reminder.monthDay in 1..31 && reminder.days.isEmpty())
      require(reminder.times.isEmpty() || reminder.repeats && reminder.times.size in 2..24 &&
        reminder.times.toSet().size == reminder.times.size && reminder.time in reminder.times)
      require(reminder.event == null || reminder.at != null)
      require(reminder.date.year in 2000..9999)
      return reminder
    }

    /**
     * What a backup brings back at [now]: one that repeats starts at its next occurrence and a single one that already
     * passed stays out. An event's number is only its own phone's: one that hangs from an event looks for it again by
     * its title and time, and keeps its hour when it is not there.
     */
    fun restorable(items: List<TimeReminder>, now: Long, zone: ZoneId): List<TimeReminder> = items.mapNotNull { item ->
      if (item.repeats) item.next(now, zone) else item.takeIf { it.instant(zone) > now }?.copy(event = item.event?.unlinked())
    }
  }
}

/**
 * The reminders at a time: their file, when each one is told and the single alarm for the next one. Without Android, so
 * the tests move the clock, the zone and the process. Every call works under the file's lock.
 *
 * Told once: the notice is shown first and the file is written after it. If the process dies in between, the reminder is
 * still due, but its notice is on screen ([Notices.showing]) or the person dismissed it ([told]), so it is only written.
 */
internal class TimeReminderBook(
  private val file: File,
  private val notices: Notices,
  /** Arms the one alarm, or takes it away with null. */
  private val arm: (Long?) -> Unit,
  private val clock: () -> Long,
  private val zone: () -> ZoneId,
  /** 1.98.0: the reminders changed, for the copy Android's backup takes. */
  private val changed: () -> Unit = {},
  /** 1.106.0: where the event of a reminder is now. */
  private val locate: (EventAnchor) -> EventPlace = { EventPlace.Unknown },
) {
  interface Notices {
    /** Whether the notice of [reminder]'s occurrence at [due] is still on screen; of one on an event, whatever hour it was told for. */
    fun showing(reminder: TimeReminder, due: Long): Boolean
    /** Shows it; false when Android does not let Insto. */
    fun show(reminder: TimeReminder, due: Long): Boolean
    /** The same for one whose event is no longer in the calendar: it says so. */
    fun showWithoutEvent(reminder: TimeReminder, due: Long): Boolean = show(reminder, due)
  }

  fun all(): List<TimeReminder> = synchronized(DurableFiles.lockFor(file)) { DurableRecords.read(file, ::decode) }

  /** False when there is no room for another. Throws when it could not be written. */
  fun add(reminder: TimeReminder): Boolean = add(listOf(reminder))

  /** All of [reminders] or none. */
  fun add(reminders: List<TimeReminder>): Boolean = change { list -> (list + reminders).takeIf { it.size <= MAX } }

  fun remove(id: String): Boolean = change { list -> list.filter { it.id != id }.takeIf { it.size < list.size } }

  /** [items] as they are; with [replace], instead of the current ones. What is already there is not repeated. */
  fun put(items: List<TimeReminder>, replace: Boolean, max: Int = MAX): Boolean = change { list ->
    val kept = if (replace) emptyList() else list
    val fresh = items.filter { item -> kept.none { it.id == item.id || it.sameAs(item) } }
    (kept + fresh).takeIf { it.size <= max }
  }

  /**
   * «Recordarme en 10 min» on the notice of [id] at [due]. Its id comes from that notice, so pressing twice saves one.
   * The limit does not apply: the person already had this one.
   */
  fun snooze(id: String, text: String, due: Long, minutes: Int) {
    val now = clock()
    val snoozed = "${id.substringBefore(SNOOZED)}$SNOOZED$due"
    change { list ->
      val at = now + minutes * 60_000L
      val local = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone())
      val told = tell(list, id, due)
      if (told.any { it.id == snoozed }) told
      else told + TimeReminder(snoozed, text, local.toLocalDate(), ClockTime.Exact(local.hour, local.minute), at = at)
    }
  }

  /** The person closed the notice of [id] at [due]: it was told, even if the process died before writing it. */
  fun told(id: String, due: Long) { change { list -> tell(list, id, due).takeIf { it != list } } }

  /** Only the occurrence at [due] is over: one of a later hour is still to be told. */
  private fun tell(list: List<TimeReminder>, id: String, due: Long): List<TimeReminder> =
    list.mapNotNull { if (it.id == id && (it.event != null || it.instant(zone()) <= due)) it.afterTelling(due, zone()) else it }

  /**
   * Tells what is due and arms the next one: on the alarm, after a boot, an update, a clock, zone or permission change
   * and when Insto opens. What cannot be shown stays due for the next of these. Returns how many were told.
   *
   * 1.106.0: those on an event follow it first, so one that moved later is armed again and not told. Once told, or with
   * its notice on screen, it is over: moving the event afterwards never tells it again.
   */
  fun refresh(): Int {
    // The calendar is read before the lock: it may take its time.
    val places = all().mapNotNull { it.event }.distinct().associateWith(locate)
    return synchronized(DurableFiles.lockFor(file)) { refresh(places) }
  }

  private fun refresh(places: Map<EventAnchor, EventPlace>): Int {
    val now = clock()
    val here = zone()
    var list = DurableRecords.readForUpdate(file, ::decode)
    var shown = 0
    var failure: Throwable? = null
    // A write that fails (a full disk) does not silence the rest: its notice on screen says it was told.
    fun keep(changed: List<TimeReminder>) { list = changed; runCatching { write(changed) }.onFailure { failure = it } }
    try {
      for (stored in list) {
        var reminder = stored
        val place = stored.event?.let { places[it] ?: EventPlace.Unknown }
        if (place != null) {
          if (notices.showing(stored, stored.instant(here))) { keep(list.filter { it.id != stored.id }); continue }
          if (place is EventPlace.Found) reminder = stored.movedTo(place.anchor, here)
          if (reminder != stored) keep(list.map { if (it.id == stored.id) reminder else it })
        }
        if (reminder.instant(here) > now) {
          // The clock was far ahead for a while and came back: the next occurrence is never more than a week away, or a month.
          if (reminder.repeats && reminder.date > Instant.ofEpochMilli(now).atZone(here).toLocalDate().plusDays(if (reminder.monthDay != null) 31 else 7))
            keep(list.map { if (it.id == reminder.id) it.next(now, here) else it })
          continue
        }
        val occurrence = reminder.lastDue(now, here)
        val due = occurrence.instant(here)
        if (!notices.showing(occurrence, due)) {
          if (!(if (place == EventPlace.Gone) notices.showWithoutEvent(occurrence, due) else notices.show(occurrence, due))) continue
          shown++
        }
        // One by one: what was told is written before the next is shown.
        keep(list.mapNotNull { if (it.id == reminder.id) it.afterTelling(now, here) else it })
      }
    } finally { arm(next(list, now, here)) }
    failure?.let { throw it }
    return shown
  }

  /** One that repeats and could not be shown still has its next occurrence. */
  private fun next(list: List<TimeReminder>, now: Long, here: ZoneId): Long? = list.mapNotNull { reminder ->
    reminder.instant(here).takeIf { it > now } ?: if (reminder.repeats) reminder.next(now, here).instant(here) else null
  }.minOrNull()

  /** Reads, applies [edit] and writes; false when it returns null. The alarm follows what was written. */
  private fun change(edit: (List<TimeReminder>) -> List<TimeReminder>?): Boolean = synchronized(DurableFiles.lockFor(file)) {
    val list = edit(DurableRecords.readForUpdate(file, ::decode)) ?: return@synchronized false
    write(list)
    arm(next(list, clock(), zone()))
    true
  }

  private fun write(list: List<TimeReminder>) {
    DurableFiles.writeAtomically(file, JSONArray(list.map(TimeReminder::encode)).toString())
    changed()
  }

  /** 1.98.0: as they are on disk, for a copy: nothing is set aside or recovered. Null without a file; throws when it cannot be read. */
  fun stored(): List<TimeReminder>? = if (file.exists()) decode(file.readText()).healthy else null

  private fun decode(text: String) = DurableRecords.of(JSONArray(text), record = TimeReminder::decode)

  companion object {
    const val FILE = "time-reminders.json"
    const val MAX = 100
    private const val SNOOZED = "~"
  }
}
