package com.example.phone.nowcast

import com.example.phone.HealthCode
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import com.example.speech.StoredKey
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.126.0: without a key of Rainbow the radar goes on alone. */
class NowcastKeylessTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = ZonedDateTime.of(2026, 12, 29, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
  private val hours = NowcastHours()
  private val place = NowcastPlace.of(WeatherPoint(-34.6, -58.38), home = false)
  /** Rainbow's moment came an hour ago, and nobody will ever meet it. */
  private val keyless = NowcastState(nextCheckAt = now - 60 * MINUTE, radarCheckAt = now + 20 * MINUTE, keyMissing = true)

  @Test fun `an overdue check of Rainbow neither runs nor holds the alarm`() {
    assertFalse(NowcastRules.due(keyless, hours, now, zone))
    assertEquals(now + 20 * MINUTE, NowcastRules.alarmAt(keyless, hours, null, now, zone))
    assertEquals("the radar keeps its own pace", now + NowcastRules.CALM, NowcastRules.radarPaced(keyless, false, now).radarCheckAt)
    assertEquals(now + NowcastRules.CALM, NowcastRules.paced(keyless, false, now).radarCheckAt)
    assertTrue("as before, with a key", NowcastRules.due(keyless.copy(keyMissing = false), hours, now, zone))
  }

  @Test fun `having no key is neither a rejected one nor the quota`() {
    assertEquals(NowcastError.NO_KEY, keyless.blockedBy(now))
    assertEquals(NowcastError.KEY, keyless.copy(keyMissing = false, keyRejected = true).blockedBy(now))
    assertEquals(NowcastError.QUOTA, keyless.copy(keyMissing = false, pausedUntil = now + 5 * MINUTE).blockedBy(now))
    assertEquals(keyless, NowcastState.decode(keyless.encode()))
    val old = org.json.JSONObject(keyless.encode()).apply { remove("keyMissing") }.toString()
    assertFalse("what 1.125.0 saved", NowcastState.decode(old).keyMissing)
  }

  @Test fun `a run without a key is no failure and keeps what the radar saw`() {
    val radar = RadarNote(now, "RMA2", RadarNote.View.ARRIVAL, startAt = now + 20 * MINUTE, frameAt = now - 10 * MINUTE)
    val input = NowcastInput(now, place, null, NowcastReply.Failed(NowcastError.NO_KEY), radar = radar, asked = false)
    val after = NowcastStep.run(keyless, input, radarConfirms = true).state
    assertEquals(0 to null, after.failures to after.error)
    assertEquals(radar.startAt, after.radarRain?.startAt)
    assertEquals(NowcastRules.Gap.NO_KEY, NowcastRules.cause(after, null, now + 2 * MINUTE, home = false, noted = true, hours, zone)?.gap)
  }

  @Test fun `another key starts again and the radar stays`() {
    val radar = RadarNote(now, "RMA2", RadarNote.View.DRY, frameAt = now)
    val before = NowcastState(radar = radar, radarAnsweredAt = now, keyRejected = true, pausedUntil = now + 60 * MINUTE, pausedBy = NowcastError.QUOTA, error = NowcastError.KEY, errorAt = now, failures = 3)
    assertEquals(NowcastState(radar = radar, radarAnsweredAt = now, keyMissing = true), before.rekeyed(present = false))
    assertEquals(NowcastState(radar = radar, radarAnsweredAt = now), before.rekeyed(present = true))
  }

  @Test fun `on without a key is not turned off`() {
    val input = NowcastStatus.Input(StoredKey.Status.MISSING, true, keyless.copy(radarAnsweredAt = now - 5 * MINUTE), hours, NoticeGate.OPEN, now = now, zone = zone)
    val status = NowcastStatus.of(input)
    assertEquals(HealthCode.LIMITED, status.code)
    assertTrue(status.headline, "no avisa" in status.headline && "Avisar también solo con el radar" in status.headline)
    assertEquals(listOf(NowcastStatus.Problem.NO_KEY), status.problems)
    assertTrue("avisa solo cuando" in NowcastStatus.of(input.copy(radarAlerts = true)).headline)
    assertEquals(HealthCode.PERMISSION, NowcastStatus.of(input.copy(radarAlerts = true, gate = NoticeGate.PERMISSION)).code)
    assertEquals(HealthCode.DISABLED, NowcastStatus.of(input.copy(on = false)).code)
  }
}
