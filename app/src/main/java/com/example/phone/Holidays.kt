package com.example.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import org.json.JSONArray

/**
 * Feriados de Argentina (1.58.0), pure: parsing ArgentinaDatos (`/v1/feriados/{año}`), the panel's questions, the
 * long weekend and the evening notice. The Android side (cache, network, notification) is [HolidayStore] and
 * [ProactiveScheduler]. Nothing here reads the clock: every rule takes its date.
 */
object Holidays {
  const val SOURCE = "ArgentinaDatos"
  const val HOST = "api.argentinadatos.com"
  fun url(year: Int) = "https://$HOST/v1/feriados/$year"

  /** «inamovible» and «trasladable» are holidays; a «puente» or a «día no laborable» is not a full holiday. */
  enum class Kind(val label: String, val holiday: Boolean) {
    INAMOVIBLE("feriado inamovible", true),
    TRASLADABLE("feriado trasladable", true),
    BRIDGE("día no laborable (puente)", false),
    NON_WORKING("día no laborable", false),
  }

  data class Holiday(val date: LocalDate, val name: String, val kind: Kind)

  /**
   * The year's list as ArgentinaDatos publishes it: `[{"fecha":"2026-01-01","tipo":"inamovible","nombre":"Año nuevo"}]`.
   * Entries of another year, without a date or a name, or of an unknown type are left out; a body that is not a JSON
   * array throws, so a broken answer never replaces a good cache.
   */
  fun parse(json: String, year: Int): List<Holiday> {
    val array = JSONArray(json.trim())
    val out = ArrayList<Holiday>()
    for (i in 0 until array.length()) {
      val item = array.optJSONObject(i) ?: continue
      val date = runCatching { LocalDate.parse(item.optString("fecha").trim()) }.getOrNull() ?: continue
      if (date.year != year) continue
      val name = item.optString("nombre").trim().takeIf { it.isNotEmpty() } ?: continue
      val kind = kind(item.optString("tipo")) ?: continue
      out += Holiday(date, name, kind)
    }
    return out.distinctBy { it.date to it.name }.sortedBy { it.date }
  }

  internal fun kind(raw: String): Kind? {
    val t = HolidayText.plain(raw)
    return when {
      t == "inamovible" -> Kind.INAMOVIBLE
      t == "trasladable" -> Kind.TRASLADABLE
      t == "puente" || "turistic" in t -> Kind.BRIDGE
      t.replace(" ", "") == "nolaborable" || "no laborable" in t -> Kind.NON_WORKING
      else -> null
    }
  }

  // ---- Questions --------------------------------------------------------------------------------------------------

  /** The first holiday or non-working day from [from] on (today included). */
  fun next(list: List<Holiday>, from: LocalDate): Holiday? = list.filter { !it.date.isBefore(from) }.minByOrNull { it.date }

  fun on(list: List<Holiday>, date: LocalDate): List<Holiday> = list.filter { it.date == date }

  /** Holidays left this year after [from] (today excluded), and the non-working days apart. */
  data class Remaining(val holidays: Int, val nonWorking: Int)

  fun remaining(list: List<Holiday>, from: LocalDate): Remaining {
    val left = list.filter { it.date.year == from.year && it.date.isAfter(from) }.distinctBy { it.date }
    return Remaining(left.count { it.kind.holiday }, left.count { !it.kind.holiday })
  }

  /** Three or more days off in a row: weekends plus holidays and non-working days. */
  data class LongWeekend(val start: LocalDate, val end: LocalDate, val days: List<Holiday>) {
    val length: Int get() = ChronoUnit.DAYS.between(start, end).toInt() + 1
    /** It counts a day that is not a full holiday (a «puente» or a «día no laborable»). */
    val includesNonWorking: Boolean get() = days.any { !it.kind.holiday }
  }

  /** The first long weekend that has not ended by [from]. */
  fun nextLongWeekend(list: List<Holiday>, from: LocalDate): LongWeekend? {
    val byDate = list.groupBy { it.date }
    fun off(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY || d in byDate
    for (holiday in list.filter { !it.date.isBefore(from.minusDays(3)) }.sortedBy { it.date }) {
      var start = holiday.date
      while (off(start.minusDays(1))) start = start.minusDays(1)
      var end = holiday.date
      while (off(end.plusDays(1))) end = end.plusDays(1)
      if (ChronoUnit.DAYS.between(start, end) < 2 || end.isBefore(from)) continue
      val days = generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.flatMap { byDate[it].orEmpty() }.toList()
      return LongWeekend(start, end, days)
    }
    return null
  }

  // ---- Cache ------------------------------------------------------------------------------------------------------

  const val REFRESH_MILLIS = 7 * 24 * 60 * 60_000L

  /** At most once a week, and at once when the year changed since the last download (or it never happened). */
  fun needsRefresh(fetchedAt: Long, fetchedYear: Int, now: Long, year: Int): Boolean =
    fetchedAt <= 0L || fetchedYear != year || now - fetchedAt >= REFRESH_MILLIS || now < fetchedAt

  // ---- Evening notice ---------------------------------------------------------------------------------------------

  const val DEFAULT_NOTICE_MINUTE = 21 * 60

  data class Notice(val holiday: Holiday, val alarmHour: Int, val alarmMinute: Int) {
    /** The date the notice is for: at most one per holiday. */
    val key: String get() = holiday.date.toString()
    val text: String get() = "Mañana es ${if (holiday.kind.holiday) "feriado" else "día no laborable"} (${holiday.name}) " +
      "y tenés una alarma a las %d:%02d".format(alarmHour, alarmMinute)
  }

  /**
   * The evening before a holiday or a non-working day, from [noticeMinute] until midnight, when the next alarm the
   * phone knows ([nextAlarm], local time) falls tomorrow. Never twice for the same day ([lastNotified]).
   */
  fun notice(list: List<Holiday>, now: LocalDateTime, noticeMinute: Int, nextAlarm: LocalDateTime?, lastNotified: String): Notice? {
    if (now.hour * 60 + now.minute < noticeMinute) return null
    val tomorrow = now.toLocalDate().plusDays(1)
    val holiday = on(list, tomorrow).minByOrNull { it.kind.ordinal } ?: return null
    if (nextAlarm == null || nextAlarm.toLocalDate() != tomorrow || holiday.date.toString() == lastNotified) return null
    return Notice(holiday, nextAlarm.hour, nextAlarm.minute)
  }

  /** The evening before a working day without an alarm (1.61.0): the reverse of [Notice]. */
  data class MissingAlarm(val date: LocalDate) {
    /** The date the notice is for: at most one per day. */
    val key: String get() = date.toString()
    val text: String get() = "Mañana (${day(date)}) es día laborable y no tenés ninguna alarma puesta."
  }

  /** Monday to Friday and not in the list, whatever its kind (a «puente» or a «día no laborable» is not a working day). */
  fun workday(list: List<Holiday>, date: LocalDate): Boolean =
    date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY && on(list, date).isEmpty()

  /**
   * The evening before a working day, from [noticeMinute] until midnight, when the phone knows no alarm for tomorrow:
   * none at all, or the next one after tomorrow. Only when the list has tomorrow's year ([years]): without it, tomorrow
   * could be a holiday. An alarm later today hides whether there is one tomorrow, so it says nothing then. Never twice
   * for the same day ([lastNotified]).
   */
  fun missingAlarm(list: List<Holiday>, years: Set<Int>, now: LocalDateTime, noticeMinute: Int, nextAlarm: LocalDateTime?,
    lastNotified: String): MissingAlarm? {
    if (now.hour * 60 + now.minute < noticeMinute) return null
    val tomorrow = now.toLocalDate().plusDays(1)
    if (tomorrow.year !in years || !workday(list, tomorrow) || tomorrow.toString() == lastNotified) return null
    if (nextAlarm != null && !nextAlarm.toLocalDate().isAfter(tomorrow)) return null
    return MissingAlarm(tomorrow)
  }

  /** What a notice already on screen needs once the next alarm changed (1.62.0). Nothing new is ever posted from it. */
  sealed interface Recheck {
    /** Still true, or the phone cannot tell (an alarm earlier than that day hides the ones after it). */
    data object Keep : Recheck
    /** No longer true: taken away. Its day stays marked, so it is not posted again. */
    data object Retract : Recheck
    /** The same holiday's alarm, at another time: the text says the new one. */
    data class Correct(val notice: Notice) : Recheck
  }

  /**
   * The holiday notice [shown] against the next alarm the phone knows now ([nextAlarm], local time): no alarm, or the
   * next one after the holiday, takes it away; an alarm that day at another time corrects it.
   */
  fun stillValid(shown: Notice, nextAlarm: LocalDateTime?): Recheck {
    val day = shown.holiday.date
    if (nextAlarm == null || nextAlarm.toLocalDate().isAfter(day)) return Recheck.Retract
    if (nextAlarm.toLocalDate().isBefore(day)) return Recheck.Keep
    if (nextAlarm.hour == shown.alarmHour && nextAlarm.minute == shown.alarmMinute) return Recheck.Keep
    return Recheck.Correct(shown.copy(alarmHour = nextAlarm.hour, alarmMinute = nextAlarm.minute))
  }

  /** The «no tenés ninguna alarma» notice [shown]: an alarm on its day takes it away. */
  fun stillValid(shown: MissingAlarm, nextAlarm: LocalDateTime?): Recheck =
    if (nextAlarm != null && nextAlarm.toLocalDate() == shown.date) Recheck.Retract else Recheck.Keep

  /** When to look again: today's notice time if it has not come yet, otherwise tomorrow's. */
  fun nextNoticeCheck(now: LocalDateTime, noticeMinute: Int): LocalDateTime {
    val today = now.toLocalDate().atStartOfDay().plusMinutes(noticeMinute.toLong())
    return if (now.isBefore(today)) today else today.plusDays(1)
  }

  // ---- Answers ----------------------------------------------------------------------------------------------------

  private val weekdays = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")
  private val months = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre",
    "octubre", "noviembre", "diciembre")

  fun weekday(date: LocalDate): String = weekdays[date.dayOfWeek.value - 1]
  fun day(date: LocalDate): String = "${weekday(date)} ${date.dayOfMonth} de ${months[date.monthValue - 1]}"

  fun relative(date: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, date)) {
    0L -> "hoy"
    1L -> "mañana"
    else -> "el " + day(date)
  }
}

/** Accents and case out, spaces collapsed: shared by the parsers of this feature. */
internal object HolidayText {
  fun plain(text: String): String = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9ñ ]"), " ").replace(Regex("\\s+"), " ").trim()
}

/** The panel's holiday questions (1.58.0): the whole phrase only, read on the phone. */
sealed interface HolidayQuestion {
  data object Next : HolidayQuestion
  /** «¿Mañana es feriado?», «¿hoy es feriado?»: [offset] days from today. */
  data class Day(val offset: Int) : HolidayQuestion
  /** «¿El lunes es feriado?»: the next such weekday (today excluded). */
  data class Weekday(val day: DayOfWeek) : HolidayQuestion
  data object Remaining : HolidayQuestion
  data object LongWeekend : HolidayQuestion

  companion object {
    private val lead = "(?:che |decime |sabes |sabes si |me decis |me decis si )?"
    private val next = Regex("^$lead(?:cuando|que dia) (?:es|cae|hay|toca) (?:el )?(?:proximo|siguiente) feriado$|" +
      "^$lead(?:cuando|que dia) (?:es|cae|hay|toca) (?:un )?feriado$|^$lead(?:cual|que) es el (?:proximo|siguiente) feriado$|" +
      "^$lead(?:cuanto|cuantos dias) (?:falta|faltan) (?:para )?(?:el )?(?:proximo|siguiente) feriado$|" +
      "^$lead(?:que|cual) (?:es el )?feriado (?:viene|sigue)$|^(?:el )?(?:proximo|siguiente) feriado$")
    private val day = Regex("^$lead(?:(hoy|manana|pasado manana) es feriado|es feriado (hoy|manana|pasado manana))$")
    private val weekday = Regex("^$lead(?:el )?(lunes|martes|miercoles|jueves|viernes|sabado|domingo)(?: que viene)? es feriado$|" +
      "^${lead}es feriado el (lunes|martes|miercoles|jueves|viernes|sabado|domingo)(?: que viene)?$")
    private val remaining = Regex("^$lead(?:cuantos|que) feriados (?:quedan|faltan|hay)(?: (?:en )?(?:este|lo que queda del) ano)?$")
    private val longWeekend = Regex("^$lead(?:cual es |cuando es |cuando hay |cuando cae )?el proximo (?:fin de semana|finde) largo$|" +
      "^${lead}(?:cuando|que dia) (?:es|hay|cae) (?:el )?(?:proximo )?(?:fin de semana|finde) largo$|^(?:proximo )?(?:fin de semana|finde) largo$")
    private val names = listOf("lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo")

    fun parse(text: String): HolidayQuestion? {
      val t = HolidayText.plain(text)
      if (t.isEmpty() || t.length > 80) return null
      if (next.matches(t)) return Next
      day.matchEntire(t)?.let { m ->
        return Day(when (m.groupValues[1].ifEmpty { m.groupValues[2] }) { "hoy" -> 0; "manana" -> 1; else -> 2 })
      }
      weekday.matchEntire(t)?.let { m ->
        return Weekday(DayOfWeek.of(names.indexOf(m.groupValues[1].ifEmpty { m.groupValues[2] }) + 1))
      }
      if (remaining.matches(t)) return Remaining
      if (longWeekend.matches(t)) return LongWeekend
      return null
    }
  }
}
