package com.example.phone

import com.example.phone.weather.DayForecast
import com.example.phone.weather.RainProbability
import com.example.phone.weather.SmnPeriod
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sugerencias proactivas (1.46.0), the pure part: the scene suggested by context and the rain notice. Both only propose
 * or inform, by a local notification of Insto: never WhatsApp, the log or Instinct, and never run anything on their own.
 * What was suggested, dismissed and counted today is [ProactiveState], written atomically by the Android side
 * ([ProactiveScheduler]). Nothing here touches Android; every rule takes the time as an argument.
 */
object SceneSuggestionRules {
  /** At a place this long without leaving before its scene is suggested. */
  const val DWELL_MILLIS = 5 * 60_000L
  /** An event's scene is suggested from this long before it starts… */
  const val BEFORE_MILLIS = 5 * 60_000L
  /** …until this long after. */
  const val AFTER_MILLIS = 10 * 60_000L
  /** Ended by hand or undone this recently: not suggested again. */
  const val RECENT_END_MILLIS = 3 * 60 * 60_000L
  const val DAILY_MAX = 3
  /** No suggestions from 23:00 to 7:00. */
  const val NIGHT_FROM = 23 * 60
  const val NIGHT_UNTIL = 7 * 60
  /** How far ahead the scenes read the calendar, and so how far their next check may be (1.101.0; it was 6 hours). */
  const val HORIZON_MILLIS = 24 * 60 * 60_000L
  /** Without a matching event in [HORIZON_MILLIS], the calendar is read again this much later. */
  const val REREAD_MILLIS = 12 * 60 * 60_000L
  /** How long a suggestion stays valid for the panel's chip after its notification. */
  const val VALID_MILLIS = 30 * 60_000L

  /** A scene with «Sugerirla cuando…». */
  data class Scene(val name: String, val places: Set<String>, val keywords: List<String>, val defaultMinutes: Int = 0) {
    val key: String get() = SceneParser.key(name)
  }

  /** A row of the calendar, as Android gives it ([ProactiveScheduler] reads them). */
  data class CalendarRow(
    val key: String,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    /** `CALENDAR_ACCESS_LEVEL`: a subscription (holidays, birthdays) is read-only. */
    val accessLevel: Int,
    val declined: Boolean,
    val canceled: Boolean,
  )

  /** `CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR`: the person's own calendars are at least this. */
  const val OWN_ACCESS_LEVEL = 500

  /** Only the person's own timed events: never a subscription, an all-day event, a declined or a canceled one. */
  fun own(row: CalendarRow): Boolean = !row.allDay && !row.declined && !row.canceled && row.accessLevel >= OWN_ACCESS_LEVEL

  /** Whether [title] has one of [keywords] as whole words, ignoring accents and capitals. */
  fun titleMatches(title: String, keywords: List<String>): Boolean {
    val words = " " + PhoneCommandParser.normalize(title) + " "
    return keywords.map(PhoneCommandParser::normalize).filter { it.isNotEmpty() }.any { words.contains(" $it ") }
  }

  fun inEventWindow(begin: Long, now: Long): Boolean = now >= begin - BEFORE_MILLIS && now <= begin + AFTER_MILLIS

  fun night(minuteOfDay: Int): Boolean = minuteOfDay >= NIGHT_FROM || minuteOfDay < NIGHT_UNTIL

  /** At the place since [since] for at least [DWELL_MILLIS], without having left. */
  fun dwelled(since: Long?, now: Long): Boolean = since != null && now - since >= DWELL_MILLIS

  data class Suggestion(
    val scene: String,
    /** Every trigger it answers: the event and the place, when both happen at once, are one suggestion. */
    val keys: List<String>,
    /** The event's end, used as the length by «Activar»; null without an event (or one without an end). */
    val endsAt: Long?,
    val defaultMinutes: Int,
    val place: String? = null,
    val event: String? = null,
  )

  fun eventKey(scene: Scene, row: CalendarRow) = "event:${scene.key}:${row.key}:${row.begin}"
  fun placeKey(scene: Scene, place: String, day: String) = "place:${scene.key}:$place:$day"

  /**
   * The suggestion due now, or null. [presence]: alias → since when the phone is at that place (absent: not there).
   * [events]: rows already filtered by [own]. [active]: the scene on now, if any.
   */
  fun decide(
    now: Long,
    minuteOfDay: Int,
    day: String,
    scenes: List<Scene>,
    presence: Map<String, Long>,
    events: List<CalendarRow>,
    active: String?,
    state: ProactiveState,
  ): Suggestion? {
    if (night(minuteOfDay)) return null
    val today = state.forDay(day)
    if (today.sceneShown >= DAILY_MAX) return null
    for (scene in scenes) {
      if (active != null && SceneParser.key(active) == scene.key) continue
      if (today.endedAt[scene.key]?.let { now - it in 0 until RECENT_END_MILLIS } == true) continue
      if (scene.key in today.dismissed) continue
      val event = if (scene.keywords.isEmpty()) null else events.filter { inEventWindow(it.begin, now) && titleMatches(it.title, scene.keywords) }
        .minByOrNull { it.begin }
      val eventKey = event?.let { eventKey(scene, it) }
      val place = scene.places.sorted().firstOrNull { dwelled(presence[it], now) }
      val placeKey = place?.let { placeKey(scene, it, day) }
      val fresh = listOfNotNull(eventKey, placeKey).filter { it !in today.suggested }
      if (fresh.isEmpty()) continue
      // Both at once: one suggestion that answers both, so neither suggests it again.
      return Suggestion(scene.name, listOfNotNull(eventKey, placeKey), event?.end?.takeIf { it > now }, scene.defaultMinutes,
        place, event?.title)
    }
    return null
  }

  /** Whether the scenes need the calendar: the suggestions on, a scene with words, and the permission. */
  fun readsCalendar(on: Boolean, scenes: List<Scene>, allowed: Boolean): Boolean =
    on && allowed && scenes.any { it.keywords.isNotEmpty() }

  /**
   * When to look again for the scenes: the end of the current stay's [DWELL_MILLIS] and the next start of a matching
   * event's window, within [HORIZON_MILLIS]; without one, [REREAD_MILLIS] from now, so that later events are seen too.
   * [events]: null when the calendar is not read ([readsCalendar]). Null when nothing is pending.
   */
  fun nextCheck(now: Long, scenes: List<Scene>, presence: Map<String, Long>, events: List<CalendarRow>?): Long? {
    val places = scenes.flatMap { it.places }.toSet()
    val stays = presence.filterKeys { it in places }.values.map { it + DWELL_MILLIS }.filter { it > now }
    val keywords = scenes.flatMap { it.keywords }
    val calendar = events?.filter { titleMatches(it.title, keywords) }?.flatMap { listOf(it.begin - BEFORE_MILLIS, it.begin) }
      ?.filter { it > now && it - now <= HORIZON_MILLIS }?.let { starts -> starts.minOrNull() ?: (now + REREAD_MILLIS) }
    return (stays + listOfNotNull(calendar)).minOrNull()
  }

  /** The length «Activar» gives the scene now: until the event's end, else its default, else none (0). */
  fun seconds(endsAt: Long?, defaultMinutes: Int, now: Long): Int = when {
    endsAt != null && endsAt - now >= 60_000 -> ((endsAt - now) / 1000).toInt().coerceAtMost(SceneParser.MAX_SECONDS)
    defaultMinutes > 0 -> defaultMinutes * 60
    else -> 0
  }

  /** «¿Activo modo clase?». */
  fun title(scene: String) = "¿Activo ${SceneText.title(scene).replaceFirstChar { it.lowercase() }}?"

  /** «Hasta las 13:00», «Por 1 h 30 min», or why: «Llegaste a casa». */
  fun detail(suggestion: Suggestion, zone: TimeZone = TimeZone.getDefault()): String {
    val length = suggestion.endsAt?.let { "Hasta las ${ArrivalText.clock(it, zone)}" }
      ?: suggestion.defaultMinutes.takeIf { it > 0 }?.let { "Por ${CompoundChainPolicy.duration(it * 60)}" }
    val why = suggestion.event?.let { "Empieza «${it.take(40)}»" }
      ?: suggestion.place?.let { "Estás en ${if (it == "trabajo") "el trabajo" else it}" }
    return listOfNotNull(length, why).joinToString(" · ")
  }
}

/** «Llevá paraguas» (1.46.0): the settings of Ajustes › Sugerencias proactivas › Aviso de lluvia. */
data class RainSettings(
  /** Minutes after midnight: 7:30 by default. */
  val alertMinute: Int = 7 * 60 + 30,
  /** [Calendar.SUNDAY]..[Calendar.SATURDAY]; every day by default. */
  val days: Set<Int> = (Calendar.SUNDAY..Calendar.SATURDAY).toSet(),
  /** The span the person is out, fixed (8:00 to 20:00 by default): never deduced from use. */
  val outFrom: Int = 8 * 60,
  val outUntil: Int = 20 * 60,
  /** 40, 60 (default) or 80 %. */
  val threshold: Int = 60,
) {
  companion object {
    val THRESHOLDS = listOf(40, 60, 80)
  }
}

object RainAlertRules {
  /** Within this of the alert's time it is on time; later it is a late alert (a phone that was off or in Doze). */
  const val ON_TIME_MILLIS = 5 * 60_000L

  enum class Due { NOT_TODAY, NOT_YET, NOW, LATE_SKIP, DONE }

  /**
   * What to do now. [handled]: today's notice was already sent or skipped. A late alert is sent only while it is still
   * before the span «afuera» starts; otherwise the day is skipped.
   */
  fun due(settings: RainSettings, dayOfWeek: Int, minuteOfDay: Int, secondOfMinute: Int = 0, handled: Boolean): Due {
    if (dayOfWeek !in settings.days) return Due.NOT_TODAY
    if (handled) return Due.DONE
    if (minuteOfDay < settings.alertMinute) return Due.NOT_YET
    val lateMillis = (minuteOfDay - settings.alertMinute) * 60_000L + secondOfMinute * 1000L
    if (lateMillis <= ON_TIME_MILLIS) return Due.NOW
    return if (minuteOfDay < settings.outFrom) Due.NOW else Due.LATE_SKIP
  }

  /** The next alert time after [now]: today's when it is still ahead, else the next configured day. */
  fun next(settings: RainSettings, now: Long, zone: TimeZone = TimeZone.getDefault()): Long? {
    if (settings.days.isEmpty()) return null
    val at = Calendar.getInstance(zone).apply {
      timeInMillis = now
      set(Calendar.HOUR_OF_DAY, settings.alertMinute / 60); set(Calendar.MINUTE, settings.alertMinute % 60)
      set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    repeat(8) {
      if (at.timeInMillis > now && at.get(Calendar.DAY_OF_WEEK) in settings.days) return at.timeInMillis
      at.add(Calendar.DAY_OF_MONTH, 1)
      at.set(Calendar.HOUR_OF_DAY, settings.alertMinute / 60); at.set(Calendar.MINUTE, settings.alertMinute % 60)
    }
    return null
  }

  /** A part of the day overlaps the span «afuera» ([from], [until], minutes after midnight). */
  fun overlaps(period: SmnPeriod, from: Int, until: Int): Boolean = period.startHour * 60 < until && from < period.endHour * 60

  /** The highest value a published probability reaches; null when it is missing (never read as zero). */
  fun upper(probability: RainProbability): Int? = when (probability) {
    is RainProbability.Exact -> probability.value
    is RainProbability.Range -> probability.max
    RainProbability.Missing -> null
  }

  /** The forecast reduced to what the rule reads. [slots]: per part of the day; [dailyPercent]: a whole-day value. */
  data class Forecast(
    val slots: List<Pair<SmnPeriod, RainProbability>>,
    val dailyPercent: Int?,
    val minCelsius: BigDecimal?,
    val maxCelsius: BigDecimal?,
    val source: String,
  ) {
    companion object {
      fun of(day: DayForecast): Forecast = Forecast(day.slots.map { it.period to it.probability }, day.rainPercent,
        day.minCelsius, day.maxCelsius, day.source.label)
    }
  }

  sealed interface Outcome {
    /** «Llevá paraguas: 70 % de lluvia a la tarde.» */
    data class Warn(val text: String, val percent: Int) : Outcome
    /** Below the threshold: no notice. */
    data object Dry : Outcome
    /** No source answered or the probability is missing where it matters: no notice, only the Centro de salud. */
    data object NoData : Outcome
  }

  /**
   * Today's notice. Only the parts of the day that overlap the span «afuera» count; one that reaches the threshold
   * warns. Without per-part data, a whole-day probability (the backup source) stands for the day.
   */
  fun decide(forecast: Forecast?, settings: RainSettings): Outcome {
    if (forecast == null) return Outcome.NoData
    val relevant = forecast.slots.filter { (period, _) -> overlaps(period, settings.outFrom, settings.outUntil) }
      .mapNotNull { (period, probability) -> upper(probability)?.let { Triple(period, probability, it) } }
    if (relevant.isNotEmpty()) {
      val worst = relevant.maxWith(compareBy<Triple<SmnPeriod, RainProbability, Int>> { it.third }.thenByDescending { it.first.startHour })
      if (worst.third < settings.threshold) return Outcome.Dry
      return Outcome.Warn(text(percent(worst.second), when (worst.first) {
        SmnPeriod.EARLY_MORNING -> "de madrugada"
        SmnPeriod.MORNING -> "a la mañana"
        SmnPeriod.AFTERNOON -> "a la tarde"
        SmnPeriod.NIGHT -> "a la noche"
      }, forecast), worst.third)
    }
    val daily = forecast.dailyPercent ?: return Outcome.NoData
    if (daily < settings.threshold) return Outcome.Dry
    return Outcome.Warn(text("$daily %", "hoy", forecast), daily)
  }

  /** «70 %» or «40–60 %». */
  fun percent(probability: RainProbability): String = when (probability) {
    is RainProbability.Exact -> "${probability.value} %"
    is RainProbability.Range -> if (probability.min == probability.max) "${probability.max} %" else "${probability.min}–${probability.max} %"
    RainProbability.Missing -> ""
  }

  /** «Llevá paraguas: 70 % de lluvia a la tarde. 14° / 22° · SMN». */
  fun text(percent: String, when_: String, forecast: Forecast): String {
    fun degrees(value: BigDecimal?) = value?.setScale(0, RoundingMode.HALF_UP)?.toPlainString()?.let { "$it°" }
    val range = listOfNotNull(degrees(forecast.minCelsius), degrees(forecast.maxCelsius)).takeIf { it.size == 2 }?.joinToString(" / ")
      ?: degrees(forecast.maxCelsius)?.let { "Máxima $it" } ?: degrees(forecast.minCelsius)?.let { "Mínima $it" }
    return "Llevá paraguas: $percent de lluvia $when_." + (range?.let { " $it" } ?: "") + " · " + forecast.source
  }

  /** «7:30». */
  fun clock(minuteOfDay: Int) = "%d:%02d".format(Locale.ROOT, minuteOfDay / 60, minuteOfDay % 60)

  /** 1.58.0: after a forecast without data, one retry this much later at the latest (or sooner, when the network returns). */
  const val RETRY_MILLIS = 15 * 60_000L
  /** The forecast's own budget, well inside the receiver's ([RECEIVER_BUDGET_MILLIS]). */
  const val FORECAST_BUDGET_MILLIS = 15_000L
  /** All the work of one broadcast ends before this, far from Android's limit for a background receiver. */
  const val RECEIVER_BUDGET_MILLIS = 20_000L

  /**
   * What an attempt leaves (1.58.0). [markDay]: today's notice is handled (sent, dry, or no data after the one retry);
   * [retryAt]: when to try again, only after a first attempt without data.
   */
  data class Attempt(val markDay: Boolean, val retryAt: Long?)

  /** The day is marked only once there is an answer, or when the one retry also had none. Never before asking. */
  fun afterAttempt(outcome: Outcome, wasRetry: Boolean, now: Long): Attempt = when (outcome) {
    is Outcome.Warn, Outcome.Dry -> Attempt(markDay = true, retryAt = null)
    Outcome.NoData -> if (wasRetry) Attempt(markDay = true, retryAt = null) else Attempt(markDay = false, retryAt = now + RETRY_MILLIS)
  }

  /** A pending retry runs once its time came, or sooner when the first attempt was offline and the network is back. */
  fun retryNow(retryAt: Long, offlineAtFailure: Boolean, online: Boolean, now: Long): Boolean =
    now >= retryAt || offlineAtFailure && online
}

/**
 * What the proactive suggestions remember (1.46.0): per day, what was suggested, dismissed and shown, when each scene was
 * last ended by hand, where the phone is since when, the suggestion still valid for the panel and whether today's rain
 * notice was handled. Pure; [encode]/[decode] are the file in `noBackupFilesDir`.
 */
data class ProactiveState(
  val day: String = "",
  val sceneShown: Int = 0,
  val suggested: Set<String> = emptySet(),
  val dismissed: Set<String> = emptySet(),
  /** Scene key → when it was ended by hand or undone (kept across days: «las últimas 3 horas»). */
  val endedAt: Map<String, Long> = emptyMap(),
  /** Place alias → since when the phone is there. */
  val presence: Map<String, Long> = emptyMap(),
  val current: Current? = null,
  /** The day whose rain notice was sent or skipped. */
  val rainDay: String = "",
  /** 1.58.0: the day of a first attempt without data, and when its one retry is due (0: none pending). */
  val rainRetryDay: String = "",
  val rainRetryAt: Long = 0L,
  /** Whether that first attempt had no network: then the network's return brings the retry forward. */
  val rainRetryOffline: Boolean = false,
  /** 1.58.0: the holiday (its date) whose evening notice was already posted: at most one per holiday. */
  val holidayNotified: String = "",
  /** 1.61.0: the working day (its date) whose «no tenés alarma» notice was already posted: at most one per day. */
  val workdayNotified: String = "",
) {
  /** Today's retry, still pending. */
  fun rainRetryPending(today: String): Boolean = rainRetryDay == today && rainRetryAt > 0L

  /** The suggestion on screen: [scene], with [endsAt] (the event's end) or [defaultMinutes], valid until [validUntil]. */
  data class Current(val scene: String, val endsAt: Long?, val defaultMinutes: Int, val validUntil: Long)

  /** The same state for [today]: the counts, dismissals and today's place keys start over each day. */
  fun forDay(today: String): ProactiveState = if (day == today) this else copy(day = today, sceneShown = 0, dismissed = emptySet(),
    suggested = suggested.filter { it.startsWith("event:") }.takeLast(MAX_KEYS).toSet())

  fun suggestedNow(suggestion: SceneSuggestionRules.Suggestion, today: String, now: Long): ProactiveState = forDay(today).let {
    it.copy(sceneShown = it.sceneShown + 1, suggested = (it.suggested + suggestion.keys).toList().takeLast(MAX_KEYS).toSet(),
      current = Current(suggestion.scene, suggestion.endsAt, suggestion.defaultMinutes, now + SceneSuggestionRules.VALID_MILLIS))
  }

  fun dismissedNow(scene: String, today: String): ProactiveState = forDay(today).let {
    it.copy(dismissed = it.dismissed + SceneParser.key(scene), current = null)
  }

  fun ended(scene: String, now: Long): ProactiveState =
    copy(endedAt = (endedAt + (SceneParser.key(scene) to now)).filterValues { now - it < SceneSuggestionRules.RECENT_END_MILLIS })

  /** Where the phone is now: a place seen for the first time starts its stay; one not seen ends it. */
  fun located(places: Map<String, Boolean>, now: Long): ProactiveState {
    val next = presence.toMutableMap()
    places.forEach { (alias, here) -> if (!here) next.remove(alias) else if (alias !in next) next[alias] = now }
    return copy(presence = next)
  }

  /** The suggestion still valid for the panel's chip, or null. */
  fun valid(now: Long): Current? = current?.takeIf { now < it.validUntil }

  fun encode(): String = JSONObject().put("v", 1).put("day", day).put("sceneShown", sceneShown)
    .put("suggested", JSONArray(suggested.toList())).put("dismissed", JSONArray(dismissed.toList()))
    .put("endedAt", JSONObject(endedAt)).put("presence", JSONObject(presence)).put("rainDay", rainDay)
    .put("rainRetryDay", rainRetryDay).put("rainRetryAt", rainRetryAt).put("rainRetryOffline", rainRetryOffline)
    .put("holidayNotified", holidayNotified).put("workdayNotified", workdayNotified)
    .apply {
      current?.let { put("current", JSONObject().put("scene", it.scene).put("defaultMinutes", it.defaultMinutes)
        .put("validUntil", it.validUntil).apply { it.endsAt?.let { end -> put("endsAt", end) } }) }
    }.toString()

  companion object {
    const val MAX_KEYS = 60

    fun decode(text: String): ProactiveState {
      val o = JSONObject(text)
      fun strings(name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().toSet()
      fun longs(name: String) = o.optJSONObject(name)?.let { m -> m.keys().asSequence().associateWith { m.optLong(it) } }.orEmpty()
      val current = o.optJSONObject("current")?.let {
        Current(it.optString("scene"), if (it.has("endsAt")) it.optLong("endsAt") else null, it.optInt("defaultMinutes"), it.optLong("validUntil"))
      }?.takeIf { it.scene.isNotBlank() }
      return ProactiveState(o.optString("day"), o.optInt("sceneShown"), strings("suggested"), strings("dismissed"),
        longs("endedAt"), longs("presence"), current, o.optString("rainDay"), o.optString("rainRetryDay"),
        o.optLong("rainRetryAt"), o.optBoolean("rainRetryOffline"), o.optString("holidayNotified"),
        o.optString("workdayNotified"))
    }

    /** «2026-12-07» in [zone]. */
    fun day(now: Long, zone: TimeZone = TimeZone.getDefault()): String {
      val c = Calendar.getInstance(zone).apply { timeInMillis = now }
      return "%04d-%02d-%02d".format(Locale.ROOT, c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    fun minuteOfDay(now: Long, zone: TimeZone = TimeZone.getDefault()): Int =
      Calendar.getInstance(zone).apply { timeInMillis = now }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
  }
}
