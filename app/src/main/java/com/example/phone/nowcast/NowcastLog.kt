package com.example.phone.nowcast

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * The trial's measurements (1.107.0): each prediction that met the rule and whether it rained, and the rain that came
 * without a notice. In `noBackupFilesDir`, at most [MAX]; never where the phone was.
 */
data class NowcastLog(val records: List<Record> = emptyList()) {
  enum class Notice { SHOWN, SILENCED, RETRACTED, NOT_SHOWN }
  enum class Answer { PENDING, YES, NO, UNKNOWN, NONE }

  data class Record(
    val id: Long,
    /** The predicted start; for an omission, when the person said it was raining. */
    val startAt: Long,
    val omission: Boolean = false,
    val peak: Double = 0.0,
    val confirmed: Boolean = false,
    /** Asked for the habitual locality, not for where the phone was: counted apart. */
    val home: Boolean = false,
    val notice: Notice = Notice.SHOWN,
    val askedAt: Long = 0L,
    val answer: Answer = Answer.PENDING,
  )

  fun plus(record: Record) = NowcastLog((records + record).takeLast(MAX))

  private fun change(id: Long, edit: (Record) -> Record) = NowcastLog(records.map { if (it.id == id && !it.omission) edit(it) else it })

  fun retracted(id: Long) = change(id) { it.copy(notice = if (it.notice == Notice.SHOWN) Notice.RETRACTED else it.notice) }
  fun asked(id: Long, now: Long) = change(id) { it.copy(askedAt = now) }
  /** Only a question still open takes an answer. */
  fun answered(id: Long, answer: Answer) = change(id) { if (it.answer == Answer.PENDING) it.copy(answer = answer) else it }

  /** Null when the last omission is so recent that this one is the same rain. */
  fun omission(now: Long): NowcastLog? =
    if (records.any { it.omission && now - it.startAt in 0 until OMISSION_GAP }) null
    else plus(Record(now, now, omission = true, notice = Notice.NOT_SHOWN, answer = Answer.NONE))

  /** Closes the questions nobody answered, and those that could not be asked in time. */
  fun expired(now: Long) = NowcastLog(records.map {
    val late = if (it.askedAt > 0) now - it.askedAt >= ANSWER_WAIT else now - it.startAt >= ASK_LIMIT
    if (it.answer == Answer.PENDING && late) it.copy(answer = Answer.NONE) else it
  })

  /** Turned off: nothing more is asked. */
  fun closed() = NowcastLog(records.map { if (it.answer == Answer.PENDING) it.copy(answer = Answer.NONE) else it })

  private fun waiting() = records.filter { it.answer == Answer.PENDING && it.askedAt == 0L }
  fun due(now: Long, zone: ZoneId): List<Record> = waiting().filter { askAt(it, zone) <= now && !quiet(now, zone) }
  fun nextQuestion(zone: ZoneId): Long? = waiting().minOfOrNull { askAt(it, zone) }

  // ---- Summary -----------------------------------------------------------------------------------------------------

  data class Totals(val hits: Int, val answered: Int, val omissions: Int, val unanswered: Int, val unknown: Int) {
    /** Only once there are [PERCENT_FROM] answers. */
    val percent: Int? get() = if (answered >= PERCENT_FROM) Math.round(hits * 100f / answered) else null
    val empty: Boolean get() = answered + omissions + unanswered + unknown == 0
  }

  fun totals(home: Boolean): Totals = records.filter { it.home == home }.let { group ->
    fun count(answer: Answer) = group.count { !it.omission && it.answer == answer }
    Totals(count(Answer.YES), count(Answer.YES) + count(Answer.NO), group.count { it.omission }, count(Answer.NONE), count(Answer.UNKNOWN))
  }

  /** «Acertó 7 de 10 (70 %) · 2 omisiones · 3 sin respuesta · 1.240 consultas este mes». */
  fun summary(monthQueries: Int): String =
    listOf(describe(totals(home = false)), plural(monthQueries, "consulta", "consultas") + " este mes").joinToString(" · ")

  /** The predictions made for the habitual locality, apart; null when there are none. */
  fun homeSummary(): String? = totals(home = true).takeUnless { it.empty }?.let { "Con la localidad habitual, sin la posición del teléfono: ${describe(it).replaceFirstChar(Char::lowercase)}." }

  /** What the totals above include; null when there is nothing to say. */
  fun noticeSummary(): String? {
    fun count(notice: Notice) = records.count { !it.omission && it.notice == notice }
    val parts = listOfNotNull(
      count(Notice.RETRACTED).takeIf { it > 0 }?.let { plural(it, "aviso retirado", "avisos retirados") + " antes de empezar" },
      count(Notice.SILENCED).takeIf { it > 0 }?.let { plural(it, "silenciado", "silenciados") + " por una escena" },
      count(Notice.NOT_SHOWN).takeIf { it > 0 }?.let { "$it sin permiso de notificaciones" })
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ", "Incluye ", ".")
  }

  private fun describe(t: Totals): String = listOfNotNull(
    if (t.answered == 0) "Todavía sin respuestas" else "Acertó ${t.hits} de ${t.answered}" + (t.percent?.let { " ($it %)" } ?: ""),
    plural(t.omissions, "omisión", "omisiones"), "${grouped(t.unanswered)} sin respuesta",
    t.unknown.takeIf { it > 0 }?.let { "$it «no sé»" }).joinToString(" · ")

  // ---- Storage -----------------------------------------------------------------------------------------------------

  fun encode(): String = JSONObject().put("records", JSONArray(records.map {
    JSONObject().put("id", it.id).put("start", it.startAt).put("omission", it.omission).put("peak", it.peak).put("confirmed", it.confirmed)
      .put("home", it.home).put("notice", it.notice.name).put("askedAt", it.askedAt).put("answer", it.answer.name)
  })).toString()

  companion object {
    const val MAX = 200
    const val PERCENT_FROM = 10
    /** «¿Llovió?» comes this long after the predicted start, and waits this long for an answer. */
    const val ASK_AFTER = 20 * NowcastRules.MINUTE
    const val ANSWER_WAIT = 3 * 60 * NowcastRules.MINUTE
    /** A phone that was off: later than this nobody remembers. */
    const val ASK_LIMIT = 12 * 60 * NowcastRules.MINUTE
    const val OMISSION_GAP = 30 * NowcastRules.MINUTE
    private val QUIET_FROM = LocalTime.of(23, 0)
    private val QUIET_UNTIL = LocalTime.of(7, 0)

    private fun quiet(at: Long, zone: ZoneId) = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().let { it >= QUIET_FROM || it < QUIET_UNTIL }

    /** At night the question waits for the morning. */
    fun askAt(record: Record, zone: ZoneId): Long {
      val at = record.startAt + ASK_AFTER
      if (!quiet(at, zone)) return at
      val local = Instant.ofEpochMilli(at).atZone(zone)
      val day = if (local.toLocalTime() >= QUIET_FROM) local.toLocalDate().plusDays(1) else local.toLocalDate()
      return day.atTime(QUIET_UNTIL).atZone(zone).toInstant().toEpochMilli()
    }

    private fun grouped(n: Int) = n.toString().reversed().chunked(3).joinToString(".").reversed()
    private fun plural(n: Int, one: String, many: String) = "${grouped(n)} ${if (n == 1) one else many}"

    fun decode(text: String): NowcastLog {
      val rows = JSONObject(text).getJSONArray("records")
      return NowcastLog((0 until rows.length()).map { rows.getJSONObject(it) }.map {
        Record(it.getLong("id"), it.getLong("start"), it.optBoolean("omission"), it.optDouble("peak", 0.0), it.optBoolean("confirmed"),
          it.optBoolean("home"), Notice.valueOf(it.getString("notice")), it.optLong("askedAt"), Answer.valueOf(it.getString("answer")))
      })
    }
  }
}
