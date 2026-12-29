package com.example.phone.nowcast

import com.example.phone.weather.HourlyRain
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import org.json.JSONObject

/*
 * «Lluvia inminente (prueba)», the pure part (1.107.0): who answers, how a forecast is read, when a notice is due, how
 * often to ask and what is kept between two checks. Nothing here reads the clock, the network or Android. To take the
 * trial out: this package, its settings screen and the lines that name it (docs/WEATHER-SMN.md, «Lluvia inminente»).
 */

/** Who forecasts the next hours minute by minute. Another provider only implements this. */
interface RainNowcastSource {
  val name: String
  suspend fun forecast(point: WeatherPoint): NowcastReply
  /** When the source's data was last renewed, in epoch seconds; null when it cannot say. It takes no request of the quota. */
  suspend fun snapshot(): Long? = null
}

/** One stretch of the forecast. [rate] is null when the source gave none: never zero. [type] is as published. */
data class NowcastSlot(val beginMillis: Long, val endMillis: Long, val rate: Double?, val type: String?)

/** A forecast, or why there is none. A failure is never «it will not rain». */
sealed interface NowcastReply {
  data class Forecast(val slots: List<NowcastSlot>) : NowcastReply
  data class Failed(val error: NowcastError, val retryAfterMillis: Long? = null) : NowcastReply
}

enum class NowcastError(val text: String) {
  KEY("Rainbow rechazó la clave. Las consultas quedan detenidas hasta que la cambies o «Probar» funcione."),
  QUOTA("Rainbow pidió esperar: se alcanzó el límite de consultas."),
  NO_COVERAGE("Rainbow no tiene cobertura en este lugar."),
  NETWORK("No hubo conexión con Rainbow o tardó demasiado."),
  SERVER("Rainbow tuvo un error."),
  MALFORMED("Rainbow respondió algo que no se pudo leer."),
  CAP("Se alcanzó el tope propio de consultas."),
  NO_PLACE("No hay una ubicación para consultar."),
}

/**
 * Where a check was made. [home]: the habitual locality, for lack of the phone's position; [name] is then its name.
 * [positionedAt]: when [point] is the one of an earlier check, the time of that check; null when it was read now.
 */
data class NowcastPlace(val point: WeatherPoint, val home: Boolean, val name: String? = null, val positionedAt: Long? = null) {
  companion object {
    /** How old the last known position, or the check that had one, may be before the habitual locality is used. */
    const val KNOWN_AGE = 60 * NowcastRules.MINUTE

    /**
     * Where the phone is (1.112.0): [verified], a position under 10 minutes old or just read; the last [known] one; the
     * point of the last check made with one. Null: only the habitual locality is left. A check that reuses a point does
     * not make it younger.
     */
    internal fun phone(verified: WeatherPoint?, known: WeatherFix?, last: NowcastState.Check?, now: Long): NowcastPlace? {
      (verified ?: known?.takeIf { now - it.time in 0..KNOWN_AGE }?.point)?.let { return of(it, home = false) }
      return last?.takeIf { it.home == false && now - it.positionedAt in 0..KNOWN_AGE }?.let { of(it.point, home = false).copy(positionedAt = it.positionedAt) }
    }

    /** Three decimals (about 100 m): what is sent to the source and compared between two checks. */
    fun of(point: WeatherPoint, home: Boolean, name: String? = null) = NowcastPlace(
      WeatherPoint(round(point.latitude * 1_000) / 1_000, round(point.longitude * 1_000) / 1_000), home, name)
  }
}

/** The hours in which the source is asked, in minutes of the local day. The same hour twice is the whole day. */
data class NowcastHours(val from: Int = 7 * 60, val until: Int = 23 * 60) {
  fun open(now: Long, zone: ZoneId): Boolean {
    val time = Instant.ofEpochMilli(now).atZone(zone).toLocalTime()
    val minute = time.hour * 60 + time.minute
    return when {
      from == until -> true
      from < until -> minute in from until until
      else -> minute >= from || minute < until
    }
  }

  /** [at] when it is inside the hours, or the next time they begin. */
  fun next(at: Long, zone: ZoneId): Long {
    if (open(at, zone)) return at
    val local = Instant.ofEpochMilli(at).atZone(zone)
    val today = local.toLocalDate().atTime(from / 60, from % 60).atZone(zone)
    return (if (today.isAfter(local)) today else local.toLocalDate().plusDays(1).atTime(from / 60, from % 60).atZone(zone))
      .toInstant().toEpochMilli()
  }
}

/** The app's own limit of requests, whatever the plan of the key allows. Counted before each request. */
data class NowcastUsage(val day: String = "", val dayCount: Int = 0, val month: String = "", val monthCount: Int = 0) {
  fun at(date: LocalDate): NowcastUsage {
    val today = date.toString()
    val thisMonth = today.take(7)
    return NowcastUsage(today, if (day == today) dayCount else 0, thisMonth, if (month == thisMonth) monthCount else 0)
  }

  fun plus(requests: Int) = copy(dayCount = dayCount + requests, monthCount = monthCount + requests)

  /** The points around are a luxury: with this many requests made, what is left is for the checks. */
  fun roomAround() = dayCount <= NowcastRules.AROUND_DAY_MAX && monthCount <= NowcastRules.AROUND_MONTH_MAX

  /** When requests are allowed again; null while they are. For usage already brought to its date with [at]. */
  fun blockedUntil(zone: ZoneId): Long? {
    val today = LocalDate.parse(day)
    val next = when {
      monthCount >= NowcastRules.MONTH_MAX -> today.withDayOfMonth(1).plusMonths(1)
      dayCount >= NowcastRules.DAY_MAX -> today.plusDays(1)
      else -> return null
    }
    return next.atStartOfDay(zone).toInstant().toEpochMilli()
  }
}

/** What survives between two checks, in `noBackupFilesDir`. Only the last check keeps its (rounded) place. */
data class NowcastState(
  val last: Check? = null,
  /** The last check that said it was raining. */
  val rainAt: Long = 0L,
  /** The last notice, still in force or not. */
  val warned: Warned? = null,
  /** The rain the radar is seeing: one record per episode of its own, which never stops a notice. */
  val radarRain: RadarRain? = null,
  /** What the radar said in the last check. */
  val radar: RadarNote? = null,
  val attentive: Boolean = false,
  /** The last time the work ran, so two alarms are never closer than [NowcastRules.ALARM_GAP]. */
  val lastRunAt: Long = 0L,
  val nextCheckAt: Long = 0L,
  /** After a 429, a 404 or the own limit. */
  val pausedUntil: Long = 0L,
  /** Why it is paused; null when it is not. */
  val pausedBy: NowcastError? = null,
  /** 401 or 403: no request until the key changes or «Probar» works. */
  val keyRejected: Boolean = false,
  val answeredAt: Long = 0L,
  val error: NowcastError? = null,
  val errorAt: Long = 0L,
  val usage: NowcastUsage = NowcastUsage(),
  /** [rainAt] and [warned] of the checks made for the habitual locality: neither origin touches the other's (1.112.0). */
  val homeRainAt: Long = 0L,
  val homeWarned: Warned? = null,
  /** The last time the source was asked by an alarm, whether or not it answered. */
  val checkedAt: Long = 0L,
  /** Checks in a row that failed in a way worth trying again soon. */
  val failures: Int = 0,
) {
  /**
   * [raining]: whether it said it was raining; null when 1.107.0 did not keep it. [home]: made for the habitual
   * locality; null up to 1.111.0, which did not keep it. [positionedAt]: the check whose position [point] is.
   * [snapshot]: the data it was answered with ([RainNowcastSource.snapshot]).
   */
  data class Check(val at: Long, val point: WeatherPoint, val onsetAt: Long?, val raining: Boolean? = false, val home: Boolean? = false,
    val positionedAt: Long = at, val snapshot: Long? = null)
  /**
   * [firstAt]: the start it was given for; [shownAt]: the one it shows now. [live]: it can still move or be taken back.
   * [id] is the time of the check that gave it, or of the radar's prediction it joined. [home]: given for the habitual
   * locality. [doubt]: the check that found it without its rain; a second one in a row takes it back (1.112.0).
   * [heaviest]: the rate its words were taken from; null up to 1.111.0.
   */
  data class Warned(val id: Long, val firstAt: Long, val shownAt: Long = firstAt, val live: Boolean = true, val retracted: Boolean = false,
    val home: Boolean = false, val doubt: Doubt? = null, val heaviest: Double? = null) {
    fun alive(now: Long) = live && now < shownAt + NowcastRules.NOTICE_LIFE
  }
  data class Doubt(val at: Long, val snapshot: Long? = null)
  /** [id]: its record when only the radar predicted it. [seenAt]: the last check that saw this rain. */
  data class RadarRain(val id: Long?, val startAt: Long, val seenAt: Long)

  fun rainAt(home: Boolean) = if (home) homeRainAt else rainAt
  fun warned(home: Boolean) = if (home) homeWarned else warned

  /** After the clock moved back, nothing kept may hold the work until that future arrives. */
  fun normalized(now: Long) = copy(
    last = last?.takeIf { it.at <= now }, rainAt = rainAt.takeIf { it <= now } ?: 0L, warned = warned?.takeIf { it.id <= now },
    homeRainAt = homeRainAt.takeIf { it <= now } ?: 0L, homeWarned = homeWarned?.takeIf { it.id <= now }, lastRunAt = lastRunAt.takeIf { it <= now } ?: 0L,
    nextCheckAt = nextCheckAt.coerceAtMost(now + NowcastRules.CALM), radarRain = radarRain?.takeIf { it.seenAt <= now },
    radar = radar?.takeIf { it.at <= now }, checkedAt = checkedAt.takeIf { it <= now } ?: 0L)

  /**
   * The last error of the radar stays until one of its images can be read again, and a check that read none keeps what
   * was known of its images.
   */
  fun heard(note: RadarNote?): NowcastState {
    val before = radar?.takeIf { it.radar == note?.radar }
    return when {
      note == null -> this
      before == null || note.frameAt > before.frameAt -> copy(radar = note)
      else -> copy(radar = note.copy(frameAt = before.frameAt, learned = maxOf(note.learned, before.learned),
        error = note.error ?: before.error, errorAt = if (note.error != null) note.errorAt else before.errorAt))
    }
  }

  /** What turning it off forgets: everything but the usage, and the last run, so on and off do not multiply requests. */
  fun stopped() = NowcastState(lastRunAt = lastRunAt, usage = usage)

  fun answered(now: Long) = copy(answeredAt = now, error = null, errorAt = 0L, keyRejected = false, pausedUntil = 0L, pausedBy = null, failures = 0)

  /** What each failure does to the next requests. The last check stays: a failure says nothing about the rain. */
  fun failed(failure: NowcastReply.Failed, now: Long): NowcastState {
    val noted = copy(error = failure.error, errorAt = now)
    fun pause(millis: Long) = noted.copy(pausedUntil = now + millis, pausedBy = failure.error)
    return when (failure.error) {
      NowcastError.KEY -> noted.copy(keyRejected = true)
      NowcastError.QUOTA, NowcastError.CAP -> pause(failure.retryAfterMillis ?: NowcastRules.LONG_PAUSE)
      NowcastError.NO_COVERAGE -> pause(NowcastRules.LONG_PAUSE)
      else -> noted
    }
  }

  fun encode(): String = JSONObject()
    .put("last", last?.let { JSONObject().put("at", it.at).put("lat", it.point.latitude).put("lon", it.point.longitude).put("onset", it.onsetAt)
      .put("raining", it.raining).put("home", it.home).put("positionedAt", it.positionedAt).put("snapshot", it.snapshot) })
    .put("rainAt", rainAt).put("warned", warned?.json()).put("homeRainAt", homeRainAt).put("homeWarned", homeWarned?.json())
    .put("checkedAt", checkedAt).put("failures", failures)
    .put("radarRain", radarRain?.let { JSONObject().put("id", it.id).put("start", it.startAt).put("seen", it.seenAt) }).put("radar", radar?.json())
    .put("attentive", attentive).put("lastRunAt", lastRunAt).put("nextCheckAt", nextCheckAt).put("pausedUntil", pausedUntil)
    .put("pausedBy", pausedBy?.name).put("keyRejected", keyRejected).put("answeredAt", answeredAt).put("error", error?.name).put("errorAt", errorAt)
    .put("day", usage.day).put("dayCount", usage.dayCount).put("month", usage.month).put("monthCount", usage.monthCount).toString()

  private fun Warned.json() = JSONObject().put("id", id).put("first", firstAt).put("shown", shownAt).put("live", live).put("retracted", retracted)
    .put("home", home).put("doubt", doubt?.let { JSONObject().put("at", it.at).put("snapshot", it.snapshot) }).put("heaviest", heaviest)

  companion object {
    private fun JSONObject.snapshot() = if (has("snapshot")) getLong("snapshot") else null
    private fun warned(o: JSONObject) = Warned(o.getLong("id"), o.getLong("first"), o.getLong("shown"), o.getBoolean("live"), o.getBoolean("retracted"),
      o.optBoolean("home"), o.optJSONObject("doubt")?.let { Doubt(it.getLong("at"), it.snapshot()) },
      if (o.has("heaviest")) o.getDouble("heaviest") else null)

    fun decode(text: String): NowcastState {
      val o = JSONObject(text)
      fun error(key: String) = NowcastError.entries.firstOrNull { it.name == o.optString(key) }
      val last = o.optJSONObject("last")?.let { Check(it.getLong("at"), WeatherPoint(it.getDouble("lat"), it.getDouble("lon")),
          if (it.has("onset")) it.getLong("onset") else null,
          // 1.107.0 kept no start when it was raining, nor when there was no rain at all.
          if (it.has("raining")) it.getBoolean("raining") else if (it.has("onset")) false else null,
          if (it.has("home")) it.getBoolean("home") else null, it.optLong("positionedAt", it.getLong("at")), it.snapshot()) }
      // Up to 1.109.0 there was an «episode» instead of these times: only its rain and its notice in force are kept.
      val rainAt = if (o.has("rainAt")) o.getLong("rainAt") else last?.takeIf { it.raining == true }?.at ?: 0L
      return NowcastState(last, rainAt, o.optJSONObject("warned")?.let(::warned)
          ?: o.optJSONObject("live")?.let { Warned(it.getLong("id"), it.getLong("start")) },
        o.optJSONObject("radarRain")?.let { RadarRain(if (it.has("id")) it.getLong("id") else null, it.getLong("start"), it.getLong("seen")) },
        o.optJSONObject("radar")?.let { RadarNote.of(it) },
        o.optBoolean("attentive"), o.optLong("lastRunAt"), o.optLong("nextCheckAt"), o.optLong("pausedUntil"), error("pausedBy"),
        o.optBoolean("keyRejected"), o.optLong("answeredAt"), error("error"), o.optLong("errorAt"),
        NowcastUsage(o.optString("day"), o.optInt("dayCount"), o.optString("month"), o.optInt("monthCount")),
        // Before 1.112.0 the rain seen could be of either origin: it counts for both, so none is notified twice.
        o.optLong("homeRainAt", rainAt), o.optJSONObject("homeWarned")?.let(::warned),
        o.optLong("checkedAt", last?.at ?: 0L), o.optInt("failures"))
    }
  }
}

object NowcastRules {
  /** Goes up only when [decide] changes: each record says which rule made it, and each rule is measured apart. 1: up to 1.111.0. */
  const val VERSION = 2
  const val MINUTE = 60_000L
  /** Below this a minute is dry. */
  const val WET_MM_H = 0.3
  /** «Empieza a llover»: this many wet minutes out of [SPAN] in a row. */
  const val SPAN_WET = 5
  const val SPAN = 8
  /** The notice is given when the rain begins between these. */
  const val LEAD_MIN = 3 * MINUTE
  const val LEAD_MAX = 25 * MINUTE
  /** From this rate a notice needs no confirmation: what the app no longer calls light (1.112.0; it was 1.0). */
  const val STRONG_MM_H = 2.5
  /** From this one, without a confirmation, the points around decide ([around]). */
  const val MIDDLE_MM_H = 1.0
  /** The previous check confirms when it is this recent, said about the same start and was made about here. */
  const val CONFIRM_AGE = 25 * MINUTE
  const val CONFIRM_DRIFT = 15 * MINUTE
  const val CONFIRM_KM = 2.0
  /**
   * Too late for a second check to confirm it (the start is nearer than [ATTENTIVE] + [LEAD_MIN]): the notice goes out
   * without it when this many of the first [LONG_SPAN] minutes are wet.
   */
  const val LONG_SPAN_WET = 12
  const val LONG_SPAN = 20
  /** The points around: this far north, south, east and west. They agree when this many of the five begin about the same time. */
  const val AROUND_KM = 2.5
  const val AROUND_AGREE = 3
  /** With fewer answers of the four, it is as if nobody had been asked. */
  const val AROUND_ANSWERS = 3
  const val AROUND_DRIFT = 15 * MINUTE
  const val AROUND_DAY_MAX = 160
  const val AROUND_MONTH_MAX = 8_000
  /** The radar and Rainbow speak of the same rain, enough to confirm it. */
  const val RADAR_DRIFT = 20 * MINUTE
  /** The previous check must be this recent, and about here, to say the rain began without a notice. */
  const val MISSED_AGE = 60 * MINUTE
  /** What the radar said is still worth keeping with an omission. */
  const val RADAR_RECENT = 30 * MINUTE
  /** A start nearer than this to the rain seen, or to a notice not taken back, is the same rain. */
  const val SAME_RAIN = 40 * MINUTE
  /** A start that moves up to this keeps its notice; farther, for whoever read it, the rain did not come. */
  const val MOVED = 30 * MINUTE
  /** Two checks in a row without the rain of a notice, this close, take it back: one alone may be a hole in the data. */
  const val DOUBT_AGE = 25 * MINUTE
  /** A notice ends, and leaves the screen, this long after the start it shows. */
  const val NOTICE_LIFE = 15 * MINUTE
  /** Until this long after the first start of a notice taken back, only a confirmed one goes out. */
  const val RETRACTED_QUIET = 60 * MINUTE
  /** Without an arrival for this long, what the radar sees next is another rain. */
  const val RADAR_GAP = 60 * MINUTE
  /** The two paces, and the least time between two alarms. */
  const val CALM = 20 * MINUTE
  const val ATTENTIVE = 10 * MINUTE
  const val ALARM_GAP = 10 * MINUTE
  /** After this many failures in a row, the pace is the usual one again. */
  const val RETRIES = 3
  const val ATTENTIVE_AHEAD = 90 * MINUTE
  const val HOURLY_AHEAD = 3 * 60 * MINUTE
  const val HOURLY_PERCENT = 10
  /** After a 404, and after a 429 that says no wait. */
  const val LONG_PAUSE = 6 * 60 * MINUTE
  const val DAY_MAX = 200
  const val MONTH_MAX = 9_000
  /** «It will not rain» needs this many known minutes in the next hour. */
  private const val KNOWN_MINUTES = 60
  private const val KNOWN_MIN = 48
  const val REACH_MINUTES = 240
  /** «It rains now»: the rain begins in one of these first minutes. */
  private const val NOW_MINUTES = 3

  /** How far from its start the rain is looked at to say how heavy it is. */
  private const val HEAVIEST_MINUTES = 60

  /**
   * The first rain of a forecast: when it begins, its highest rate over [SPAN] minutes, which is what the rule looks at,
   * and the wet ones of [LONG_SPAN]. [heaviest]: its highest rate until it ends or for an hour, which is what is said.
   */
  data class Onset(val at: Long, val peak: Double, val wetMinutes: Int, val heaviest: Double = peak)

  /** What a forecast says at a moment. */
  data class Reading(val raining: Boolean, val onset: Onset?)

  /** The next four hours, minute by minute; null where the forecast says nothing. */
  internal fun minutes(slots: List<NowcastSlot>, now: Long): List<NowcastSlot?> {
    val ordered = slots.sortedBy { it.beginMillis }
    var index = 0
    return List(REACH_MINUTES) { minute ->
      val at = now + minute * MINUTE
      while (index < ordered.size && ordered[index].endMillis <= at) index++
      ordered.getOrNull(index)?.takeIf { it.beginMillis <= at }
    }
  }

  internal fun wet(slot: NowcastSlot?) = (slot?.rate ?: 0.0) >= WET_MM_H

  /** Null when the forecast has too many gaps to say it stays dry: not an answer. */
  fun read(slots: List<NowcastSlot>, now: Long): Reading? {
    val minutes = minutes(slots, now)
    val first = minutes.indices.firstOrNull { i ->
      wet(minutes[i]) && minutes.subList(i, minOf(i + SPAN, minutes.size)).count(::wet) >= SPAN_WET
    }
    val onset = first?.let { i ->
      Onset(maxOf(now, minutes[i]!!.beginMillis), minutes.subList(i, minOf(i + SPAN, minutes.size)).maxOf { it?.rate ?: 0.0 },
        minutes.subList(i, minOf(i + LONG_SPAN, minutes.size)).count(::wet),
        minutes.subList(i, minutes.size).let { it.take(minOf(RainOutlook.dryFrom(it) ?: it.size, HEAVIEST_MINUTES)) }.maxOf { it?.rate ?: 0.0 })
    }
    // A forecast may begin a minute or two ahead of the phone's clock. A loose wet minute is not rain.
    val raining = first != null && first < NOW_MINUTES
    if (onset == null && minutes.take(KNOWN_MINUTES).count { it?.rate != null } < KNOWN_MIN) return null
    return Reading(raining, onset)
  }

  /** Light, moderate or heavy. */
  private fun words(rate: Double) = HourlyRain.intensity(rate.toBigDecimal())

  /** The same rain said again by a check of a few minutes ago, made about here. */
  fun confirmed(previous: NowcastState.Check?, onset: Onset, place: NowcastPlace, now: Long): Boolean =
    previous?.onsetAt != null && now - previous.at in 0..CONFIRM_AGE && abs(previous.onsetAt - onset.at) <= CONFIRM_DRIFT &&
      previous.point.distanceTo(place.point) <= CONFIRM_KM

  /**
   * [notice]: a prediction that met the rule. [moved]: the notice in force, with its new start or its new words. [retract]: the notice in
   * force to take back. [missed]: it
   * began to rain and nothing had been predicted. [radarOnly]: a rain only the radar sees, to record and never to
   * notify. [seconded]: the prediction whose rain the radar now sees too. [askAround]: there is no notice yet, and what
   * the points around say decides it.
   */
  data class Decision(val state: NowcastState, val notice: Notice? = null, val retract: Long? = null, val missed: Boolean = false,
    val radarOnly: NowcastState.RadarRain? = null, val seconded: Long? = null, val moved: Moved? = null, val askAround: Boolean = false)
  data class Moved(val id: Long, val startAt: Long, val heaviest: Double)
  /** [around]: how many of the five points agreed; null when they were not asked or did not answer. */
  data class Notice(val id: Long, val startAt: Long, val peak: Double, val reason: NowcastLog.Reason, val around: Int? = null,
    val heaviest: Double = peak)

  /** What the four points around said of a rain. */
  sealed interface Around {
    /** How many of the five, with the place itself, begin about the same time. */
    data class Points(val count: Int) : Around
    /** Too few answered, or there were no requests to spend: it never costs a notice. */
    data object Failed : Around
  }

  fun surroundings(point: WeatherPoint): List<WeatherPoint> {
    val north = AROUND_KM / 111.2
    val east = north / cos(Math.toRadians(point.latitude)).coerceAtLeast(0.01)
    return listOf(north to 0.0, -north to 0.0, 0.0 to east, 0.0 to -east).map { (lat, lon) ->
      NowcastPlace.of(WeatherPoint(point.latitude + lat, point.longitude + lon), home = false).point }
  }

  /** [readings]: one per point asked, null for the ones that did not answer. A point where it already rains began by now. */
  fun around(onset: Onset, readings: List<Reading?>): Around {
    val answered = readings.filterNotNull()
    if (answered.size < AROUND_ANSWERS) return Around.Failed
    return Around.Points(1 + answered.count { it.onset != null && abs(it.onset.at - onset.at) <= AROUND_DRIFT })
  }

  /**
   * Why the rain that begins at [onset] can be notified now; null when it must wait for the next check. [quiet]: soon
   * after a notice taken back.
   */
  private fun reason(previous: NowcastState.Check?, onset: Onset, place: NowcastPlace, now: Long, quiet: Boolean, radarStart: Long?,
    around: Around?): NowcastLog.Reason? {
    val late = onset.at - now < ATTENTIVE + LEAD_MIN
    val middle = onset.peak >= MIDDLE_MM_H
    return when {
      onset.at - now !in LEAD_MIN..LEAD_MAX -> null
      confirmed(previous, onset, place, now) -> NowcastLog.Reason.CONFIRMED
      quiet -> null
      onset.peak >= STRONG_MM_H -> NowcastLog.Reason.STRONG
      radarStart != null && (middle || !late) && abs(radarStart - onset.at) <= RADAR_DRIFT -> NowcastLog.Reason.RADAR
      // It would go out whatever the points around said.
      late && onset.wetMinutes >= LONG_SPAN_WET -> NowcastLog.Reason.LATE
      !middle -> null
      around == Around.Failed -> NowcastLog.Reason.STRONG
      around is Around.Points && around.count >= AROUND_AGREE -> NowcastLog.Reason.AROUND
      else -> null
    }
  }

  /**
   * [radar] is what it said in this same check. It works in the shadow: with [radarConfirms] it can stand in for the
   * second check of a light rain, and in no case does it stop, delay or take back a notice. [snapshot]: the source's
   * data of this check. A check made with the data of an earlier one says nothing new: it neither confirms a rain nor
   * counts to take a notice back (1.112.0). Without it on either side, each check counts. [around]: null until it is asked.
   * [answered]: the records whose outcome is already known, which another notice must not reuse.
   */
  fun decide(before: NowcastState, reading: Reading, place: NowcastPlace, now: Long, radar: RadarNote? = null,
    radarConfirms: Boolean = false, snapshot: Long? = null, around: Around? = null,
    answered: Set<Long> = emptySet()): Decision {
    val onset = reading.onset?.takeIf { !reading.raining }
    // The phone's position and the habitual locality are two places: each has its rain and its notice, and only a notice
    // in force of the other one counts here, so the same rain is not notified twice.
    val given = before.warned(place.home)
    val other = before.warned(!place.home)
    val rainAt = before.rainAt(place.home)
    val previous = before.last?.takeIf { it.home == null || it.home == place.home }
    val live = given?.takeIf { it.alive(now) && !reading.raining }
    // Up to half an hour later it is a rain that is late; sooner, the same one unless it is far enough to be another.
    val moved = live != null && onset != null && onset.at - live.shownAt <= MOVED && live.shownAt - onset.at < SAME_RAIN
    val gone = live?.takeIf { now < it.shownAt && (onset == null || onset.at > it.shownAt + MOVED) }
    // The first check without it leaves the notice as it was; a failure never gets here, so the doubt survives it.
    val repeated = snapshot != null && previous?.snapshot == snapshot
    val counts = !repeated && (snapshot == null || gone?.doubt?.snapshot != snapshot)
    val retract = gone?.takeIf { counts && it.doubt != null && now - it.doubt.at in 0..DOUBT_AGE }
    val warned = given?.copy(live = live != null && retract == null, retracted = given.retracted || retract != null,
      shownAt = if (moved) onset!!.at else given.shownAt, doubt = when {
        gone == null || retract != null -> null
        counts -> NowcastState.Doubt(now, snapshot)
        else -> gone.doubt
      }, heaviest = if (moved) onset!!.heaviest else given.heaviest)
    val changed = moved && (onset!!.at != live!!.shownAt || live.heaviest == null || words(live.heaviest) != words(onset.heaviest))
    val known = onset != null && (abs(onset.at - rainAt) < SAME_RAIN || warned != null && !warned.retracted && abs(onset.at - warned.shownAt) < SAME_RAIN ||
      other != null && other.alive(now) && abs(onset.at - other.shownAt) < SAME_RAIN)
    // Neither rain nor a notice, taken back or not, about now.
    val uncovered = now - rainAt >= SAME_RAIN && listOfNotNull(given, other).none { abs(now - it.shownAt) < SAME_RAIN }
    val quiet = warned != null && warned.retracted && now < warned.firstAt + RETRACTED_QUIET
    val arrival = radar?.takeIf { it.view == RadarNote.View.ARRIVAL }?.startAt
    val seen = before.radarRain?.takeIf { now - it.seenAt < RADAR_GAP }
    val reason = onset?.takeIf { !known }?.let { reason(previous.takeUnless { repeated }, it, place, now, quiet, arrival.takeIf { radarConfirms }, around) }
    val askAround = onset != null && !known && reason == null && around == null && !quiet && onset.peak >= MIDDLE_MM_H && onset.at - now in LEAD_MIN..LEAD_MAX
    val notice = reason
      ?.let {
        // The same rain the radar alone had predicted, before asking about it: one record.
        val same = seen?.takeIf { abs(it.startAt - onset!!.at) < NowcastLog.OMISSION_GAP && now < it.startAt + NowcastLog.ASK_AFTER }?.id
        // The rain of a notice taken back, after all: also one record.
        val again = given?.takeIf { it.retracted && abs(onset!!.at - it.shownAt) < SAME_RAIN && it.id !in answered }?.id
        Notice(again ?: same ?: now, onset!!.at, onset.peak, reason, (around as? Around.Points)?.count, onset.heaviest)
      }
    val missed = reading.raining && uncovered && previous?.let {
      it.raining == false && now - it.at in 0..MISSED_AGE && it.point.distanceTo(place.point) <= CONFIRM_KM
    } == true
    val radarOnly = arrival?.takeIf { seen == null && uncovered && !reading.raining && notice == null }
      ?.let { NowcastState.RadarRain(now, it, now) }
    val radarRain = radarOnly ?: when {
      arrival != null || reading.raining && seen != null -> seen?.copy(seenAt = now) ?: NowcastState.RadarRain(null, arrival!!, now)
      else -> seen
    // A record is joined once: another notice of the same rain has its own.
    }?.let { if (it.id != null && it.id == notice?.id) it.copy(id = null) else it }
    val rained = if (reading.raining) now else rainAt
    val left = notice?.let { NowcastState.Warned(it.id, it.startAt, home = place.home, heaviest = it.heaviest) } ?: warned
    val checked = before.copy(last = NowcastState.Check(now, place.point, onset?.at, reading.raining, place.home, place.positionedAt ?: now, snapshot), radarRain = radarRain)
    return Decision(if (place.home) checked.copy(homeRainAt = rained, homeWarned = left) else checked.copy(rainAt = rained, warned = left),
      notice, retract?.id, missed, radarOnly,
      warned?.takeIf { it.live && arrival != null && notice == null && abs(it.shownAt - arrival) < NowcastLog.OMISSION_GAP }?.id,
      if (changed && notice == null) Moved(live!!.id, onset!!.at, onset.heaviest) else null, askAround)
  }

  /**
   * Whether to ask every ten minutes. [percent] and [warning] come from Open-Meteo and the SMN; null when they failed,
   * which changes nothing. Without an answer now ([reading] null) the last check's rain still counts.
   */
  fun attentive(reading: Reading?, last: NowcastState.Check?, percent: Int?, warning: Boolean?, now: Long): Boolean {
    val soon = if (reading != null) reading.raining || reading.onset != null && reading.onset.at - now <= ATTENTIVE_AHEAD
      else last?.onsetAt != null && last.onsetAt - now in 0..ATTENTIVE_AHEAD
    return soon || (percent ?: 0) >= HOURLY_PERCENT || warning == true
  }

  /** With a notice in force it is always the attentive pace: it may have to move or be taken back. */
  fun paced(state: NowcastState, attentive: Boolean, now: Long): NowcastState {
    val soon = attentive || listOfNotNull(state.warned, state.homeWarned).any { it.alive(now) }
    return state.copy(attentive = soon, nextCheckAt = now + if (soon) ATTENTIVE else CALM)
  }

  /** The pace after a failed check: without network, or with the source down, it tries again in ten minutes, [RETRIES] times. */
  fun pacedAfter(error: NowcastError, state: NowcastState, attentive: Boolean, now: Long): NowcastState {
    val paced = paced(state, attentive, now)
    if (error != NowcastError.NETWORK && error != NowcastError.SERVER && error != NowcastError.MALFORMED) return paced
    val failures = state.failures + 1
    return paced.copy(failures = failures, nextCheckAt = if (failures <= RETRIES) now + ATTENTIVE else paced.nextCheckAt)
  }

  /**
   * Whether this run asks the source, and not only «¿Llovió?». [question]: one is due, so the phone is awake anyway: a
   * check that would come within ten minutes is made now, if the last one was not just before.
   */
  fun due(state: NowcastState, hours: NowcastHours, now: Long, zone: ZoneId, question: Boolean = false): Boolean {
    if (state.keyRejected || !hours.open(now, zone) || state.pausedUntil > now + 1_000L) return false
    return state.nextCheckAt <= now + 1_000L || question && state.nextCheckAt - now <= ATTENTIVE && now - state.checkedAt >= ATTENTIVE
  }

  /** The one alarm: the next check or the next question, never less than [ALARM_GAP] after the last run. A question never wakes the phone at night. */
  fun alarmAt(state: NowcastState, hours: NowcastHours, questionAt: Long?, now: Long, zone: ZoneId): Long? {
    val earliest = maxOf(now + 5_000L, state.lastRunAt + ALARM_GAP)
    val check = if (state.keyRejected) null else hours.next(maxOf(state.nextCheckAt, state.pausedUntil, earliest), zone)
    return listOfNotNull(check, questionAt?.let { NowcastLog.awake(maxOf(it, earliest), zone) }).minOrNull()
  }
}
