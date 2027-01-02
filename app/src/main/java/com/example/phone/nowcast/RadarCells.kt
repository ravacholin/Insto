package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RadarSite.Companion.SIZE
import com.example.phone.weather.WeatherPoint
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The storm cores of three or more radar images, one by one (1.118.0): where each one goes, whether it grows or
 * weakens, and when its outline reaches a place. Pure, and only in the shadow. What cannot be followed is unknown.
 */
object RadarCells {
  /** What is a core, and the fewest pixels it has: some 5 km². */
  const val CORE_DBZ = 35
  const val CORE_PIXELS = 6
  const val FRAMES = 3
  private const val MAX_KM_H = 130.0
  /** From one image to the next, a core does not grow or shrink more than this. */
  private const val MAX_CHANGE = 3.0
  /** How far, in pixels, the images in between may be from a straight line. */
  private const val OFF_LINE = 5.0
  /** Growth is followed no farther than this, up or down: it does not go on for half an hour. */
  private const val MAX_SCALE = 1.4
  private const val MIN_SCALE = 0.5
  private const val MARGIN = 2

  enum class Trend(val text: String) { GROWS("crece"), STEADY("se mantiene"), WEAKENS("se debilita") }
  data class Frame(val at: Long, val levels: ByteArray)

  sealed interface Outlook {
    data class Arrival(val startAt: Long, val trend: Trend) : Outlook
    /** Every core near enough was followed, or there are none, and none comes. */
    data object Dry : Outlook
    data object Unknown : Outlook
  }

  class Core(val x: Double, val y: Double, val pixels: Set<Int>)
  /** Pixels per minute, and how much its width is multiplied each minute, as a logarithm. */
  data class Track(val core: Core, val east: Double, val south: Double, val growth: Double) {
    /** Over ten minutes. */
    val trend get() = when { growth * 10 > 0.08 -> Trend.GROWS; growth * 10 < -0.08 -> Trend.WEAKENS; else -> Trend.STEADY }
  }

  fun cores(levels: ByteArray): List<Core> {
    val seen = BooleanArray(levels.size)
    val found = ArrayList<Core>()
    val queue = ArrayDeque<Int>()
    for (start in levels.indices) {
      if (seen[start] || levels[start] < CORE_DBZ) continue
      val pixels = HashSet<Int>()
      seen[start] = true
      queue += start
      while (queue.isNotEmpty()) {
        val i = queue.removeFirst()
        pixels += i
        val x = i % SIZE
        for (next in intArrayOf(if (x > 0) i - 1 else -1, if (x < SIZE - 1) i + 1 else -1, i - SIZE, i + SIZE))
          if (next in levels.indices && !seen[next] && levels[next] >= CORE_DBZ) { seen[next] = true; queue += next }
      }
      if (pixels.size >= CORE_PIXELS) found += Core(pixels.sumOf { (it % SIZE).toDouble() } / pixels.size, pixels.sumOf { (it / SIZE).toDouble() } / pixels.size, pixels)
    }
    return found
  }

  /** The core of [last] in each image, newest first, or null when one of them loses it. */
  private fun track(last: Core, older: List<Pair<Long, List<Core>>>, at: Long, reach: Double): Track? {
    val path = arrayListOf(at to last)
    for ((time, cores) in older) {
      val (nextAt, next) = path.last()
      val minutes = (nextAt - time) / MINUTE.toDouble()
      val before = path.getOrNull(path.size - 2)
      // Where it should be by the movement already seen.
      val (x, y) = if (before == null) next.x to next.y else ((before.first - nextAt) / MINUTE.toDouble()).let { step ->
        next.x - (before.second.x - next.x) / step * minutes to next.y - (before.second.y - next.y) / step * minutes }
      val limit = if (before == null) reach * minutes else OFF_LINE
      fun far(core: Core) = hypot(core.x - x, core.y - y)
      val near = cores.filter { far(it) <= limit && it.pixels.size.toDouble() / next.pixels.size in 1 / MAX_CHANGE..MAX_CHANGE }.sortedBy(::far)
      val match = near.firstOrNull() ?: return null
      // Two that could be the same one are not told apart.
      if (before == null && near.size > 1 && far(near[1]) < far(match) + OFF_LINE) return null
      path += time to match
    }
    val (firstAt, first) = path.last()
    val minutes = (at - firstAt) / MINUTE.toDouble()
    return Track(last, (last.x - first.x) / minutes, (last.y - first.y) / minutes, ln(sqrt(last.pixels.size.toDouble() / first.pixels.size)) / minutes)
  }

  /** Whether [track]'s outline, moved and grown for [minutes], covers a pixel. */
  private fun covers(track: Track, minutes: Double, x: Int, y: Int): Boolean {
    val scale = exp(track.growth * minutes).coerceAtMost(MAX_SCALE)
    // It is gone before getting there.
    if (scale < MIN_SCALE) return false
    val px = track.core.x + (x - track.core.x - track.east * minutes) / scale
    val py = track.core.y + (y - track.core.y - track.south * minutes) / scale
    for (dy in -MARGIN..MARGIN) for (dx in -MARGIN..MARGIN) {
      val nx = px.roundToInt() + dx
      if (nx in 0 until SIZE && (py.roundToInt() + dy) * SIZE + nx in track.core.pixels) return true
    }
    return false
  }

  /** [frames]: already clean ([RadarReading.clean]), oldest first, and no more than twenty minutes apart. */
  fun look(frames: List<Frame>, site: RadarSite, point: WeatherPoint, now: Long): Outlook {
    if (frames.size < FRAMES || frames.zipWithNext().any { (a, b) -> b.at - a.at !in 1..20 * MINUTE }) return Outlook.Unknown
    val latest = frames.last()
    val (x, y) = site.pixel(point)
    val perMinute = MAX_KM_H / 60 / site.kmPerPixel(point.latitude)
    val until = (RadarReading.horizon(now, latest.at) - latest.at) / MINUTE.toDouble()
    // Only what could get here in time.
    val near = cores(latest.levels).filter { core -> core.pixels.minOf { hypot((it % SIZE - x).toDouble(), (it / SIZE - y).toDouble()) } <= perMinute * until }
    if (near.isEmpty()) return if (RadarReading.known(latest.levels, x, y) >= RadarReading.KNOWN_WINDOW) Outlook.Dry else Outlook.Unknown
    val older = frames.dropLast(1).reversed().map { it.at to cores(it.levels) }
    val tracks = near.map { track(it, older, latest.at, perMinute) }
    val first = tracks.filterNotNull().mapNotNull { track ->
      (0..(until.toInt())).firstOrNull { minute -> latest.at + minute * MINUTE - now >= RadarReading.START_MIN && covers(track, minute.toDouble(), x, y) }?.let { it to track }
    }.minByOrNull { it.first }
    return when {
      first != null -> Outlook.Arrival(latest.at + first.first * MINUTE, first.second.trend)
      tracks.any { it == null } || abs(x - SIZE / 2) > SIZE / 2 || abs(y - SIZE / 2) > SIZE / 2 -> Outlook.Unknown
      else -> Outlook.Dry
    }
  }
}
