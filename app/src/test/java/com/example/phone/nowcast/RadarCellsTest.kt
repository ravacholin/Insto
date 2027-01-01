package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RadarCells.Outlook
import com.example.phone.nowcast.RadarCells.Trend
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarCellsTest {
  private val size = RadarSite.SIZE
  private val place = WeatherPoint(-38.343, -57.993)
  private val site = RadarSites.nearest(place)!!
  private val at = Instant.parse("2026-12-29T11:10:00Z").toEpochMilli()
  private val x = site.pixel(place).first
  private val y = site.pixel(place).second
  private class Blob(val x: Int, val y: Int, val radius: Int, val dbz: Int = 45)

  private fun image(vararg blobs: Blob) = ByteArray(size * size) { i ->
    blobs.firstOrNull { abs(i % size - it.x) <= it.radius && abs(i / size - it.y) <= it.radius }?.dbz?.toByte() ?: RadarLevels.NO_ECHO }
  /** Three images ten minutes apart, the last one twelve minutes old. */
  private fun look(images: (Int) -> ByteArray) =
    RadarCells.look(List(3) { RadarCells.Frame(at + (it - 2) * 10 * MINUTE, images(it)) }, site, place, at + 12 * MINUTE)
  private fun arrives(outlook: Outlook) = (outlook as Outlook.Arrival).let { (it.startAt - at) / MINUTE to it.trend }

  @Test fun `each core goes its own way`() {
    // One comes from the west at a pixel a minute; the other, larger, goes north and never gets here.
    val coming = look { image(Blob(x - 50 + it * 10, y, 4), Blob(x + 60, y - it * 12, 9)) }
    val (minutes, trend) = arrives(coming)
    assertTrue("$minutes", minutes in 23..26)
    assertEquals(Trend.STEADY, trend)
    assertEquals(Outlook.Dry, look { image(Blob(x - 50 + it * 10, y - 40, 4)) })
    assertEquals(Outlook.Dry, look { image() })
    assertEquals("light rain is no core", Outlook.Dry, look { image(Blob(x - 50 + it * 10, y, 4, dbz = 30)) })
  }

  @Test fun `it grows or it dies on the way`() {
    assertEquals(Trend.GROWS, arrives(look { image(Blob(x - 60 + it * 12, y, 4 + it * 2)) }).second)
    assertEquals("a weakening one does not last", Outlook.Dry, look { image(Blob(x - 56 + it * 10, y, 9 - it * 2 - it / 2)) })
  }

  @Test fun `what cannot be followed is unknown`() {
    assertEquals("two images", Outlook.Unknown, RadarCells.look(List(2) { RadarCells.Frame(at + (it - 1) * 10 * MINUTE, image()) }, site, place, at))
    assertEquals("a hole", Outlook.Unknown, RadarCells.look(listOf(0, 10, 40).map { RadarCells.Frame(at + it * MINUTE, image()) }, site, place, at + 45 * MINUTE))
    assertEquals("it has just appeared", Outlook.Unknown, look { if (it < 2) image() else image(Blob(x - 30, y, 4)) })
    assertEquals("two alike", Outlook.Unknown, look { image(Blob(x - 50 + it * 10, y, 3), Blob(x - 50 + it * 10, y + 8, 3)) })
    assertEquals("no straight line", Outlook.Unknown, look { image(Blob(x - 50 + it * 10, if (it == 1) y - 15 else y, 4)) })
    assertEquals("hidden", Outlook.Unknown, look { RadarReading.clean(image(), BooleanArray(size * size) { true }) })
  }
}
