package com.example.phone.nowcast

import com.example.phone.weather.WeatherPoint
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/*
 * The table of [RadarSites.all] and the legend of [RadarLevels] come from SINARAME_RADARS and _SINARAME_LEGEND of
 * https://github.com/pabloantonelli/smn-ar-ha (custom_components/smn_ar/nowcast.py):
 *
 * MIT License
 *
 * Copyright (c) 2024 catastrophicode
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
 * documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
 * rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
 * persons to whom the Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
 * Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
 * WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
 * COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
 * OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

/** One radar of SINARAME and the limits of its image, in degrees. The image is [SIZE] × [SIZE], in Web Mercator. */
data class RadarSite(val id: String, val name: String, val south: Double, val west: Double, val north: Double, val east: Double) {
  val center = WeatherPoint((south + north) / 2, (west + east) / 2)

  /** The column and row of [point]; they may fall outside the image. */
  fun pixel(point: WeatherPoint): Pair<Int, Int> {
    val x = (point.longitude - west) / (east - west) * SIZE
    val y = (mercator(north) - mercator(point.latitude)) / (mercator(north) - mercator(south)) * SIZE
    return floor(x).toInt() to floor(y).toInt()
  }

  fun kmPerPixel(latitude: Double) = (east - west) / SIZE * KM_PER_DEGREE * cos(Math.toRadians(latitude))

  private fun mercator(latitude: Double) = ln(tan(PI / 4 + Math.toRadians(latitude) / 2))

  companion object {
    const val SIZE = 512
    private const val KM_PER_DEGREE = 111.32
  }
}

object RadarSites {
  /** Farther than this the beam passes too high. */
  const val REACH_KM = 180.0

  val all = listOf(
    RadarSite("RMA1", "Córdoba", -33.6118, -66.719, -29.2708, -61.6651),
    RadarSite("RMA2", "Ezeiza", -36.9713, -61.1411, -32.6303, -55.89),
    RadarSite("RMA3", "Las Lomitas", -26.9008, -62.925, -22.5598, -58.1778),
    RadarSite("RMA4", "Resistencia", -29.6223, -61.4806, -25.2813, -56.6215),
    RadarSite("RMA5", "Bernardo de Irigoyen", -28.4486, -56.0752, -24.1076, -51.2664),
    RadarSite("RMA6", "Mar del Plata", -40.0836, -60.2605, -35.7426, -54.7951),
    RadarSite("RMA7", "Neuquén", -41.0471, -70.9143, -36.7061, -65.3755),
    RadarSite("RMA8", "Mercedes", -31.3664, -60.5145, -27.0254, -55.5751),
    RadarSite("RMA9", "Río Grande", -55.9545, -71.3933, -51.6135, -64.0953),
    RadarSite("RMA10", "Bahía Blanca", -40.9048, -64.9272, -36.5638, -59.3996),
    RadarSite("RMA11", "Termas de Río Hondo", -29.6731, -67.3364, -25.3321, -62.4752),
    RadarSite("RMA12", "Las Grutas", -42.9427, -67.923, -38.6017, -62.2293),
    RadarSite("RMA13", "Ituzaingó", -29.7929, -59.275, -25.4519, -54.4084),
    RadarSite("RMA14", "Bolívar", -38.3597, -63.7415, -34.0187, -58.3989),
    RadarSite("RMA15", "Patquía", -32.2013, -69.3663, -27.8603, -64.3859),
    RadarSite("RMA16", "Villa Reynolds", -35.8888, -67.9675, -31.5478, -62.7835),
    RadarSite("RMA17", "Alejandro Roca", -35.5219, -66.2848, -31.1809, -61.1228),
    RadarSite("RMA18", "Santa Isabel", -38.394, -69.6088, -34.053, -64.2638),
    RadarSite("RMA20", "Las Lajitas", -26.9154, -66.6251, -22.5744, -61.8772),
  )

  /** The nearest radar within reach, or null. */
  fun nearest(point: WeatherPoint): RadarSite? = near(point).firstOrNull()

  /** The two nearest within reach (1.118.0): the second one only speaks when the first has nothing to say. */
  fun near(point: WeatherPoint): List<RadarSite> =
    all.map { it to it.center.distanceTo(point) }.filter { it.second <= REACH_KM }.sortedBy { it.second }.take(2).map { it.first }

  fun name(id: String) = all.firstOrNull { it.id == id }?.name ?: id
}

/** The images are published every ten minutes, named by their time in Argentina. Nobody lists them. */
object RadarSlots {
  const val STEP = 10 * NowcastRules.MINUTE
  /** An image appears some 11 minutes after its time: a younger one is not asked for. */
  const val YOUNGEST = 10 * NowcastRules.MINUTE
  const val OLDEST = 50 * NowcastRules.MINUTE
  /** 1.111.0: while the mask is being learned, how far back the images are asked for and how many in one check. */
  const val LEARN_OLDEST = 4 * 60 * NowcastRules.MINUTE
  const val LEARN_MOST = 12
  /** Older than this an image that is not there will not appear. */
  const val LATE = 60 * NowcastRules.MINUTE
  /** On a metered connection at the calm pace, once the mask is learned: until 1.118.0, on any. */
  const val CALM_EVERY = 6 * 60 * NowcastRules.MINUTE
  private const val HOST = "https://radares.hidricosargentina.gob.ar/cache"
  private val stamp = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.ofHours(-3))

  fun url(radar: String, slot: Long) = "$HOST/$radar/${stamp.format(Instant.ofEpochMilli(slot))}.png"

  /** The images not read yet, newest first: of the last 50 minutes, or of the last four hours while the mask is learned. [sparse]: one every [CALM_EVERY] is enough. */
  fun wanted(read: Collection<Long>, learned: Boolean, sparse: Boolean, now: Long): List<Long> {
    if (sparse && learned && read.any { now - it < CALM_EVERY }) return emptyList()
    val newest = Math.floorDiv(now - YOUNGEST, STEP) * STEP
    return generateSequence(newest) { it - STEP }.takeWhile { now - it <= if (learned) OLDEST else LEARN_OLDEST }.filter { it !in read }
      .take(if (learned) Int.MAX_VALUE else LEARN_MOST).toList()
  }
}
