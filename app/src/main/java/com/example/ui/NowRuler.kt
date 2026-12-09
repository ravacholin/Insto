package com.example.ui

import java.util.Calendar
import java.util.TimeZone

/**
 * «Regla del tiempo» (1.49.0; short scales of 5, 15 and 30 minutes since 1.55.0): what is running in [NowStrip], laid on a ruler that starts «ahora». Timers are a notch at
 * their end; a mode or a scene with an end, a span up to it; «hasta que…», the span to its cap, dotted (it may end
 * before); a scene without an end, the span to the right edge with an arrow. Reminders and pending requests are not on
 * it: their time is an expiry, not a moment something happens, and drawing it would lie. Pure, for the tests; every
 * position is a fraction of the width, 0..1.
 */
object NowRuler {
  enum class Kind { TIMER, SPAN, OPEN }

  /**
   * A tick: every 15 minutes, taller on the hour, [label] the hour every 1, 2 or 3 hours by scale. On the short scales
   * (1.55.0) the ticks count from «ahora»: every minute up to 15 minutes (taller every 5), every 5 up to 30 (taller every
   * 15); [label] then is the minutes from now, «5′».
   */
  data class Tick(val x: Float, val hour: Boolean, val label: String?)

  /** One thing running: [startX] is «ahora», [endX] its end; [dashed] for «hasta que…», [arrow] past the edge. */
  data class Mark(val id: String, val kind: Kind, val startX: Float, val endX: Float, val dashed: Boolean, val arrow: Boolean)

  data class Ruler(val horizonMillis: Long, val ticks: List<Tick>, val marks: List<Mark>)

  private const val MINUTE = 60_000L
  /** 1.55.0: the short scales, for a timer of a few minutes; from an hour on, rounded to 30 minutes as before. */
  val SHORT_HORIZONS = listOf(5 * MINUTE, 15 * MINUTE, 30 * MINUTE)
  const val MIN_HORIZON = 5 * MINUTE
  const val HOUR_HORIZON = 60 * MINUTE
  const val MAX_HORIZON = 12 * 60 * MINUTE
  /** The scale goes down only once the farthest end is this far into the smaller one: no back and forth at its edge. */
  const val HYSTERESIS = 0.9f
  private const val ROUND = 30 * MINUTE
  private const val QUARTER = 15 * MINUTE

  private fun drawable(item: NowStrip.Item) =
    item.kind == NowStrip.Kind.TIMER && item.paused == null || item.kind == NowStrip.Kind.MODE || item.kind == NowStrip.Kind.SCENE

  /** The scale for an end [farthest] away: 5, 15 or 30 minutes, then rounded up to 30 minutes, 1 to 12 hours. */
  fun scale(farthest: Long, short: Boolean = true): Long {
    if (short) SHORT_HORIZONS.firstOrNull { farthest <= it }?.let { return it }
    val rounded = (farthest + ROUND - 1) / ROUND * ROUND
    return rounded.coerceIn(HOUR_HORIZON, MAX_HORIZON)
  }

  /**
   * The farthest end of what is drawable, on its [scale]; null with nothing drawable. Something without an end keeps
   * an hour at least. [current]: the scale shown now; a larger one comes at once, a smaller one only once the end is
   * [HYSTERESIS] into it.
   */
  fun horizon(items: List<NowStrip.Item>, now: Long, current: Long? = null): Long? {
    val shown = NowStrip.live(items, now).filter(::drawable)
    if (shown.isEmpty()) return null
    val farthest = shown.filter { it.until != NowStrip.OPEN_ENDED }.maxOfOrNull { it.until - now } ?: 0L
    val short = shown.none { it.until == NowStrip.OPEN_ENDED }
    val target = scale(farthest, short)
    if (current == null || target >= current) return target
    return minOf(current, scale((farthest / HYSTERESIS).toLong(), short))
  }

  /** The ruler at [now]; [horizonMillis] overrides the scale while it animates to a new one. */
  fun build(items: List<NowStrip.Item>, now: Long, zone: TimeZone = TimeZone.getDefault(), horizonMillis: Long? = null): Ruler? {
    val target = horizon(items, now) ?: return null
    val horizon = (horizonMillis ?: target).coerceAtLeast(1L)
    fun x(at: Long) = ((at - now).toFloat() / horizon).coerceIn(0f, 1f)
    val ticks = if (horizon <= SHORT_HORIZONS.last()) minuteTicks(horizon) else clockTicks(now, horizon, zone, ::x)
    val marks = NowStrip.live(items, now).filter(::drawable).map { item ->
      when {
        item.until == NowStrip.OPEN_ENDED -> Mark(item.id, Kind.OPEN, 0f, 1f, dashed = false, arrow = true)
        item.kind == NowStrip.Kind.TIMER ->
          Mark(item.id, Kind.TIMER, x(item.until), x(item.until), dashed = false, arrow = item.until - now > horizon)
        else -> Mark(item.id, Kind.SPAN, 0f, x(item.until), dashed = item.condition != null, arrow = item.until - now > horizon)
      }
    }
    return Ruler(horizon, ticks, marks)
  }

  /**
   * 1.55.0: the short scales count from now, so their ticks stand still while the marks run towards «ahora». Up to 5
   * minutes, every minute, each labeled; up to 15, every minute, taller and labeled every 5; up to 30, every 5, taller and
   * labeled every 15.
   */
  private fun minuteTicks(horizon: Long): List<Tick> {
    val (step, major, labeled) = when {
      horizon <= SHORT_HORIZONS[0] -> Triple(1, 5, 1)
      horizon <= SHORT_HORIZONS[1] -> Triple(1, 5, 5)
      else -> Triple(5, 15, 15)
    }
    val ticks = ArrayList<Tick>()
    var minute = step
    while (minute * MINUTE <= horizon) {
      ticks += Tick(minute * MINUTE.toFloat() / horizon, minute % major == 0, if (minute % labeled == 0) "$minute′" else null)
      minute += step
    }
    return ticks
  }

  /** From an hour on: a tick every 15 minutes of the zone's clock, taller on the hour, the hour every 1, 2 or 3. */
  private fun clockTicks(now: Long, horizon: Long, zone: TimeZone, x: (Long) -> Float): List<Tick> {
    val step = when {
      horizon <= 3 * 60 * MINUTE -> 1
      horizon <= 6 * 60 * MINUTE -> 2
      else -> 3
    }
    val ticks = ArrayList<Tick>()
    val calendar = Calendar.getInstance(zone)
    var at = (now / QUARTER + 1) * QUARTER
    // Quarters of the zone's own hour (zones with half-hour offsets still put the hour on :00).
    calendar.timeInMillis = at
    val offsetMinutes = calendar.get(Calendar.MINUTE) % 15
    at -= offsetMinutes * MINUTE
    if (at <= now) at += QUARTER
    while (at <= now + horizon) {
      calendar.timeInMillis = at
      val hour = calendar.get(Calendar.MINUTE) == 0
      val h = calendar.get(Calendar.HOUR_OF_DAY)
      ticks += Tick(x(at), hour, if (hour && h % step == 0) "$h" else null)
      at += QUARTER
    }
    return ticks
  }

  /** The mark nearest to [x] (a fraction) within [radius] (a fraction too), by its end; null when none is that close. */
  fun nearest(ruler: Ruler, x: Float, radius: Float): Mark? =
    ruler.marks.minByOrNull { kotlin.math.abs(it.endX - x) }?.takeIf { kotlin.math.abs(it.endX - x) <= radius }
}
