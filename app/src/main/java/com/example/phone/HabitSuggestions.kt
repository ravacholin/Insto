package com.example.phone

import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * «Sugerencias según tus hábitos» (1.39.0): up to [MAX] chips computed on the phone from the panel's journal of the
 * last [WINDOW_DAYS] days. Pure: the caller passes the journal's entries and what the phone is doing now; nothing is
 * sent, logged or backed up (only the keys of «No sugerir esto»).
 *
 * A candidate is an action that ended in «Hecho» or «Se lo pasé a la app», repeated on at least [MIN_DAYS] different
 * days within [SLACK_MINUTES] of the current time, counting weekdays and weekends apart. Equivalent orders are one:
 * the same alarm or timer; a volume or a brightness within [TOLERANCE] points.
 */
object HabitSuggestions {
  const val WINDOW_DAYS = 28
  const val MIN_DAYS = 3
  const val SLACK_MINUTES = 60
  const val TOLERANCE = 10
  const val MAX = 3
  const val SLOT_MINUTES = 15
  /** An event that starts within this many minutes suggests «No molestar hasta» its end. */
  const val EVENT_LEAD_MINUTES = 30
  private const val DAY = 86_400_000L
  private val keyShape = Regex("[a-z0-9_.:-]{1,80}")
  private const val MAX_MUTED = 200

  /** [PROACTIVE] (1.46.0): the scene suggested by context, still valid, above the habits ([ProactiveScheduler.chip]). */
  enum class Kind { HABIT, EVENT, BRIEFING, PROACTIVE }

  /** A chip. [command] is null only for «¿Cómo viene el día?» ([Kind.BRIEFING]), which is a read. */
  data class Suggestion(val key: String, val label: String, val command: PhoneCommand?, val kind: Kind)

  /** The next event of the calendar, if it starts soon. */
  data class Event(val title: String, val begin: Long, val end: Long)

  /** What the phone is doing now, read off the main thread by the caller. */
  data class Now(
    val at: Long,
    val zone: TimeZone = TimeZone.getDefault(),
    /** [android.app.AlarmManager.getNextAlarmClock]'s trigger time, if any. */
    val nextAlarm: Long? = null,
    /** Temporary modes Insto has on now. */
    val activeModes: Set<ModeKind> = emptySet(),
    val nextEvent: Event? = null,
    /** Days (yyyy-MM-dd) «¿Cómo viene el día?» was asked, for the morning chip. */
    val briefingDays: Set<String> = emptySet(),
    val muted: Set<String> = emptySet(),
  )

  fun suggest(entries: List<PanelHistory.Entry>, now: Now): List<Suggestion> {
    val out = ArrayList<Suggestion>()
    contextual(now).forEach { if (it.key !in now.muted) out += it }
    for (candidate in candidates(entries, now)) {
      if (out.size >= MAX) break
      if (candidate.key in now.muted || out.any { it.key == candidate.key }) continue
      out += candidate
    }
    return out.take(MAX)
  }

  /** The chips that come from the moment, not from the journal: a meeting about to start, the morning briefing. */
  internal fun contextual(now: Now): List<Suggestion> = buildList {
    now.nextEvent?.takeIf { it.begin > now.at && it.begin - now.at <= EVENT_LEAD_MINUTES * 60_000L && it.end > it.begin }?.let { event ->
      if (ModeKind.DND !in now.activeModes) {
        val seconds = ((event.end - now.at) / 1000).toInt().coerceAtLeast(60)
        add(Suggestion("event.dnd", "No molestar hasta las ${clock(event.end, now.zone)}",
          PhoneCommand.TemporaryMode(ModeKind.DND, seconds, deadlineMillis = event.end), Kind.EVENT))
      }
    }
    val hour = calendar(now.at, now.zone).get(Calendar.HOUR_OF_DAY)
    if (hour in 5..11 && habitualBriefing(now)) add(Suggestion("briefing", "¿Cómo viene el día?", null, Kind.BRIEFING))
  }

  /** The briefing was asked on [MIN_DAYS] or more of the last [WINDOW_DAYS] mornings. */
  private fun habitualBriefing(now: Now): Boolean {
    val since = now.at - WINDOW_DAYS * DAY
    return now.briefingDays.count { day -> dayStart(day, now.zone)?.let { it >= since - DAY } == true } >= MIN_DAYS
  }

  /** The journal's candidates, best first (more days, then more recent). */
  internal fun candidates(entries: List<PanelHistory.Entry>, now: Now): List<Suggestion> {
    val since = now.at - WINDOW_DAYS * DAY
    val minute = minuteOfDay(now.at, now.zone)
    val weekend = weekend(now.at, now.zone)
    val usable = entries.filter { it.at in since..now.at && eligible(it.command) }
    // Equivalent orders together; the newest first in each group.
    val groups = cluster(usable.sortedByDescending { it.at })
    return groups.mapNotNull { group ->
      val latest = group.first()
      // The last time it ended in «No se pudo» (or was left unsure): not suggested.
      if (!ActionRepeatPolicy.finished(latest)) return@mapNotNull null
      val near = group.filter { ActionRepeatPolicy.finished(it) && near(minuteOfDay(it.at, now.zone), minute) &&
        weekend(it.at, now.zone) == weekend }
      val days = near.map { dayOf(it.at, now.zone) }.toSet()
      if (days.size < MIN_DAYS) return@mapNotNull null
      val command = near.first().command
      if (alreadyThere(command, now)) return@mapNotNull null
      Triple(days.size, near.first().at, Suggestion(key(command), label(command, near.first().summary), command, Kind.HABIT))
    }.sortedWith(compareByDescending<Triple<Int, Long, Suggestion>> { it.first }.thenByDescending { it.second }).map { it.third }
  }

  /**
   * Never a call, a message, a file, a delete, a routine or anything to or from Instinct; only what «otra vez» could
   * repeat ([ActionRepeatPolicy.repeatable]) and is an action (not a chain's own row: each step is its own order).
   */
  fun eligible(command: PhoneCommand): Boolean {
    if (!ActionRepeatPolicy.repeatable(command)) return false
    return when (command) {
      is PhoneCommand.Dial, is PhoneCommand.SavePlace, is PhoneCommand.Stopwatch -> false
      is PhoneCommand.Platform -> command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON,
        PlatformAction.DND_ON, PlatformAction.DND_OFF, PlatformAction.BRIGHTNESS, PlatformAction.BATTERY, PlatformAction.CALENDAR_AGENDA,
        PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST)
      is PhoneCommand.CalendarEvent -> false
      else -> true
    }
  }

  /** An alarm already set at that time, or a temporary mode already on: nothing to suggest. */
  private fun alreadyThere(command: PhoneCommand, now: Now): Boolean = when (command) {
    is PhoneCommand.Alarm -> now.nextAlarm?.let { next ->
      val c = calendar(next, now.zone)
      c.get(Calendar.HOUR_OF_DAY) == command.hour && c.get(Calendar.MINUTE) == command.minute
    } == true
    is PhoneCommand.TemporaryMode -> command.kind in now.activeModes
    is PhoneCommand.Platform -> command.action == PlatformAction.DND_ON && ModeKind.DND in now.activeModes ||
      command.action == PlatformAction.SILENT_ON && ModeKind.SILENT in now.activeModes
    else -> false
  }

  /** Groups equivalent orders: equal ones, and volumes or brightnesses within [TOLERANCE] of the group's newest. */
  internal fun cluster(newestFirst: List<PanelHistory.Entry>): List<List<PanelHistory.Entry>> {
    val groups = ArrayList<MutableList<PanelHistory.Entry>>()
    for (entry in newestFirst) {
      val group = groups.firstOrNull { equivalent(it.first().command, entry.command) }
      if (group != null) group += entry else groups += mutableListOf(entry)
    }
    return groups
  }

  internal fun equivalent(a: PhoneCommand, b: PhoneCommand): Boolean = when {
    a is PhoneCommand.Alarm && b is PhoneCommand.Alarm -> a.hour == b.hour && a.minute == b.minute && a.days == b.days
    a is PhoneCommand.Timer && b is PhoneCommand.Timer -> a.seconds == b.seconds
    a is PhoneCommand.Volume && b is PhoneCommand.Volume -> a.operation == b.operation &&
      (a.operation != VolumeOp.SET || kotlin.math.abs(a.percent - b.percent) <= TOLERANCE)
    a is PhoneCommand.Platform && b is PhoneCommand.Platform && a.action == PlatformAction.BRIGHTNESS && b.action == PlatformAction.BRIGHTNESS ->
      kotlin.math.abs((a.percent ?: 0) - (b.percent ?: 0)) <= TOLERANCE
    a is PhoneCommand.TemporaryMode && b is PhoneCommand.TemporaryMode -> a.kind == b.kind && a.seconds == b.seconds &&
      (a.kind != ModeKind.MEDIA_VOLUME || kotlin.math.abs(a.percent - b.percent) <= TOLERANCE)
    else -> a == b
  }

  /**
   * A short, stable key for «No sugerir esto»: the kind and its value, never free text («alarm:07:00», «volume:30»). An
   * order with words of its own (an app, a search) is a digest of them.
   */
  fun key(command: PhoneCommand): String = when (command) {
    is PhoneCommand.Alarm -> "alarm:%02d%02d".format(Locale.ROOT, command.hour, command.minute) +
      if (command.days.isEmpty()) "" else ":" + command.days.sorted().joinToString("")
    is PhoneCommand.Timer -> "timer:${command.seconds}"
    is PhoneCommand.Volume -> "volume:" + command.operation.name.lowercase(Locale.ROOT) +
      if (command.operation == VolumeOp.SET) ":" + (command.percent + 5) / 10 * 10 else ""
    is PhoneCommand.Torch -> "torch:${command.enabled}"
    is PhoneCommand.TemporaryMode -> "mode:${command.kind.name.lowercase(Locale.ROOT)}:${command.seconds}"
    is PhoneCommand.Platform -> "platform:${command.action.name.lowercase(Locale.ROOT)}" +
      if (command.action == PlatformAction.BRIGHTNESS) ":" + ((command.percent ?: 0) + 5) / 10 * 10 else ""
    is PhoneCommand.Media -> "media:${command.operation.name.lowercase(Locale.ROOT)}"
    else -> "cmd:" + digest(runCatching { PhoneCommandCodec.encode(command).toString() }.getOrDefault(command.toString()))
  }

  private fun label(command: PhoneCommand, summary: String): String = when (command) {
    is PhoneCommand.Alarm, is PhoneCommand.Timer, is PhoneCommand.TemporaryMode, is PhoneCommand.Volume, is PhoneCommand.Torch ->
      CompoundChainPolicy.label(command)
    else -> summary.trim().take(40).ifBlank { CompoundChainPolicy.label(command) }
  }

  // «No sugerir esto» as stored: keys joined by «|».
  fun decodeMuted(stored: String?): Set<String> =
    stored.orEmpty().split('|').filter { keyShape.matches(it) }.take(MAX_MUTED).toSet()

  fun encodeMuted(keys: Set<String>): String = keys.filter { keyShape.matches(it) }.takeLast(MAX_MUTED).joinToString("|")

  /** A backup's value: only keys, nothing else. */
  fun validMuted(value: String): Boolean =
    value.length <= MAX_MUTED * 81 && (value.isEmpty() || value.split('|').all { keyShape.matches(it) })

  /** The cache's slot: the suggestions are recomputed every [SLOT_MINUTES] at most. */
  fun slot(at: Long): Long = at / (SLOT_MINUTES * 60_000L)

  private fun near(a: Int, b: Int): Boolean {
    val d = kotlin.math.abs(a - b)
    return minOf(d, 24 * 60 - d) <= SLACK_MINUTES
  }

  private fun calendar(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }
  private fun minuteOfDay(at: Long, zone: TimeZone) = calendar(at, zone).let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
  private fun weekend(at: Long, zone: TimeZone) = calendar(at, zone).get(Calendar.DAY_OF_WEEK).let { it == Calendar.SATURDAY || it == Calendar.SUNDAY }
  fun dayOf(at: Long, zone: TimeZone): String = calendar(at, zone).let {
    "%04d-%02d-%02d".format(Locale.ROOT, it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
  }
  private fun dayStart(day: String, zone: TimeZone): Long? = runCatching {
    val (y, m, d) = day.split('-').map(String::toInt)
    Calendar.getInstance(zone).apply { clear(); set(y, m - 1, d) }.timeInMillis
  }.getOrNull()
  private fun clock(at: Long, zone: TimeZone) = calendar(at, zone).let { "%d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }

  private fun digest(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
}
