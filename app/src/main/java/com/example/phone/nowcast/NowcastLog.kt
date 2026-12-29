package com.example.phone.nowcast

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * The trial's measurements (1.107.0): each prediction that met the rule and whether it rained, and the rain that came
 * without a notice. One record per rain, whatever the sources that spoke of it (1.109.0). In `noBackupFilesDir`, at most
 * [MAX]; never where the phone was.
 */
data class NowcastLog(val records: List<Record> = emptyList()) {
  enum class Notice { SHOWN, SILENCED, RETRACTED, NOT_SHOWN }
  enum class Answer { PENDING, YES, NO, UNKNOWN, NONE }

  /**
   * [PREDICTION]: Rainbow met the rule. [RADAR]: only the radar predicted it. [MANUAL]: the person said it was raining
   * without a notice. [DETECTED]: Rainbow said it was already raining and nothing had been predicted.
   */
  enum class Kind { PREDICTION, RADAR, MANUAL, DETECTED }

  /** What let Rainbow's notice out: the second check, a strong rate, no time left for a second check, the radar, or the points around (1.112.0). */
  enum class Reason { CONFIRMED, STRONG, LATE, RADAR, AROUND }

  /** What the radar said of this rain, and how old its image was. [startAt] only counts for an arrival. */
  data class RadarSaid(val radar: String, val view: RadarNote.View, val startAt: Long = 0L, val ageMinutes: Int? = null)

  data class Record(
    val id: Long,
    /** The start first predicted, the one that is measured; for an omission, when it was already raining. */
    val startAt: Long,
    val kind: Kind = Kind.PREDICTION,
    val peak: Double = 0.0,
    /** Null for what Rainbow did not predict. */
    val reason: Reason? = null,
    /** Asked for the habitual locality, not for where the phone was: counted apart. */
    val home: Boolean = false,
    val notice: Notice = Notice.SHOWN,
    val askedAt: Long = 0L,
    val answer: Answer = Answer.PENDING,
    /** Null when no radar was asked. */
    val radar: RadarSaid? = null,
    /** The start its notice came to show, when it moved. */
    val correctedAt: Long? = null,
    /** How many of the five points, this one and the four around, agreed; null when it was not asked. */
    val around: Int? = null,
  ) {
    /** When the rain was last expected: «¿Llovió?» is about this. */
    val expectedAt: Long get() = correctedAt ?: startAt
    val rained: Boolean get() = answer == Answer.YES || kind == Kind.MANUAL
    val radarPredicted: Boolean get() = radar?.view == RadarNote.View.ARRIVAL
  }

  fun plus(record: Record) = NowcastLog((records + record).takeLast(MAX))

  private fun change(id: Long, edit: (Record) -> Record) =
    NowcastLog(records.map { if (it.id == id && it.kind != Kind.MANUAL) edit(it) else it })

  /** The last record that is the rain of [at]. */
  private fun near(at: Long, which: (Record) -> Boolean) = records.lastOrNull { which(it) && abs(at - it.startAt) < OMISSION_GAP }
  /** A prediction of the radar that the person did not deny. */
  private fun radarOnly(at: Long) = near(at) { it.kind == Kind.RADAR && it.answer != Answer.NO }

  /** Rainbow's prediction; when it carries the id of a prediction of the radar alone, they become one. */
  fun predicted(record: Record): NowcastLog = if (records.none { it.id == record.id && it.kind == Kind.RADAR }) plus(record)
    else change(record.id) { record.copy(radar = it.radar) }
  /** The radar came to see the rain of a prediction already recorded. */
  fun seconded(id: Long, said: RadarSaid) = change(id) { if (it.radarPredicted) it else it.copy(radar = said) }
  /** The notice in force now shows another start. */
  fun moved(id: Long, startAt: Long) = change(id) { if (it.expectedAt == startAt) it else it.copy(correctedAt = startAt) }
  fun retracted(id: Long) = change(id) { it.copy(notice = if (it.notice == Notice.SHOWN) Notice.RETRACTED else it.notice) }
  fun asked(id: Long, now: Long) = change(id) { it.copy(askedAt = now) }
  /** Only a question still open takes an answer. */
  fun answered(id: Long, answer: Answer) = change(id) { if (it.answer == Answer.PENDING) it.copy(answer = answer) else it }

  /** «Está lloviendo y no me avisó». Null when this same rain was already noted by hand. */
  fun omission(now: Long, said: RadarSaid? = null): NowcastLog? {
    if (near(now) { it.kind == Kind.MANUAL } != null) return null
    near(now) { it.kind == Kind.DETECTED }?.let { found ->
      return if (found.answer == Answer.YES) null else change(found.id) { it.copy(answer = Answer.YES) }
    }
    radarOnly(now)?.let { found -> return change(found.id) { it.copy(kind = Kind.MANUAL, startAt = now, answer = Answer.NONE) } }
    return plus(Record(now, now, Kind.MANUAL, notice = Notice.NOT_SHOWN, answer = Answer.NONE, radar = said))
  }

  /** Rain already falling that nobody predicted. What was noted by hand is the same rain, already confirmed. */
  fun detected(now: Long, home: Boolean, said: RadarSaid?): NowcastLog {
    if (near(now) { it.kind == Kind.MANUAL || it.kind == Kind.DETECTED } != null) return this
    radarOnly(now)?.let { found -> return change(found.id) { it.copy(kind = Kind.DETECTED, startAt = now) } }
    return plus(Record(now, now, Kind.DETECTED, home = home, notice = Notice.NOT_SHOWN, radar = said))
  }

  /** Closes the questions nobody answered, and those that could not be asked in time. */
  fun expired(now: Long) = NowcastLog(records.map {
    val late = if (it.askedAt > 0) now - it.askedAt >= ANSWER_WAIT else now - it.expectedAt >= ASK_LIMIT
    if (it.answer == Answer.PENDING && late) it.copy(answer = Answer.NONE) else it
  })

  /** Turned off: nothing more is asked. */
  fun closed() = NowcastLog(records.map { if (it.answer == Answer.PENDING) it.copy(answer = Answer.NONE) else it })

  private fun waiting() = records.filter { it.answer == Answer.PENDING && it.askedAt == 0L }
  fun due(now: Long, zone: ZoneId): List<Record> = waiting().filter { askAt(it, zone) <= now && !quiet(now, zone) }
  fun nextQuestion(zone: ZoneId): Long? = waiting().minOfOrNull { askAt(it, zone) }

  // ---- Summary -----------------------------------------------------------------------------------------------------

  /** [hits] of [answered] predictions, and [foreseen] of [rains]. */
  data class Score(val hits: Int, val answered: Int, val foreseen: Int, val rains: Int) {
    fun hits(): String = "acertó ${share(hits, answered)}"
    fun text(): String = listOfNotNull(if (answered == 0) "todavía sin respuestas" else hits(),
      if (rains == 0) null else "previó $foreseen de $rains ${if (rains == 1) "lluvia" else "lluvias"}${percent(foreseen, rains)}").joinToString(" · ")
  }

  private fun group(home: Boolean) = records.filter { it.home == home }
  private fun score(group: List<Record>, predicted: (Record) -> Boolean) = Score(
    group.count { predicted(it) && it.rained }, group.count { predicted(it) && (it.rained || it.answer == Answer.NO) },
    group.count { predicted(it) && it.rained }, group.count { it.rained })

  fun rainbow(home: Boolean = false) = score(group(home)) { it.kind == Kind.PREDICTION }
  /** Only what the radar had data for; [id] picks one radar. */
  fun radar(home: Boolean = false, id: String? = null) =
    score(withRadar(home).filter { id == null || it.radar?.radar == id }) { it.radarPredicted }
  private fun withRadar(home: Boolean) = group(home).filter { it.radar != null && it.radar.view != RadarNote.View.NONE }

  /** One line per source, and one per radar when there was more than one. */
  fun sources(home: Boolean = false): List<String> {
    val radars = withRadar(home).mapNotNull { it.radar?.radar }.distinct()
    return listOf("Rainbow: ${rainbow(home).text()}", "Radar: ${radar(home).text()}") +
      if (radars.size < 2) emptyList() else radars.map { "Radar de ${RadarSites.name(it)}: ${radar(home, it).text()}" }
  }

  /** «Omisiones: 2 anotadas · 1 detectada · 1 sin confirmar». A detected one denied by the person was no rain. */
  fun omissions(home: Boolean = false): String {
    val group = group(home)
    val noted = group.count { it.kind == Kind.MANUAL }
    val detected = group.count { it.kind == Kind.DETECTED && it.answer == Answer.YES }
    val open = group.count { it.kind == Kind.DETECTED && (it.answer == Answer.UNKNOWN || it.answer == Answer.NONE) }
    return "Omisiones: ${plural(noted, "anotada", "anotadas")} · ${plural(detected, "detectada", "detectadas")} · $open sin confirmar"
  }

  /** The predictions that count for nothing, and what the month took: «3 sin respuesta · 1.240 consultas este mes». */
  fun rest(monthQueries: Int): String {
    fun count(answer: Answer) = group(false).count { (it.kind == Kind.PREDICTION || it.kind == Kind.RADAR) && it.answer == answer }
    return listOfNotNull("${grouped(count(Answer.NONE))} sin respuesta", count(Answer.UNKNOWN).takeIf { it > 0 }?.let { "$it «no sé»" },
      plural(monthQueries, "consulta", "consultas") + " este mes").joinToString(" · ")
  }

  /** What was asked for the habitual locality, apart; null when there is nothing. */
  fun homeSummary(): String? = if (group(true).none { it.answer != Answer.PENDING }) null
    else "Con la localidad habitual, sin la posición del teléfono. ${(sources(home = true) + omissions(home = true)).joinToString(". ")}."

  /** What became of Rainbow's notices; null when there is nothing to say. */
  fun noticeSummary(): String? {
    fun count(notice: Notice) = records.count { it.kind == Kind.PREDICTION && it.notice == notice }
    val parts = listOfNotNull(
      count(Notice.RETRACTED).takeIf { it > 0 }?.let { plural(it, "aviso retirado", "avisos retirados") + " antes de empezar" },
      count(Notice.SILENCED).takeIf { it > 0 }?.let { plural(it, "silenciado", "silenciados") + " por una escena" },
      count(Notice.NOT_SHOWN).takeIf { it > 0 }?.let { "$it sin permiso de notificaciones" })
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ", "Incluye ", ".")
  }

  // ---- Storage -----------------------------------------------------------------------------------------------------

  fun encode(): String = JSONObject().put("records", JSONArray(records.map {
    JSONObject().put("id", it.id).put("start", it.startAt).put("kind", it.kind.name).put("peak", it.peak).put("reason", it.reason?.name)
      .put("home", it.home).put("notice", it.notice.name).put("askedAt", it.askedAt).put("answer", it.answer.name).put("corrected", it.correctedAt)
      .put("around", it.around)
      .put("radar", it.radar?.let { said ->
        JSONObject().put("id", said.radar).put("view", said.view.name).put("start", said.startAt).put("age", said.ageMinutes)
      })
  })).toString()

  companion object {
    const val MAX = 200
    const val PERCENT_FROM = 10
    /** «¿Llovió?» comes this long after the start last expected, and waits this long for an answer. */
    const val ASK_AFTER = 20 * NowcastRules.MINUTE
    const val ANSWER_WAIT = 3 * 60 * NowcastRules.MINUTE
    /** A phone that was off: later than this nobody remembers. */
    const val ASK_LIMIT = 12 * 60 * NowcastRules.MINUTE
    const val OMISSION_GAP = 30 * NowcastRules.MINUTE
    private val QUIET_FROM = LocalTime.of(23, 0)
    private val QUIET_UNTIL = LocalTime.of(7, 0)

    private fun quiet(at: Long, zone: ZoneId) = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().let { it >= QUIET_FROM || it < QUIET_UNTIL }

    /** At night the question waits for the morning. */
    fun askAt(record: Record, zone: ZoneId): Long = awake(record.expectedAt + ASK_AFTER, zone)

    /** [at], or the morning when it falls at night. */
    fun awake(at: Long, zone: ZoneId): Long {
      if (!quiet(at, zone)) return at
      val local = Instant.ofEpochMilli(at).atZone(zone)
      val day = if (local.toLocalTime() >= QUIET_FROM) local.toLocalDate().plusDays(1) else local.toLocalDate()
      return day.atTime(QUIET_UNTIL).atZone(zone).toInstant().toEpochMilli()
    }

    private fun grouped(n: Int) = n.toString().reversed().chunked(3).joinToString(".").reversed()
    private fun percent(part: Int, whole: Int) = if (whole >= PERCENT_FROM) " (${Math.round(part * 100f / whole)} %)" else ""
    private fun share(part: Int, whole: Int) = "$part de $whole${percent(part, whole)}"
    private fun plural(n: Int, one: String, many: String) = "${grouped(n)} ${if (n == 1) one else many}"

    fun decode(text: String): NowcastLog {
      val rows = JSONObject(text).getJSONArray("records")
      return NowcastLog((0 until rows.length()).map { rows.getJSONObject(it) }.map {
        val kind = if (it.has("kind")) Kind.valueOf(it.getString("kind")) else if (it.optBoolean("omission")) Kind.MANUAL else Kind.PREDICTION
        Record(it.getLong("id"), it.getLong("start"), kind, it.optDouble("peak", 0.0), reason(it, kind),
          it.optBoolean("home"), Notice.valueOf(it.getString("notice")), it.optLong("askedAt"), Answer.valueOf(it.getString("answer")),
          it.optJSONObject("radar")?.let { said ->
            RadarSaid(said.getString("id"), RadarNote.View.valueOf(said.getString("view")), said.optLong("start"), if (said.has("age")) said.getInt("age") else null)
          }, if (it.has("corrected")) it.getLong("corrected") else null,
          if (it.has("around")) it.getInt("around") else null)
      })
    }

    /** 1.107.0 kept only whether the second check confirmed; without it, the rate was strong. */
    private fun reason(o: JSONObject, kind: Kind): Reason? = when {
      o.has("reason") -> Reason.valueOf(o.getString("reason"))
      o.has("kind") || kind != Kind.PREDICTION -> null
      else -> if (o.optBoolean("confirmed")) Reason.CONFIRMED else Reason.STRONG
    }
  }
}
