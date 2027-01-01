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

/** The images and masks on disk, without the real site: the «PNG» is one byte and every image is a clear sky, with a faint echo, but the [empty] ones. */
class SinarameRadarTest {
  @get:Rule val folder = TemporaryFolder()
  private val southSea = WeatherPoint(-38.343, -57.993)
  private val downtown = WeatherPoint(-34.613, -58.383)
  private var now = Instant.parse("2026-12-29T11:12:00Z").toEpochMilli()
  private val asked = ArrayList<String>()
  private var code = 200
  private var on = true
  private var broken = false
  /** Images the site does not have. */
  private var missing: (String) -> Boolean = { false }

  private var empty: (String) -> Boolean = { false }
  private val faint = IntArray(RadarSite.SIZE * RadarSite.SIZE) { 0xff3d5989.toInt() }

  private var metered = false
  private var bytes = 0L

  private fun look(point: WeatherPoint, attentive: Boolean = false) = runBlocking {
    SinarameRadar(folder.root, { write -> if (on) write(); on }, downloaded = { _, size -> bytes += size }, metered = { metered }, decode = { png -> (if (png[0] == 'e'.code.toByte()) IntArray(faint.size) else faint).takeUnless { broken } }, transport = Interceptor { chain ->
      synchronized(asked) { asked += chain.request().url.toString().substringAfter("cache/") }
      if (code == 0) throw IOException("sin red")
      val status = if (missing(chain.request().url.toString().substringAfter("cache/"))) 404 else code
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x").body((if (empty(chain.request().url.toString())) "e" else "x").toResponseBody("image/png".toMediaType())).build()
    }).look(point, attentive, now)
  }
  private fun masks() = File(folder.root, SinarameRadar.MASKS_DIR).list().orEmpty().sorted()
  private fun learn(point: WeatherPoint, times: Int) = List(times) { look(point).also { now += 20 * MINUTE } }.last()

  @Test fun `it learns in two hours without reading an image twice and then says what it sees`() {
    val start = now
    val first = look(southSea)
    assertEquals(12, asked.size)
    assertEquals("the newest first", "RMA6/20261229080000.png", asked.max())
    assertEquals("RMA6/20261229061000.png", asked.min())
    assertEquals(RadarGap.LEARNING, first.gap)
    assertEquals(12, first.learned)
    now += 20 * MINUTE
    var learned = 0
    // 23 images at once and then the two of each 20 minutes: the last check is at 2 h 40 min.
    while (learned < 36) { learned = look(southSea).learned; now += 20 * MINUTE }
    assertTrue("${(now - start) / MINUTE}", now - start <= 180 * MINUTE)
    assertTrue("${asked.size}", asked.size in 36..37)
    assertEquals("no image twice", asked.size, asked.toSet().size)
    asked.clear()
    now += 60 * MINUTE
    val seen = look(southSea)
    assertEquals("calm and learned: what is missing of the last 50 minutes", RadarNote.View.DRY, seen.view)
    assertEquals(4, asked.size)
    look(southSea, attentive = true)
    assertEquals("no image is asked for twice", 4, asked.size)
    now += 20 * MINUTE
    assertEquals(RadarQuality.HIGH, look(southSea).quality)
    assertEquals("and then two in each check", 6, asked.size)
  }

  @Test fun `an image that is not there is asked again only while it may appear`() {
    missing = { it.endsWith("073000.png") || it.endsWith("063000.png") }
    assertEquals(10, look(southSea).learned)
    asked.clear()
    look(southSea)
    assertTrue("42 minutes old", "RMA6/20261229073000.png" in asked)
    assertFalse("102 minutes old", "RMA6/20261229063000.png" in asked)
    asked.clear()
    now += 20 * MINUTE
    look(southSea)
    assertTrue("62 minutes old, for the last time", "RMA6/20261229073000.png" in asked)
    asked.clear()
    look(southSea)
    assertFalse("RMA6/20261229073000.png" in asked)
  }

  @Test fun `an empty image teaches nothing, is not kept and is not asked for again`() {
    empty = { it.endsWith("073000.png") }
    val emptyAt = Instant.parse("2026-12-29T10:30:00Z").toEpochMilli()
    val first = look(southSea)
    assertEquals(12 to 11, asked.size to first.learned)
    val frames = File(folder.root, SinarameRadar.FRAMES_DIR)
    assertFalse("RMA6-$emptyAt.png" in frames.list()!!)
    assertTrue("RMA6-${emptyAt + 10 * MINUTE}.png" in frames.list()!!)
    asked.clear()
    look(southSea)
    assertFalse("RMA6/20261229073000.png" in asked)
  }

  @Test fun `with the newest image empty the one before it speaks, while it is not too old`() {
    learn(southSea, 36)
    val good = look(southSea)
    assertEquals(RadarNote.View.DRY, good.view)
    empty = { true }
    now += 20 * MINUTE
    val before = look(southSea)
    assertEquals(RadarNote.View.DRY to good.frameAt, before.view to before.frameAt)
    // One that 1.120.0 kept is passed over too.
    val kept = File(folder.root, "${SinarameRadar.FRAMES_DIR}/RMA6-${good.frameAt + 10 * MINUTE}.png").apply { writeText("e") }
    val over = look(southSea)
    assertEquals(RadarNote.View.DRY to good.frameAt, over.view to over.frameAt)
    assertTrue(kept.isFile)
    now += 20 * MINUTE
    val none = look(southSea)
    assertEquals(Triple(RadarNote.View.NONE, RadarGap.OLD, RadarQuality.NONE), Triple(none.view, none.gap, none.quality))
  }

  @Test fun `a mask of 1_109_0 does not learn again what it had forgotten`() {
    look(southSea)
    val file = File(folder.root, "${SinarameRadar.MASKS_DIR}/RMA6.mask")
    val bytes = java.util.zip.GZIPInputStream(file.inputStream()).use { it.readBytes() }
    bytes[3] = 1
    java.util.zip.GZIPOutputStream(file.outputStream()).use { it.write(bytes) }
    asked.clear()
    now += 20 * MINUTE
    assertEquals(14, look(southSea).learned)
    assertEquals(listOf("RMA6/20261229081000.png", "RMA6/20261229082000.png"), asked.sorted())
  }

  @Test fun `another radar shares nothing and the first keeps its mask`() {
    learn(southSea, 36)
    val other = look(downtown, attentive = true)
    assertEquals("RMA2", other.radar)
    assertEquals("its own images only", RadarGap.LEARNING, other.gap)
    assertEquals(12, other.learned)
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

  @Test fun `the second radar speaks when the first one cannot, and never a third`() {
    // Between Córdoba and Alejandro Roca.
    val between = WeatherPoint(-32.3, -64.0)
    val (first, second) = RadarSites.near(between).map { it.id }
    assertEquals(2, RadarSites.near(between).size)
    // The first one's images never come, so it never learns.
    missing = { it.startsWith("$first/") }
    var note = look(between)
    repeat(4) { now += 120 * MINUTE; note = look(between, attentive = true) }
    assertEquals(second to RadarNote.View.DRY, note.radar to note.view)
    assertEquals(RadarQuality.HIGH, note.quality)
    assertEquals(setOf(first, second), asked.map { it.substringBefore('/') }.toSet())
    // It learns at last, and then it is the only one asked.
    missing = { false }
    repeat(5) { now += 120 * MINUTE; note = look(between, attentive = true) }
    assertEquals(first to RadarNote.View.DRY, note.radar to note.view)
    asked.clear()
    now += 20 * MINUTE
    look(between, attentive = true)
    assertEquals(setOf(first), asked.map { it.substringBefore('/') }.toSet())
    // At the calm pace, on a metered connection, neither is asked.
    asked.clear()
    now += 60 * MINUTE
    metered = true
    assertEquals(RadarGap.OLD, look(between).gap)
    assertEquals(emptyList<String>(), asked)
  }

  @Test fun `a metered connection keeps one image every six hours, unless rain is near`() {
    learn(southSea, 36)
    asked.clear()
    bytes = 0
    metered = true
    now += 60 * MINUTE
    val note = look(southSea)
    assertEquals(Triple(0, RadarGap.OLD, null), Triple(asked.size, note.gap, note.available()))
    assertTrue(note.sparse)
    now += RadarSlots.CALM_EVERY
    look(southSea)
    assertEquals(1, asked.size)
    assertFalse(look(southSea, attentive = true).sparse)
    assertEquals("one byte each", asked.size.toLong(), bytes)
    assertTrue(asked.size in 4..5)
  }

  @Test fun `a calm day takes 96 images at most`() {
    learn(southSea, 36)
    now = Instant.parse("2026-12-30T10:00:00Z").toEpochMilli()
    asked.clear()
    repeat(16 * 3) { look(southSea); now += 20 * MINUTE }
    // The first check of the day also brings the 50 minutes before it.
    assertTrue("${asked.size}", asked.size in 94..99)
  }

  @Test fun `a damaged mask is learned again`() {
    learn(southSea, 2)
    File(folder.root, "${SinarameRadar.MASKS_DIR}/RMA6.mask").writeText("roto")
    assertEquals(12, look(southSea).learned)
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
