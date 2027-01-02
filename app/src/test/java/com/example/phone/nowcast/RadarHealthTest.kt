package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** With the times measured on the real site on 2027-01-02: images appear 11 min 16 s after their time, some ten or twenty minutes later, and some never. */
class RadarHealthTest {
  private val slot = Instant.parse("2027-01-02T02:40:00Z").toEpochMilli()
  private val day = LocalDate.of(2027, 1, 1)
  private val usual = 676_000L
  private fun image(slot: Long, lag: Long? = usual, usable: Boolean = true) = RadarReport.Image(slot, 27_000, lag?.let { slot + it }, usable)
  private fun RadarHealth.after(at: Long, arrived: List<RadarReport.Image> = emptyList(), missing: List<Long> = emptyList(), failed: List<RadarReport.Failure> = emptyList(), metered: Boolean = false) =
    plus(RadarReport(radar, at, arrived, missing, failed), day, metered)

  @Test fun `it learns how long the radar takes, and an outage does not teach it`() {
    var health = RadarHealth("RMA2")
    assertEquals(RadarSlots.LAG to null, health.lag to health.usualLag)
    health = health.after(slot + 12 * MINUTE, listOf(image(slot), image(slot - 10 * MINUTE, usual + 10 * MINUTE), image(slot - 20 * MINUTE)))
    assertEquals(usual to usual, health.lag to health.usualLag)
    assertEquals(slot to slot + usual, health.publishedAt to health.appearedAt)
    assertEquals("uploaded four hours later in one go", health.lags, health.after(slot + 13 * MINUTE, listOf(image(slot - 240 * MINUTE, 230 * MINUTE))).lags)
    assertEquals("a site without the date", health.lags, health.after(slot + 22 * MINUTE, listOf(image(slot + 10 * MINUTE, null))).lags)
    val slow = RadarHealth("RMA9").after(slot + 60 * MINUTE, List(4) { image(slot - it * 10 * MINUTE, 26 * MINUTE) })
    assertEquals("never so late that the image would be of no use", RadarSlots.LAG_MOST, slow.lag)
  }

  @Test fun `an image that is late is no image that is missing`() {
    val late = RadarHealth("RMA6").after(slot + 12 * MINUTE, missing = listOf(slot))
    assertEquals(listOf(slot), late.pending)
    assertEquals(1 to 0, late.on(day).late to late.on(day).never)
    val came = late.after(slot + 32 * MINUTE, listOf(image(slot, 21 * MINUTE)))
    assertEquals(Triple(emptyList<Long>(), 0, 0), Triple(came.pending, came.on(day).never, came.barren))
    val never = late.after(slot + 52 * MINUTE, missing = listOf(slot + 40 * MINUTE))
    assertEquals(listOf(slot + 40 * MINUTE) to 1, never.pending to never.on(day).never)
    assertNull("too few to say a share", never.availability())
    assertEquals(90, never.after(slot + 60 * MINUTE, List(9) { image(slot + it * MINUTE) }).availability())
  }

  @Test fun `each failure is counted as what it is, and three empty looks are an outage`() {
    val failures = listOf(RadarReport.Failure(RadarError.NETWORK), RadarReport.Failure(RadarError.TIMEOUT), RadarReport.Failure(RadarError.SERVER, 503), RadarReport.Failure(RadarError.SERVER, 503),
      RadarReport.Failure(RadarError.SERVER, 429, 120_000L), RadarReport.Failure(RadarError.UNREADABLE))
    val first = RadarHealth("RMA2").after(slot, failed = failures)
    val said = first.on(day)
    assertEquals(listOf(6, 1, 1, 1), listOf(said.asked, said.offline, said.timeouts, said.invalid))
    assertEquals(mapOf(503 to 2, 429 to 1), said.codes)
    assertEquals(slot + 120_000L, first.quietUntil)
    assertFalse(first.out)
    val out = first.after(slot + 20 * MINUTE, missing = listOf(slot)).after(slot + 40 * MINUTE, missing = listOf(slot))
    assertTrue(out.out)
    assertTrue("nothing was asked", out.after(slot + 41 * MINUTE).out)
    assertFalse(out.after(slot + 50 * MINUTE, listOf(image(slot))).out)
  }

  @Test fun `it is kept with the state, by radar, and mobile data is counted apart`() {
    val now = slot + 12 * MINUTE
    val report = RadarReport("RMA2", now, listOf(image(slot), image(slot - 10 * MINUTE, usable = false)), listOf(slot - 20 * MINUTE), listOf(RadarReport.Failure(RadarError.SERVER, 500)), 1, mapOf(RadarSkip.OUTAGE to 2))
    val state = NowcastState().reported(report, day, metered = true).reported(RadarReport("RMA6", now, listOf(image(slot))), day, metered = false)
    assertEquals(54_000L, state.metered(day))
    assertEquals(NowcastState.RadarDay("2027-01-01", 3, 81_000), state.radarUse.single())
    assertEquals(state, NowcastState.decode(state.encode()))
    assertEquals("turning it off forgets nothing of this", state.radars, state.stopped().radars)
    assertEquals("as of 1.123.0", emptyList<RadarHealth>(), NowcastState.decode("""{"nextCheckAt":9}""").radars)
    assertEquals("it moves no check", NowcastState().nextCheckAt to NowcastState().radarCheckAt, state.nextCheckAt to state.radarCheckAt)
    val many = listOf("RMA1", "RMA3", "RMA4").fold(state) { all, radar -> all.reported(RadarReport(radar, now), day, false) }
    assertEquals(listOf("RMA1", "RMA3", "RMA4"), many.radars.map { it.radar })
    // What is shared says no name, no date and no address.
    val shared = NowcastExport.json(NowcastRecording(), emptyList(), "1", state.copy(runs = listOf(NowcastState.Run(now - 90_000, now))), now).toString()
    assertFalse(shared, "RMA" in shared || "2027" in shared || "$slot" in shared)
    val radars = JSONObject(shared).getJSONArray("radars")
    assertEquals("A" to 720, radars.getJSONObject(0).let { it.getString("radar") to it.getInt("imageAge") })
    assertEquals(676, radars.getJSONObject(0).getInt("imageLag"))
    assertEquals(90, JSONObject(shared).getJSONArray("androidDelays").getInt(0))
  }

  @Test fun `on its own the radar is asked just after it publishes`() {
    val asked = slot + 15 * MINUTE
    val state = NowcastState(keyRejected = true, radar = RadarNote(asked, "RMA2", RadarNote.View.DRY, frameAt = slot))
    // It appears at minute 1:16 of every ten; the check is a minute later.
    val next = NowcastRules.radarPaced(state, attentive = false, asked).radarCheckAt
    assertEquals(slot + 32 * MINUTE, next)
    assertEquals("and then every twenty minutes", next + 20 * MINUTE, NowcastRules.radarPaced(state.copy(radar = state.radar!!.copy(frameAt = slot + 20 * MINUTE)), false, next).radarCheckAt)
  }

  @Test fun `a question brings another forecast only when there may be one`() {
    val lag = 90_000L
    val minutes = RainOutlook.Minutes(emptyList(), slot + 3 * MINUTE, snapshot = slot / 1_000)
    assertFalse(NowcastQuestion.renewed(minutes, lag, slot + 11 * MINUTE))
    assertTrue(NowcastQuestion.renewed(minutes, lag, slot + 12 * MINUTE))
    assertFalse(NowcastQuestion.renewed(minutes.copy(snapshot = null), lag, slot + 3 * MINUTE + 59_000))
    assertTrue(NowcastQuestion.renewed(minutes.copy(snapshot = null), lag, slot + 4 * MINUTE))
  }
}
