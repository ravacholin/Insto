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

  /**
   * [PROACTIVE] (1.46.0): the scene suggested by context, still valid, above the habits ([ProactiveScheduler.chip]).
   * [CONTEXT] (1.47.0): a rule of the moment that needs no history (headphones just connected).
   */
  enum class Kind { HABIT, EVENT, BRIEFING, PROACTIVE, CONTEXT }

  /**
   * A chip. [command] is null only for «¿Cómo viene el día?» ([Kind.BRIEFING]), which is a read. [reason] (1.47.0) is
   * why it is suggested now, shown on a long press: Ambient explains itself.
   */
  data class Suggestion(val key: String, val label: String, val command: PhoneCommand?, val kind: Kind, val reason: String? = null)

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
    /**
     * Ambient (1.47.0): the circumstances read now ([com.example.ambient.AmbientSignals]) and what was learned. Null
     * circumstances (Ambient unavailable) keep the 1.39 behaviour: the journal and the clock only.
     */
    val circumstances: com.example.ambient.Circumstances? = null,
    val ambient: com.example.ambient.AmbientModel.State = com.example.ambient.AmbientModel.State(),
    /** Insto saw a media session before, so «Seguir escuchando» has something to resume. */
    val lastMediaKnown: Boolean = false,
    /** Silence and «No molestar» can be set (the notification policy access is granted). */
    val quietAllowed: Boolean = true,
  ) {
    val tags: Set<com.example.ambient.Tag> get() = circumstances?.tags.orEmpty()
  }

  /**
   * At most [MAX] chips, in this order: the moment's rules (an event about to start, the morning briefing), what
   * Ambient learned for these circumstances, the headphones rule, then the journal's time habits. Never two of the
   * same family (two ways of silencing, two ways of playing music), never one muted, snoozed or dismissed again and
   * again ([com.example.ambient.AmbientModel.suppressed]), never one already in effect or not allowed now. 1.62.0:
   * never two chips that read the same ([sameLabel]): the one offered first, the better ranked, stays.
   */
  fun suggest(entries: List<PanelHistory.Entry>, now: Now): List<Suggestion> {
    val out = ArrayList<Suggestion>()
    fun offer(candidate: Suggestion) {
      if (out.size >= MAX || candidate.key in now.muted || out.any { it.key == candidate.key || family(it) == family(candidate) }) return
      if (out.any { sameLabel(it.label, candidate.label) }) return
      if (com.example.ambient.AmbientModel.suppressed(now.ambient, candidate.key, now.at)) return
      if (candidate.command != null && (!allowed(candidate.command, now) || alreadyThere(candidate.command, now))) return
      out += candidate
    }
    contextual(now).forEach(::offer)
    learned(entries, now).forEach(::offer)
    headphones(now)?.let(::offer)
    candidates(entries, now).forEach(::offer)
    return out
  }

  /** The chips that come from the moment, not from the journal: an event about to start, the morning briefing. */
  internal fun contextual(now: Now): List<Suggestion> = buildList {
    now.nextEvent?.takeIf { it.begin > now.at && it.begin - now.at <= EVENT_LEAD_MINUTES * 60_000L && it.end > it.begin }?.let { event ->
      val seconds = ((event.end - now.at) / 1000).toInt().coerceAtLeast(60)
      val starts = clock(event.begin, now.zone)
      // A class: silence until it ends (1.47.0); a meeting or another event: «No molestar» until it ends.
      if (com.example.ambient.AmbientRules.eventTag(event.title) == com.example.ambient.Tag.CLASS) {
        if (ModeKind.SILENT !in now.activeModes && ModeKind.DND !in now.activeModes)
          add(Suggestion("event.silent", "Silenciar hasta las ${clock(event.end, now.zone)}",
            PhoneCommand.TemporaryMode(ModeKind.SILENT, seconds, deadlineMillis = event.end), Kind.EVENT, "Tenés una clase a las $starts."))
      } else if (ModeKind.DND !in now.activeModes) {
        add(Suggestion("event.dnd", "No molestar hasta las ${clock(event.end, now.zone)}",
          PhoneCommand.TemporaryMode(ModeKind.DND, seconds, deadlineMillis = event.end), Kind.EVENT, "Tenés un evento a las $starts."))
      }
    }
    val hour = calendar(now.at, now.zone).get(Calendar.HOUR_OF_DAY)
    if (hour in 5..11 && habitualBriefing(now)) add(Suggestion("briefing", "¿Cómo viene el día?", null, Kind.BRIEFING,
      "Lo preguntaste varias mañanas."))
  }

  /**
   * What Ambient learned for these circumstances ([com.example.ambient.AmbientModel.ranked]), as the journal's newest
   * finished command with that key: the learning keeps keys only, the journal the command.
   */
  internal fun learned(entries: List<PanelHistory.Entry>, now: Now): List<Suggestion> {
    val circumstances = now.circumstances ?: return emptyList()
    if (now.ambient.keys.isEmpty()) return emptyList()
    val commands = LinkedHashMap<String, PanelHistory.Entry>()
    entries.sortedByDescending { it.at }.forEach { entry ->
      if (entry.at <= now.at && eligible(entry.command) && ActionRepeatPolicy.finished(entry)) commands.putIfAbsent(key(entry.command), entry)
    }
    return com.example.ambient.AmbientModel.ranked(now.ambient, circumstances).mapNotNull { score ->
      val entry = commands[score.key] ?: return@mapNotNull null
      Suggestion(score.key, label(entry.command, entry.summary), entry.command, Kind.HABIT, score.reason)
    }
  }

  /** Headphones just connected and nothing playing: resume what was playing last (1.47.0), when Insto knows it. */
  internal fun headphones(now: Now): Suggestion? {
    if (com.example.ambient.Tag.HEADPHONES !in now.tags || com.example.ambient.Tag.MEDIA in now.tags || !now.lastMediaKnown) return null
    return Suggestion("media:resume_last", "Seguir escuchando", PhoneCommand.Media(MediaOp.RESUME_LAST), Kind.CONTEXT,
      "Conectaste auriculares.")
  }

  /**
   * One family per chip: two ways of quieting the phone or of playing something are redundant. A command's own key
   * otherwise.
   */
  internal fun family(suggestion: Suggestion): String = when (val command = suggestion.command) {
    null -> suggestion.key
    is PhoneCommand.TemporaryMode -> if (command.kind == ModeKind.MEDIA_VOLUME) "volume" else "quiet"
    is PhoneCommand.Platform -> when (command.action) {
      PlatformAction.SILENT_ON, PlatformAction.VIBRATE_ON, PlatformAction.DND_ON -> "quiet"
      else -> suggestion.key
    }
    is PhoneCommand.Media -> if (command.operation == MediaOp.PLAY || command.operation == MediaOp.RESUME_LAST) "media" else suggestion.key
    is PhoneCommand.MusicSearch, is PhoneCommand.SpotifySearch, is PhoneCommand.YouTubeSearch -> "media"
    is PhoneCommand.OpenApp -> if (MediaApp.entries.any { it.packageName == command.packageName }) "media" else suggestion.key
    else -> suggestion.key
  }

  /** What the phone allows now: silence and «No molestar» need the notification policy access. */
  internal fun allowed(command: PhoneCommand, now: Now): Boolean = when (command) {
    is PhoneCommand.TemporaryMode -> command.kind == ModeKind.MEDIA_VOLUME || now.quietAllowed
    is PhoneCommand.Platform -> command.action !in setOf(PlatformAction.SILENT_ON, PlatformAction.VIBRATE_ON, PlatformAction.DND_ON,
      PlatformAction.DND_OFF, PlatformAction.SILENT_OFF) || now.quietAllowed
    else -> true
  }

  /**
   * Checked again when a chip is tapped (1.47.0): time passed while it was on screen. Its moment passed, it is already
   * in effect, or it is no longer allowed: it does not run, and the chip goes.
   */
  fun stillValid(suggestion: Suggestion, now: Now): Boolean {
    val command = suggestion.command ?: return true
    if (!allowed(command, now) || alreadyThere(command, now)) return false
    return !PanelHistoryPolicy.stale(command, now.at, now.zone)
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
    // An action run from its suggestion is not a habit (1.47.0): insisting on a chip cannot teach it.
    val usable = entries.filter { it.at in since..now.at && eligible(it.command) && !fromSuggestion(it, now) }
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
      Triple(days.size, near.first().at, Suggestion(key(command), label(command, near.first().summary), command, Kind.HABIT,
        com.example.ambient.AmbientModel.reason(days.size, emptySet())))
    }.sortedWith(compareByDescending<Triple<Int, Long, Suggestion>> { it.first }.thenByDescending { it.second }).map { it.third }
  }

  /**
   * Never a call, a message, a file, a delete, a routine or anything to or from Instinct; only what «otra vez» could
   * repeat ([ActionRepeatPolicy.repeatable]) and is an action (not a chain's own row: each step is its own order).
   */
  fun eligible(command: PhoneCommand): Boolean {
    if (!ActionRepeatPolicy.repeatable(command)) return false
    // 1.106.0: the forecast of a date is of no use another day.
    if (command is PhoneCommand.Platform && command.action == PlatformAction.WEATHER_FORECAST && command.argument?.firstOrNull()?.isDigit() == true) return false
    // 1.111.0: what the rain notice opens is not something the person asks for.
    if (command is PhoneCommand.Platform && WeatherIntentParser.rainHere(command.argument)) return false
    return when (command) {
      is PhoneCommand.Dial, is PhoneCommand.SavePlace, is PhoneCommand.Stopwatch -> false
      is PhoneCommand.Platform -> command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON,
        PlatformAction.DND_ON, PlatformAction.DND_OFF, PlatformAction.BRIGHTNESS, PlatformAction.BATTERY, PlatformAction.CALENDAR_AGENDA,
        PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST)
      is PhoneCommand.CalendarEvent -> false
      else -> true
    }
  }

  private fun fromSuggestion(entry: PanelHistory.Entry, now: Now): Boolean {
    val accepted = now.ambient.keys[key(entry.command)]?.feedback?.accepted ?: return false
    return accepted.any { entry.at - it in 0..com.example.ambient.AmbientModel.SUGGESTED_WINDOW_MILLIS }
  }

  /** An alarm already set at that time, a temporary mode already on, music already playing: nothing to suggest. */
  private fun alreadyThere(command: PhoneCommand, now: Now): Boolean = when (command) {
    is PhoneCommand.Alarm -> now.nextAlarm?.let { next ->
      val c = calendar(next, now.zone)
      c.get(Calendar.HOUR_OF_DAY) == command.hour && c.get(Calendar.MINUTE) == command.minute
    } == true
    is PhoneCommand.TemporaryMode -> command.kind in now.activeModes
    is PhoneCommand.Platform -> command.action == PlatformAction.DND_ON && ModeKind.DND in now.activeModes ||
      command.action == PlatformAction.SILENT_ON && ModeKind.SILENT in now.activeModes
    is PhoneCommand.Media -> (command.operation == MediaOp.PLAY || command.operation == MediaOp.RESUME_LAST) &&
      com.example.ambient.Tag.MEDIA in now.tags
    is PhoneCommand.MusicSearch, is PhoneCommand.SpotifySearch -> com.example.ambient.Tag.MEDIA in now.tags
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
    a is PhoneCommand.Volume && b is PhoneCommand.Volume -> a.operation == b.operation && a.points == b.points &&
      (a.operation != VolumeOp.SET || kotlin.math.abs(a.percent - b.percent) <= TOLERANCE)
    a is PhoneCommand.Platform && b is PhoneCommand.Platform && a.action == PlatformAction.BRIGHTNESS && b.action == PlatformAction.BRIGHTNESS ->
      a.argument == b.argument && kotlin.math.abs((a.percent ?: 0) - (b.percent ?: 0)) <= TOLERANCE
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
      if (command.operation == VolumeOp.SET) ":" + (command.percent + 5) / 10 * 10 else if (command.points > 0) ":${command.points}" else ""
    is PhoneCommand.Torch -> "torch:${command.enabled}"
    is PhoneCommand.TemporaryMode -> "mode:${command.kind.name.lowercase(Locale.ROOT)}:${command.seconds}"
    is PhoneCommand.Platform -> "platform:${command.action.name.lowercase(Locale.ROOT)}" +
      if (command.action == PlatformAction.BRIGHTNESS) ":" + (command.argument ?: ((command.percent ?: 0) + 5) / 10 * 10) else ""
    is PhoneCommand.Media -> "media:${command.operation.name.lowercase(Locale.ROOT)}"
    else -> "cmd:" + digest(runCatching { PhoneCommandCodec.encode(command).toString() }.getOrDefault(command.toString()))
  }

  /**
   * A chip's label: the action's short name ([CompoundChainPolicy.label]); the journal's summary only as a last resort,
   * shortened at a word boundary ([shorten]), never in the middle of a word.
   */
  internal fun label(command: PhoneCommand, summary: String): String = when (command) {
    is PhoneCommand.Alarm, is PhoneCommand.Timer, is PhoneCommand.TemporaryMode, is PhoneCommand.Volume, is PhoneCommand.Torch ->
      CompoundChainPolicy.label(command)
    is PhoneCommand.Platform -> CompoundChainPolicy.platformLabel(command)
      ?: shorten(summary).ifBlank { CompoundChainPolicy.label(command) }
    else -> shorten(summary).ifBlank { CompoundChainPolicy.label(command) }
  }

  const val LABEL_CHARS = 32

  /** Two chip labels that read the same, case and accents aside (1.62.0). */
  internal fun sameLabel(a: String, b: String): Boolean = labelKey(a) == labelKey(b)

  private fun labelKey(label: String): String = java.text.Normalizer.normalize(label.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{Mn}+"), "").replace(Regex("\\s+"), " ").trim()

  /**
   * [text] in at most about [LABEL_CHARS] characters, cut at the last word boundary before them and ended in «…». A
   * single word longer than that is kept whole (the chip ellipsizes it), never cut.
   */
  internal fun shorten(text: String): String {
    val clean = text.trim().replace(Regex("\\s+"), " ")
    if (clean.length <= LABEL_CHARS) return clean
    val cut = clean.lastIndexOf(' ', LABEL_CHARS)
    val head = if (cut > 0) clean.substring(0, cut) else clean.substringBefore(' ')
    if (head == clean) return clean
    // «…de hoy o» reads worse than «…de hoy»: a dangling article or connector goes too.
    var words = head.trimEnd(' ', ',', ';', ':', '.', '-', '—', '(').split(' ')
    while (words.size > 1 && words.last().lowercase(Locale.ROOT) in danglingWords) words = words.dropLast(1)
    return words.joinToString(" ").trimEnd(',', ';', ':', '.', '-', '—', '(') + "…"
  }

  private val danglingWords = setOf("a", "al", "con", "de", "del", "el", "en", "la", "las", "lo", "los", "o", "para", "por",
    "que", "u", "un", "una", "y", "e")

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
