package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Headers.Companion.toHeaders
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

  private var spent = false
  private val reports = ArrayList<RadarReport>()
  private val health = HashMap<String, RadarHealth>()
  private var patience = SinarameRadar.Patience.ALARM
  /** What happens to a request before it is answered: by default, nothing. */
  private var before: (String) -> Unit = {}
  private var headers = emptyMap<String, String>()
  private var body: ByteArray? = null

  private fun look(point: WeatherPoint, attentive: Boolean = false) = runBlocking { radar().look(point, attentive, now) }
  private fun radar() =
    SinarameRadar(folder.root, { write -> if (on) write(); on }, report = { synchronized(reports) { reports += it } }, known = { health[it] ?: RadarHealth(it) }, spent = { spent }, patience = patience,
      decode = { png -> (if (png[0] == 'e'.code.toByte()) IntArray(faint.size) else faint).takeUnless { broken } }, transport = Interceptor { chain ->
      synchronized(asked) { asked += chain.request().url.toString().substringAfter("cache/") }
      before(chain.request().url.toString().substringAfter("cache/"))
      if (code == 0) throw IOException("sin red")
      if (code == -1) throw SocketTimeoutException("tarde")
      val status = if (missing(chain.request().url.toString().substringAfter("cache/"))) 404 else code
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x").headers(headers.toHeaders())
        .body((body ?: (if (empty(chain.request().url.toString())) "e" else "x").toByteArray()).toResponseBody("image/png".toMediaType())).build()
    })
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
    // And when it fails, the other one speaks.
    missing = { it.startsWith("$first/") }
    now += 60 * MINUTE
    assertEquals(second to RadarNote.View.DRY, look(between).let { it.radar to it.view })
  }

  @Test fun `mobile data takes the same images, and fewer only after its day is spent and with no rain near`() {
    learn(southSea, 36)
    fun asks(attentive: Boolean): Int { now += 60 * MINUTE; asked.clear(); look(southSea, attentive); return asked.size }
    assertEquals(4, asks(attentive = false))
    spent = true
    assertEquals(2, asks(attentive = false))
    assertEquals(mapOf(RadarSkip.BUDGET to 2), reports.last().skipped)
    assertEquals("with rain near it asks for all there is", 4, asks(attentive = true))
    patience = SinarameRadar.Patience.QUESTION
    assertEquals("and so does a question", 4, asks(attentive = false))
  }

  @Test fun `what is not published yet is no failure, and each failure says which it is`() {
    learn(southSea, 36)
    File(folder.root, SinarameRadar.FRAMES_DIR).deleteRecursively()
    now += 60 * MINUTE
    fun seen(answer: Int) = run { code = answer; asked.clear(); look(southSea, attentive = true).let { listOf(it.gap, it.error, it.code) } to asked.size }
    assertEquals("nothing is insisted on", listOf(RadarGap.UNPUBLISHED, null, null) to 4, seen(404))
    assertEquals("two more tries between all of them", listOf(RadarGap.OLD, RadarError.SERVER, 503) to 6, seen(503))
    assertEquals(listOf(RadarGap.OLD, RadarError.TIMEOUT, null) to 6, seen(-1))
    assertEquals(listOf(RadarGap.OLD, RadarError.NETWORK, null) to 6, seen(0))
    headers = mapOf("Retry-After" to "120")
    assertEquals("the site asks to wait", listOf(RadarGap.OLD, RadarError.SERVER, 429) to 4, seen(429))
    assertEquals(120_000L, reports.last().failed.first().waitMillis)
    health["RMA6"] = RadarHealth("RMA6", quietUntil = now + MINUTE)
    headers = emptyMap()
    assertEquals(listOf(RadarGap.OLD, null, null) to 0, seen(200))
    assertEquals(mapOf(RadarSkip.SERVER to 4), reports.last().skipped)
    now += MINUTE
    assertEquals(4, seen(200).second)
  }

  @Test fun `a passing failure is tried again once and a slow image holds no other`() {
    learn(southSea, 36)
    now += 60 * MINUTE
    val newest = "RMA6/${RadarSlots.url("RMA6", Math.floorDiv(now - RadarSlots.LAG, RadarSlots.STEP) * RadarSlots.STEP).substringAfterLast('/')}"
    asked.clear()
    before = { if (it == newest && asked.count { one -> one == it } == 1) throw IOException("se cortó") }
    val note = look(southSea)
    assertEquals(Triple(RadarNote.View.DRY, null, RadarQuality.HIGH), Triple(note.view, note.error, note.quality))
    assertEquals(5 to 1, asked.size to reports.last().retries)
    // The newest one hangs: with the others there is enough to answer.
    now += 60 * MINUTE
    patience = SinarameRadar.Patience(total = 20_000, download = 1_500, call = 1_000, spare = 500)
    val hung = "RMA6/${RadarSlots.url("RMA6", Math.floorDiv(now - RadarSlots.LAG, RadarSlots.STEP) * RadarSlots.STEP).substringAfterLast('/')}"
    before = { if (it == hung) runCatching { Thread.sleep(5_000) } }
    assertEquals(RadarNote.View.DRY, look(southSea).view)
    assertEquals(3 to listOf(RadarError.TIMEOUT), reports.last().arrived.size to reports.last().failed.map { it.error })
  }

  @Test fun `what Insto had no time for is nobody's failure, and what arrived is used`() {
    learn(southSea, 36)
    now += 60 * MINUTE
    fun file(slot: Long) = "RMA6/${RadarSlots.url("RMA6", slot).substringAfterLast('/')}"
    val newest = Math.floorDiv(now - RadarSlots.LAG, RadarSlots.STEP) * RadarSlots.STEP
    // Less time than one request is given: the one that hangs was cut from here.
    patience = SinarameRadar.Patience.ALARM.within(2_500)
    assertTrue(patience.short && patience.call < patience.download)
    before = { if (it == file(newest)) runCatching { Thread.sleep(3_000) } }
    val note = look(southSea)
    assertEquals(RadarNote.View.DRY to null, note.view to note.error)
    assertEquals(Triple(3, 0, mapOf(RadarSkip.NO_TIME to 1)), reports.last().let { Triple(it.arrived.size, it.failed.size, it.skipped) })
    // With nothing at all: it does not count for how the radar is doing.
    now += 120 * MINUTE
    before = { runCatching { Thread.sleep(3_000) } }
    val none = look(southSea)
    assertEquals(listOf(RadarGap.CUT, null, null), listOf(none.gap, none.error, none.available()))
    assertEquals(0, RadarHealth("RMA6").plus(reports.last(), java.time.LocalDate.of(2026, 12, 29), false).let { it.barren + it.days.single().timeouts })
  }

  @Test fun `two that look at once share the images, and a question does not insist on one that was not there`() {
    learn(southSea, 36)
    now += 60 * MINUTE
    asked.clear()
    val notes = runBlocking(Dispatchers.IO) { List(3) { async { radar().look(southSea, true, now) } }.awaitAll() }
    assertEquals(4 to setOf(RadarNote.View.DRY), asked.size to notes.map { it.view }.toSet())
    assertEquals(listOf(4, 0, 0), reports.takeLast(3).map { it.arrived.size })
    patience = SinarameRadar.Patience.QUESTION
    missing = { true }
    now += 10 * MINUTE
    asked.clear()
    look(southSea)
    now += 20_000L
    look(southSea)
    assertEquals(1, asked.size)
    assertEquals(mapOf(RadarSkip.JUST_ASKED to 1), reports.last().skipped)
    now += MINUTE
    missing = { false }
    look(southSea)
    assertEquals("by then it was", 2, asked.size)
  }

  @Test fun `a radar that stopped publishing is asked for little until it comes back`() {
    learn(southSea, 36)
    health["RMA6"] = RadarHealth("RMA6", barren = 3)
    missing = { true }
    now += 60 * MINUTE
    asked.clear()
    look(southSea)
    assertEquals(2 to mapOf(RadarSkip.OUTAGE to 2), asked.size to reports.last().skipped)
    missing = { false }
    asked.clear()
    assertEquals(RadarQuality.HIGH, look(southSea).quality)
    assertEquals("one appeared, so the rest are asked for too", 4, asked.size)
  }

  @Test fun `an image cut in the middle is not learned and is asked for again, with its publication`() {
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47) + ByteArray(20)
    body = png
    assertEquals(RadarError.UNREADABLE, look(southSea).error)
    assertEquals(12, reports.last().failed.size)
    body = png + byteArrayOf(0x49, 0x45, 0x4e, 0x44, 0, 0, 0, 0)
    headers = mapOf("Last-Modified" to "Tue, 29 Dec 2026 11:11:16 GMT")
    assertEquals(12, look(southSea).learned)
    assertEquals(Instant.parse("2026-12-29T11:11:16Z").toEpochMilli(), reports.last().arrived.last().publishedAt)
    assertEquals(null, SinarameRadar.published("ayer"))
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
    for ((answer, error) in listOf(0 to RadarError.NETWORK, -1 to RadarError.TIMEOUT, 500 to RadarError.SERVER, 302 to RadarError.SERVER, 404 to null)) {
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
