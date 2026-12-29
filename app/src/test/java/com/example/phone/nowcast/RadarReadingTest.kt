package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarReadingTest {
  private val size = RadarSite.SIZE
  private val southSea = WeatherPoint(-38.343, -57.993)
  private val downtown = WeatherPoint(-34.613, -58.383)
  private val at = Instant.parse("2026-12-29T11:10:00Z").toEpochMilli()
  private val none = BooleanArray(size * size)
  private val rma6 = RadarSites.nearest(southSea)!!

  private fun image(vararg blobs: Blob) = ByteArray(size * size) { i ->
    blobs.firstOrNull { abs(i % size - it.x) <= it.radius && abs(i / size - it.y) <= it.radius }?.dbz?.toByte() ?: RadarLevels.NO_ECHO
  }
  private class Blob(val x: Int, val y: Int, val radius: Int, val dbz: Int)

  /** A square of rain that in twenty minutes moved [shift] pixels to the east, seen [age] minutes after its image. */
  private fun moving(shift: Int, distance: Int, age: Int = 12, mask: BooleanArray = none): RadarOutlook {
    val (x, y) = rma6.pixel(southSea)
    fun seen(centerX: Int) = RadarReading.clean(image(Blob(centerX, y, 8, 40)), mask)
    return RadarReading.outlook(seen(x - distance - shift), at - 20 * MINUTE, seen(x - distance), at, rma6, southSea, at + age * MINUTE)
  }

  @Test fun `each place has its radar and its pixel`() {
    assertEquals("RMA6", rma6.id)
    val center = RadarSites.nearest(downtown)!!
    assertEquals("RMA2", center.id)
    for ((expected, pixel) in listOf((212 to 303) to rma6.pixel(southSea), (268 to 230) to center.pixel(downtown)))
      assertTrue("$pixel", abs(expected.first - pixel.first) <= 1 && abs(expected.second - pixel.second) <= 1)
    assertNull("in the sea", RadarSites.nearest(WeatherPoint(-45.0, -50.0)))
    assertEquals(0.94, center.kmPerPixel(downtown.latitude), 0.01)
  }

  @Test fun `an image is named by its time in Argentina`() {
    assertEquals("https://radares.hidricosargentina.gob.ar/cache/RMA2/20261229081000.png", RadarSlots.url("RMA2", at))
    val now = at + 13 * MINUTE
    fun wanted(read: List<Long>, learned: Boolean, attentive: Boolean) = RadarSlots.wanted(read, learned, attentive, now).map { (at - it) / MINUTE }
    assertEquals(listOf(0L, 10L, 20L, 30L), wanted(emptyList(), learned = true, attentive = true))
    assertEquals("only what is missing", listOf(10L, 30L), wanted(listOf(at, at - 20 * MINUTE), learned = true, attentive = true))
    assertEquals("calm and learned: every six hours", emptyList<Long>(), wanted(listOf(at - 340 * MINUTE), learned = true, attentive = false))
    assertEquals(0L, wanted(listOf(at - 350 * MINUTE), learned = true, attentive = false).first())
    // Learning: twelve of the last four hours at any pace, and none already read.
    assertEquals(List(12) { it * 10L }, wanted(emptyList(), learned = false, attentive = false))
    assertEquals(List(11) { 120L + it * 10 }, wanted(List(12) { at - it * 10 * MINUTE }, learned = false, attentive = true))
  }

  @Test fun `colors are levels and what is between two is mixed`() {
    val levels = RadarLevels()
    fun dbz(rgb: Int) = levels.dbz(0xff000000.toInt() or rgb).toInt()
    RadarLevels.LEGEND.forEachIndexed { i, color -> assertEquals(-15 + 5 * i, dbz(color)) }
    assertEquals("between 25 and 30", 27, dbz(0x31921f))
    assertEquals(RadarLevels.NO_ECHO, levels.dbz(0x00c50017))
    assertEquals(45, levels.read(IntArray(size * size) { if (it == 7) 0xffc50017.toInt() else 0 })[7].toInt())
  }

  @Test fun `a radar gone wrong is not read`() {
    val rain = Blob(100, 100, 20, 30)
    assertFalse(RadarReading.broken(image(rain, Blob(300, 300, 9, 60))))
    assertTrue(RadarReading.broken(image(rain, Blob(300, 300, 13, 60))))
    assertFalse("too few pixels to tell", RadarReading.broken(image(Blob(300, 300, 10, 60))))
  }

  @Test fun `the fixed echoes are learned from dry images only`() {
    val city = Blob(268, 230, 3, 50)
    val clutter = RadarClutter()
    val wide = image(Blob(400, 100, 30, 25), city)
    assertFalse(RadarReading.dry(wide))
    repeat(40) { clutter.note(it * RadarSlots.STEP, wide) }
    assertEquals("nothing from the rain", 0, clutter.dry)
    // The city in every image, and a shower in fewer than half.
    repeat(36) {
      assertNull(clutter.mask())
      clutter.note((100 + it) * RadarSlots.STEP, if (it < 17) image(city, Blob(50, 50, 3, 40)) else image(city))
    }
    val mask = clutter.mask()!!
    assertEquals("one pixel wider", 9 * 9, mask.count { it })
    assertTrue(mask[226 * size + 264])
    assertFalse("read twice", clutter.note(135 * RadarSlots.STEP, image(city)))
    // Another building, in the later half: the old images lose weight.
    repeat(60) { clutter.note((200 + it) * RadarSlots.STEP, image(Blob(50, 50, 3, 40))) }
    assertTrue(clutter.mask()!![50 * size + 50])

    val back = RadarClutter.decode(clutter.encode())
    assertArrayEquals(clutter.mask(), back.mask())
    assertEquals(clutter.read, back.read)
    val damaged = clutter.encode().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
    assertTrue(runCatching { RadarClutter.decode(damaged) }.isFailure)
  }

  @Test fun `a hidden pixel is unknown and a loose one is nothing`() {
    val mask = BooleanArray(size * size) { it % size == 101 }
    val clean = RadarReading.clean(image(Blob(100, 100, 4, 40), Blob(300, 300, 0, 40)), mask)
    assertEquals(RadarLevels.UNKNOWN, clean[100 * size + 101])
    assertEquals(40, clean[100 * size + 98].toInt())
    assertEquals(RadarLevels.NO_ECHO, clean[300 * size + 300])
  }

  @Test fun `rain with a known speed arrives when it should`() {
    // One pixel a minute and its edge 28 pixels away: 30 minutes after the image, whenever it is read.
    assertEquals(RadarOutlook.Arrival(at + 30 * MINUTE), moving(20, 36))
    assertEquals(RadarOutlook.Arrival(at + 30 * MINUTE), moving(20, 36, age = 25))
    assertEquals("going away", RadarOutlook.Dry, moving(-20, 36))
    assertEquals("standing still", RadarOutlook.Dry, moving(0, 36))
    assertEquals("too far ahead", RadarOutlook.Dry, moving(20, 60))
  }

  @Test fun `no data is not no rain`() {
    val (x, y) = rma6.pixel(southSea)
    fun outlook(before: ByteArray, after: ByteArray) = RadarReading.outlook(before, at - 20 * MINUTE, after, at, rma6, southSea, at + 12 * MINUTE)
    val rain = image(Blob(x - 40, y, 8, 40))
    assertEquals("a clear sky", RadarOutlook.Dry, outlook(rain, image()))
    assertEquals("echoes that cannot be followed", RadarOutlook.Unknown, outlook(image(), rain))
    assertEquals("faster than any storm", RadarOutlook.Unknown, outlook(image(Blob(x + 80, y, 8, 40)), rain))
    // Everything on the way is hidden by fixed echoes.
    val hidden = BooleanArray(size * size) { abs(it / size - y) <= 5 && it % size in x - 60..x + 30 }
    val beside = RadarReading.clean(image(Blob(x - 40, y - 40, 8, 40)), hidden)
    assertEquals(RadarOutlook.Unknown, RadarReading.arrival(beside, at, RadarReading.Motion(1.0, 0.0), x, y, at + 12 * MINUTE))
    assertEquals(at - 20 * MINUTE, RadarReading.previous(listOf(at, at - 10 * MINUTE, at - 20 * MINUTE, at - 30 * MINUTE), at))
    assertNull(RadarReading.previous(listOf(at, at - 10 * MINUTE, at - 40 * MINUTE), at))
  }
}
