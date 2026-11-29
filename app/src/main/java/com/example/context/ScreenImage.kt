package com.example.context

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A capture of the screen, already reduced (longer side at most [ScreenImageMath.MAX_SIDE_PX]) and compressed to
 * JPEG. Process memory only: never written to disk, backups, logs or metrics. [toString] never shows the bytes.
 *
 * [scale] is how many image pixels there are per screen pixel when the capture and the tree share coordinates (same
 * display, same origin, same aspect); null when they do not, and then a zone uses the cropped image only.
 */
class ScreenImage(
  val jpeg: ByteArray,
  val width: Int,
  val height: Int,
  val scale: Float?,
) {
  init { require(width > 0 && height > 0 && jpeg.isNotEmpty()) }
  override fun toString() = "ScreenImage(${width}x$height, bytes=${jpeg.size}, aligned=${scale != null})"
}

/** A rectangle the person marked, in pixels of the shown [ScreenImage]. */
data class ScreenZone(val left: Int, val top: Int, val right: Int, val bottom: Int) {
  val width: Int get() = right - left
  val height: Int get() = bottom - top
}

/** Pure arithmetic for reducing, cropping and lining up a capture with the tree. */
object ScreenImageMath {
  /** Longer side sent to the model. */
  const val MAX_SIDE_PX = 1_280
  /** JPEG quality; [QUALITY_FALLBACK] when the first pass exceeds [MAX_JPEG_BYTES]. */
  const val QUALITY = 80
  const val QUALITY_FALLBACK = 60
  /** Far below the provider's 20 MB request limit: an image larger than this after the fallback is not sent. */
  const val MAX_JPEG_BYTES = 1_500_000
  /** A zone narrower or shorter than this (image pixels) is a tap, not a rectangle. */
  const val MIN_ZONE_PX = 24
  /** Aspect ratios within this fraction are the same display. */
  private const val ASPECT_TOLERANCE = 0.01f
  /** The tree may stick out of the display by this many screen pixels (rounding, shadows) and still line up. */
  private const val EXTENT_TOLERANCE_PX = 4

  /** The reduced size: the longer side at most [max], the aspect kept, never enlarged, never 0. */
  fun reduced(width: Int, height: Int, max: Int = MAX_SIDE_PX): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val longer = maxOf(width, height)
    if (longer <= max) return width to height
    val factor = max.toDouble() / longer
    return (width * factor).roundToInt().coerceAtLeast(1) to (height * factor).roundToInt().coerceAtLeast(1)
  }

  /**
   * Image pixels per screen pixel, or null when the capture and the tree do not share coordinates: a capture of
   * another size or aspect than the display (another display, a rotated or letterboxed buffer) or a tree reaching
   * beyond the display. [captureWidth]/[captureHeight] are the capture before reduction, [display] the real display
   * size (system bars and cutouts included, the origin of the tree's absolute bounds), [extent] the tree's farthest
   * right and bottom edges and [reducedWidth] the width after reduction.
   */
  fun alignment(
    captureWidth: Int, captureHeight: Int,
    displayWidth: Int, displayHeight: Int,
    extent: Pair<Int, Int>,
    reducedWidth: Int,
  ): Float? {
    if (captureWidth <= 0 || captureHeight <= 0 || displayWidth <= 0 || displayHeight <= 0 || reducedWidth <= 0) return null
    val captureAspect = captureWidth.toFloat() / captureHeight
    val displayAspect = displayWidth.toFloat() / displayHeight
    if (abs(captureAspect - displayAspect) > displayAspect * ASPECT_TOLERANCE) return null
    if (extent.first > displayWidth + EXTENT_TOLERANCE_PX || extent.second > displayHeight + EXTENT_TOLERANCE_PX) return null
    return reducedWidth.toFloat() / displayWidth
  }

  /** The zone clamped to the image and ordered; null when it is smaller than [MIN_ZONE_PX] on either side. */
  fun normalize(zone: ScreenZone, imageWidth: Int, imageHeight: Int): ScreenZone? {
    val left = minOf(zone.left, zone.right).coerceIn(0, imageWidth)
    val right = maxOf(zone.left, zone.right).coerceIn(0, imageWidth)
    val top = minOf(zone.top, zone.bottom).coerceIn(0, imageHeight)
    val bottom = maxOf(zone.top, zone.bottom).coerceIn(0, imageHeight)
    if (right - left < MIN_ZONE_PX || bottom - top < MIN_ZONE_PX) return null
    return ScreenZone(left, top, right, bottom)
  }

  /** A rectangle drawn on the image shown at [shownWidth] px wide, in pixels of the image itself. */
  fun fromShown(left: Float, top: Float, right: Float, bottom: Float, shownWidth: Float, imageWidth: Int): ScreenZone {
    val factor = if (shownWidth > 0f) imageWidth / shownWidth else 1f
    return ScreenZone((left * factor).roundToInt(), (top * factor).roundToInt(), (right * factor).roundToInt(), (bottom * factor).roundToInt())
  }

  /** The zone in screen pixels (the tree's coordinates), given the image's [scale]. */
  fun toScreen(zone: ScreenZone, scale: Float): ScreenZone = ScreenZone(
    (zone.left / scale).roundToInt(), (zone.top / scale).roundToInt(),
    (zone.right / scale).roundToInt(), (zone.bottom / scale).roundToInt())
}

/** Restricting a screen to the zone the person marked. */
object ScreenZones {
  /** True when [line] overlaps [zone] (screen pixels). A line without size counts by its top-left point. */
  fun intersects(line: ScreenContextFlattener.Line, zone: ScreenZone): Boolean {
    if (line.width <= 0 || line.height <= 0) return line.left in zone.left until zone.right && line.top in zone.top until zone.bottom
    return line.left < zone.right && zone.left < line.right && line.top < zone.bottom && zone.top < line.bottom
  }

  fun linesIn(lines: List<ScreenContextFlattener.Line>, zone: ScreenZone): List<ScreenContextFlattener.Line> =
    lines.filter { intersects(it, zone) }

  /**
   * The screen restricted to [zone] (image pixels) with [cropped] as its image. With an aligned image the text and
   * the chips keep only the lines that intersect the zone; otherwise, or without bounds, there is no text at all
   * and only the cropped image goes.
   */
  fun apply(screen: ScreenContext, zone: ScreenZone, cropped: ScreenImage): ScreenContext {
    val scale = screen.image?.scale
    val lines = if (scale == null || scale <= 0f || screen.lines.none { it.width > 0 && it.height > 0 }) emptyList()
      else linesIn(screen.lines, ScreenImageMath.toScreen(zone, scale))
    val text = lines.joinToString("\n") { it.text }
    return screen.copy(text = text, entities = ScreenEntities.extract(text), truncated = false, lines = lines,
      image = cropped, zoned = true)
  }
}

/** «Mandar imagen»: never, when needed (default) or always. */
enum class ScreenImageMode { NEVER, WHEN_NEEDED, ALWAYS }

/** When the image travels and when a capture is thrown away. Pure. */
object ScreenImagePolicy {
  /** Less readable text than this and the image is what explains the screen. */
  const val FEW_CHARS = 40

  /** «Qué es esto», «qué ves», «describí», «foto», «imagen», «gráfico», «mapa» and their forms. */
  private val visual = Regex("\\b(?:que es esto|que (?:es|son) eso|que ves|que se ve|describi(?:me|lo|la)?|describir|describe|" +
    "fotos?|imagen(?:es)?|graficos?|mapas?|dibujos?|colores?|captura)\\b")

  fun namesSomethingVisual(instruction: String): Boolean = visual.containsMatchIn(ScreenDeixis.fold(instruction))

  /** Whether this request carries the image, when there is one. */
  fun shouldSend(mode: ScreenImageMode, instruction: String, screenText: String): Boolean = when (mode) {
    ScreenImageMode.NEVER -> false
    ScreenImageMode.ALWAYS -> true
    ScreenImageMode.WHEN_NEEDED -> namesSomethingVisual(instruction) || screenText.trim().length < FEW_CHARS
  }

  enum class Discard { EXCLUDED_APP, OWN_APP, PASSWORD_OR_BLOCKED }

  /** Null when the capture may be kept; otherwise why it is thrown away before anything else sees it. */
  fun discard(packageName: String?, ownPackage: String, excluded: Set<String>, windows: List<ScreenWindow>): Discard? = when {
    packageName.isNullOrBlank() || packageName == ownPackage -> Discard.OWN_APP
    packageName in excluded -> Discard.EXCLUDED_APP
    ScreenContextFlattener.sensitive(windows) -> Discard.PASSWORD_OR_BLOCKED
    else -> null
  }
}
