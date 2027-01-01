package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the card shows of the radar (1.120.0), from what is already on disk. JVM only: the «PNG» is one byte. */
class RadarPictureTest {
  @get:Rule val folder = TemporaryFolder()
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val taken = LocalDateTime.of(2026, 12, 29, 14, 20).atZone(zone).toInstant().toEpochMilli()
  private val now = taken + 18 * MINUTE
  private val here = WeatherPoint(-34.604, -58.382)
  private val site = RadarSites.nearest(here)!!
  private val size = RadarSite.SIZE
  private val spot = site.pixel(here)
  private val note = RadarNote(now, site.id, RadarNote.View.ARRIVAL, now + 20 * MINUTE, taken, 36, quality = RadarQuality.MEDIUM, east = 0.6, south = -0.8)

  /** A block of echoes around a pixel, from here. */
  private fun block(dx: Int, dy: Int, dbz: Int, into: ByteArray = ByteArray(size * size) { RadarLevels.NO_ECHO }) = into.also {
    for (y in -4..4) for (x in -4..4) it[(spot.second + dy + y) * size + spot.first + dx + x] = dbz.toByte() }

  private fun save(dry: Int, echo: ByteArray? = null, at: Long? = taken) {
    val clutter = RadarClutter()
    repeat(dry) { clutter.note(taken - (dry - it) * 10 * MINUTE, echo ?: ByteArray(size * size) { RadarLevels.NO_ECHO }) }
    File(folder.root, SinarameRadar.MASKS_DIR).apply { mkdirs() }.resolve("${site.id}.mask").writeBytes(clutter.encode())
    val frames = File(folder.root, SinarameRadar.FRAMES_DIR).apply { deleteRecursively(); mkdirs() }
    if (at != null) frames.resolve("${site.id}-$at.png").writeBytes(byteArrayOf(1))
  }
  /** A dry sky: a faint echo all over, as every real image has. */
  private val faint = IntArray(size * size) { 0xff3d5989.toInt() }
  private fun look(said: RadarNote? = note, point: WeatherPoint = here, at: Long = now, image: IntArray = faint) = runBlocking {
    SinarameRadar(folder.root, { error("it writes nothing") }, decode = { image }, transport = Interceptor { error("it asks nothing") }).picture(point, said, at) }
  private fun why(look: RadarPicture.Look) = (look as RadarPicture.Look.Nothing).why

  @Test fun `a radar that learns, an old image and a place out of reach say why`() {
    save(dry = 20)
    assertEquals(RadarPicture.learning("RMA2"), why(look()))
    save(dry = 36)
    assertEquals(taken, (look() as RadarPicture.Look.Seen).picture.frameAt)
    assertNotNull(look(at = taken + 35 * MINUTE) as? RadarPicture.Look.Seen)
    assertEquals("Sin una imagen del radar de Ezeiza de los últimos 35 minutos.", why(look(at = taken + 36 * MINUTE)))
    save(dry = 36, at = null)
    assertEquals(RadarPicture.old("RMA2"), why(look()))
    assertEquals(RadarPicture.OUT_OF_REACH, why(look(point = WeatherPoint(41.9, 12.5))))
  }

  @Test fun `an empty image kept by 1_120_0 cannot be read, and is no clear map`() {
    save(dry = 36)
    assertEquals(RadarPicture.FAILED, why(look(image = IntArray(size * size))))
    assertEquals(RadarPicture.FAILED, why(look(image = faint.copyOf().also { it.fill(0, 499) })))
    assertNotNull(look(image = faint.copyOf().also { it.fill(0, 500) }) as? RadarPicture.Look.Seen)
  }

  @Test fun `a fixed echo over the place is hidden, never dry nor rain`() {
    save(dry = 36, echo = block(0, 0, 40))
    val picture = (look() as RadarPicture.Look.Seen).picture
    assertTrue(picture.placeHidden)
    assertEquals("Rayado: ahí el radar no puede ver. Tu lugar está en esa zona.", picture.legend())
    assertEquals("Radar de Ezeiza, imagen de las 14:20, hace 18 minutos. Ve lluvia llegando. Tu lugar está en una zona que el radar no puede ver.", picture.spoken(zone))
    val ink = picture.pixels(0xff102030.toInt(), 1)
    assertTrue("only the ink, more or less solid", ink.all { it and 0xffffff == 0x102030 })
    assertEquals("dry is clear", 0, ink[0] ushr 24)
  }

  @Test fun `it is a square of 120 km with the place in the middle`() {
    val clean = block(20, -10, 45)
    val picture = RadarPicture.of(site, here, taken, clean, note, now)
    assertEquals(120.0, picture.side * picture.kmPerPixel, 1.5)
    val middle = picture.side / 2
    assertEquals(3, picture.tones[(middle - 10) * picture.side + middle + 20].toInt())
    assertFalse(picture.anyHidden)
    assertNull(picture.legend())
    assertEquals(listOf(0, 1, 2, 3, 4), listOf(14, 15, 30, 40, 60).map { RadarPicture.of(site, here, taken, block(0, 0, it), null, now).let { one -> one.tones[one.tones.size / 2].toInt() } })
    // Near the edge of the image, what is beyond it is not seen.
    val edge = RadarPicture.of(site, WeatherPoint(-34.604, site.east - 0.1), taken, clean, null, now)
    assertEquals(RadarPicture.HIDDEN, edge.tones[middle * edge.side + edge.side - 1])
  }

  @Test fun `an arrow only for a movement of this image that can be trusted`() {
    fun of(said: RadarNote?) = RadarPicture.of(site, here, taken, block(0, 0, 30), said, now)
    assertEquals(0.6f to -0.8f, of(note).heading)
    assertEquals("Radar de Ezeiza · imagen de las 14:20, hace 18 min · calidad media", of(note).caption(zone))
    for (other in listOf(null, note.copy(frameAt = taken - 10 * MINUTE), note.copy(radar = "RMA6"), note.copy(quality = RadarQuality.LOW)))
      of(other).let { assertEquals("$other", null to null, it.heading to it.arriving) }
    assertEquals("Radar de Ezeiza · imagen de las 14:20, hace 18 min", of(null).caption(zone))
    assertNull("it could not be followed", of(note.copy(east = null, south = null)).heading)
    assertNull("it is still", of(note.copy(east = 0.01, south = 0.0)).heading)
    assertEquals(false, of(note.copy(view = RadarNote.View.DRY)).arriving)
  }
}
