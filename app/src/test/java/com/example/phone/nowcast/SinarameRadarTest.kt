package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The images and masks on disk, without the real site: the «PNG» is one byte and every image is a clear sky. */
class SinarameRadarTest {
  @get:Rule val folder = TemporaryFolder()
  private val southSea = WeatherPoint(-38.343, -57.993)
  private val downtown = WeatherPoint(-34.613, -58.383)
  private var now = Instant.parse("2026-12-29T11:12:00Z").toEpochMilli()
  private val asked = ArrayList<String>()
  private var code = 200
  private var on = true
  private var broken = false

  private fun look(point: WeatherPoint, attentive: Boolean = false) = runBlocking {
    SinarameRadar(folder.root, { write -> if (on) write(); on }, decode = { IntArray(RadarSite.SIZE * RadarSite.SIZE).takeUnless { broken } }, transport = Interceptor { chain ->
      synchronized(asked) { asked += chain.request().url.toString().substringAfter("cache/") }
      if (code == 0) throw IOException("sin red")
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body("x".toResponseBody("image/png".toMediaType())).build()
    }).look(point, attentive, now)
  }
  private fun masks() = File(folder.root, SinarameRadar.MASKS_DIR).list().orEmpty().sorted()
  private fun learn(point: WeatherPoint, times: Int) = List(times) { look(point).also { now += 20 * MINUTE } }.last()

  @Test fun `it learns one image per check and then says what it sees`() {
    val first = look(southSea)
    assertEquals(listOf("RMA6/20261229080000.png"), asked)
    assertEquals(RadarGap.LEARNING, first.gap)
    assertEquals(1, first.learned)
    now += 20 * MINUTE
    assertEquals(36, learn(southSea, 35).learned)
    asked.clear()
    now += 60 * MINUTE
    assertEquals("calm and learned: nothing to ask, nothing to say", RadarGap.OLD, look(southSea).gap)
    assertEquals(emptyList<String>(), asked)
    val seen = look(southSea, attentive = true)
    assertEquals(RadarNote.View.DRY, seen.view)
    val requests = asked.size
    assertTrue(requests in 2..5)
    look(southSea, attentive = true)
    assertEquals("no image is asked for twice", requests, asked.size)
  }

  @Test fun `another radar shares nothing and the first keeps its mask`() {
    learn(southSea, 36)
    val other = look(downtown, attentive = true)
    assertEquals("RMA2", other.radar)
    assertEquals("its own images only", RadarGap.LEARNING, other.gap)
    assertTrue(other.learned < 10)
    now += MINUTE
    assertEquals(36, look(southSea).learned)
    now += MINUTE
    look(WeatherPoint(-31.4, -64.18))
    now += MINUTE
    assertEquals(3, masks().size)
    look(WeatherPoint(-38.95, -68.06))
    assertEquals("the one used longest ago leaves", listOf("RMA1.mask", "RMA6.mask", "RMA7.mask"), masks())
    asked.clear()
    assertEquals(RadarGap.OUT_OF_REACH, look(WeatherPoint(-45.0, -50.0)).gap)
    assertEquals(emptyList<String>(), asked)
  }

  @Test fun `a damaged mask is learned again`() {
    learn(southSea, 2)
    File(folder.root, "${SinarameRadar.MASKS_DIR}/RMA6.mask").writeText("roto")
    assertEquals(1, look(southSea).learned)
  }

  @Test fun `no failure is a dry sky`() {
    learn(southSea, 36)
    File(folder.root, SinarameRadar.FRAMES_DIR).deleteRecursively()
    now += 60 * MINUTE
    for ((answer, error) in listOf(0 to RadarError.NETWORK, 500 to RadarError.SERVER, 302 to RadarError.SERVER, 404 to null)) {
      code = answer
      val note = look(southSea, attentive = true)
      assertEquals("$answer", RadarNote.View.NONE, note.view)
      assertEquals("$answer", error, note.error)
    }
    code = 200
    broken = true
    assertEquals(RadarError.UNREADABLE, look(southSea, attentive = true).error)
  }

  @Test fun `turned off in the middle it writes nothing`() {
    on = false
    assertEquals(RadarNote.View.NONE, look(southSea).view)
    assertEquals(emptyList<String>(), masks())
    on = true
    learn(southSea, 1)
    SinarameRadar.forgetFrames(folder.root)
    assertFalse(File(folder.root, SinarameRadar.FRAMES_DIR).exists())
    assertEquals("the mask stays", listOf("RMA6.mask"), masks())
  }
}
