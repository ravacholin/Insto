package com.example.phone.nowcast

import com.example.phone.weather.WeatherPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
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

/** Where a check was made. [home]: the habitual locality, for lack of the phone's position. */
data class NowcastPlace(val point: WeatherPoint, val home: Boolean) {
  companion object {
    /** Three decimals (about 100 m): what is sent to the source and compared between two checks. */
    fun of(point: WeatherPoint, home: Boolean) = NowcastPlace(
      WeatherPoint(round(point.latitude * 1_000) / 1_000, round(point.longitude * 1_000) / 1_000), home)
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

  fun plusOne() = copy(dayCount = dayCount + 1, monthCount = monthCount + 1)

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
  /** A notice was already given for this rain, or it is already falling; [drySince] counts the dry time that ends it. */
  val episode: Boolean = false,
  val drySince: Long = 0L,
  /** The prediction whose notice may still be taken back. */
  val live: Live? = null,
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
) {
  /** [raining]: whether it said it was raining; null when 1.107.0 did not keep it. */
  data class Check(val at: Long, val point: WeatherPoint, val onsetAt: Long?, val raining: Boolean? = false)
  data class Live(val id: Long, val startAt: Long)
  /** [id]: its record when only the radar predicted it. [seenAt]: the last check that saw this rain. */
  data class RadarRain(val id: Long?, val startAt: Long, val seenAt: Long)

  /** After the clock moved back, nothing kept may hold the work until that future arrives. */
  fun normalized(now: Long) = copy(
    last = last?.takeIf { it.at <= now }, drySince = drySince.coerceAtMost(now), lastRunAt = lastRunAt.takeIf { it <= now } ?: 0L,
    nextCheckAt = nextCheckAt.coerceAtMost(now + NowcastRules.CALM), radarRain = radarRain?.takeIf { it.seenAt <= now },
    radar = radar?.takeIf { it.at <= now })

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

  fun answered(now: Long) = copy(answeredAt = now, error = null, errorAt = 0L, keyRejected = false, pausedUntil = 0L, pausedBy = null)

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
      .put("raining", it.raining) })
    .put("episode", episode).put("drySince", drySince).put("live", live?.let { JSONObject().put("id", it.id).put("start", it.startAt) })
    .put("radarRain", radarRain?.let { JSONObject().put("id", it.id).put("start", it.startAt).put("seen", it.seenAt) }).put("radar", radar?.json())
    .put("attentive", attentive).put("lastRunAt", lastRunAt).put("nextCheckAt", nextCheckAt).put("pausedUntil", pausedUntil)
    .put("pausedBy", pausedBy?.name).put("keyRejected", keyRejected).put("answeredAt", answeredAt).put("error", error?.name).put("errorAt", errorAt)
    .put("day", usage.day).put("dayCount", usage.dayCount).put("month", usage.month).put("monthCount", usage.monthCount).toString()

  companion object {
    fun decode(text: String): NowcastState {
      val o = JSONObject(text)
      fun error(key: String) = NowcastError.entries.firstOrNull { it.name == o.optString(key) }
      return NowcastState(
        o.optJSONObject("last")?.let { Check(it.getLong("at"), WeatherPoint(it.getDouble("lat"), it.getDouble("lon")),
          if (it.has("onset")) it.getLong("onset") else null,
          // 1.107.0 kept no start when it was raining, nor when there was no rain at all.
          if (it.has("raining")) it.getBoolean("raining") else if (it.has("onset")) false else null) },
        o.optBoolean("episode"), o.optLong("drySince"), o.optJSONObject("live")?.let { Live(it.getLong("id"), it.getLong("start")) },
        o.optJSONObject("radarRain")?.let { RadarRain(if (it.has("id")) it.getLong("id") else null, it.getLong("start"), it.getLong("seen")) },
        o.optJSONObject("radar")?.let { RadarNote.of(it) },
        o.optBoolean("attentive"), o.optLong("lastRunAt"), o.optLong("nextCheckAt"), o.optLong("pausedUntil"), error("pausedBy"),
        o.optBoolean("keyRejected"), o.optLong("answeredAt"), error("error"), o.optLong("errorAt"),
        NowcastUsage(o.optString("day"), o.optInt("dayCount"), o.optString("month"), o.optInt("monthCount")))
    }
  }
}

object NowcastRules {
  const val MINUTE = 60_000L
  /** Below this a minute is dry. */
  const val WET_MM_H = 0.3
  /** «Empieza a llover»: this many wet minutes out of [SPAN] in a row. */
  const val SPAN_WET = 5
  const val SPAN = 8
  /** The notice is given when the rain begins between these. */
  const val LEAD_MIN = 3 * MINUTE
  const val LEAD_MAX = 25 * MINUTE
  /** From this rate a notice needs no confirmation. */
  const val STRONG_MM_H = 1.0
  /** The previous check confirms when it is this recent, said about the same start and was made about here. */
  const val CONFIRM_AGE = 15 * MINUTE
  const val CONFIRM_DRIFT = 15 * MINUTE
  const val CONFIRM_KM = 2.0
  /**
   * Too late for a second check to confirm it (the start is nearer than [ATTENTIVE] + [LEAD_MIN]): the notice goes out
   * without it when this many of the first [LONG_SPAN] minutes are wet.
   */
  const val LONG_SPAN_WET = 12
  const val LONG_SPAN = 20
  /** The radar and Rainbow speak of the same rain, enough to confirm it. */
  const val RADAR_DRIFT = 20 * MINUTE
  /** The previous check must be this recent, and about here, to say the rain began without a notice. */
  const val MISSED_AGE = 60 * MINUTE
  /** What the radar said is still worth keeping with an omission. */
  const val RADAR_RECENT = 30 * MINUTE
  /** The dry time that ends an episode; rain expected within the same time keeps it open. */
  const val EPISODE_DRY = 60 * MINUTE
  /** Without a good answer for this long (the reach of a forecast), what was known no longer applies. */
  const val EPISODE_STALE = 4 * 60 * MINUTE
  /** A notice leaves the screen this long after the predicted start. */
  const val NOTICE_LIFE = 30 * MINUTE
  /** The two paces, and the least time between two alarms. */
  const val CALM = 20 * MINUTE
  const val ATTENTIVE = 10 * MINUTE
  const val ALARM_GAP = 10 * MINUTE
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
  private const val REACH_MINUTES = 240

  /** The first rain of a forecast: when it begins, its highest rate over [SPAN] minutes and the wet ones of [LONG_SPAN]. */
  data class Onset(val at: Long, val peak: Double, val wetMinutes: Int)

  /** What a forecast says at a moment. */
  data class Reading(val raining: Boolean, val onset: Onset?)

  /** Null when the forecast has too many gaps to say it stays dry: not an answer. */
  fun read(slots: List<NowcastSlot>, now: Long): Reading? {
    val ordered = slots.sortedBy { it.beginMillis }
    var index = 0
    val minutes = List(REACH_MINUTES) { minute ->
      val at = now + minute * MINUTE
      while (index < ordered.size && ordered[index].endMillis <= at) index++
      ordered.getOrNull(index)?.takeIf { it.beginMillis <= at }
    }
    fun wet(slot: NowcastSlot?) = (slot?.rate ?: 0.0) >= WET_MM_H
    // A forecast may begin a minute or two ahead of the phone's clock.
    val raining = wet(minutes.take(3).firstOrNull { it?.rate != null })
    val first = minutes.indices.firstOrNull { i ->
      wet(minutes[i]) && minutes.subList(i, minOf(i + SPAN, minutes.size)).count(::wet) >= SPAN_WET
    }
    val onset = first?.let { i ->
      Onset(maxOf(now, minutes[i]!!.beginMillis), minutes.subList(i, minOf(i + SPAN, minutes.size)).maxOf { it?.rate ?: 0.0 },
        minutes.subList(i, minOf(i + LONG_SPAN, minutes.size)).count(::wet))
    }
    if (!raining && onset == null && minutes.take(KNOWN_MINUTES).count { it?.rate != null } < KNOWN_MIN) return null
    return Reading(raining, onset)
  }

  /** The same rain said again by a check of a few minutes ago, made about here. */
  fun confirmed(previous: NowcastState.Check?, onset: Onset, place: NowcastPlace, now: Long): Boolean =
    previous?.onsetAt != null && now - previous.at in 0..CONFIRM_AGE && abs(previous.onsetAt - onset.at) <= CONFIRM_DRIFT &&
      previous.point.distanceTo(place.point) <= CONFIRM_KM

  /**
   * [notice]: a prediction that met the rule. [retract]: the notice of [NowcastState.live] to take back. [missed]: it
   * began to rain and nothing had been predicted. [radarOnly]: a rain only the radar sees, to record and never to
   * notify. [seconded]: the prediction whose rain the radar now sees too.
   */
  data class Decision(val state: NowcastState, val notice: Notice? = null, val retract: Long? = null, val missed: Boolean = false,
    val radarOnly: NowcastState.RadarRain? = null, val seconded: Long? = null)
  data class Notice(val id: Long, val startAt: Long, val peak: Double, val reason: NowcastLog.Reason)

  /** Why the rain that begins at [onset] can be notified now; null when it must wait for the next check. */
  private fun reason(before: NowcastState, onset: Onset, place: NowcastPlace, now: Long, radarStart: Long?): NowcastLog.Reason? = when {
    onset.at - now !in LEAD_MIN..LEAD_MAX -> null
    confirmed(before.last, onset, place, now) -> NowcastLog.Reason.CONFIRMED
    onset.peak >= STRONG_MM_H -> NowcastLog.Reason.STRONG
    onset.at - now < ATTENTIVE + LEAD_MIN -> NowcastLog.Reason.LATE.takeIf { onset.wetMinutes >= LONG_SPAN_WET }
    radarStart != null && abs(radarStart - onset.at) <= RADAR_DRIFT -> NowcastLog.Reason.RADAR
    else -> null
  }

  /**
   * [radar] is what it said in this same check. It works in the shadow: with [radarConfirms] it can stand in for the
   * second check of a light rain, and in no case does it stop, delay or take back a notice.
   */
  fun decide(before: NowcastState, reading: Reading, place: NowcastPlace, now: Long, radar: RadarNote? = null,
    radarConfirms: Boolean = false): Decision {
    val onset = reading.onset
    val near = reading.raining || onset != null && onset.at - now <= EPISODE_DRY
    val drySince = if (near) 0L else before.drySince.takeIf { it > 0 } ?: now
    val stale = before.last == null || now - before.last.at > EPISODE_STALE
    val episode = before.episode && !stale && (near || now - drySince < EPISODE_DRY)
    // Rain that moved past the life of its notice is, for whoever read it, rain that did not come.
    val gone = before.live?.takeIf { now < it.startAt && !reading.raining && (onset == null || onset.at > it.startAt + NOTICE_LIFE) }
    val arrival = radar?.takeIf { it.view == RadarNote.View.ARRIVAL }?.startAt
    val seen = before.radarRain?.takeIf { now - it.seenAt < EPISODE_DRY }
    val notice = onset?.takeIf { !reading.raining && !episode }
      ?.let { reason(before, it, place, now, arrival.takeIf { radarConfirms }) }
      ?.let { reason ->
        // The same rain the radar alone had predicted, before asking about it: one record.
        val same = seen?.takeIf { abs(it.startAt - onset.at) < NowcastLog.OMISSION_GAP && now < it.startAt + NowcastLog.ASK_AFTER }?.id
        Notice(same ?: now, onset.at, onset.peak, reason)
      }
    val missed = reading.raining && !episode && before.last?.let {
      it.raining == false && now - it.at in 0..MISSED_AGE && it.point.distanceTo(place.point) <= CONFIRM_KM
    } == true
    val radarOnly = arrival?.takeIf { seen == null && !episode && !reading.raining && notice == null }
      ?.let { NowcastState.RadarRain(now, it, now) }
    val radarRain = radarOnly ?: when {
      arrival != null || reading.raining && seen != null -> seen?.copy(seenAt = now) ?: NowcastState.RadarRain(null, arrival!!, now)
      else -> seen
    }
    val live = before.live?.takeIf { gone == null && now < it.startAt }
    return Decision(before.copy(
      last = NowcastState.Check(now, place.point, onset?.at?.takeIf { !reading.raining }, reading.raining),
      episode = episode || notice != null || reading.raining, drySince = drySince,
      live = notice?.let { NowcastState.Live(it.id, it.startAt) } ?: live, radarRain = radarRain),
      notice, gone?.id, missed, radarOnly,
      live?.takeIf { arrival != null && notice == null && !reading.raining && abs(it.startAt - arrival) < NowcastLog.OMISSION_GAP }?.id)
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

  fun paced(state: NowcastState, attentive: Boolean, now: Long) =
    state.copy(attentive = attentive, nextCheckAt = now + if (attentive) ATTENTIVE else CALM)

  /** Whether this run asks the source, and not only «¿Llovió?». */
  fun due(state: NowcastState, hours: NowcastHours, now: Long, zone: ZoneId): Boolean =
    !state.keyRejected && maxOf(state.nextCheckAt, state.pausedUntil) <= now + 1_000L && hours.open(now, zone)

  /** The one alarm: the next check or the next question, never less than [ALARM_GAP] after the last run. */
  fun alarmAt(state: NowcastState, hours: NowcastHours, questionAt: Long?, now: Long, zone: ZoneId): Long? {
    val earliest = maxOf(now + 5_000L, state.lastRunAt + ALARM_GAP)
    val check = if (state.keyRejected) null else hours.next(maxOf(state.nextCheckAt, state.pausedUntil, earliest), zone)
    return listOfNotNull(check, questionAt?.coerceAtLeast(earliest)).minOrNull()
  }

  /** «unos 15 minutos»: to the nearest five, never zero. */
  fun roundedMinutes(startAt: Long, now: Long): Int =
    (round((startAt - now) / (5.0 * MINUTE)).toInt() * 5).coerceAtLeast(5)
}
