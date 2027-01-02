package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * How an image of SINARAME is read, without Android, clock or network: its colors as dBZ, the fixed echoes it must not
 * take for rain, how the rain moves and whether it reaches a point. An image is a row-major array of
 * [RadarSite.SIZE] × [RadarSite.SIZE].
 */

private const val SIZE = RadarSite.SIZE

/** ARGB to dBZ. Keeps the colors already matched: one per reading. */
class RadarLevels {
  private val known = HashMap<Int, Byte>()

  fun read(argb: IntArray): ByteArray {
    require(argb.size == SIZE * SIZE)
    var last = 0
    var level = NO_ECHO
    return ByteArray(argb.size) { i ->
      val color = argb[i]
      if (color != last) { last = color; level = dbz(color) }
      level
    }
  }

  fun dbz(argb: Int): Byte = if (argb ushr 24 == 0) NO_ECHO else known.getOrPut(argb and 0xffffff) {
    fun part(color: Int, shift: Int) = color shr shift and 0xff
    (SHADES.indices.minByOrNull { i ->
      listOf(16, 8, 0).sumOf { shift -> (part(SHADES[i], shift) - part(argb, shift)).let { it * it } }
    }!! + LOWEST).toByte()
  }

  companion object {
    const val NO_ECHO: Byte = -128
    /** Hidden by a fixed echo: never dry. */
    const val UNKNOWN: Byte = -127
    private const val LOWEST = -15
    private const val STEP = 5
    val LEGEND = ("3d416b 3b4f78 3d5989 3d6595 3772a6 3189bb 25a1cf 4ce132 3ab027 237219 c9d333 d69818 c50017 c1005f cb00cd " +
      "e2f5ee a7ecce 88dfbd").split(' ').map { it.toInt(16) }
    /** One color per dBZ, from -15 to 70. */
    private val SHADES = IntArray((LEGEND.size - 1) * STEP + 1) { i ->
      val from = LEGEND[i / STEP]
      val to = LEGEND[minOf(i / STEP + 1, LEGEND.size - 1)]
      listOf(16, 8, 0).fold(0) { color, shift ->
        val a = from shr shift and 0xff
        val b = to shr shift and 0xff
        color shl 8 or (a + (b - a) * (i % STEP) / STEP.toDouble()).roundToInt()
      }
    }
  }
}

/**
 * Where a radar always shows an echo, rain or not: buildings and hills. Learned only from dry images, one memory per
 * radar. Each pixel keeps the share of dry images with an echo; past [MEMORY] images the old ones lose weight.
 * [read]: the images already read, or that will never be there, so none is asked for twice.
 */
class RadarClutter(dry: Int = 0, private val share: ShortArray = ShortArray(SIZE * SIZE), read: List<Long> = emptyList(), lastFrameAt: Long = 0L) {
  var dry = dry
    private set
  var read = read
    private set
  /** The newest image that could be used. */
  var lastFrameAt = lastFrameAt
    private set
  val learned: Boolean get() = dry >= NEEDED

  /** Notes the image of [slot]; [levels] is null when it was no use. False when it had been read already. */
  fun note(slot: Long, levels: ByteArray?): Boolean {
    if (slot in read) return false
    val newest = maxOf(slot, read.maxOrNull() ?: slot)
    read = (read + slot).filter { newest - it <= KEEP_READ }
    if (levels == null) return true
    lastFrameAt = maxOf(lastFrameAt, slot)
    if (!RadarReading.dry(levels)) return true
    dry = minOf(dry + 1, MEMORY)
    for (i in share.indices) {
      val before = share[i].toInt() and 0xffff
      val target = if (levels[i] >= RadarReading.ECHO) FULL else 0
      if (before != target) share[i] = (before + ((target - before) / dry.toDouble()).roundToInt()).toShort()
    }
    return true
  }

  /** The hidden pixels, one wider on each side; null while there are too few dry images. */
  fun mask(): BooleanArray? {
    if (!learned) return null
    // Half, less what rounding may have taken: far under the weight of one image.
    return RadarReading.grown(BooleanArray(share.size) { (share[it].toInt() and 0xffff) >= FULL / 2 - 100 })
  }

  fun encode(): ByteArray = ByteArrayOutputStream().also { bytes ->
    DataOutputStream(GZIPOutputStream(bytes)).use { out ->
      out.writeInt(FORMAT)
      out.writeInt(dry)
      out.writeLong(lastFrameAt)
      out.writeInt(read.size)
      read.forEach(out::writeLong)
      val raw = ByteArray(share.size * 2) { i -> (share[i / 2].toInt() shr (if (i % 2 == 0) 8 else 0)).toByte() }
      out.write(raw)
    }
  }.toByteArray()

  companion object {
    const val NEEDED = 36
    /** Up to here every image weighs the same. */
    const val MEMORY = 72
    private const val FORMAT = 2
    /** Of 1.109.0: it forgot after two hours which images it had read. */
    private const val SHORT_FORMAT = 1
    private const val FULL = 0xffff
    /** Longer than [RadarSlots.LEARN_OLDEST]: an image forgotten while it can still be asked for would be learned twice. */
    private const val KEEP_READ = RadarSlots.LEARN_OLDEST + 60 * MINUTE

    /** Throws when it is damaged: gzip checks itself. */
    fun decode(bytes: ByteArray): RadarClutter = DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { input ->
      val format = input.readInt().also { require(it == FORMAT || it == SHORT_FORMAT) }
      val dry = input.readInt().also { require(it in 0..MEMORY) }
      val last = input.readLong()
      val kept = List(input.readInt().also { require(it in 0..100) }) { input.readLong() }
      // Any image older than the ones it remembers may have been learned already.
      val read = if (format == FORMAT || kept.isEmpty()) kept
        else generateSequence(kept.min() - RadarSlots.STEP) { it - RadarSlots.STEP }.takeWhile { kept.max() - it <= KEEP_READ }.toList() + kept
      val raw = ByteArray(SIZE * SIZE * 2).also(input::readFully)
      require(input.read() == -1)
      RadarClutter(dry, ShortArray(SIZE * SIZE) { ((raw[it * 2].toInt() shl 8) or (raw[it * 2 + 1].toInt() and 0xff)).toShort() }, read, last)
    }
  }
}

/** What two images say about a point. */
sealed interface RadarOutlook {
  /** [startAt] is counted from the time of the image, not from now. */
  data class Arrival(val startAt: Long) : RadarOutlook
  data object Dry : RadarOutlook
  /** There are echoes and their movement could not be measured, or too much of the way is hidden or out of the image. Never «dry». */
  data object Unknown : RadarOutlook
}

/**
 * How much what the radar says is worth (1.118.0), by the age of its image, the part of the sky it can see, how well the
 * movement could be followed and whether images are missing. It decides no notice.
 */
enum class RadarQuality(val text: String) {
  HIGH("alta"), MEDIUM("media"), LOW("baja"), NONE("sin dato");

  companion object {
    /** [known]: see [RadarReading.Look]. [correlation]: null for a clear sky, with nothing to follow. [frames]: images in a row, ten minutes apart. */
    fun of(view: RadarNote.View, ageMillis: Long, known: Double, correlation: Double?, frames: Int): RadarQuality = when {
      view == RadarNote.View.NONE -> NONE
      ageMillis <= 20 * MINUTE && known >= 0.85 && (correlation == null || correlation >= 0.6) && frames >= 3 -> HIGH
      ageMillis <= 30 * MINUTE && known >= 0.65 && (correlation == null || correlation >= 0.4) && frames >= 2 -> MEDIUM
      else -> LOW
    }
  }
}

object RadarReading {
  /** From here a pixel is an echo. */
  const val ECHO = 15
  private const val DRY_DBZ = 20
  private const val DRY_PIXELS = 2_621
  /** The owner's criterion (1.121.0): with a dry sky, the emptiest image of 20 radars had 1,803 pixels with some color. */
  private const val LEAST_COLORED = 500
  private const val BROKEN_DBZ = 55
  private const val BROKEN_ACTIVE = 500
  private const val BROKEN_SHARE = 0.25
  private const val WINDOW = 256
  private const val BLOCK = 4
  private const val FINE = 4
  private const val WEIGHT_FROM = 20
  private const val WEIGHT_TOP = 55
  private const val WEIGHT_PIXELS = 40
  private const val MAX_KM_H = 130.0
  private const val MIN_CORRELATION = 0.3
  private const val RAIN_DBZ = 28
  private const val RAIN_SHARE = 0.3
  private const val AROUND = 3
  /** How far the second reading widens it: 15 × 15 pixels, some 6.6 km to each side (1.121.0). */
  private const val WIDEST = 7
  private const val KNOWN_PIXELS = 10
  private const val STEP = 5
  /** How far after its own time an image is followed. */
  const val REACH = 50
  /**
   * Without this much of the window known, and of the way to the place, no rain seen is not «no rain» (1.118.0). The way is
   * where the rain would come from, or everything within [NEAR] pixels when there is no movement to follow.
   */
  const val KNOWN_WINDOW = 0.5
  const val KNOWN_WAY = 0.6
  private const val NEAR = 40
  const val START_MIN = 3 * MINUTE
  const val START_MAX = 35 * MINUTE
  const val FRAME_AGE = 35 * MINUTE

  /** Until when an image of [frameAt] can say something at [at] (1.126.0), at most: the older it is, the less of what is to come. Without its time (0), as far as it is looked at. */
  fun horizon(at: Long, frameAt: Long): Long = if (frameAt <= 0) at + START_MAX else minOf(frameAt + REACH * MINUTE, at + START_MAX)

  /** A radar gone wrong paints extreme values over most of its image. */
  fun broken(levels: ByteArray): Boolean {
    val active = levels.count { it != RadarLevels.NO_ECHO }
    return active >= BROKEN_ACTIVE && levels.count { it >= BROKEN_DBZ } > active * BROKEN_SHARE
  }

  /** An image that says nothing: empty, which is a failure and not a clear sky (1.121.0), or [broken]. [levels] is as it came, before [clean]. */
  fun useless(levels: ByteArray): Boolean = levels.count { it != RadarLevels.NO_ECHO } < LEAST_COLORED || broken(levels)

  /** Without widespread rain: the only images the fixed echoes are learned from. */
  fun dry(levels: ByteArray): Boolean = levels.count { it >= DRY_DBZ } < DRY_PIXELS

  /** Hides the fixed echoes and then drops the loose ones: an opening of 3 × 3. */
  fun clean(levels: ByteArray, mask: BooleanArray): ByteArray {
    val echoes = BooleanArray(levels.size) { !mask[it] && levels[it] >= ECHO }
    val core = BooleanArray(levels.size)
    for (y in 1 until SIZE - 1) for (x in 1 until SIZE - 1)
      if (echoes[y * SIZE + x]) core[y * SIZE + x] = (-1..1).all { dy -> (-1..1).all { dx -> echoes[(y + dy) * SIZE + x + dx] } }
    val kept = grown(core)
    return ByteArray(levels.size) { i ->
      when {
        mask[i] -> RadarLevels.UNKNOWN
        echoes[i] && !kept[i] -> RadarLevels.NO_ECHO
        else -> levels[i]
      }
    }
  }

  /** One pixel wider on each side. */
  fun grown(from: BooleanArray): BooleanArray {
    val out = BooleanArray(from.size)
    for (i in from.indices) if (from[i]) {
      val x = i % SIZE
      val y = i / SIZE
      for (ny in maxOf(0, y - 1)..minOf(SIZE - 1, y + 1)) for (nx in maxOf(0, x - 1)..minOf(SIZE - 1, x + 1)) out[ny * SIZE + nx] = true
    }
    return out
  }

  /** The part of what surrounds a pixel that can be seen. */
  fun known(levels: ByteArray, x: Int, y: Int): Double = Window(levels, x, y).let { minOf(it.known, it.knownNear) }

  /** Inside the image and the circle the radar reaches, and not hidden by a fixed echo. */
  private fun visible(levels: ByteArray, x: Int, y: Int) = x in 0 until SIZE && y in 0 until SIZE &&
    hypot(x - SIZE / 2.0, y - SIZE / 2.0) <= SIZE / 2.0 && levels[y * SIZE + x] != RadarLevels.UNKNOWN

  /** Pixels per minute, to the east and to the south. [correlation]: how well the images fit once moved. */
  data class Motion(val x: Double, val y: Double, val correlation: Double = 1.0)

  /** The weights of the window centered on a point; outside the image, nothing. */
  private class Window(levels: ByteArray, centerX: Int, centerY: Int) {
    /** The part of the window, and of what is near its center, that the radar can see. */
    val known: Double
    val knownNear: Double
    val weights = IntArray(WINDOW * WINDOW) { i ->
      val x = centerX - WINDOW / 2 + i % WINDOW
      val y = centerY - WINDOW / 2 + i / WINDOW
      if (x !in 0 until SIZE || y !in 0 until SIZE) 0
      else levels[y * SIZE + x].toInt().let { if (it >= WEIGHT_FROM) minOf(it, WEIGHT_TOP) - ECHO else 0 }
    }
    val pixels = weights.count { it > 0 }
    init {
      var seen = 0
      var near = 0
      for (y in centerY - WINDOW / 2 until centerY + WINDOW / 2) for (x in centerX - WINDOW / 2 until centerX + WINDOW / 2) if (visible(levels, x, y)) {
        seen++
        if (kotlin.math.abs(x - centerX) <= NEAR && kotlin.math.abs(y - centerY) <= NEAR) near++
      }
      known = seen / (WINDOW * WINDOW).toDouble()
      knownNear = near / ((2 * NEAR + 1) * (2 * NEAR + 1)).toDouble()
    }
    fun blocks(): IntArray = IntArray((WINDOW / BLOCK) * (WINDOW / BLOCK)).also { sums ->
      weights.forEachIndexed { i, weight -> sums[i / WINDOW / BLOCK * (WINDOW / BLOCK) + i % WINDOW / BLOCK] += weight }
    }
  }

  /** The shift of [before] that best covers [after], among [shifts], and its normalized correlation. */
  private fun best(before: IntArray, after: IntArray, width: Int, shifts: List<Pair<Int, Int>>): Pair<Pair<Int, Int>, Double>? {
    fun norm(values: IntArray) = sqrt(values.sumOf { it.toDouble() * it })
    val scale = norm(before) * norm(after)
    if (scale == 0.0) return null
    val filled = before.indices.filter { before[it] > 0 }.toIntArray()
    return shifts.map { shift ->
      var sum = 0L
      for (i in filled) {
        val x = i % width + shift.first
        val y = i / width + shift.second
        if (x in 0 until width && y in 0 until width) sum += before[i].toLong() * after[y * width + x]
      }
      shift to sum / scale
    }.maxByOrNull { it.second }
  }

  private fun shifts(centerX: Int, centerY: Int, reach: Int, longest: Double, unit: Int = 1): List<Pair<Int, Int>> =
    (centerY - reach..centerY + reach).flatMap { y -> (centerX - reach..centerX + reach).map { x -> x to y } }
      .filter { (x, y) -> hypot(x.toDouble(), y.toDouble()) * unit <= longest }
      // Of two shifts that fit the same, the shorter one.
      .sortedBy { (x, y) -> x * x + y * y }

  private fun motion(before: Window, after: Window, minutes: Double, kmPerPixel: Double): Motion? {
    val longest = MAX_KM_H * minutes / 60 / kmPerPixel
    val coarse = best(before.blocks(), after.blocks(), WINDOW / BLOCK, shifts(0, 0, (longest / BLOCK).toInt(), longest, BLOCK)) ?: return null
    val (x, y) = coarse.first
    val (shift, score) = best(before.weights, after.weights, WINDOW, shifts(x * BLOCK, y * BLOCK, FINE, longest)) ?: return null
    return if (score < MIN_CORRELATION) null else Motion(shift.first / minutes, shift.second / minutes, score)
  }

  /**
   * Whether there is rain in the 7 × 7 pixels around a place; null when too few of them are known. With a larger [widest] the
   * square grows one pixel to each side until enough are: a hidden one is never dry nor wet.
   */
  private fun rainAt(levels: ByteArray, x: Int, y: Int, widest: Int): Boolean? = (AROUND..widest).firstNotNullOfOrNull { rainWithin(levels, x, y, it) }
  private fun rainWithin(levels: ByteArray, x: Int, y: Int, around: Int): Boolean? {
    var known = 0
    var wet = 0
    for (ny in y - around..y + around) for (nx in x - around..x + around) {
      if (!visible(levels, nx, ny)) continue
      val level = levels[ny * SIZE + nx]
      known++
      if (level >= RAIN_DBZ) wet++
    }
    return if (known < KNOWN_PIXELS) null else wet > known * RAIN_SHARE
  }

  /**
   * [known]: the least of the part of the window and of the way that can be seen. [correlation]: null when there was nothing to follow.
   * [until]: see [RadarNote.until]. [neighbors]: the same with the square of [rainAt] widened, only when it had to be (1.121.0).
   */
  data class Look(val outlook: RadarOutlook, val known: Double = 0.0, val correlation: Double? = null, val motion: Motion? = null, val neighbors: Look? = null, val until: Long = 0L)

  /** [before] and [after] are already [clean]; their times are those of the images. */
  fun look(before: ByteArray, beforeAt: Long, after: ByteArray, afterAt: Long, site: RadarSite, point: WeatherPoint, now: Long): Look {
    val (x, y) = site.pixel(point)
    val latest = Window(after, x, y)
    val near = minOf(latest.known, latest.knownNear)
    if (latest.pixels < WEIGHT_PIXELS)
      return Look(if (latest.known >= KNOWN_WINDOW && latest.knownNear >= KNOWN_WAY) RadarOutlook.Dry else RadarOutlook.Unknown, near, until = horizon(now, afterAt))
    val previous = Window(before, x, y)
    if (previous.pixels < WEIGHT_PIXELS) return Look(RadarOutlook.Unknown, near)
    val motion = motion(previous, latest, (afterAt - beforeAt) / MINUTE.toDouble(), site.kmPerPixel(point.latitude)) ?: return Look(RadarOutlook.Unknown, near)
    fun read(widest: Int): Look {
      val outlook = arrival(after, afterAt, motion, x, y, now, widest).let { if (it == RadarOutlook.Dry && latest.known < KNOWN_WINDOW) RadarOutlook.Unknown else it }
      return Look(outlook, minOf(latest.known, way(after, afterAt, motion, x, y, now, widest)), motion.correlation, motion, until = seenUntil(after, afterAt, motion, x, y, now, widest))
    }
    val hidden = steps(afterAt, now).any { rainAhead(after, motion, x, y, it, AROUND) == null }
    return read(AROUND).copy(neighbors = if (hidden) read(WIDEST) else null)
  }

  fun outlook(before: ByteArray, beforeAt: Long, after: ByteArray, afterAt: Long, site: RadarSite, point: WeatherPoint, now: Long): RadarOutlook =
    look(before, beforeAt, after, afterAt, site, point, now).outlook

  /** The minutes after the image in which its rain would come in time to matter. */
  private fun steps(at: Long, now: Long) = (0..REACH step STEP).filter { at + it * MINUTE - now in START_MIN..START_MAX }
  private fun rainAhead(levels: ByteArray, motion: Motion, x: Int, y: Int, ahead: Int, widest: Int) =
    rainAt(levels, (x - motion.x * ahead).roundToInt(), (y - motion.y * ahead).roundToInt(), widest)
  /** [horizon], or the last moment whose rain can be seen when from there on all of its way is hidden or outside the image (1.126.0). */
  private fun seenUntil(levels: ByteArray, at: Long, motion: Motion, x: Int, y: Int, now: Long, widest: Int): Long {
    val steps = steps(at, now)
    val last = steps.lastOrNull { rainAhead(levels, motion, x, y, it, widest) != null } ?: return now
    return if (last == steps.last()) horizon(now, at) else at + last * MINUTE
  }
  /** The part of the way of the rain to the place that can be seen. */
  private fun way(levels: ByteArray, at: Long, motion: Motion, x: Int, y: Int, now: Long, widest: Int): Double =
    steps(at, now).let { steps -> if (steps.isEmpty()) 0.0 else steps.count { rainAhead(levels, motion, x, y, it, widest) != null } / steps.size.toDouble() }

  fun arrival(levels: ByteArray, at: Long, motion: Motion, x: Int, y: Int, now: Long, widest: Int = AROUND): RadarOutlook =
    steps(at, now).firstOrNull { rainAhead(levels, motion, x, y, it, widest) == true }?.let { RadarOutlook.Arrival(at + it * MINUTE) }
      ?: if (way(levels, at, motion, x, y, now, widest) >= KNOWN_WAY) RadarOutlook.Dry else RadarOutlook.Unknown

  /** The image to compare the one of [latest] with: 15 to 30 minutes older, the nearest one. */
  fun previous(slots: Collection<Long>, latest: Long): Long? = slots.filter { latest - it in 15 * MINUTE..30 * MINUTE }.maxOrNull()
}
