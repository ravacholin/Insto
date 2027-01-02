package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Why Insto itself did not ask for an image that could be there. */
enum class RadarSkip(val text: String) {
  FRESH("ya estaba la última publicada"),
  JUST_ASKED("se había buscado hace menos de un minuto"),
  OUTAGE("el radar lleva varias consultas sin imágenes"),
  BUDGET("se llegó al límite diario de datos móviles"),
  SERVER("el sitio pidió esperar"),
  /** It was not asked for, or was left on its way (1.126.0). */
  NO_TIME("se terminó el tiempo de la consulta"),
}

/** What one look asked of one radar and how it went (1.124.0). Nothing in it says for where. */
class RadarReport(val radar: String, val at: Long, val arrived: List<Image> = emptyList(), val missing: List<Long> = emptyList(),
  val failed: List<Failure> = emptyList(), val retries: Int = 0, val skipped: Map<RadarSkip, Int> = emptyMap()) {
  /** [publishedAt]: when the site says it was published. */
  class Image(val slot: Long, val bytes: Int, val publishedAt: Long?, val usable: Boolean)
  /** [waitMillis]: what the site asked to wait. [fault]: what was behind it (1.125.0), only to be told. */
  class Failure(val error: RadarError, val code: Int? = null, val waitMillis: Long? = null, val fault: NowcastFault? = null)
  val bytes: Long get() = arrived.sumOf { it.bytes.toLong() }
}

/**
 * How a radar has been publishing and how asking it has gone (1.124.0), from what the looks themselves found: it asks
 * nothing. It sets when an image is worth asking for, and is shown in the Centro de salud and the export.
 */
data class RadarHealth(
  val radar: String,
  /** The newest image known to exist, and when the site published it (0: it did not say). */
  val publishedAt: Long = 0L,
  val appearedAt: Long = 0L,
  /** The last time an image arrived. */
  val takenAt: Long = 0L,
  /** From the time of an image to its publication, in seconds: the last [LAGS], oldest first. */
  val lags: List<Int> = emptyList(),
  /** Images that were asked for, were not there and may still appear. */
  val pending: List<Long> = emptyList(),
  /** Looks in a row that asked and got nothing. */
  val barren: Int = 0,
  val quietUntil: Long = 0L,
  val lastError: RadarError? = null,
  val lastCode: Int? = null,
  val lastErrorAt: Long = 0L,
  val days: List<Day> = emptyList(),
) {
  /** [late]: requests for an image that was not there yet; [never]: images that did not appear in [RadarSlots.OLDEST]; [invalid]: empty, broken or unreadable ones. [metered]: the bytes that went over mobile data. */
  data class Day(val day: String, val asked: Int = 0, val arrived: Int = 0, val late: Int = 0, val never: Int = 0, val invalid: Int = 0, val retries: Int = 0,
    val offline: Int = 0, val timeouts: Int = 0, val codes: Map<Int, Int> = emptyMap(), val bytes: Long = 0L, val metered: Long = 0L,
    val skipped: Map<RadarSkip, Int> = emptyMap())

  /** An image younger than this is not asked for: the quickest the radar has been lately, or [RadarSlots.LAG] until it is known. */
  val lag: Long get() = if (lags.size < KNOWN) RadarSlots.LAG else (lags.min() * 1_000L).coerceIn(RadarSlots.LAG_LEAST, RadarSlots.LAG_MOST)
  val usualLag: Long? get() = lags.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2] * 1_000L }
  /** It has published nothing for a while: it is asked for little until something appears. */
  val out: Boolean get() = barren >= OUT
  fun on(day: LocalDate): Day = days.firstOrNull { it.day == day.toString() } ?: Day(day.toString())
  /** Of the images whose turn to appear is over, those that did, in percent; null while there are too few. */
  fun availability(): Int? = days.sumOf { it.arrived }.let { arrived -> (arrived + days.sumOf { it.never }).takeIf { it >= ENOUGH }?.let { arrived * 100 / it } }

  fun plus(report: RadarReport, day: LocalDate, metered: Boolean): RadarHealth {
    val now = report.at
    val newest = report.arrived.maxByOrNull { it.slot }?.takeIf { it.slot > publishedAt }
    val arrived = report.arrived.map { it.slot }.toSet()
    val (over, open) = (pending + report.missing).distinct().filter { it !in arrived }.partition { now - it > RadarSlots.OLDEST }
    val asked = arrived.size + report.missing.size + report.failed.size
    val failure = report.failed.lastOrNull()
    fun failed(error: RadarError) = report.failed.count { it.error == error }
    val today = on(day).let { old -> old.copy(asked = old.asked + asked, arrived = old.arrived + arrived.size, late = old.late + report.missing.size, never = old.never + over.size,
      invalid = old.invalid + report.arrived.count { !it.usable } + failed(RadarError.UNREADABLE), retries = old.retries + report.retries, offline = old.offline + failed(RadarError.NETWORK),
      timeouts = old.timeouts + failed(RadarError.TIMEOUT),
      codes = report.failed.filter { it.error == RadarError.SERVER }.fold(old.codes) { all, one -> (one.code ?: 0).let { all + (it to (all[it] ?: 0) + 1) } },
      bytes = old.bytes + report.bytes, metered = old.metered + if (metered) report.bytes else 0L,
      skipped = report.skipped.entries.fold(old.skipped) { all, (why, n) -> all + (why to (all[why] ?: 0) + n) }) }
    return copy(
      publishedAt = newest?.slot ?: publishedAt, appearedAt = if (newest != null) newest.publishedAt ?: 0L else appearedAt,
      takenAt = if (arrived.isEmpty()) takenAt else now,
      // What the site uploads in one go after an outage says nothing of how long it usually takes.
      lags = (lags + report.arrived.sortedBy { it.slot }.mapNotNull { image -> image.publishedAt?.let { it - image.slot }?.takeIf { it in 0..RadarSlots.OLDEST }?.let { (it / 1_000).toInt() } }).takeLast(LAGS),
      pending = open, barren = if (arrived.isNotEmpty()) 0 else if (asked == 0) barren else barren + 1,
      quietUntil = report.failed.mapNotNull { it.waitMillis }.maxOrNull()?.let { now + it } ?: quietUntil,
      lastError = failure?.error ?: lastError, lastCode = if (failure != null) failure.code else lastCode, lastErrorAt = if (failure != null) now else lastErrorAt,
      days = (days.filter { it.day != today.day } + today).sortedBy { it.day }.takeLast(NowcastRules.RADAR_DAYS))
  }

  /** After the clock moved back. */
  fun normalized(now: Long) = copy(publishedAt = publishedAt.takeIf { it <= now } ?: 0L, takenAt = takenAt.takeIf { it <= now } ?: 0L, pending = pending.filter { it <= now },
    quietUntil = quietUntil.coerceAtMost(now + NowcastRules.LONG_PAUSE), lastErrorAt = lastErrorAt.coerceAtMost(now))

  fun json(): JSONObject = JSONObject().put("radar", radar).put("published", publishedAt).put("appeared", appearedAt).put("taken", takenAt).put("lags", JSONArray(lags))
    .put("pending", JSONArray(pending)).put("barren", barren).put("quiet", quietUntil).put("error", lastError?.name).put("code", lastCode).put("errorAt", lastErrorAt)
    .put("days", JSONArray(days.map { it.json().put("day", it.day) }))

  companion object {
    const val LAGS = 24
    private const val KNOWN = 3
    private const val OUT = 3
    private const val ENOUGH = 6
    /** Mobile data an unhurried day may take before it asks for less: more than a whole day at the calm pace. */
    const val METERED_DAY = 5_000_000L

    internal fun Day.json(): JSONObject = JSONObject().put("asked", asked).put("arrived", arrived).put("late", late).put("never", never).put("invalid", invalid).put("retries", retries)
      .put("offline", offline).put("timeouts", timeouts).put("bytes", bytes).put("metered", metered)
      .put("codes", JSONObject().also { all -> codes.forEach { (code, n) -> all.put("$code", n) } })
      .put("skipped", JSONObject().also { all -> skipped.forEach { (why, n) -> all.put(why.name, n) } })

    fun of(o: JSONObject): RadarHealth {
      fun longs(key: String) = o.optJSONArray(key)?.let { all -> List(all.length()) { all.getLong(it) } }.orEmpty()
      return RadarHealth(o.getString("radar"), o.optLong("published"), o.optLong("appeared"), o.optLong("taken"), longs("lags").map { it.toInt() }, longs("pending"), o.optInt("barren"),
        o.optLong("quiet"), RadarError.entries.firstOrNull { it.name == o.optString("error") }, if (o.has("code")) o.getInt("code") else null, o.optLong("errorAt"),
        o.optJSONArray("days")?.let { all -> List(all.length()) { day(all.getJSONObject(it)) } }.orEmpty())
    }
    private fun day(o: JSONObject): Day {
      fun counts(key: String) = o.optJSONObject(key)?.let { all -> all.keys().asSequence().associateWith { all.getInt(it) } }.orEmpty()
      return Day(o.getString("day"), o.optInt("asked"), o.optInt("arrived"), o.optInt("late"), o.optInt("never"), o.optInt("invalid"), o.optInt("retries"), o.optInt("offline"),
        o.optInt("timeouts"), counts("codes").entries.associate { it.key.toInt() to it.value }, o.optLong("bytes"), o.optLong("metered"),
        counts("skipped").entries.mapNotNull { (name, n) -> RadarSkip.entries.firstOrNull { it.name == name }?.let { it to n } }.toMap())
    }
  }
}
