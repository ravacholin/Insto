package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastConfidence.Evidence
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowcastConfidenceTest {
  private val now = Instant.parse("2026-12-29T18:00:00Z").toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.6, -58.4), home = false)
  private fun of(evidence: Evidence) = NowcastConfidence.of(evidence)

  @Test fun `the four levels`() {
    val best = Evidence(steady = true, radar = true)
    assertEquals(NowcastConfidence.HIGH, of(best))
    assertEquals(NowcastConfidence.HIGH, of(Evidence(steady = true, warning = true)))
    assertEquals(NowcastConfidence.UNKNOWN, of(best.copy(unreadable = true)))
    for (one in listOf(Evidence(steady = true), Evidence(radar = true), Evidence(warning = true), Evidence(around = true), best.copy(shifted = true)))
      assertEquals("$one", NowcastConfidence.MEDIUM, of(one))
    for (weak in listOf(Evidence(), Evidence(hourly = true), Evidence(steady = true, radarDry = true, apart = true))) assertEquals("$weak", NowcastConfidence.LOW, of(weak))
    assertEquals("Open-Meteo raises nothing by itself", of(Evidence(steady = true)), of(Evidence(steady = true, hourly = true)))
  }

  @Test fun `what each source says`() {
    val onset = NowcastRules.Onset(now + 20 * MINUTE, 1.0, 20)
    val input = NowcastInput(now, here, NowcastRules.Reading(false, onset), snapshot = now / 1_000 - 300)
    val last = NowcastState.Check(now - 10 * MINUTE, here.point, onset.at + 15 * MINUTE, snapshot = now / 1_000 - 900)
    fun evidence(input: NowcastInput, last: NowcastState.Check? = null) = NowcastConfidence.evidence(input, last)
    fun radar(view: RadarNote.View, startAt: Long = 0, quality: RadarQuality = RadarQuality.MEDIUM) = input.copy(radar = RadarNote(now, "RMA2", view, startAt, quality = quality))
    assertEquals(Evidence(), evidence(input))
    assertEquals(Evidence(steady = true), evidence(input, last))
    assertEquals("the same data", Evidence(), evidence(input, last.copy(snapshot = input.snapshot)))
    assertEquals(Evidence(shifted = true), evidence(input, last.copy(onsetAt = onset.at + 16 * MINUTE)))
    assertEquals(Evidence(radar = true), evidence(radar(RadarNote.View.ARRIVAL, onset.at + 20 * MINUTE)))
    assertEquals(Evidence(), evidence(radar(RadarNote.View.ARRIVAL, onset.at + 21 * MINUTE)))
    assertEquals(Evidence(), evidence(radar(RadarNote.View.ARRIVAL, onset.at, RadarQuality.LOW)))
    assertEquals(Evidence(radarDry = true), evidence(radar(RadarNote.View.DRY)))
    assertEquals(Evidence(), evidence(radar(RadarNote.View.NONE)))
    assertEquals(Evidence(warning = true, hourly = true), evidence(input.copy(warning = true, hourly = mapOf(now to 50))))
    assertEquals(Evidence(), evidence(input.copy(warning = false, hourly = mapOf(now to 49, now + 60 * MINUTE to 100))))
    assertEquals(Evidence(around = true), evidence(input.copy(around = NowcastRules.Around.Points(3))))
    assertEquals(Evidence(apart = true), evidence(input.copy(around = NowcastRules.Around.Points(2))))
    assertEquals(Evidence(), evidence(input.copy(around = NowcastRules.Around.Failed(1))))
    assertEquals(Evidence(unreadable = true), evidence(input.copy(snapshot = now / 1_000 - 1_801)))
    // Gaps in the first hour: twelve minutes are 20 %, and thirteen are more.
    fun gaps(minutes: Int) = NowcastRules.read(List(240) { NowcastSlot(now + it * MINUTE, now + (it + 1) * MINUTE, if (it < minutes) null else if (it < 20) 0.0 else 1.0, null) }, now)!!
    assertEquals(false to true, evidence(input.copy(reading = gaps(12)))!!.unreadable to evidence(input.copy(reading = gaps(13)))!!.unreadable)
    assertNull("no rain, nothing to trust", NowcastConfidence.of(input.copy(reading = NowcastRules.Reading(false, null)), last))
  }

  @Test fun `it is kept with the check and with the record, and says who spoke`() {
    val input = NowcastInput(now, here, NowcastRules.Reading(false, NowcastRules.Onset(now + 20 * MINUTE, 1.0, 20)), snapshot = now / 1_000 - 300, warning = false,
      radar = RadarNote(now, "RMA2", RadarNote.View.DRY, quality = RadarQuality.HIGH), hourly = mapOf(now to 60))
    val trust = NowcastConfidence.trust(input, null)!!
    assertEquals(NowcastConfidence.Trust(NowcastConfidence.LOW, listOf(NowcastConfidence.Source.RADAR, NowcastConfidence.Source.OPEN_METEO)), trust)
    assertEquals(listOf(NowcastConfidence.Source.OPEN_METEO), NowcastConfidence.trust(input.copy(radar = input.radar!!.copy(quality = RadarQuality.LOW)), null)!!.also)
    val state = NowcastState(NowcastState.Check(now, here.point, now + 20 * MINUTE)).trusted(trust)
    assertEquals(trust, NowcastState.decode(state.encode()).last!!.trust)
    assertEquals("without a rain, as it was", state, state.trusted(null))
    fun record(id: Long, level: NowcastConfidence?, answer: NowcastLog.Answer) = NowcastLog.Record(id, now, answer = answer, confidence = level)
    val log = NowcastLog(listOf(record(1, NowcastConfidence.LOW, NowcastLog.Answer.NO), record(2, NowcastConfidence.HIGH, NowcastLog.Answer.YES),
      record(3, null, NowcastLog.Answer.YES), record(4, NowcastConfidence.LOW, NowcastLog.Answer.YES), record(5, NowcastConfidence.MEDIUM, NowcastLog.Answer.PENDING)))
    assertEquals(log, NowcastLog.decode(log.encode()))
    assertEquals("Por confianza: alta, acertó 1 de 1 · baja, acertó 1 de 2", log.byConfidence())
    assertNull(NowcastLog().byConfidence())
    assertEquals(NowcastConfidence.HIGH, log.trusted(5, NowcastConfidence.HIGH).records.last().confidence)
  }
}
