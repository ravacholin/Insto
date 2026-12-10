package com.example.ui.screens

import com.example.phone.DayBriefing
import com.example.phone.weather.HourlyRain
import com.example.phone.weather.OpenMeteoHour
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * HOY's 24-hour rule and its rain (1.65.0), pure so they are tested on the JVM. Every position is a fraction of the
 * width, 0..1, as in [com.example.ui.NowRuler]; but where NowRuler's scale starts «ahora» and changes with what is
 * running, this one is the whole local day, fixed: midnight to midnight, with its real length (23 or 25 hours on a
 * clock change), so an hour of the rule and an hour of rain fall on the same place.
 */
internal object InicioDayScale {
  /** An event of today as a span of the rule. */
  data class Span(val start: Float, val end: Float)

  /** An hour's tick: [major] every 6 hours, which also carry their [label] («00», «06», «12», «18»). */
  data class Tick(val x: Float, val major: Boolean, val label: String?)

  /** What the rule draws: «ahora», today's timed events, the alarm and the running timers, each where it falls. */
  data class Ruler(val now: Float, val events: List<Span>, val alarm: Float?, val timers: List<Float>, val ticks: List<Tick>)

  private fun bounds(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
    date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

  /** Where [at] falls on [date]'s rule, clamped to its ends. */
  fun fraction(at: Long, date: LocalDate, zone: ZoneId): Float {
    val (start, end) = bounds(date, zone)
    return ((at - start).toFloat() / (end - start)).coerceIn(0f, 1f)
  }

  /** Whether [at] is on [date], at [zone]. */
  fun today(at: Long, date: LocalDate, zone: ZoneId): Boolean {
    val (start, end) = bounds(date, zone)
    return at in start until end
  }

  /** A tick on each hour of [date] (24, or 23/25 on a clock change), taller and labelled every 6 hours. */
  fun ticks(date: LocalDate, zone: ZoneId): List<Tick> {
    val (start, end) = bounds(date, zone)
    return generateSequence(start) { it + HOUR }.takeWhile { it < end }.map { at ->
      val hour = Instant.ofEpochMilli(at).atZone(zone).hour
      val major = hour % 6 == 0
      Tick(fraction(at, date, zone), major, if (major) String.format(Locale.ROOT, "%02d", hour) else null)
    }.toList()
  }

  /**
   * The rule at [now]: the timed events that touch [date] (all-day ones would cover it whole: they are only counted in
   * [summary]), today's [alarm] and the [timers]' ends that fall today.
   */
  fun build(
    date: LocalDate, zone: ZoneId, now: Long, events: List<DayBriefing.Event>, alarm: Long?, timers: List<Long>,
  ): Ruler {
    val (start, end) = bounds(date, zone)
    val spans = events.filter { !it.allDay && it.end > start && it.begin < end }
      .map { Span(fraction(it.begin, date, zone), fraction(maxOf(it.end, it.begin), date, zone)) }
    return Ruler(
      now = fraction(now, date, zone),
      events = spans,
      alarm = alarm?.takeIf { today(it, date, zone) }?.let { fraction(it, date, zone) },
      timers = timers.filter { it > now && today(it, date, zone) }.map { fraction(it, date, zone) },
      ticks = ticks(date, zone),
    )
  }

  private fun clock(at: Long, zone: ZoneId): String {
    val time = Instant.ofEpochMilli(at).atZone(zone)
    return String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)
  }

  /**
   * The rule for TalkBack, one node: «3 eventos hoy, el próximo a las 18:00; alarma 07:30». [events] null: there is no
   * calendar (no permission or it failed), so nothing is said of it. Ends with what is running.
   */
  fun summary(
    date: LocalDate, zone: ZoneId, now: Long, events: List<DayBriefing.Event>?, alarm: Long?, timers: List<Long>,
  ): String {
    val (start, end) = bounds(date, zone)
    val parts = ArrayList<String>()
    if (events != null) {
      // All-day events are dated in UTC (the calendar's convention): compared by date, not by overlap.
      val todays = events.filter { if (it.allDay) today(it.begin, date, ZoneOffset.UTC) else it.end > start && it.begin < end }
      val next = todays.filter { !it.allDay && it.begin > now }.minOfOrNull { it.begin }
      parts += when (todays.size) {
        0 -> "Sin eventos hoy"
        1 -> "1 evento hoy"
        else -> "${todays.size} eventos hoy"
      } + (next?.let { ", el próximo a las ${clock(it, zone)}" } ?: "")
    }
    alarm?.takeIf { today(it, date, zone) && it > now }?.let { parts += "alarma ${clock(it, zone)}" }
    val running = timers.filter { it > now && today(it, date, zone) }.sorted()
    when (running.size) {
      0 -> Unit
      1 -> parts += "temporizador hasta las ${clock(running[0], zone)}"
      else -> parts += "${running.size} temporizadores, el primero termina a las ${clock(running[0], zone)}"
    }
    if (parts.isEmpty()) parts += "Son las ${clock(now, zone)}"
    return parts.joinToString("; ")
  }

  /** One hour of rain on the rule: where it starts and ends, and how high its bar is (0..1). */
  data class RainBar(val start: Float, val end: Float, val height: Float)

  /** Above this many millimetres in an hour a bar is whole (heavy rain, by [HourlyRain]'s own bounds). */
  private val FULL_MM = BigDecimal("7.6")

  /**
   * Today's rain hour by hour, aligned with the rule, or empty when no hour of [date] is rainy ([HourlyRain.wet]): then
   * nothing is drawn, not even its place. A bar's height is the hour's probability or, without one, its millimetres
   * against heavy rain. An hour without data has no bar (missing is never zero).
   */
  fun rain(hours: List<OpenMeteoHour>, date: LocalDate, zone: ZoneId): List<RainBar> {
    val todays = hours.filter { today(it.atMillis, date, zone) }
    if (todays.none { HourlyRain.wet(it) == true }) return emptyList()
    return todays.mapNotNull { hour ->
      val height = hour.probability?.let { it / 100f }
        ?: hour.millimetres?.let { (it.toFloat() / FULL_MM.toFloat()).coerceAtMost(1f) }
        ?: return@mapNotNull null
      RainBar(fraction(hour.atMillis, date, zone), fraction(hour.atMillis + HOUR, date, zone), height.coerceIn(0f, 1f))
    }
  }

  /** «Lluvia probable entre las 15 y las 18»: from the first rainy hour of [date] to the end of the last. Null: none. */
  fun rainSummary(hours: List<OpenMeteoHour>, date: LocalDate, zone: ZoneId): String? {
    val wet = hours.filter { today(it.atMillis, date, zone) && HourlyRain.wet(it) == true }.map { it.atMillis }
    val first = wet.minOrNull() ?: return null
    val last = wet.max() + HOUR
    fun hour(at: Long) = Instant.ofEpochMilli(at).atZone(zone).hour.let { if (at >= bounds(date, zone).second) 24 else it }
    return "Lluvia probable entre las ${hour(first)} y las ${hour(last)}"
  }

  private const val HOUR = 3_600_000L
}
