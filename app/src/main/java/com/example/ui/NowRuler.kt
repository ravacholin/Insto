package com.example.ui

import java.util.Calendar
import java.util.TimeZone

/**
 * «Regla del tiempo» (1.49.0): what is running in [NowStrip], laid on a ruler that starts «ahora». Timers are a notch at
 * their end; a mode or a scene with an end, a span up to it; «hasta que…», the span to its cap, dotted (it may end
 * before); a scene without an end, the span to the right edge with an arrow. Reminders and pending requests are not on
 * it: their time is an expiry, not a moment something happens, and drawing it would lie. Pure, for the tests; every
 * position is a fraction of the width, 0..1.
 */
object NowRuler {
  enum class Kind { TIMER, SPAN, OPEN }

  /** A tick every 15 minutes, taller on the hour; [label] is the hour, every 1, 2 or 3 hours by scale. */
  data class Tick(val x: Float, val hour: Boolean, val label: String?)

  /** One thing running: [startX] is «ahora», [endX] its end; [dashed] for «hasta que…», [arrow] past the edge. */
  data class Mark(val id: String, val kind: Kind, val startX: Float, val endX: Float, val dashed: Boolean, val arrow: Boolean)

  data class Ruler(val horizonMillis: Long, val ticks: List<Tick>, val marks: List<Mark>)

  const val MIN_HORIZON = 60 * 60_000L
  const val MAX_HORIZON = 12 * 60 * 60_000L
  private const val ROUND = 30 * 60_000L
  private const val QUARTER = 15 * 60_000L

  private fun drawable(item: NowStrip.Item) =
    item.kind == NowStrip.Kind.TIMER && item.paused == null || item.kind == NowStrip.Kind.MODE || item.kind == NowStrip.Kind.SCENE

  /** The farthest end of what is drawable, rounded up to 30 minutes, 1 to 12 hours; null with nothing drawable. */
  fun horizon(items: List<NowStrip.Item>, now: Long): Long? {
    val shown = NowStrip.live(items, now).filter(::drawable)
    if (shown.isEmpty()) return null
    val farthest = shown.filter { it.until != NowStrip.OPEN_ENDED }.maxOfOrNull { it.until - now } ?: 0L
    val rounded = (farthest + ROUND - 1) / ROUND * ROUND
    return rounded.coerceIn(MIN_HORIZON, MAX_HORIZON)
  }

  /** The ruler at [now]; [horizonMillis] overrides the scale while it animates to a new one. */
  fun build(items: List<NowStrip.Item>, now: Long, zone: TimeZone = TimeZone.getDefault(), horizonMillis: Long? = null): Ruler? {
    val target = horizon(items, now) ?: return null
    val horizon = (horizonMillis ?: target).coerceAtLeast(1L)
    fun x(at: Long) = ((at - now).toFloat() / horizon).coerceIn(0f, 1f)
    val step = when {
      horizon <= 3 * 60 * 60_000L -> 1
      horizon <= 6 * 60 * 60_000L -> 2
      else -> 3
    }
    val ticks = ArrayList<Tick>()
    val calendar = Calendar.getInstance(zone)
    var at = (now / QUARTER + 1) * QUARTER
    // Quarters of the zone's own hour (zones with half-hour offsets still put the hour on :00).
    calendar.timeInMillis = at
    val offsetMinutes = calendar.get(Calendar.MINUTE) % 15
    at -= offsetMinutes * 60_000L
    if (at <= now) at += QUARTER
    while (at <= now + horizon) {
      calendar.timeInMillis = at
      val hour = calendar.get(Calendar.MINUTE) == 0
      val h = calendar.get(Calendar.HOUR_OF_DAY)
      ticks += Tick(x(at), hour, if (hour && h % step == 0) "$h" else null)
      at += QUARTER
    }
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

  /** The mark nearest to [x] (a fraction) within [radius] (a fraction too), by its end; null when none is that close. */
  fun nearest(ruler: Ruler, x: Float, radius: Float): Mark? =
    ruler.marks.minByOrNull { kotlin.math.abs(it.endX - x) }?.takeIf { kotlin.math.abs(it.endX - x) <= radius }
}
