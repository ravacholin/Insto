package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.ByteArrayInputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * With images of Ezeiza and Mar del Plata as the site published them on 2027-01-02 (`resources/radar`), and, only with
 * `INSTO_RADAR_LIVE=1`, against the site itself.
 */
class RadarRealImagesTest {
  @get:Rule val folder = TemporaryFolder()
  private val places = mapOf("RMA2" to WeatherPoint(-34.603, -58.381), "RMA6" to WeatherPoint(-38.0, -57.55))
  private val images = File(javaClass.getResource("/radar")!!.toURI()).listFiles()!!.associate { file ->
    file.name.substringBefore('-').let { it to file.name.substringAfter('-').substringBefore('.').toLong() } to file.readBytes() }
  private var cut = false
  private val reports = ArrayList<RadarReport>()

  private fun pixels(png: ByteArray): IntArray? = ImageIO.read(ByteArrayInputStream(png))?.takeIf { it.width == RadarSite.SIZE && it.height == RadarSite.SIZE }?.let { it.getRGB(0, 0, it.width, it.height, null, 0, it.width) }
  private val site = Interceptor { chain ->
    val found = images.entries.firstOrNull { (key, _) -> RadarSlots.url(key.first, key.second) == chain.request().url.toString() }?.value?.let { if (cut) it.copyOf(it.size / 2) else it }
    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (found == null) 404 else 200).message("x").body((found ?: ByteArray(0)).toResponseBody("image/png".toMediaType())).build()
  }
  private fun radar(transport: Interceptor? = site) = SinarameRadar(folder.root, report = { synchronized(reports) { reports += it } }, decode = ::pixels, transport = transport, patience = SinarameRadar.Patience.QUESTION)
  /** As if no echo were fixed: the real masks take 36 images. */
  private fun learned(radar: String) = File(folder.root, SinarameRadar.MASKS_DIR).apply { mkdirs() }.resolve("$radar.mask").writeBytes(RadarClutter(dry = RadarClutter.NEEDED).encode())

  @Test fun `real images are read, looked at and shown, and never after they are too old`() = runBlocking {
    for ((id, place) in places) {
      learned(id)
      val latest = images.keys.filter { it.first == id }.maxOf { it.second }
      val now = latest + 12 * MINUTE
      val note = radar().look(place, attentive = true, now)
      assertEquals(Triple(id, latest, null), Triple(note.radar, note.frameAt, note.error))
      assertTrue("$note", note.view != RadarNote.View.NONE || note.gap == RadarGap.NO_MOTION || note.gap == RadarGap.HIDDEN)
      val report = reports.last { it.radar == id }
      assertTrue("real images are neither empty nor broken", report.arrived.size == 3 && report.arrived.all { it.usable })
      val seen = (radar().picture(place, note, now) as RadarPicture.Look.Seen).picture
      assertEquals(latest to 12L, seen.frameAt to (seen.now - seen.frameAt) / MINUTE)
      assertTrue(seen.caption(ZoneOffset.UTC), "hace 12 min" in seen.caption(ZoneOffset.UTC))
      assertEquals(latest + 35 * MINUTE, seen.at(latest + 35 * MINUTE)?.now)
      assertNull(seen.at(latest + 36 * MINUTE))
      // Nothing newer was published: it says so, and neither shows the old one nor calls it dry.
      val later = latest + 40 * MINUTE
      val after = radar().look(place, attentive = true, later)
      assertEquals(Triple(RadarNote.View.NONE, RadarGap.UNPUBLISHED, null), Triple(after.view, after.gap, after.said()?.startAt?.takeIf { it > 0 }))
      assertEquals("El radar de ${RadarSites.name(id)} no publicó ninguna imagen de los últimos 35 minutos.", (radar().picture(place, after, later) as RadarPicture.Look.Nothing).why)
    }
  }

  @Test fun `a real image that arrives cut is not taken for a clear sky`() = runBlocking {
    learned("RMA2")
    cut = true
    val now = images.keys.filter { it.first == "RMA2" }.maxOf { it.second } + 12 * MINUTE
    val note = radar().look(places.getValue("RMA2"), attentive = true, now)
    assertEquals(Triple(RadarNote.View.NONE, RadarGap.OLD, RadarError.UNREADABLE), Triple(note.view, note.gap, note.error))
    cut = false
    assertEquals("and it is asked for again", null, radar().look(places.getValue("RMA2"), attentive = true, now).error)
  }

  @Test fun theRealSiteOnlyWhenItIsAskedFor() = runBlocking {
    assumeTrue("Opt in with INSTO_RADAR_LIVE=1", System.getenv("INSTO_RADAR_LIVE") == "1")
    for ((id, place) in places) {
      learned(id)
      val now = System.currentTimeMillis()
      val note = radar(transport = null).look(place, attentive = true, now)
      val report = reports.last { it.radar == id }
      val health = RadarHealth(id).plus(report, LocalDate.now(), metered = false)
      println("$id: ${System.currentTimeMillis() - now} ms, ${report.arrived.size} imágenes, ${report.bytes} bytes, ${report.missing.size} sin publicar, ${report.failed.size} fallas, ${report.retries} reintentos, " +
        "la última de hace ${(now - health.publishedAt) / MINUTE} min, demoras ${health.lags} s, ${note.view} ${note.gap} ${note.quality}")
      assertTrue("$id answered", report.failed.isEmpty())
      assertTrue("the publication time is in every answer", report.arrived.all { it.publishedAt != null && it.usable })
    }
  }
}
