package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RadarNote.View
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.126.0: a radar says «no rain» only as far as its image reaches; after that it knows nothing. */
class NowcastHorizonTest {
  private val now = Instant.parse("2026-12-29T18:00:00Z").toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.6, -58.4), home = false)
  private fun dry(age: Int, until: Long = 0L) = RadarNote(now, "RMA2", View.DRY, frameAt = now - age * MINUTE, quality = RadarQuality.HIGH, until = until)
  private fun slots(at: Long, from: Int?) = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (from != null && it >= from) 1.5 else 0.0, null) }

  @Test fun `it is fifty minutes from the image and thirty-five from now at most`() {
    fun left(note: RadarNote) = (note.validUntil - now) / MINUTE
    assertEquals(listOf(35L, 35L, 30L, 15L), listOf(5, 15, 20, 35).map { left(dry(it)) })
    assertEquals("the way of the rain stops being seen", 8L, left(dry(5, now + 8 * MINUTE)))
    assertEquals("nothing widens it", 15L, left(dry(35, now + 90 * MINUTE)))
    assertEquals("without the time of its image", 35L, left(RadarNote(now, "RMA2", View.DRY)))
    val saved = dry(20, now + 8 * MINUTE).copy(neighbors = RadarNote.Neighbors(View.DRY, until = now + 20 * MINUTE))
    assertEquals(saved, RadarNote.of(JSONObject(saved.json().toString())))
    assertEquals(20L, left(saved.widened()))
    val old = JSONObject(saved.json().toString()).apply { remove("until"); getJSONObject("neighbors").remove("until") }
    assertEquals("a note of before is measured by its image", 30L, left(RadarNote.of(old)))
  }

  @Test fun `fifteen minutes of sight do not deny a rain in thirty`() {
    fun against(age: Int, minute: Int) = NowcastConfidence.evidence(NowcastInput(now, here, NowcastRules.read(slots(now, minute), now), snapshot = now / 1_000, radar = dry(age)), null)!!.radarDry
    assertTrue(against(35, 15))
    assertFalse(against(35, 16))
    assertFalse(against(35, 30))
    assertTrue(against(10, 30))
  }

  @Test fun `a notice of the radar alone is not taken back by an image that cannot see its hour`() {
    fun given(minute: Int) = NowcastState(warned = NowcastState.Warned(now - 10 * MINUTE, now + minute * MINUTE, heaviest = 0.0, point = here.point, byRadar = true))
    fun taken(minute: Int, age: Int, down: Boolean): Boolean {
      var state = given(minute)
      // Twice, which is what it takes.
      return (0..1).map { turn -> (now + turn * MINUTE).let { at ->
        val note = dry(age + turn).copy(at = at, frameAt = now - (age - turn) * MINUTE)
        val said = if (down) NowcastRules.unanswered(state, note, here, at) else NowcastRules.decide(state, NowcastRules.read(slots(at, null), at)!!, here, at, note, snapshot = at / 1_000)
        state = said.state
        said.retract != null
      } }.any { it }
    }
    for (down in listOf(true, false)) {
      assertTrue("$down", taken(20, 10, down))
      assertFalse("$down", taken(25, 34, down))
    }
  }

  @Test fun `the rules in the shadow know no more than their image`() {
    fun input(at: Long, note: RadarNote) = NowcastInput(at, here, null, NowcastReply.Failed(NowcastError.SERVER), radar = note)
    val coming = RadarNote(now, "RMA2", View.ARRIVAL, now + 23 * MINUTE, now - 5 * MINUTE, quality = RadarQuality.HIGH)
    for (rule in listOf(NowcastRule.RADAR, NowcastRule.CELLS)) {
      val first = NowcastShadow.step(rule, NowcastState(), input(now, coming), RadarCells.Outlook.Arrival(now + 23 * MINUTE, RadarCells.Trend.STEADY))
      assertNotNull("$rule", first.decision?.notice)
      fun gone(age: Int): Long? {
        var state = first.state
        return (1..3).firstNotNullOfOrNull { turn -> (now + turn * MINUTE).let { at ->
          NowcastShadow.step(rule, state, input(at, dry(0).copy(at = at, frameAt = at - age * MINUTE)), RadarCells.Outlook.Dry).also { state = it.state }.decision?.retract } }
      }
      assertNull("$rule", gone(34))
      assertEquals("$rule", now, gone(5))
    }
  }

  @Test fun `the words say until when, and end with it`() {
    val zone = ZoneId.of("America/Argentina/Buenos_Aires")
    val note = dry(35)
    assertEquals("en la imagen de las 14:25 no veía lluvia en camino hasta las 15:15", NowcastText.seen(note, now, zone))
    assertNull(NowcastText.seen(dry(20, now + 5 * MINUTE), now + 6 * MINUTE, zone))
    val picture = RadarPicture("RMA2", note.frameAt, now, 1, 1.0, byteArrayOf(0), note)
    assertEquals(false, picture.arriving)
    assertTrue(picture.spoken(zone), "No ve lluvia llegando hasta las 15:15." in picture.spoken(zone))
    val short = dry(5, now + 5 * MINUTE).let { RadarPicture("RMA2", it.frameAt, now, 1, 1.0, byteArrayOf(0), it) }
    assertNull("past its hour it is not known", short.at(now + 6 * MINUTE)!!.arriving)
  }

  @Test fun `rain whose way is hidden further back is seen only up to there`() {
    val size = RadarSite.SIZE
    val at = now
    val point = WeatherPoint(-38.5, -56.5)
    val site = RadarSites.nearest(point)!!
    val (x, y) = site.pixel(point)
    fun image(shift: Int, hidden: Boolean) = RadarReading.clean(ByteArray(size * size) { i -> (if (abs(i % size - (x - 40 - shift)) <= 8 && abs(i / size - (y - 60)) <= 8) 40 else RadarLevels.NO_ECHO).toByte() },
      BooleanArray(size * size) { hidden && abs(it / size - y) <= 14 && it % size in x - 90..x - 32 })
    fun look(hidden: Boolean) = RadarReading.look(image(20, hidden), at - 20 * MINUTE, image(0, hidden), at, site, point, at + 5 * MINUTE)
    val open = look(false)
    val closed = look(true)
    assertEquals(RadarOutlook.Dry to RadarOutlook.Dry, open.outlook to closed.outlook)
    assertEquals(at + 40 * MINUTE, open.until)
    assertTrue("${(closed.until - at) / MINUTE}", closed.until in at + 20 * MINUTE until at + 40 * MINUTE)
  }
}
