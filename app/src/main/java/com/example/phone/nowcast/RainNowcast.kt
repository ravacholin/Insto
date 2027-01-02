package com.example.phone.nowcast

import com.example.phone.weather.HourlyRain
import com.example.phone.weather.HourlyRain.Intensity
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import org.json.JSONArray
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
  /** The same for whoever waits [budgetMillis] and no more (1.125.0): the source's own limits end before. */
  suspend fun forecast(point: WeatherPoint, budgetMillis: Long): NowcastReply = forecast(point)
  /** When the source's data was last renewed, in epoch seconds; null when it cannot say. It takes no request of the quota. */
  suspend fun snapshot(): Long? = null
}

/** One stretch of the forecast. [rate] is null when the source gave none: never zero. [type] is as published. */
data class NowcastSlot(val beginMillis: Long, val endMillis: Long, val rate: Double?, val type: String?)

/** A forecast, or why there is none. A failure is never «it will not rain». */
sealed interface NowcastReply {
  data class Forecast(val slots: List<NowcastSlot>) : NowcastReply
  data class Failed(val error: NowcastError, val retryAfterMillis: Long? = null) : NowcastReply {
    /** What was behind [error] (1.125.0), only to be told: two failures are the same one without it. */
    var fault: NowcastFault? = null
      private set
    fun because(fault: NowcastFault?): Failed = also { it.fault = fault }
  }
}

enum class NowcastError(val text: String) {
  KEY("Rainbow rechazó la clave. Sus consultas quedan detenidas hasta que la cambies o «Probar» funcione."),
  QUOTA("Rainbow pidió esperar: se alcanzó el límite de consultas."),
  NO_COVERAGE("Rainbow no tiene cobertura en este lugar."),
  NETWORK("No hubo conexión con Rainbow o tardó demasiado."),
  SERVER("Rainbow tuvo un error."),
  MALFORMED("Rainbow respondió algo que no se pudo leer."),
  CAP("Se alcanzó el tope propio de consultas."),
  NO_PLACE("No hay una ubicación para consultar."),
  /** The whole run, not only the source (1.118.0). */
  TIMEOUT("La consulta no terminó a tiempo."),
  /** There is no key, or it cannot be read (1.126.0): nobody asked and nobody refused. */
  NO_KEY("Sin una clave de Rainbow que se pueda usar."),
  /** The run had no time left for it (1.126.0), which says nothing of the source. */
  NO_TIME("No alcanzó el tiempo para consultar a Rainbow."),
}

/**
 * Where a check was made. [home]: the habitual locality, for lack of the phone's position; [name] is then its name.
 * [positionedAt] and [approximate]: when that position was read and how, however many checks use it since; null for the
 * habitual locality, which is always now.
 */
data class NowcastPlace(val point: WeatherPoint, val home: Boolean, val name: String? = null, val positionedAt: Long? = null, val approximate: Boolean = false) {
  companion object {
    /** How old the last known position, or the check that had one, may be before the habitual locality is used. */
    const val KNOWN_AGE = 60 * NowcastRules.MINUTE

    /**
     * Where the phone is (1.112.0): [verified], a position under 10 minutes old or just read; the last [known] one; the
     * point of the last check made with one. Null: only the habitual locality is left. Using a point again never makes it
     * younger, whichever of the three it came from (1.118.0).
     */
    internal fun phone(verified: WeatherFix?, known: WeatherFix?, last: NowcastState.Check?, now: Long): NowcastPlace? {
      (verified ?: known?.takeIf { now - it.time in 0..KNOWN_AGE })?.let {
        return of(it.point, home = false).copy(positionedAt = minOf(it.time, now), approximate = it.approximate) }
      return last?.takeIf { it.home == false && now - it.positionedAt in 0..KNOWN_AGE }
        ?.let { of(it.point, home = false).copy(positionedAt = it.positionedAt, approximate = it.approximate) }
    }

    /** Three decimals (about 100 m): what is sent to the source and compared between two checks. */
    fun of(point: WeatherPoint, home: Boolean, name: String? = null) = NowcastPlace(
      WeatherPoint(round(point.latitude * 1_000) / 1_000, round(point.longitude * 1_000) / 1_000), home, name)
  }
}

/** The hours in which it asks by itself and warns; a question is answered with new data at any time (1.124.0). In minutes of the local day. The same hour twice is the whole day. */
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
data class NowcastUsage(val day: String = "", val dayCount: Int = 0, val month: String = "", val monthCount: Int = 0,
  /** Of the month (1.118.0): the checks that said how new their data was, and how many of them brought the data of the one before. */
  val dated: Int = 0, val repeated: Int = 0,
  /**
   * Of the month (1.119.0): the forecasts compared with the one before by what they say ([ForecastPrint]), and how many
   * times the snapshot said the opposite: [changed], the same data with other content; [unchanged], new data with the same one.
   */
  val compared: Int = 0, val changed: Int = 0, val unchanged: Int = 0) {
  fun at(date: LocalDate): NowcastUsage {
    val today = date.toString()
    val thisMonth = today.take(7)
    return (if (month == thisMonth) this else NowcastUsage()).copy(day = today, dayCount = if (day == today) dayCount else 0, month = thisMonth)
  }

  fun plus(requests: Int) = copy(dayCount = dayCount + requests, monthCount = monthCount + requests)

  fun answered(repeated: Boolean) = copy(dated = dated + 1, repeated = this.repeated + if (repeated) 1 else 0)

  /** [dated]: the snapshot was the one of the check before; [said]: so was what the forecast says. */
  fun compared(dated: Boolean, said: Boolean) = copy(compared = compared + 1, changed = changed + if (dated && !said) 1 else 0, unchanged = unchanged + if (!dated && said) 1 else 0)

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

/**
 * What survives between two checks, in `noBackupFilesDir`. Its places are rounded and there is no history of them: the
 * one of the last check and, only while it matters, the one of each rain or notice kept ([tidy]).
 */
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
  /** Rainbow's next moment; [pausedUntil] and [keyRejected] hold it, and nothing else (1.119.0). */
  val nextCheckAt: Long = 0L,
  /** After a 429 or the own limit. Up to 1.117.0, also after a 404: see [uncovered]. */
  val pausedUntil: Long = 0L,
  /** Why it is paused; null when it is not. */
  val pausedBy: NowcastError? = null,
  /** 401 or 403: no request to Rainbow until the key changes or «Probar» works. */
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
  /** What each origin keeps of the rain itself, apart from its notice (1.116.0). */
  val fall: Fall = Fall(),
  val homeFall: Fall = Fall(),
  /** The checks of the last [NowcastRules.CONSULTS_AGE], to say why a rain was missed (1.116.0). */
  val consults: List<Consult> = emptyList(),
  /** Where the rain of [rainAt] and [homeRainAt] was seen (1.118.0). Null: up to 1.117.0 it did not say, and it counts as here. */
  val rainPoint: WeatherPoint? = null,
  val homeRainPoint: WeatherPoint? = null,
  /** The stay each origin is in: another one begins farther than [NowcastRules.SAME_PLACE_KM] from its point. */
  val episode: Episode? = null,
  val homeEpisode: Episode? = null,
  /** Where the source has no coverage, and until when it is not asked there. */
  val uncovered: List<Uncovered> = emptyList(),
  /** The last [NowcastRules.RUNS_MAX] runs of the alarm, without a place. */
  val runs: List<Run> = emptyList(),
  val renewal: Renewal = Renewal(),
  /** Where and when the last check was recorded, to write the next one as a distance from it. */
  val recorded: Episode? = null,
  /**
   * The last answer to a question or to «Probar» (1.119.0), apart from [answeredAt], which is the monitoring's own: asking
   * by hand proves the key, not that the phone wakes up and asks. Up to 1.118.0 both were [answeredAt].
   */
  val manualAt: Long = 0L,
  /** Where a question found no coverage: only questions are not asked there again. */
  val unserved: List<Uncovered> = emptyList(),
  /** The radar's next moment (1.119.0): Rainbow's own while Rainbow is asked, so that one alarm serves both. */
  val radarCheckAt: Long = nextCheckAt,
  /** What the radar's images took, by day: the last [NowcastRules.RADAR_DAYS]. */
  val radarUse: List<RadarDay> = emptyList(),
  /** Of the forecast of [last]. */
  val print: ForecastPrint? = null,
  /** The last time the radar had something to say, rain or not. */
  val radarAnsweredAt: Long = 0L,
  /** The rain the notice on screen goes with (1.120.0). Apart from everything a notice is decided with. */
  val follow: RainFollow? = null,
  /** The rain «Avisar cuando esté por parar» is about (1.120.0). */
  val stop: RainStop? = null,
  /** The data of the last answer, also when it was too old to be [last] (1.123.0). Null up to 1.122.0: see [latest]. */
  val data: Long? = null,
  /** Whether the last rain is over, for [follow] and [stop] (1.123.0). */
  val end: RainEnd? = null,
  /** How each radar has been publishing and answering (1.124.0): the last [RADARS_MAX] asked, the latest at the end. */
  val radars: List<RadarHealth> = emptyList(),
  /** There is no key of Rainbow (1.126.0), as it was the last time it was looked at ([keyed]): it holds Rainbow and nothing else. */
  val keyMissing: Boolean = false,
) {
  /** Rainbow is not asked until the key changes: its next moment counts for nothing. */
  val keyless: Boolean get() = keyMissing || keyRejected
  fun keyed(present: Boolean) = if (keyMissing == !present) this else copy(keyMissing = !present)
  /** Another key, or none (1.126.0): what the one before had of its own, its errors and its limits, goes with it. */
  fun rekeyed(present: Boolean) = copy(keyMissing = !present, keyRejected = false, pausedUntil = 0L, pausedBy = null, error = null, errorAt = 0L, failures = 0)

  fun health(radar: String): RadarHealth = radars.firstOrNull { it.radar == radar } ?: RadarHealth(radar)
  /** What a look found, also one made by hand: it moves neither the pace nor what the monitoring knows. */
  fun reported(report: RadarReport, day: LocalDate, metered: Boolean): NowcastState =
    (if (report.arrived.isEmpty()) this else downloaded(day, report.arrived.size, report.bytes))
      .copy(radars = (radars.filter { it.radar != report.radar } + health(report.radar).plus(report, day, metered)).takeLast(RADARS_MAX))
  /** The mobile data the radars took on [day]. */
  fun metered(day: LocalDate): Long = radars.sumOf { it.on(day).metered }

  val latest: Long? get() = data ?: last?.snapshot

  data class RadarDay(val day: String, val frames: Int, val bytes: Long)
  fun downloaded(day: LocalDate, frames: Int, bytes: Long): NowcastState {
    val old = radarUse.firstOrNull { it.day == day.toString() } ?: RadarDay(day.toString(), 0, 0L)
    return copy(radarUse = (radarUse - old + old.copy(frames = old.frames + frames, bytes = old.bytes + bytes)).takeLast(NowcastRules.RADAR_DAYS))
  }

  /** Why Rainbow is not asked now; null when it can be. */
  fun blockedBy(now: Long): NowcastError? = if (keyMissing) NowcastError.NO_KEY else if (keyRejected) NowcastError.KEY else (pausedBy ?: NowcastError.QUOTA).takeIf { pausedUntil > now + 1_000L }

  /** What the check after [before] was answered, compared with the one before and kept for the next (1.119.0). It decides nothing. */
  fun printed(before: NowcastState, slots: List<NowcastSlot>): NowcastState {
    val now = last ?: return this
    val old = before.last?.takeIf { it.point == now.point && it.snapshot != null && now.snapshot != null && before.print?.at == it.at }
    val said = old?.let { before.print!!.same(slots) }
    return copy(print = ForecastPrint.of(slots, now.at), usage = if (said == null) usage else usage.compared(old.snapshot == now.snapshot, said))
  }

  /**
   * [raining]: whether it said it was raining; null when 1.107.0 did not keep it. [home]: made for the habitual
   * locality; null up to 1.111.0, which did not keep it. [positionedAt]: the check whose position [point] is.
   * [approximate]: that position was an approximate one. [snapshot]: the data it was answered with ([RainNowcastSource.snapshot]). [heavyAt]: when it said the heavy rain begins.
   * [trust]: how much its rain ahead can be counted on, with the sources that had answered.
   */
  data class Check(val at: Long, val point: WeatherPoint, val onsetAt: Long?, val raining: Boolean? = false, val home: Boolean? = false,
    val positionedAt: Long = at, val snapshot: Long? = null, val heavyAt: Long? = null, val approximate: Boolean = false,
    val trust: NowcastConfidence.Trust? = null) {
    /** It was made with data too old to say anything of what comes (1.119.0). */
    val stale: Boolean get() = NowcastRules.stale(snapshot, at)
  }
  /**
   * [firstAt]: the start it was given for; [shownAt]: the one it shows now. [live]: it can still move or be taken back.
   * [id] is the time of the check that gave it, or of the radar's prediction it joined. [home]: given for the habitual
   * locality. [doubt]: the check that found it without its rain; a second one in a row takes it back (1.112.0).
   * [heaviest]: the rate its words were taken from; null up to 1.111.0. [sounded]: the highest intensity it has sounded
   * with; null when it is the one of [heaviest]. [waiting]: a scene silenced it and nobody has seen it (1.116.0).
   * [point]: where it was given for, while it can be tapped; after that only its [episode] is left (1.118.0).
   * [unposted]: it is still to be posted, with these words: the process died, it was blocked or Android refused it.
   * [floor]: it is «Viene más fuerte», about the rain from this rate up ([NowcastRules.floor]); null for the others.
   * [byRadar]: the radar alone gave it, and until Rainbow sees its rain only the radar moves it or takes it back.
   */
  data class Warned(val id: Long, val firstAt: Long, val shownAt: Long = firstAt, val live: Boolean = true, val retracted: Boolean = false,
    val home: Boolean = false, val doubt: Doubt? = null, val heaviest: Double? = null, val sounded: Intensity? = null,
    val waiting: Waiting? = null, val point: WeatherPoint? = null, val episode: Long? = null, val unposted: Waiting? = null, val byRadar: Boolean = false,
    val floor: Double? = null) {
    /** Up to 1.111.0 it did not say: it is not given again for that. */
    val loudest: Intensity get() = sounded ?: heaviest?.let(NowcastRules::level) ?: Intensity.HEAVY
    fun alive(now: Long) = live && now < shownAt + NowcastRules.NOTICE_LIFE
  }
  /** The words a notice nobody has seen still has to say: how long and how much, and the habitual locality when it is its place. */
  data class Waiting(val lasts: String?, val place: String?)
  /**
   * [peak]: the highest rate seen in the rain of [rainAt], null when it is not known. [heavy]: «Se larga fuerte», which
   * lives while it rains, when a [Warned] has already ended. [begun]: «Está empezando a llover». Its place is the one of
   * [rainPoint]; the notices have their own. [told]: the highest rate, in mm/h, a notice of this rain sounded for, and
   * [worse]: «Viene más fuerte» was already given for it, once per rain (1.118.0).
   */
  data class Fall(val peak: Double? = null, val heavy: Warned? = null, val begun: Begun? = null, val told: Double? = null, val worse: Boolean = false)
  /** [id]: its notice; 0 up to 1.117.0. [point] and [episode]: as in [Warned]. */
  data class Begun(val at: Long, val level: Intensity, val id: Long = 0L, val point: WeatherPoint? = null, val episode: Long? = null)
  /** [id] says that two things happened about the same place, without saying where: it is what the log keeps. */
  data class Episode(val id: Long, val point: WeatherPoint)
  data class Uncovered(val point: WeatherPoint, val until: Long)
  /**
   * What the age of the source's data says of when new data can be read (1.118.0). [lag]: how long after its own time it
   * is still not there. [fastest]: the shortest time seen between two data, to know whether [NowcastRules.RENEWAL] is right.
   */
  data class Renewal(val lag: Long = 0L, val fastest: Long? = null) {
    /** [snapshot] and [before], the data of this check and of the one before, in epoch seconds. */
    fun seen(snapshot: Long, before: Long?, now: Long): Renewal {
      val age = now - snapshot * 1_000
      val between = before?.let { (snapshot - it) * 1_000 }?.takeIf { it > 0 }
      return Renewal(when {
        // Older than twice the usual, the source is not renewing: it says nothing of when it does.
        age !in 0 until 2 * NowcastRules.RENEWAL -> lag
        age > NowcastRules.RENEWAL + lag -> minOf(age - NowcastRules.RENEWAL, NowcastRules.RENEWAL - NowcastRules.MINUTE)
        age < lag -> age
        else -> lag
      }, listOfNotNull(fastest, between).minOrNull())
    }
  }

  /** [plannedAt]: when the alarm was due. Without an end, the process died in the middle. */
  data class Run(val plannedAt: Long, val startedAt: Long, val endedAt: Long? = null, val result: Result? = null) {
    /** [RADAR]: only the radar was asked, because Rainbow could not be (1.119.0). */
    enum class Result { ASKED, NOT_DUE, ERROR, TIMEOUT, RADAR }
  }
  /**
   * One check: its answer or its [error], and [why] it gave no notice; null when it gave one or there was no rain ahead.
   * [onsetAt]: null without rain, and when it was already falling. Never where it was made; [home] only says which origin.
   */
  data class Consult(val at: Long, val home: Boolean?, val error: NowcastError? = null, val raining: Boolean = false, val onsetAt: Long? = null,
    val peak: Double = 0.0, val why: NowcastRules.Why? = null, val episode: Long? = null) {
    /** It says something of the rain: it was answered, and not with old data (1.123.0). */
    val useful: Boolean get() = error == null && why != NowcastRules.Why.STALE
  }
  data class Doubt(val at: Long, val snapshot: Long? = null)
  /** [id]: its record when only the radar predicted it. [seenAt]: the last check that saw this rain. */
  data class RadarRain(val id: Long?, val startAt: Long, val seenAt: Long, val point: WeatherPoint? = null)

  /** [last] with how much its rain can be counted on (1.118.0): it only goes with the check, and decides nothing. */
  fun trusted(trust: NowcastConfidence.Trust?) = if (trust == null) this else copy(last = last?.copy(trust = trust))

  fun rainAt(home: Boolean) = if (home) homeRainAt else rainAt
  fun warned(home: Boolean) = if (home) homeWarned else warned
  fun fall(home: Boolean) = if (home) homeFall else fall
  fun episode(home: Boolean) = if (home) homeEpisode else episode
  fun withWarned(home: Boolean, edit: (Warned) -> Warned) = if (home) copy(homeWarned = homeWarned?.let(edit)) else copy(warned = warned?.let(edit))

  /** A notice of this rain sounds now for [heaviest]. */
  fun told(home: Boolean, heaviest: Double?): NowcastState {
    fun Fall.told() = copy(told = listOfNotNull(told, heaviest).maxOrNull())
    return if (home) copy(homeFall = homeFall.told()) else copy(fall = fall.told())
  }

  fun consulted(consult: Consult) = copy(consults = (consults.filter { consult.at - it.at in 0..NowcastRules.CONSULTS_AGE } + consult).takeLast(NowcastRules.CONSULTS_MAX))

  /**
   * The scene that silenced a notice is over: the notice, with the last time and words known, and the state in which it
   * has been given. Null when none waits, or its rain has come, was taken back or should have begun by now.
   */
  fun release(now: Long, which: (Warned) -> Boolean = { true }): Pair<NowcastState, Warned>? = silenced(now).firstOrNull(which)
      ?.let { given -> withWarned(given.home) { it.copy(waiting = null, sounded = null) }.told(given.home, given.heaviest) to given }

  /** The notices a scene silenced that are still of use. */
  fun silenced(now: Long): List<Warned> = listOfNotNull(warned, homeWarned).filter { it.waiting != null && it.live && !it.retracted && now < it.shownAt }

  /** Where the notice [id] was given for, while it can be tapped (1.118.0). [home]: for the habitual locality. */
  fun notified(id: Long): Notified? = follow?.takeIf { it.id == id }?.let { Notified(it.point, it.home) } ?: stop?.takeIf { it.given?.id == id }?.let { Notified(it.point, it.home) } ?: listOf(false, true).firstNotNullOfOrNull { home ->
    val fall = fall(home)
    (listOfNotNull(warned(home), fall.heavy).firstOrNull { it.id == id }?.point ?: fall.begun?.takeIf { it.id == id }?.point)?.let { Notified(it, home) }
  }
  data class Notified(val point: WeatherPoint, val home: Boolean)

  /** Until when the source is not asked about [point], because it said it does not cover it; null when it can be. */
  fun uncoveredUntil(point: WeatherPoint, now: Long, byHand: Boolean = false): Long? =
    (if (byHand) uncovered + unserved else uncovered).filter { now < it.until && it.point.distanceTo(point) <= NowcastRules.UNCOVERED_KM }.maxOfOrNull { it.until }

  /** The source does not cover [point]. What a check there does not ask says nothing new. */
  fun uncovered(point: WeatherPoint, now: Long) = if (uncoveredUntil(point, now) != null) this
    else copy(uncovered = uncovered.with(point, now))
  private fun List<Uncovered>.with(point: WeatherPoint, now: Long) = (filter { now < it.until } + Uncovered(point, now + NowcastRules.LONG_PAUSE)).takeLast(NowcastRules.UNCOVERED_MAX)

  /** Forgets the places of what is over: a notice that cannot be tapped any more, a rain that no other can be joined to. */
  private fun tidy(now: Long): NowcastState {
    fun Warned.tidy() = if (point != null && (retracted || now >= shownAt + NowcastRules.NOTICE_LIFE)) copy(point = null) else this
    fun Fall.tidy() = copy(heavy = heavy?.tidy(), begun = begun?.let { if (it.point != null && now >= it.id + NowcastRules.NOTICE_LIFE) it.copy(point = null) else it })
    return copy(warned = warned?.tidy(), homeWarned = homeWarned?.tidy(), fall = fall.tidy(), homeFall = homeFall.tidy(),
      rainPoint = rainPoint.takeIf { now - rainAt < NowcastRules.SAME_RAIN }, homeRainPoint = homeRainPoint.takeIf { now - homeRainAt < NowcastRules.SAME_RAIN },
      radarRain = radarRain?.takeIf { now - it.seenAt < NowcastRules.RADAR_GAP }, uncovered = uncovered.filter { now < it.until }, unserved = unserved.filter { now < it.until }, runs = runs.filter { it.startedAt <= now },
      recorded = recorded?.takeIf { now - it.id in 0 until NowcastRecording.MEMORY }, follow = follow?.takeIf { it.at <= now && now < it.until }, stop = stop?.takeIf { it.lasts(now) }, end = end?.takeIf { it.at <= now })
  }

  fun withHeavy(home: Boolean, edit: (Warned) -> Warned) = if (home) copy(homeFall = homeFall.copy(heavy = homeFall.heavy?.let(edit)))
    else copy(fall = fall.copy(heavy = fall.heavy?.let(edit)))

  /** The notice still to be posted whose rain has not come (1.118.0), «Se larga fuerte» first. [heavier]: it is that one. */
  fun undelivered(now: Long): Undelivered? = pending(now).firstOrNull()
  fun pending(now: Long): List<Undelivered> =
    (listOfNotNull(fall.heavy, homeFall.heavy).map { Undelivered(it, heavier = true) } + listOfNotNull(warned, homeWarned).map { Undelivered(it, heavier = false) })
      .filter { (given) -> given.unposted != null && given.waiting == null && given.live && !given.retracted && now < given.shownAt }
  data class Undelivered(val given: Warned, val heavier: Boolean)

  /** The notices [ids] are of a place that was left (1.119.0): as in [NowcastRules.arrived], nothing of them stays. */
  fun without(ids: Collection<Long>): NowcastState {
    fun Warned?.kept() = this?.takeIf { it.id !in ids }
    return copy(warned = warned.kept(), homeWarned = homeWarned.kept(), fall = fall.copy(heavy = fall.heavy.kept()), homeFall = homeFall.copy(heavy = homeFall.heavy.kept()),
      follow = follow?.takeIf { it.id !in ids })
  }

  /** Android took it: it is not posted again. */
  fun posted(id: Long): NowcastState {
    fun Warned.posted() = if (this.id == id) copy(unposted = null) else this
    return copy(warned = warned?.posted(), homeWarned = homeWarned?.posted(), fall = fall.copy(heavy = fall.heavy?.posted()),
      homeFall = homeFall.copy(heavy = homeFall.heavy?.posted()))
  }

  /** The data a check was answered with: how new it is and whether it is the one of the check before. */
  fun dated(snapshot: Long?, before: Long?, now: Long) = NowcastData.known(snapshot, now).let { known -> if (known == null) copy(data = null)
    else copy(usage = usage.answered(repeated = known == before), renewal = renewal.seen(known, NowcastData.known(before, now), now), data = known) }

  fun began(run: Run) = copy(runs = (runs + run).takeLast(NowcastRules.RUNS_MAX))

  /**
   * How the run that began at [started] ended. [due]: it was one to ask. [cut]: its time was over: when nothing of its
   * check was kept yet, that is what is kept, and it is tried again soon like any other failure. [rainbow]: it was asked.
   */
  fun ended(started: Long, now: Long, due: Boolean, cut: Boolean, rainbow: Boolean = true): NowcastState {
    if (runs.none { it.startedAt == started && it.endedAt == null }) return this
    val check = consults.lastOrNull()?.takeIf { it.at >= started }
    val lost = due && cut && check == null
    val result = when {
      !due -> Run.Result.NOT_DUE
      lost -> Run.Result.TIMEOUT
      !rainbow -> Run.Result.RADAR
      check != null && check.error == null -> Run.Result.ASKED
      else -> Run.Result.ERROR
    }
    val ended = copy(runs = runs.map { if (it.startedAt == started && it.endedAt == null) it.copy(endedAt = now, result = result) else it })
    return if (!lost || !rainbow) ended else NowcastRules.pacedAfter(NowcastError.TIMEOUT,
      ended.copy(error = NowcastError.TIMEOUT, errorAt = now).consulted(Consult(now, null, NowcastError.TIMEOUT)), attentive, now)
  }

  /** After the clock moved back, nothing kept may hold the work until that future arrives. Also forgets what is over ([tidy]). */
  fun normalized(now: Long) = copy(
    last = last?.takeIf { it.at <= now }, data = NowcastData.known(data, now), rainAt = rainAt.takeIf { it <= now } ?: 0L, warned = warned?.takeIf { it.id <= now },
    homeRainAt = homeRainAt.takeIf { it <= now } ?: 0L, homeWarned = homeWarned?.takeIf { it.id <= now }, lastRunAt = lastRunAt.takeIf { it <= now } ?: 0L,
    nextCheckAt = nextCheckAt.coerceAtMost(now + NowcastRules.CALM), radarCheckAt = radarCheckAt.coerceAtMost(now + if (radar?.gap == RadarGap.OUT_OF_REACH) NowcastRules.RADAR_FAR else NowcastRules.CALM), radarRain = radarRain?.takeIf { it.seenAt <= now },
    radar = radar?.takeIf { it.at <= now }, checkedAt = checkedAt.takeIf { it <= now } ?: 0L,
    fall = fall.normalized(rainAt, now), homeFall = homeFall.normalized(homeRainAt, now), consults = consults.filter { it.at <= now },
    uncovered = uncovered.filter { it.until <= now + NowcastRules.LONG_PAUSE }, unserved = unserved.filter { it.until <= now + NowcastRules.LONG_PAUSE }, radars = radars.map { it.normalized(now) }).tidy(now)

  private fun Fall.normalized(rainAt: Long, now: Long) =
    Fall(peak.takeIf { rainAt <= now }, heavy?.takeIf { it.id <= now }, begun?.takeIf { it.at <= now + NowcastRules.LEAD_MIN }, told, worse)

  /**
   * The last error of the radar stays until one of its images can be read again, and a check that read none keeps what
   * was known of its images.
   */
  fun heard(note: RadarNote?): NowcastState =
    if (note != null && note.error == null && note.available() == true) noted(note).copy(radarAnsweredAt = note.at) else noted(note)
  private fun noted(note: RadarNote?): NowcastState {
    val before = radar?.takeIf { it.radar == note?.radar }
    return when {
      note == null -> this
      before == null || note.frameAt > before.frameAt -> copy(radar = note)
      else -> copy(radar = note.copy(frameAt = before.frameAt, learned = maxOf(note.learned, before.learned),
        error = note.error ?: before.error, errorAt = if (note.error != null) note.errorAt else before.errorAt))
    }
  }

  /** What turning it off forgets: everything but the usage of both sources, and the last run, so on and off do not multiply requests. */
  fun stopped() = NowcastState(lastRunAt = lastRunAt, usage = usage, renewal = renewal, radarUse = radarUse, radars = radars, keyMissing = keyMissing)

  fun answered(now: Long) = copy(answeredAt = now, error = null, errorAt = 0L, keyRejected = false, pausedUntil = 0L, pausedBy = null, failures = 0)

  /**
   * What a question or «Probar» got (1.119.0). It only says something of the key: that it works, that it was rejected or
   * that it has no requests left. The errors, the failures in a row and the next check are the monitoring's.
   */
  fun answeredByHand(now: Long) = copy(manualAt = now, keyRejected = false, pausedUntil = 0L, pausedBy = null, error = error.takeUnless { it in OF_THE_KEY },
    errorAt = if (error in OF_THE_KEY) 0L else errorAt)
  fun failedByHand(failure: NowcastReply.Failed, now: Long, point: WeatherPoint?): NowcastState = when (failure.error) {
    NowcastError.KEY -> copy(keyRejected = true)
    NowcastError.QUOTA, NowcastError.CAP -> copy(pausedUntil = now + (failure.retryAfterMillis ?: NowcastRules.LONG_PAUSE), pausedBy = failure.error)
    NowcastError.NO_COVERAGE -> if (point == null || uncoveredUntil(point, now, byHand = true) != null) this else copy(unserved = unserved.with(point, now))
    else -> this
  }

  /**
   * What each failure does to the next requests. The last check stays: a failure says nothing about the rain. Only the
   * key and the limits stop every request to it: without coverage at [point], the source is not asked about there (1.118.0).
   */
  fun failed(failure: NowcastReply.Failed, now: Long, point: WeatherPoint? = null): NowcastState {
    val noted = copy(error = failure.error, errorAt = now)
    fun pause(millis: Long) = noted.copy(pausedUntil = now + millis, pausedBy = failure.error)
    return when (failure.error) {
      NowcastError.KEY -> noted.copy(keyRejected = true)
      NowcastError.QUOTA, NowcastError.CAP -> pause(failure.retryAfterMillis ?: NowcastRules.LONG_PAUSE)
      NowcastError.NO_COVERAGE -> if (point == null) noted else noted.uncovered(point, now)
      else -> noted
    }
  }

  fun encode(): String = JSONObject()
    .put("last", last?.let { JSONObject().put("at", it.at).put("lat", it.point.latitude).put("lon", it.point.longitude).put("onset", it.onsetAt)
      .put("raining", it.raining).put("home", it.home).put("positionedAt", it.positionedAt).put("snapshot", it.snapshot).put("heavy", it.heavyAt)
      .put("approximate", it.approximate).put("trust", it.trust?.level?.name).put("also", it.trust?.let { said -> JSONArray(said.also.map { one -> one.name }) }) })
    .put("rainAt", rainAt).put("warned", warned?.json()).put("homeRainAt", homeRainAt).put("homeWarned", homeWarned?.json())
    .put("checkedAt", checkedAt).put("failures", failures)
    .put("radarRain", radarRain?.let { JSONObject().put("id", it.id).put("start", it.startAt).put("seen", it.seenAt).put("point", it.point?.json()) }).put("radar", radar?.json())
    .put("attentive", attentive).put("lastRunAt", lastRunAt).put("nextCheckAt", nextCheckAt).put("pausedUntil", pausedUntil)
    .put("pausedBy", pausedBy?.name).put("keyRejected", keyRejected).put("answeredAt", answeredAt).put("error", error?.name).put("errorAt", errorAt)
    .put("fall", fall.json()).put("homeFall", homeFall.json()).put("consults", JSONArray(consults.map { it.json() }))
    .put("rainPoint", rainPoint?.json()).put("homeRainPoint", homeRainPoint?.json()).put("episode", episode?.json()).put("homeEpisode", homeEpisode?.json())
    .put("recorded", recorded?.json()).put("runs", JSONArray(runs.map { JSONObject().put("planned", it.plannedAt).put("start", it.startedAt).put("end", it.endedAt).put("result", it.result?.name) }))
    .put("uncovered", uncovered.json()).put("unserved", unserved.json()).put("manualAt", manualAt)
    .put("radarCheckAt", radarCheckAt).put("radarUse", JSONArray(radarUse.map { JSONObject().put("day", it.day).put("frames", it.frames).put("bytes", it.bytes) }))
    .put("radarAnsweredAt", radarAnsweredAt).put("print", print?.json()).put("compared", usage.compared).put("changed", usage.changed).put("unchanged", usage.unchanged)
    .put("day", usage.day).put("dayCount", usage.dayCount).put("month", usage.month).put("monthCount", usage.monthCount)
    .put("dated", usage.dated).put("repeated", usage.repeated).put("lag", renewal.lag).put("fastest", renewal.fastest)
    .put("follow", follow?.json()).put("stop", stop?.json()).put("data", data).put("end", end?.json())
    .put("radars", JSONArray(radars.map { it.json() })).put("keyMissing", keyMissing).toString()

  private fun List<Uncovered>.json() = JSONArray(map { JSONObject().put("point", it.point.json()).put("until", it.until) })
  private fun WeatherPoint.json() = JSONObject().put("lat", latitude).put("lon", longitude)
  private fun Episode.json() = JSONObject().put("id", id).put("point", point.json())
  private fun Warned.json() = JSONObject().put("id", id).put("first", firstAt).put("shown", shownAt).put("live", live).put("retracted", retracted)
    .put("home", home).put("doubt", doubt?.let { JSONObject().put("at", it.at).put("snapshot", it.snapshot) }).put("heaviest", heaviest).put("sounded", sounded?.name)
    .put("waiting", waiting?.json()).put("unposted", unposted?.json()).put("point", point?.json()).put("episode", episode).put("byRadar", byRadar).put("floor", floor)
  private fun Waiting.json() = JSONObject().put("lasts", lasts).put("place", place)
  private fun Fall.json() = JSONObject().put("peak", peak).put("heavy", heavy?.json()).put("told", told).put("worse", worse)
    .put("begun", begun?.let { JSONObject().put("at", it.at).put("level", it.level.name).put("id", it.id).put("point", it.point?.json()).put("episode", it.episode) })
  private fun Consult.json() = JSONObject().put("at", at).put("home", home).put("error", error?.name).put("raining", raining).put("onset", onsetAt)
    .put("peak", peak).put("why", why?.name).put("episode", episode)

  companion object {
    /** As many as masks are kept. */
    private const val RADARS_MAX = SinarameRadar.MAX_MASKS
    private val OF_THE_KEY = setOf(NowcastError.KEY, NowcastError.QUOTA, NowcastError.CAP)
    private fun JSONObject.uncovered(key: String) = optJSONArray(key)?.let { rows -> (0 until rows.length()).map { rows.getJSONObject(it) } }.orEmpty()
      .map { Uncovered(point(it.getJSONObject("point")), it.getLong("until")) }
    private fun JSONObject.time(key: String) = if (has(key)) getLong(key) else null
    private fun JSONObject.snapshot() = time("snapshot")
    private fun point(o: JSONObject) = WeatherPoint(o.getDouble("lat"), o.getDouble("lon"))
    private fun JSONObject.point(key: String = "point") = optJSONObject(key)?.let(::point)
    private fun JSONObject.episode(key: String) = optJSONObject(key)?.let { Episode(it.getLong("id"), point(it.getJSONObject("point"))) }
    private fun warned(o: JSONObject) = Warned(o.getLong("id"), o.getLong("first"), o.getLong("shown"), o.getBoolean("live"), o.getBoolean("retracted"),
      o.optBoolean("home"), o.optJSONObject("doubt")?.let { Doubt(it.getLong("at"), it.snapshot()) },
      if (o.has("heaviest")) o.getDouble("heaviest") else null, o.intensity("sounded"),
      o.waiting("waiting"), o.point(), o.time("episode"), o.waiting("unposted"), o.optBoolean("byRadar"), if (o.has("floor")) o.getDouble("floor") else null)
    private fun JSONObject.waiting(key: String) = optJSONObject(key)?.let { Waiting(it.text("lasts"), it.text("place")) }
    private fun JSONObject.text(key: String) = if (has(key)) getString(key) else null
    private fun JSONObject.intensity(key: String) = Intensity.entries.firstOrNull { it.name == optString(key) }
    private fun fall(o: JSONObject?) = if (o == null) Fall() else Fall(if (o.has("peak")) o.getDouble("peak") else null, o.optJSONObject("heavy")?.let(::warned),
      o.optJSONObject("begun")?.let { Begun(it.getLong("at"), it.intensity("level") ?: Intensity.HEAVY, it.optLong("id"), it.point(), it.time("episode")) },
      if (o.has("told")) o.getDouble("told") else null, o.optBoolean("worse"))
    private fun trust(o: JSONObject) = NowcastConfidence.entries.firstOrNull { it.name == o.optString("trust") }?.let { level ->
      val also = o.optJSONArray("also")
      NowcastConfidence.Trust(level, NowcastConfidence.Source.entries.filter { one -> also != null && (0 until also.length()).any { also.getString(it) == one.name } })
    }
    private fun consult(o: JSONObject) = Consult(o.getLong("at"), if (o.has("home")) o.getBoolean("home") else null,
      NowcastError.entries.firstOrNull { it.name == o.optString("error") }, o.optBoolean("raining"), if (o.has("onset")) o.getLong("onset") else null,
      o.optDouble("peak", 0.0), NowcastRules.Why.entries.firstOrNull { it.name == o.optString("why") }, o.time("episode"))

    fun decode(text: String): NowcastState {
      val o = JSONObject(text)
      fun error(key: String) = NowcastError.entries.firstOrNull { it.name == o.optString(key) }
      val last = o.optJSONObject("last")?.let { Check(it.getLong("at"), WeatherPoint(it.getDouble("lat"), it.getDouble("lon")),
          if (it.has("onset")) it.getLong("onset") else null,
          // 1.107.0 kept no start when it was raining, nor when there was no rain at all.
          if (it.has("raining")) it.getBoolean("raining") else if (it.has("onset")) false else null,
          if (it.has("home")) it.getBoolean("home") else null, it.optLong("positionedAt", it.getLong("at")), it.snapshot(),
          it.time("heavy"), it.optBoolean("approximate"), trust(it)) }
      // Up to 1.117.0 a 404 stopped every request, also far from there: that pause is dropped.
      val pausedBy = error("pausedBy").takeIf { it != NowcastError.NO_COVERAGE }
      // Up to 1.109.0 there was an «episode» instead of these times: only its rain and its notice in force are kept.
      val rainAt = if (o.has("rainAt")) o.getLong("rainAt") else last?.takeIf { it.raining == true }?.at ?: 0L
      return NowcastState(last, rainAt, o.optJSONObject("warned")?.let(::warned)
          ?: o.optJSONObject("live")?.let { Warned(it.getLong("id"), it.getLong("start")) },
        o.optJSONObject("radarRain")?.let { RadarRain(if (it.has("id")) it.getLong("id") else null, it.getLong("start"), it.getLong("seen"), it.point()) },
        o.optJSONObject("radar")?.let { RadarNote.of(it) },
        o.optBoolean("attentive"), o.optLong("lastRunAt"), o.optLong("nextCheckAt"), if (error("pausedBy") == pausedBy) o.optLong("pausedUntil") else 0L, pausedBy,
        o.optBoolean("keyRejected"), o.optLong("answeredAt"), error("error"), o.optLong("errorAt"),
        NowcastUsage(o.optString("day"), o.optInt("dayCount"), o.optString("month"), o.optInt("monthCount"), o.optInt("dated"), o.optInt("repeated"),
          o.optInt("compared"), o.optInt("changed"), o.optInt("unchanged")),
        // Before 1.112.0 the rain seen could be of either origin: it counts for both, so none is notified twice.
        o.optLong("homeRainAt", rainAt), o.optJSONObject("homeWarned")?.let(::warned),
        o.optLong("checkedAt", last?.at ?: 0L), o.optInt("failures"),
        // Up to 1.115.0 nothing of this was kept.
        fall(o.optJSONObject("fall")), fall(o.optJSONObject("homeFall")),
        o.optJSONArray("consults")?.let { rows -> (0 until rows.length()).map { consult(rows.getJSONObject(it)) } }.orEmpty(),
        o.point("rainPoint"), o.point("homeRainPoint"), o.episode("episode"), o.episode("homeEpisode"),
        o.uncovered("uncovered"),
        o.optJSONArray("runs")?.let { rows -> (0 until rows.length()).map { rows.getJSONObject(it) }.map {
          Run(it.getLong("planned"), it.getLong("start"), it.time("end"), Run.Result.entries.firstOrNull { result -> result.name == it.optString("result") }) } }.orEmpty(),
        Renewal(o.optLong("lag"), o.time("fastest")), o.episode("recorded"), o.optLong("manualAt"), o.uncovered("unserved"),
        // Up to 1.118.0 the radar was only asked with Rainbow.
        o.optLong("radarCheckAt", o.optLong("nextCheckAt")),
        o.optJSONArray("radarUse")?.let { rows -> (0 until rows.length()).map { rows.getJSONObject(it) }.map { RadarDay(it.getString("day"), it.getInt("frames"), it.getLong("bytes")) } }.orEmpty(),
        o.optJSONObject("print")?.let(ForecastPrint::of), o.optLong("radarAnsweredAt"),
        // Up to 1.119.0 nothing was followed.
        o.optJSONObject("follow")?.let(RainFollow::of), o.optJSONObject("stop")?.let(RainStop::of),
        o.time("data"), o.optJSONObject("end")?.let(RainEnd::of),
        o.optJSONArray("radars")?.let { all -> List(all.length()) { RadarHealth.of(all.getJSONObject(it)) } }.orEmpty(), o.optBoolean("keyMissing"))
    }
  }
}

object NowcastRules {
  /**
   * Goes up only when [decide] changes: each record says which rule made it, and each rule is measured apart. 1: up to 1.111.0.
   * 4 (1.118.0): the place of each rain, and [NowcastLog.Reason.UNCHECKED]. 5 (1.119.0): data older than
   * [NowcastConfidence.SNAPSHOT_AGE] and a radar of low quality decide nothing. 6 (1.123.0): that data does not change what is kept either.
   */
  const val VERSION = 6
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
   * Farther than this, what is kept is about another rain (1.118.0). It is the owner's criterion, not a measurement: a
   * walk or an errand stays under the same rain, and another city does not.
   */
  const val SAME_PLACE_KM = 10.0
  /** Around a point the source does not cover, it is not asked again for [LONG_PAUSE]. */
  const val UNCOVERED_KM = 25.0
  const val UNCOVERED_MAX = 4
  /**
   * Too late for a second check to confirm it (the start is nearer than [ATTENTIVE] + [LEAD_MIN]): the notice goes out
   * without it when this many of the first [LONG_SPAN] minutes are wet.
   */
  const val LONG_SPAN_WET = 12
  const val LONG_SPAN = 20
  /** The points around: this far north, south, east and west. They agree when this many of the five begin about the same time. */
  const val AROUND_KM = 2.5
  const val AROUND_AGREE = 3
  const val AROUND_POINTS = 4
  /** With fewer answers of the four, nothing is known of them. */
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
  /**
   * The source publishes that it renews its data this often, so asking sooner spends a request on the same answer (1.118.0).
   * The checks are moved to [RENEWAL_MARGIN] after a renewal: up to [CALM_EARLIER] sooner at the usual pace and
   * [ATTENTIVE_LATER] later at the attentive one, which never asks sooner than [ALARM_GAP].
   */
  const val RENEWAL = 10 * MINUTE
  const val RENEWAL_MARGIN = MINUTE
  const val CALM_EARLIER = 10 * MINUTE
  const val ATTENTIVE_LATER = 2 * MINUTE
  /** A start that moves more than this from one data to the next is worth the attentive pace. */
  const val SHIFTED = 15 * MINUTE
  /** After this many failures in a row, the pace is the usual one again. */
  const val RETRIES = 3
  const val ATTENTIVE_AHEAD = 90 * MINUTE
  const val HOURLY_AHEAD = 3 * 60 * MINUTE
  const val HOURLY_PERCENT = 10
  /** After a 404, only about there, and after a 429 that says no wait. */
  const val LONG_PAUSE = 6 * 60 * MINUTE
  const val DAY_MAX = 200
  const val MONTH_MAX = 9_000
  /** «It will not rain» needs this many known minutes in the next hour. */
  private const val KNOWN_MINUTES = 60
  private const val KNOWN_MIN = 48
  const val REACH_MINUTES = 240
  /** What is kept of the last checks. */
  const val CONSULTS_AGE = 90 * MINUTE
  const val CONSULTS_MAX = 12
  const val RUNS_MAX = 24
  /** A check had foreseen a missed rain when it was this near its start. */
  const val FORESAW = 20 * MINUTE
  /** Heavy rain that lasts: this many heavy minutes out of [HEAVY_SPAN] in a row. A loose one is not. */
  const val HEAVY_WET = 3
  const val HEAVY_SPAN = 5
  /**
   * «Viene más fuerte» (1.118.0), after a notice that already said «fuerte»: heavy rain that lasts at this rate or more,
   * and at least this many times what was announced. The owner's criteria, not measurements.
   */
  const val WORSE_MM_H = 15.0
  const val WORSE_TIMES = 2.0
  /** From which rate what comes is news, after having announced [told]. */
  fun floor(told: Double) = maxOf(WORSE_MM_H, told * WORSE_TIMES)

  /** With Rainbow blocked and no radar within reach, how often it is looked whether there is one now (1.119.0). */
  const val RADAR_FAR = 60 * MINUTE
  const val RADAR_DAYS = 7

  /** How far from its start the rain is looked at to say how heavy it is. */
  const val HEAVIEST_MINUTES = 60

  /**
   * The first rain of a forecast: when it begins, its highest rate over [SPAN] minutes, which is what the rule looks at,
   * and the wet ones of [LONG_SPAN]. [heaviest]: its highest rate until it ends or for an hour, which is what is said.
   */
  data class Onset(val at: Long, val peak: Double, val wetMinutes: Int, val heaviest: Double = peak)

  /**
   * What a forecast says at a moment. [raining]: it is raining or begins in less than [LEAD_MIN], too late for the usual
   * notice. [falling]: the highest rate until then. [heavy]: the first heavy rain that lasts. [known]: how
   * many minutes of the first hour have data. [surges]: from [WORSE_MM_H] on, each time the rain that lasts goes over all
   * the one before, in order.
   */
  data class Reading(val raining: Boolean, val onset: Onset?, val falling: Double = 0.0, val heavy: Heavy? = null, val known: Int = KNOWN_MINUTES,
    val surges: List<Surge> = emptyList())
  /** [heaviest]: as in [Onset], from here. */
  data class Heavy(val at: Long, val heaviest: Double)
  /** [rate]: the one that [HEAVY_WET] of the [HEAVY_SPAN] minutes from here reach. */
  data class Surge(val at: Long, val rate: Double, val heaviest: Double)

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

  fun level(rate: Double): Intensity = HourlyRain.intensityOf(rate.toBigDecimal())
  private fun heavy(slot: NowcastSlot?) = slot?.rate?.let { level(it) == Intensity.HEAVY } == true

  internal fun wet(slot: NowcastSlot?) = (slot?.rate ?: 0.0) >= WET_MM_H

  /** «Empieza a llover» at minute [i]. [wet]: what counts as a wet minute. */
  internal fun begins(minutes: List<NowcastSlot?>, i: Int, wet: (NowcastSlot?) -> Boolean = ::wet) =
    wet(minutes[i]) && minutes.subList(i, minOf(i + SPAN, minutes.size)).count(wet) >= SPAN_WET

  private fun heaviest(minutes: List<NowcastSlot?>, from: Int) =
    minutes.subList(from, minutes.size).let { it.take(minOf(RainOutlook.dryFrom(it) ?: it.size, HEAVIEST_MINUTES)) }.maxOf { it?.rate ?: 0.0 }

  private fun surges(minutes: List<NowcastSlot?>, now: Long): List<Surge> {
    var over = 0.0
    return minutes.indices.mapNotNull { i ->
      val rate = minutes[i]?.rate ?: return@mapNotNull null
      val lasts = minutes.subList(i, minOf(i + HEAVY_SPAN, minutes.size)).mapNotNull { it?.rate }.sortedDescending().getOrNull(HEAVY_WET - 1) ?: return@mapNotNull null
      val both = minOf(rate, lasts)
      if (both < WORSE_MM_H || both <= over) null else Surge(maxOf(now, minutes[i]!!.beginMillis), both, heaviest(minutes, i)).also { over = both }
    }
  }

  /** Null when the forecast has too many gaps to say it stays dry: not an answer. */
  fun read(slots: List<NowcastSlot>, now: Long): Reading? {
    val minutes = minutes(slots, now)
    val first = minutes.indices.firstOrNull { begins(minutes, it) }
    val onset = first?.let { i ->
      Onset(maxOf(now, minutes[i]!!.beginMillis), minutes.subList(i, minOf(i + SPAN, minutes.size)).maxOf { it?.rate ?: 0.0 },
        minutes.subList(i, minOf(i + LONG_SPAN, minutes.size)).count(::wet),
        heaviest(minutes, i))
    }
    // A loose wet minute is not rain. The limit is the one of the notice, to the second: no lead is left between the two.
    val raining = onset != null && onset.at - now < LEAD_MIN
    if (onset == null && minutes.take(KNOWN_MINUTES).count { it?.rate != null } < KNOWN_MIN) return null
    val heavy = minutes.indices.firstOrNull { i -> heavy(minutes[i]) && minutes.subList(i, minOf(i + HEAVY_SPAN, minutes.size)).count(::heavy) >= HEAVY_WET }
    return Reading(raining, onset, minutes.filterNotNull().takeWhile { it.beginMillis - now < LEAD_MIN }.maxOfOrNull { it.rate ?: 0.0 } ?: 0.0,
      heavy?.let { Heavy(maxOf(now, minutes[it]!!.beginMillis), heaviest(minutes, it)) },
      minutes.take(KNOWN_MINUTES).count { it?.rate != null }, surges(minutes, now))
  }

  /** [snapshot], of a check made at [now], is known and too old to give, confirm or take back a notice (1.119.0). */
  fun stale(snapshot: Long?, now: Long) = snapshot != null && now - snapshot * 1_000 > NowcastConfidence.SNAPSHOT_AGE

  /**
   * Whether [given], still to be shown, is about where the phone is (1.119.0), by the distance of [arrived]. Null while it
   * is not known: without a [place], or when the check fell back to the habitual locality and the notice is the phone's.
   */
  fun here(given: NowcastState.Warned, place: NowcastPlace?): Boolean? =
    if (place == null || place.home && !given.home) null else given.point == null || given.point.distanceTo(place.point) <= SAME_PLACE_KM

  /** The same rain said again, whatever the data, by a check of a few minutes ago, made about here. */
  fun confirmed(previous: NowcastState.Check?, onset: Onset, place: NowcastPlace, now: Long, rules: RuleSet = RuleSet()): Boolean =
    previous?.onsetAt != null && !previous.stale && now - previous.at in 0..rules.confirmAge && abs(previous.onsetAt - onset.at) <= rules.confirmDrift &&
      previous.point.distanceTo(place.point) <= CONFIRM_KM

  /** Why a check with rain ahead gave no notice (1.116.0). [text] goes in «la regla frenó». */
  enum class Why(val text: String) {
    UNCONFIRMED("débil, sin confirmar"), AROUND("los alrededores no coincidieron"), CALM("calma después de un aviso retirado"),
    SAME_RAIN("misma lluvia"), STALE("datos de Rainbow de hace más de 30 minutos"), TOO_NEAR("demasiado cerca"), TOO_FAR("demasiado lejos")
  }

  /**
   * [notice]: a prediction that met the rule. [moved]: the notice in force, with its new start or its new words. [retract]: the notice in
   * force to take back. [missed]: it
   * began to rain and nothing had been predicted. [radarOnly]: a rain only the radar sees, to record and never to
   * notify. [seconded]: the prediction whose rain the radar now sees too. [askAround]: there is no notice yet, and what
   * the points around say decides it. Since 1.116.0, [kept]: the notice in force as it must read now, changed or not.
   * [late]: «Está empezando a llover», for a [missed] rain that is not light. [heavier]: «Se larga fuerte», with its own
   * [heavierKept] and [heavierRetract]; when its state has a [NowcastState.Warned.floor] it is «Viene más fuerte». [abandoned]: see [arrived].
   */
  data class Decision(val state: NowcastState, val notice: Notice? = null, val retract: Long? = null, val missed: Boolean = false,
    val radarOnly: NowcastState.RadarRain? = null, val seconded: Long? = null, val moved: Moved? = null, val askAround: Boolean = false,
    val kept: Moved? = null, val late: Alert? = null, val heavier: Alert? = null, val heavierKept: Moved? = null, val heavierRetract: Long? = null,
    val abandoned: List<Long> = emptyList()) {
    /** Something new to say, which does not wait for the other sources. */
    val given: Boolean get() = notice != null || late != null || heavier != null
  }
  /** [loud]: it became heavy with new data and has not sounded as heavy yet. */
  data class Moved(val id: Long, val startAt: Long, val heaviest: Double, val loud: Boolean = false)
  data class Alert(val id: Long, val startAt: Long, val heaviest: Double)
  /** [around]: how many of the five points agreed; null when they were not asked or too few answered. [answers]: how many of the four around did. */
  data class Notice(val id: Long, val startAt: Long, val peak: Double, val reason: NowcastLog.Reason, val around: Int? = null,
    val heaviest: Double = peak, val answers: Int? = null)

  /** [abandoned]: the notices, and the radar's prediction, given for a place too far from this one before their rain could come. */
  class Arrived(val state: NowcastState, val abandoned: List<Long>)

  /**
   * What is kept, for a check made at [place] (1.118.0). What is about somewhere farther than [SAME_PLACE_KM] is not
   * about this rain: its notice is neither taken back nor counted. Each origin only looks at its own.
   */
  fun arrived(before: NowcastState, place: NowcastPlace, now: Long): Arrived {
    // The two origins share the stay when they are about the same place.
    val stay = listOfNotNull(before.episode, before.homeEpisode).filter { it.point.distanceTo(place.point) <= SAME_PLACE_KM }.maxByOrNull { it.id }
      ?: NowcastState.Episode(now, place.point)
    val gone = ArrayList<Long>()
    fun far(point: WeatherPoint?, episode: Long? = null) = if (point != null) point.distanceTo(place.point) > SAME_PLACE_KM else episode != null && episode != stay.id
    fun NowcastState.Warned.here(): NowcastState.Warned? {
      if (!far(point, episode)) return this
      if (alive(now)) gone += id
      return null
    }
    val left = if (far(before.radarRain?.point)) null else before.radarRain
    if (left == null) before.radarRain?.takeIf { it.id != null && now < it.startAt + NOTICE_LIFE }?.let { gone += it.id!! }
    val fall = before.fall(place.home)
    val away = far(if (place.home) before.homeRainPoint else before.rainPoint)
    val same = !away && before.episode(place.home).let { it == null || it.id == stay.id }
    val falls = NowcastState.Fall(fall.peak.takeUnless { away }, fall.heavy?.here(), fall.begun?.takeUnless { begun ->
      far(begun.point, begun.episode).also { if (it && now < begun.id + NOTICE_LIFE) gone += begun.id } }, fall.told.takeIf { same }, fall.worse && same)
    val warned = before.warned(place.home)?.here()
    val here = before.copy(radarRain = left)
    return Arrived(if (place.home) here.copy(homeEpisode = stay, homeWarned = warned, homeFall = falls, homeRainAt = if (away) 0L else here.homeRainAt,
      homeRainPoint = here.homeRainPoint.takeUnless { away })
      else here.copy(episode = stay, warned = warned, fall = falls, rainAt = if (away) 0L else here.rainAt, rainPoint = here.rainPoint.takeUnless { away }), gone.distinct())
  }

  /** The notice of the other origin, when it is about here too. */
  private fun near(warned: NowcastState.Warned?, place: NowcastPlace, episode: Long) =
    warned?.takeIf { if (it.point != null) it.point.distanceTo(place.point) <= SAME_PLACE_KM else it.episode == null || it.episode == episode }

  /** What the four points around said of a rain: they agree, they do not, or nobody can tell. */
  sealed interface Around {
    /** How many of the four answered. */
    val answers: Int
    /** [count]: how many of the five, with the place itself, begin about the same time. */
    data class Points(val count: Int, override val answers: Int = AROUND_POINTS) : Around {
      /** Which of the four agree, in the order of [surroundings]: for the shadow. */
      var agree: List<Boolean> = emptyList()
        internal set
    }
    /** Too few answered, or there were no requests to spend: it never costs a notice, and it is not a confirmation either. */
    data class Failed(override val answers: Int = 0) : Around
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
    if (answered.size < AROUND_ANSWERS) return Around.Failed(answered.size)
    val agree = readings.map { it?.onset != null && abs(it.onset.at - onset.at) <= AROUND_DRIFT }
    return Around.Points(1 + agree.count { it }, answered.size).also { it.agree = agree }
  }

  /** What the rule says of a rain: the [reason] to notify it now, or [why] not. */
  private class Verdict(val reason: NowcastLog.Reason?, val why: Why? = null)

  /** [quiet]: soon after a notice taken back. [dated]: this check and the one before are of two different known data. */
  private fun verdict(previous: NowcastState.Check?, onset: Onset, place: NowcastPlace, now: Long, quiet: Boolean, radarStart: Long?,
    around: Around?, rules: RuleSet, judge: ((Onset) -> Boolean)?, dated: Boolean): Verdict {
    val late = onset.at - now < ATTENTIVE + rules.leadMin
    val middle = onset.peak >= rules.middle
    return when {
      onset.at - now < rules.leadMin -> Verdict(null, Why.TOO_NEAR)
      onset.at - now > rules.leadMax -> Verdict(null, Why.TOO_FAR)
      judge != null && !quiet -> if (judge(onset)) Verdict(NowcastLog.Reason.CONFIRMED) else Verdict(null, Why.UNCONFIRMED)
      // Two checks of unknown date may be the same data said twice (1.126.0).
      dated && confirmed(previous, onset, place, now, rules) -> Verdict(NowcastLog.Reason.CONFIRMED)
      quiet -> Verdict(null, Why.CALM)
      onset.peak >= rules.strong -> Verdict(NowcastLog.Reason.STRONG)
      radarStart != null && (middle || !late) && abs(radarStart - onset.at) <= rules.radarDrift -> Verdict(NowcastLog.Reason.RADAR)
      // It would go out whatever the points around said.
      late && onset.wetMinutes >= rules.longSpanWet -> Verdict(NowcastLog.Reason.LATE)
      !middle -> Verdict(null, Why.UNCONFIRMED)
      around is Around.Failed -> Verdict(NowcastLog.Reason.UNCHECKED)
      around is Around.Points -> if (around.count >= rules.aroundAgree) Verdict(NowcastLog.Reason.AROUND) else Verdict(null, Why.AROUND)
      else -> Verdict(null, Why.UNCONFIRMED)
    }
  }

  /**
   * A notice after a check. [live]: in force before it. [start]: where the check puts its rain, when it is the same one;
   * [gone]: the check shows it without its rain. The first check without it leaves the notice as it was, and a second one
   * with other data ([counts] tells by the last doubt) takes it back; a failure never gets here, so the doubt survives it.
   */
  private fun followed(given: NowcastState.Warned?, live: Boolean, start: Long?, heaviest: Double?, gone: Boolean, now: Long, snapshot: Long?,
    repeated: Boolean, rules: RuleSet): NowcastState.Warned? {
    if (given == null) return null
    val counts = gone && !repeated && given.doubt?.let { NowcastData.repeated(it.at, it.snapshot, now, snapshot) } != true
    val retract = counts && given.doubt != null && now - given.doubt.at in 0..rules.doubtAge
    val moved = given.copy(live = live && !retract, retracted = given.retracted || retract, shownAt = start ?: given.shownAt, doubt = when {
      !gone || retract -> null
      counts -> NowcastState.Doubt(now, snapshot)
      else -> given.doubt
    })
    return if (start == null || heaviest == null) moved else moved.said(heaviest, given.loudest)
  }

  /** With the words of [heaviest], after having sounded as [sounded]. */
  private fun NowcastState.Warned.said(heaviest: Double, sounded: Intensity) = copy(heaviest = heaviest, sounded = sounded.takeIf { it != level(heaviest) })

  /** How far the words of a notice given for [start] reach: what it announced is not announced again until then. */
  private fun covers(start: Long, now: Long) = now < start + HEAVIEST_MINUTES * MINUTE
  /** The most intense rain already announced for now: null when nothing was, or it was taken back. */
  private fun announced(warned: NowcastState.Warned?, fall: NowcastState.Fall, now: Long): Intensity? = listOfNotNull(
    warned?.takeIf { !it.retracted && covers(it.shownAt, now) }?.loudest,
    fall.heavy?.takeIf { !it.retracted && covers(it.shownAt, now) }?.let { Intensity.HEAVY },
    fall.begun?.takeIf { covers(it.at, now) }?.level).maxOrNull()

  /**
   * [radar] is what it said in this same check. It works in the shadow: with [radarConfirms] it can stand in for the
   * second check of a light rain, and in no case does it stop, delay or take back a notice. [snapshot]: the source's
   * data of this check. A check made with the data of an earlier one says nothing new: it neither confirms a rain nor
   * counts to take a notice back (1.112.0): see [NowcastData], which [same] is for. Data that is [stale] says nothing of the rain (1.123.0): it is
   * as if Rainbow had not answered ([unanswered]), and only that it was asked is kept. [around]: null until it is asked.
   * [answered]: the records whose outcome is already known, which another notice must not reuse. [rules]: see [RuleSet]. [judge]: only
   * for the shadow, what decides a rain in the window instead of the usual reasons.
   */
  fun decide(stored: NowcastState, reading: Reading, place: NowcastPlace, now: Long, radar: RadarNote? = null,
    radarConfirms: Boolean = false, snapshot: Long? = null, around: Around? = null,
    answered: Set<Long> = emptySet(), rules: RuleSet = RuleSet(), judge: ((Onset) -> Boolean)? = null, same: Boolean? = null): Decision {
    if (snapshot != null && NowcastData.known(snapshot, now) == null) return decide(stored, reading, place, now, radar, radarConfirms, null, around, answered, rules, judge, same)
    if (stale(snapshot, now)) return unanswered(stored, radar, place, now, rules, answered).let { it.copy(state = it.state.consulted(
      NowcastState.Consult(now, place.home, why = Why.STALE, episode = it.state.episode(place.home)?.id))) }
    val arrived = arrived(stored, place, now)
    val before = arrived.state
    val episode = before.episode(place.home)!!.id
    val onset = reading.onset?.takeIf { !reading.raining }
    // The phone's position and the habitual locality are two places: each has its rain and its notice, and only a notice
    // in force of the other one, given for about here, counts, so the same rain is not notified twice.
    val given = before.warned(place.home)
    val other = near(before.warned(!place.home), place, episode)
    val fall = before.fall(place.home)
    val rainAt = before.rainAt(place.home)
    val sameRain = now - rainAt < rules.sameRain
    val previous = before.last?.takeIf { (it.home == null || it.home == place.home) && !it.stale }
    val repeated = previous != null && NowcastData.repeated(previous.at, previous.snapshot, now, snapshot, same)
    val dryBefore = previous?.raining == false && now - previous.at in 0..MISSED_AGE && previous.point.distanceTo(place.point) <= CONFIRM_KM

    // «Se larga fuerte», which goes on while it rains and ends when the heavy rain begins.
    val heavyAt = reading.heavy?.at
    // «Viene más fuerte» follows its own rate, not all the heavy rain.
    val stormFrom = fall.heavy?.floor
    val surge = stormFrom?.let { floor -> reading.surges.firstOrNull { it.rate >= floor } }
    val stormAt = if (stormFrom == null) heavyAt else surge?.at
    val heavyLive = fall.heavy?.takeIf { it.alive(now) && (stormAt == null || stormAt - now >= rules.leadMin) }
    val heavyStart = stormAt?.takeIf { heavyLive != null && abs(it - heavyLive.shownAt) <= rules.moved }
    val heavy = followed(fall.heavy, heavyLive != null, heavyStart, if (stormFrom == null) reading.heavy?.heaviest else surge?.heaviest,
      heavyLive != null && heavyStart == null && now < heavyLive.shownAt, now, snapshot, repeated, rules)

    val live = given?.takeIf { it.alive(now) && !reading.raining }
    // Up to half an hour later it is a rain that is late; sooner, the same one unless it is far enough to be another.
    val moved = live != null && onset != null && onset.at - live.shownAt <= rules.moved && live.shownAt - onset.at < rules.sameRain
    // What the radar sees is recorded; only a radar that can be trusted confirms, moves or is said to see it too.
    val seenAt = radar?.takeIf { it.view == RadarNote.View.ARRIVAL }?.startAt
    val arrival = seenAt.takeIf { radar?.trusted == true }
    // A notice of the radar alone, whose rain Rainbow does not see.
    val alone = live?.takeIf { it.byRadar && !moved }
    val aloneAt = alone?.let { given -> arrival?.takeIf { abs(it - given.shownAt) <= rules.moved } }
    val gone = if (alone != null) aloneAt == null && radar.denies(alone.shownAt) && now < alone.shownAt
      else live != null && now < live.shownAt && (onset == null || onset.at > live.shownAt + rules.moved)
    // It became heavy, or its rain begins heavy when it had said less. Once: what already sounded as heavy does not sound again.
    val heavyNow = heavyAt != null && heavyAt - now < rules.leadMin
    val loud = given != null && !repeated && given.loudest < Intensity.HEAVY && heavy?.alive(now) != true &&
      (moved && level(onset!!.heaviest) == Intensity.HEAVY || reading.raining && given.alive(now) && heavyNow)
    val warned = followed(given, live != null, onset?.at?.takeIf { moved } ?: aloneAt, onset?.heaviest.takeIf { moved || alone == null }, gone, now,
      if (alone != null) radar?.frameAt?.let { it / 1_000 } else snapshot, repeated && alone == null, rules)
      ?.let { if (loud) it.said(reading.onset!!.heaviest, Intensity.HEAVY) else it }
    val retract = warned?.takeIf { it.retracted && !given!!.retracted }?.id
    val changed = moved && (onset!!.at != live!!.shownAt || live.heaviest == null || level(live.heaviest) != level(onset.heaviest))

    // More than what was seen of this rain and than what was announced of it: a storm after a drizzle is news.
    val seen = fall.peak?.takeIf { sameRain }?.let(::level)
    val told = announced(warned, fall.copy(heavy = heavy), now)
    fun news(level: Intensity) = seen != null && level > seen && (told == null || level > told)
    val stronger = onset != null && seen == Intensity.LIGHT && news(level(onset.heaviest))
    val known = onset != null && (abs(onset.at - rainAt) < rules.sameRain && !stronger ||
      warned != null && !warned.retracted && abs(onset.at - warned.shownAt) < rules.sameRain && !(stronger && live == null) ||
      heavy != null && heavy.alive(now) && abs(onset.at - heavy.shownAt) < rules.sameRain ||
      other != null && other.alive(now) && abs(onset.at - other.shownAt) < rules.sameRain)
    val quiet = warned != null && warned.retracted && now < warned.firstAt + rules.retractedQuiet
    val radarSeen = radarSeen(before, now)
    val verdict = onset?.takeIf { !known }?.let { verdict(previous.takeUnless { repeated }, it, place, now, quiet, arrival.takeIf { radarConfirms }, around, rules, judge, NowcastData.distinct(previous?.snapshot, snapshot)) }
    val askAround = onset != null && !known && verdict?.reason == null && around == null && !quiet && onset.peak >= rules.middle && onset.at - now in rules.leadMin..rules.leadMax
    val rainbow = verdict?.reason
      ?.let {
        // The same rain the radar alone had predicted, before asking about it: one record.
        val same = radarSeen?.takeIf { abs(it.startAt - onset.at) < NowcastLog.OMISSION_GAP && now < it.startAt + NowcastLog.ASK_AFTER }?.id
        // The rain of a notice taken back, after all: also one record.
        val again = given?.takeIf { it.retracted && abs(onset.at - it.shownAt) < SAME_RAIN }?.id
        Notice(again?.takeIf { it !in answered } ?: same?.takeIf { it !in answered } ?: now, onset.at, onset.peak, it, (around as? Around.Points)?.count, onset.heaviest, around?.answers)
      }
    val notice = rainbow ?: if (reading.raining) null else radarNotice(before, warned, radar, place, now, rules, answered)

    // Rain that nobody announced: a notice taken back announces nothing (1.116.0).
    val grew = reading.raining && news(level(reading.onset!!.peak))
    val covered = listOfNotNull(given, other, fall.heavy).any { !it.retracted && abs(now - it.shownAt) < rules.sameRain && (it.alive(now) || !grew) }
    val missed = reading.raining && (!sameRain || grew) && !covered && dryBefore
    val late = reading.onset?.takeIf { missed && now - previous!!.at <= rules.confirmAge && level(it.peak) > Intensity.LIGHT }?.let { Alert(now, it.at, it.heaviest) }
    val begun = late?.let { NowcastState.Begun(it.startAt, level(it.heaviest), it.id, place.point, episode) } ?: fall.begun

    val falling = if (!reading.raining) fall.peak else maxOf(reading.falling, fall.peak?.takeIf { sameRain } ?: 0.0)
    val heavyQuiet = heavy != null && heavy.retracted && now < heavy.firstAt + rules.retractedQuiet
    val heavyTold = announced(warned, NowcastState.Fall(heavy = heavy, begun = begun), now) == Intensity.HEAVY ||
      listOfNotNull(other?.takeIf { it.loudest == Intensity.HEAVY }, near(before.fall(!place.home).heavy, place, episode)).any { it.alive(now) && heavyAt != null && abs(heavyAt - it.shownAt) < SAME_RAIN }
    val heavier = heavyAt?.takeIf { reading.raining && late == null && it - now in rules.leadMin..rules.leadMax && level(falling!!) < Intensity.HEAVY && !heavyTold &&
        (!heavyQuiet || !repeated && previous?.heavyAt != null && now - previous.at in 0..rules.confirmAge && abs(previous.heavyAt - it) <= rules.confirmDrift &&
          previous.point.distanceTo(place.point) <= CONFIRM_KM) }
      ?.let { Alert(now, it, reading.heavy.heaviest) }
    // Much more than the heavy rain already announced, with other data and once per rain.
    val going = sameRain || told != null
    val toldRate = fall.told?.takeIf { going }
    val worseThan = toldRate?.takeIf { level(it) == Intensity.HEAVY && !fall.worse && !repeated && notice == null && late == null && heavier == null && !loud &&
      given?.waiting == null }?.let(::floor)
    val worse = worseThan?.let { floor -> reading.surges.firstOrNull { it.rate >= floor } }?.takeIf { it.at - now in rules.leadMin..rules.leadMax }
      ?.takeUnless { next -> near(before.fall(!place.home).heavy, place, episode)?.let { it.floor != null && it.alive(now) && abs(it.shownAt - next.at) < SAME_RAIN } == true }
      ?.let { Alert(now, it.at, it.heaviest) }

    val radarOnly = if (reading.raining || notice != null) null else radarAlone(before, seenAt, place, now)
    val radarRain = radarOnly ?: when {
      seenAt != null || reading.raining && radarSeen != null -> radarSeen?.copy(seenAt = now) ?: NowcastState.RadarRain(null, seenAt!!, now, place.point)
      else -> radarSeen
    // A record is joined once: another notice of the same rain has its own.
    }?.let { if (it.id != null && it.id == notice?.id) it.copy(id = null) else it }
    val why = when {
      notice != null || late != null -> null
      reading.raining -> if (missed) Why.TOO_NEAR else if (sameRain || covered) Why.SAME_RAIN else null
      known -> Why.SAME_RAIN
      else -> verdict?.why
    }
    val rained = if (reading.raining) now else rainAt
    val rainedAt = if (reading.raining) place.point else if (place.home) before.homeRainPoint else before.rainPoint
    fun issued(id: Long, startAt: Long, heaviest: Double) = NowcastState.Warned(id, startAt, home = place.home, heaviest = heaviest, point = place.point, episode = episode)
    val left = notice?.let { issued(it.id, it.startAt, it.heaviest).copy(byRadar = it.reason == NowcastLog.Reason.ALONE) } ?: warned
    val sounds = listOfNotNull(notice?.heaviest, late?.heaviest, heavier?.heaviest, warned?.heaviest?.takeIf { loud })
    val falls = NowcastState.Fall(falling, (heavier ?: worse)?.let { issued(it.id, it.startAt, it.heaviest).copy(floor = worseThan.takeIf { worse != null }) } ?: heavy, begun,
      (listOfNotNull(toldRate) + sounds).maxOrNull(), fall.worse && going || worse != null)
    val checked = before.copy(last = NowcastState.Check(now, place.point, onset?.at, reading.raining, place.home, place.positionedAt ?: now, snapshot, heavyAt, place.approximate), radarRain = radarRain)
      .consulted(NowcastState.Consult(now, place.home, raining = reading.raining, onsetAt = reading.onset?.at?.takeIf { it > now }, peak = reading.onset?.heaviest ?: 0.0, why = why, episode = episode))
    val kept = when {
      notice != null -> null
      loud -> Moved(given!!.id, warned!!.shownAt, warned.heaviest!!, loud = true)
      moved -> Moved(live!!.id, onset!!.at, onset.heaviest)
      aloneAt != null -> Moved(alone.id, aloneAt, alone.heaviest ?: 0.0)
      else -> null
    }
    return Decision(if (place.home) checked.copy(homeRainAt = rained, homeRainPoint = rainedAt, homeWarned = left, homeFall = falls)
        else checked.copy(rainAt = rained, rainPoint = rainedAt, warned = left, fall = falls),
      notice, retract, missed, radarOnly,
      warned?.takeIf { it.live && arrival != null && notice == null && abs(it.shownAt - arrival) < NowcastLog.OMISSION_GAP }?.id,
      kept?.takeIf { changed || loud || aloneAt != null && aloneAt != alone.shownAt }, askAround, kept, late, heavier ?: worse, heavyStart.takeIf { worse == null }?.let { Moved(heavyLive!!.id, it, heavy!!.heaviest!!) },
      heavy?.takeIf { it.retracted && !fall.heavy!!.retracted }?.id, arrived.abandoned)
  }

  private fun radarSeen(state: NowcastState, now: Long) = state.radarRain?.takeIf { now - it.seenAt < RADAR_GAP }
  /** A rain only the radar sees come: one per rain, with neither rain nor a notice, taken back or not, about now. */
  private fun radarAlone(state: NowcastState, arrival: Long?, place: NowcastPlace, now: Long): NowcastState.RadarRain? {
    if (arrival == null || radarSeen(state, now) != null || now - state.rainAt(place.home) < SAME_RAIN) return null
    val notices = listOfNotNull(state.warned(place.home), near(state.warned(!place.home), place, state.episode(place.home)!!.id))
    return if (notices.any { abs(now - it.shownAt) < SAME_RAIN }) null else NowcastState.RadarRain(now, arrival, now, place.point)
  }

  /** A radar that can be trusted sees as far as [at], and no rain. */
  private fun RadarNote?.denies(at: Long) = this != null && trusted && dryAt(at)

  /**
   * «Avisar también solo con el radar (experimental)» (1.118.0): a rain about to come that only a radar of high quality
   * sees, with no rain nor notice about then. [warned]: the notice of this place as the check leaves it.
   */
  private fun radarNotice(state: NowcastState, warned: NowcastState.Warned?, radar: RadarNote?, place: NowcastPlace, now: Long, rules: RuleSet, answered: Set<Long>): Notice? {
    if (!rules.radarAlerts || radar?.view != RadarNote.View.ARRIVAL || radar.quality != RadarQuality.HIGH) return null
    val startAt = radar.startAt
    if (startAt - now !in rules.leadMin..rules.leadMax || now - state.rainAt(place.home) < rules.sameRain) return null
    val episode = state.episode(place.home)!!.id
    val told = listOfNotNull(warned, near(state.warned(!place.home), place, episode), state.fall(place.home).heavy)
    if (told.any { abs(startAt - it.shownAt) < rules.sameRain }) return null
    val same = radarSeen(state, now)?.takeIf { abs(it.startAt - startAt) < NowcastLog.OMISSION_GAP }?.id?.takeIf { it !in answered }
    return Notice(same ?: now, startAt, 0.0, NowcastLog.Reason.ALONE)
  }

  /**
   * A check at [place] that Rainbow did not answer (1.118.0), or did with data too old to look at: what the radar predicts is kept all the same, by the same
   * criterion as [decide], and so is a notice of the radar alone.
   */
  fun unanswered(stored: NowcastState, radar: RadarNote?, place: NowcastPlace, now: Long, rules: RuleSet = RuleSet(), answered: Set<Long> = emptySet()): Decision {
    val arrived = arrived(stored, place, now)
    val before = arrived.state
    val seenAt = radar?.takeIf { it.view == RadarNote.View.ARRIVAL }?.startAt
    val arrival = seenAt.takeIf { radar?.trusted == true }
    val alone = before.warned(place.home)?.takeIf { it.byRadar && it.alive(now) }
    val aloneAt = alone?.let { given -> arrival?.takeIf { abs(it - given.shownAt) <= rules.moved } }
    val warned = if (alone == null) before.warned(place.home) else
      followed(alone, true, aloneAt, null, aloneAt == null && radar.denies(alone.shownAt) && now < alone.shownAt, now, radar?.frameAt?.let { it / 1_000 }, false, rules)
    val notice = radarNotice(before, warned, radar, place, now, rules, answered)
    val only = radarAlone(before, seenAt, place, now).takeIf { notice == null }
    val seen = only ?: if (seenAt == null) before.radarRain else radarSeen(before, now)?.copy(seenAt = now) ?: NowcastState.RadarRain(null, seenAt, now, place.point)
    val left = notice?.let { NowcastState.Warned(it.id, it.startAt, home = place.home, heaviest = it.heaviest, point = place.point, episode = before.episode(place.home)!!.id, byRadar = true) } ?: warned
    val state = before.copy(radarRain = seen?.let { if (it.id != null && it.id == notice?.id) it.copy(id = null) else it })
    return Decision(if (place.home) state.copy(homeWarned = left) else state.copy(warned = left), notice, warned?.takeIf { it.retracted && !before.warned(place.home)!!.retracted }?.id,
      radarOnly = only, moved = aloneAt?.takeIf { it != alone.shownAt }?.let { Moved(alone.id, it, alone.heaviest ?: 0.0) },
      kept = aloneAt?.let { Moved(alone.id, it, alone.heaviest ?: 0.0) }, abandoned = arrived.abandoned,
      seconded = warned?.takeIf { it.alive(now) && arrival != null && notice == null && abs(it.shownAt - arrival) < NowcastLog.OMISSION_GAP }?.id)
  }

  /** Why the rain of now was missed (1.116.0). */
  data class Cause(val kind: Kind, val why: Why? = null, val gap: Gap? = null) {
    enum class Kind { RETRACTED, RULE, NEAR, NO_CHECK, UNSEEN,
      /** It was asked, and Rainbow only had data too old to look at (1.123.0). */
      NO_DATA,
      /** It was foreseen and its notice did not get to the screen (1.118.0): the forecast was right. */
      UNDELIVERED }
  }
  /** Why nobody had asked. */
  enum class Gap(val text: String) {
    HOURS("fuera de horario"), NETWORK("sin conexión"), SOURCE("Rainbow falló"), KEY("clave rechazada"), NO_KEY("sin clave"), QUOTA("sin cupo"), COVERAGE("sin cobertura"),
    PLACE("sin ubicación"), CUT("la consulta no terminó a tiempo"), ASLEEP("el teléfono no despertó")
  }

  /**
   * The first of these that is true of a rain missed at [now], from the checks kept in [state], with the one that marked
   * it. [last]: the last check before asking. [noted]: the person says it, and nothing was detected. Null when it cannot
   * be told: a notice did announce it, or what was kept does not go back to its start.
   */
  fun cause(state: NowcastState, last: NowcastState.Check?, now: Long, home: Boolean, noted: Boolean, hours: NowcastHours, zone: ZoneId): Cause? {
    // What was asked about another place says nothing of the rain here (1.118.0).
    val episode = state.episode(home)?.id
    val own = state.consults.filter { it.at <= now && (it.home == null || it.home == home) && (it.episode == null || episode == null || it.episode == episode) }
    val answered = own.filter { it.useful }
    val rain = answered.takeLastWhile { it.raining }.takeIf { run -> run.isNotEmpty() && now - run.last().at <= CONFIRM_AGE }.orEmpty()
    val start = rain.firstOrNull()?.let { it.onsetAt ?: it.at } ?: now
    val asked = own.filter { it.at < (rain.firstOrNull()?.at ?: (now + 1)) }
    val before = asked.filter { it.useful }
    val notice = state.warned(home)?.takeIf { abs(start - it.shownAt) < SAME_RAIN }
    if (notice?.retracted == true) return Cause(Cause.Kind.RETRACTED)
    if (notice != null && noted) return null
    val foresaw = before.lastOrNull { !it.raining && it.onsetAt != null && abs(it.onsetAt - start) <= FORESAW }
    if (foresaw != null) return foresaw.why?.let { Cause(Cause.Kind.RULE, why = it) }
    if (rain.firstOrNull()?.onsetAt != null) return Cause(Cause.Kind.NEAR)
    if (before.any { start - it.at in 0..CONFIRM_AGE }) return Cause(Cause.Kind.UNSEEN)
    if (asked.any { it.why == Why.STALE && start - it.at in 0..CONFIRM_AGE }) return Cause(Cause.Kind.NO_DATA)
    // A check of before 1.116.0, or a rain older than what is kept.
    val cut = last != null && now - last.at <= CONSULTS_AGE && own.none { it.at == last.at }
    if (before.isEmpty() && (cut || now - start + CONFIRM_AGE > CONSULTS_AGE)) return null
    return Cause(Cause.Kind.NO_CHECK, gap = when {
      asked.lastOrNull()?.error != null -> gap(asked.last().error!!)
      state.keyMissing -> Gap.NO_KEY
      state.keyRejected -> Gap.KEY
      state.pausedUntil > now && state.pausedBy != null -> gap(state.pausedBy)
      listOf(start - CONFIRM_AGE, start - MINUTE).any { !hours.open(it, zone) } -> Gap.HOURS
      asked.isNotEmpty() -> Gap.ASLEEP
      else -> null
    })
  }

  private fun gap(error: NowcastError) = when (error) {
    NowcastError.KEY -> Gap.KEY
    NowcastError.NO_KEY -> Gap.NO_KEY
    NowcastError.QUOTA, NowcastError.CAP -> Gap.QUOTA
    NowcastError.NO_COVERAGE -> Gap.COVERAGE
    NowcastError.NETWORK -> Gap.NETWORK
    NowcastError.SERVER, NowcastError.MALFORMED -> Gap.SOURCE
    NowcastError.NO_PLACE -> Gap.PLACE
    NowcastError.TIMEOUT, NowcastError.NO_TIME -> Gap.CUT
  }

  /**
   * Whether to ask every ten minutes. [percent] and [warning] come from Open-Meteo and the SMN; null when they failed,
   * which changes nothing. Without an answer now ([reading] null) the last check's rain still counts.
   */
  fun attentive(reading: Reading?, last: NowcastState.Check?, percent: Int?, warning: Boolean?, now: Long, radar: RadarNote? = null,
    shifted: Boolean = false): Boolean {
    val soon = if (reading != null) reading.raining || reading.onset != null && reading.onset.at - now <= ATTENTIVE_AHEAD
      else last?.onsetAt != null && last.onsetAt - now in 0..ATTENTIVE_AHEAD
    return soon || shifted || radar?.view == RadarNote.View.ARRIVAL && radar.trusted || (percent ?: 0) >= HOURLY_PERCENT || warning == true
  }

  /** The start moved more than [SHIFTED] between two checks made about here with different data. */
  fun shifted(previous: NowcastState.Check?, onset: Onset?, place: NowcastPlace, now: Long, snapshot: Long?): Boolean =
    previous?.onsetAt != null && onset != null && (previous.home == null || previous.home == place.home) && now - previous.at in 0..CONFIRM_AGE &&
      !NowcastData.repeated(previous.at, previous.snapshot, now, snapshot) && previous.point.distanceTo(place.point) <= CONFIRM_KM && abs(previous.onsetAt - onset.at) > SHIFTED

  /**
   * [planned], moved to just after the source renews its data (1.118.0). [snapshot]: the last data known, in epoch
   * seconds; without it, or when it is older than an hour, nothing moves.
   */
  fun aligned(planned: Long, attentive: Boolean, snapshot: Long?, lag: Long, now: Long): Long {
    val renewed = snapshot?.let { it * 1_000 }?.takeIf { now - it in -NowcastData.CLOCK_DRIFT..60 * MINUTE } ?: return planned
    // How long before [planned] the last renewal could be read.
    val since = Math.floorMod(planned - (renewed + lag + RENEWAL_MARGIN), RENEWAL)
    if (!attentive) return planned - minOf(since, CALM_EARLIER)
    return if (since == 0L || RENEWAL - since > ATTENTIVE_LATER) planned else planned + RENEWAL - since
  }

  /** With a notice in force it is always the attentive pace: it may have to move or be taken back. */
  private fun soon(state: NowcastState, attentive: Boolean, now: Long) =
    attentive || listOfNotNull(state.warned, state.homeWarned, state.fall.heavy, state.homeFall.heavy).any { it.alive(now) }
  /** On its own, the radar is asked just after it publishes (1.124.0), as Rainbow is after it renews. */
  private fun radarAt(state: NowcastState, soon: Boolean, now: Long): Long {
    val radar = state.radar ?: return now + if (soon) ATTENTIVE else CALM
    if (radar.gap == RadarGap.OUT_OF_REACH && !soon) return now + RADAR_FAR
    return aligned(now + if (soon) ATTENTIVE else CALM, soon, radar.frameAt / 1_000, radar.radar?.let { state.health(it).lag } ?: RadarSlots.LAG, now)
  }

  /** The next moment of both sources: the same one, unless Rainbow is blocked. */
  fun paced(state: NowcastState, attentive: Boolean, now: Long): NowcastState {
    val soon = soon(state, attentive, now)
    return state.copy(attentive = soon, nextCheckAt = aligned(now + if (soon) ATTENTIVE else CALM, soon, state.latest, state.renewal.lag, now)).together(soon, now)
  }
  private fun NowcastState.together(soon: Boolean, now: Long) =
    copy(radarCheckAt = if (keyless || pausedUntil > nextCheckAt) radarAt(this, soon, now) else nextCheckAt)

  /** After a run that only asked the radar (1.119.0): Rainbow's moment stays where it was. */
  fun radarPaced(state: NowcastState, attentive: Boolean, now: Long): NowcastState =
    soon(state, attentive, now).let { state.copy(attentive = it, radarCheckAt = radarAt(state, it, now)) }

  /** The pace after a failed check: without network, or with the source down, it tries again in ten minutes, [RETRIES] times. */
  fun pacedAfter(error: NowcastError, state: NowcastState, attentive: Boolean, now: Long): NowcastState {
    val paced = paced(state, attentive, now)
    if (error != NowcastError.NETWORK && error != NowcastError.SERVER && error != NowcastError.MALFORMED && error != NowcastError.TIMEOUT) return paced
    val failures = state.failures + 1
    return paced.copy(failures = failures, nextCheckAt = if (failures <= RETRIES) now + ATTENTIVE else paced.nextCheckAt).together(paced.attentive, now)
  }

  /**
   * Whether this run asks Rainbow, and not only the radar or «¿Llovió?». [question]: one is due, so the phone is awake anyway: a
   * check that would come within ten minutes is made now, if the last one was not just before.
   */
  fun due(state: NowcastState, hours: NowcastHours, now: Long, zone: ZoneId, question: Boolean = false): Boolean {
    if (state.keyless || !hours.open(now, zone) || state.pausedUntil > now + 1_000L) return false
    return state.nextCheckAt <= now + 1_000L || question && state.nextCheckAt - now <= ATTENTIVE && now - state.checkedAt >= ATTENTIVE
  }

  /** Whether this run asks the radar (1.119.0), by the same criterion. With Rainbow due it is always asked. */
  fun radarDue(state: NowcastState, hours: NowcastHours, now: Long, zone: ZoneId, question: Boolean = false): Boolean = hours.open(now, zone) &&
    (state.radarCheckAt <= now + 1_000L || question && state.radarCheckAt - now <= ATTENTIVE && now - maxOf(state.checkedAt, state.radar?.at ?: 0L) >= ATTENTIVE)

  /** The next check of either source, from [earliest]. Without a key, or with a rejected one, there is only the radar's. */
  private fun checkAt(state: NowcastState, hours: NowcastHours, earliest: Long, zone: ZoneId): Long =
    hours.next(maxOf(earliest, listOfNotNull(maxOf(state.nextCheckAt, state.pausedUntil).takeUnless { state.keyless }, state.radarCheckAt).min()), zone)

  /** When the run that begins at [now] had been due, from what the one before left: for its delay. */
  fun planned(state: NowcastState, hours: NowcastHours, questionAt: Long?, now: Long, zone: ZoneId): Long {
    if ((if (state.keyless) state.radarCheckAt else state.nextCheckAt) == 0L) return now
    val earliest = state.lastRunAt + ALARM_GAP
    return listOfNotNull(checkAt(state, hours, earliest, zone), questionAt?.let { NowcastLog.awake(maxOf(it, earliest), zone) }).min()
  }

  private fun rainbowWaits(state: NowcastState, now: Long) = state.blockedBy(now) == null && (state.error == NowcastError.NETWORK || state.error == NowcastError.TIMEOUT)
  /** An error older than the last look was already followed by an answer. */
  private fun radarWaits(state: NowcastState) = state.radar?.let { (it.error == RadarError.NETWORK || it.error == RadarError.TIMEOUT) && it.errorAt >= it.at } == true
  /** What the network left for later is due by now, whoever moved it, and has not been made. */
  fun networkDue(state: NowcastState, hours: NowcastHours, now: Long, zone: ZoneId) = hours.open(now, zone) &&
    (rainbowWaits(state, now) && state.nextCheckAt <= now || radarWaits(state) && state.radarCheckAt <= now)

  /**
   * Internet is back (1.125.0): what the last failure of each source for lack of it left for later is due now. Each on its own: the one that
   * answered stays where it was. Null when nothing was waiting for the network, when it was already due, and out of hours, whose next
   * check is the one of the opening.
   */
  fun networkBack(state: NowcastState, hours: NowcastHours, now: Long, zone: ZoneId): NowcastState? {
    if (!hours.open(now, zone)) return null
    val rainbow = rainbowWaits(state, now)
    val radar = radarWaits(state)
    return state.copy(nextCheckAt = if (rainbow) minOf(state.nextCheckAt, now) else state.nextCheckAt, radarCheckAt = if (radar) minOf(state.radarCheckAt, now) else state.radarCheckAt)
      .takeIf { it != state }
  }

  /**
   * The one alarm: the next check of either source or the next question, never less than [ALARM_GAP] after the last run,
   * six an hour at most whatever the sources. A question never wakes the phone at night.
   */
  fun alarmAt(state: NowcastState, hours: NowcastHours, questionAt: Long?, now: Long, zone: ZoneId): Long {
    val earliest = maxOf(now + 5_000L, state.lastRunAt + ALARM_GAP)
    return listOfNotNull(checkAt(state, hours, earliest, zone), questionAt?.let { NowcastLog.awake(maxOf(it, earliest), zone) }).min()
  }
}
