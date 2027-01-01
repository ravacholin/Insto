package com.example.phone.nowcast

import com.example.phone.HealthCode
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.NowcastStatus.Line
import com.example.phone.nowcast.NowcastStatus.Problem
import com.example.phone.weather.WeatherPoint
import com.example.speech.StoredKey
import com.example.ui.HealthFix
import com.example.ui.HealthFixes
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowcastStatusTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 31, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val place = WeatherPoint(-34.603, -58.381)
  private val well = NowcastStatus.Input(StoredKey.Status.PRESENT, true, NowcastState(answeredAt = now - 12 * MINUTE, nextCheckAt = now + 8 * MINUTE,
    last = NowcastState.Check(now - 12 * MINUTE, place, null, positionedAt = now - 20 * MINUTE, approximate = true)), NowcastHours(), NoticeGate.OPEN, now = now, zone = zone)
  private fun code(input: NowcastStatus.Input) = NowcastStatus.of(input).code

  @Test fun `verified takes a recent answer, the hours and being able to notify`() {
    assertEquals(HealthCode.VERIFIED, code(well))
    assertEquals(HealthCode.PREFLIGHT, code(well.copy(state = NowcastState())))
    assertEquals("too old", HealthCode.PREFLIGHT, code(well.copy(state = NowcastState(answeredAt = now - 61 * MINUTE))))
    assertEquals(HealthCode.PERMISSION, code(well.copy(gate = NoticeGate.PERMISSION)))
    assertEquals(HealthCode.SYSTEM, code(well.copy(gate = NoticeGate.CHANNEL)))
    assertEquals(HealthCode.CREDENTIAL_REJECTED, code(well.copy(state = well.state.copy(keyRejected = true))))
    assertEquals("off is no fault", HealthCode.DISABLED, code(well.copy(key = StoredKey.Status.MISSING, on = false)))
    assertEquals(HealthCode.NETWORK, code(well.copy(state = NowcastState(error = NowcastError.NETWORK, errorAt = now))))
  }

  @Test fun `out of hours is a pause and no fault`() {
    val night = NowcastStatus.of(well.copy(now = now + 9 * 60 * MINUTE))
    assertEquals(HealthCode.PAUSED to "En pausa por horario.", night.code to night.headline)
    assertFalse(night.code.state.isProblem)
  }

  @Test fun `each problem has its button`() {
    val status = NowcastStatus.of(well.copy(gate = NoticeGate.CHANNEL, location = false, always = false, exact = false))
    assertEquals(listOf(Problem.CHANNEL, Problem.LOCATION, Problem.EXACT_ALARMS), status.problems)
    assertEquals(emptyList<Problem>(), NowcastStatus.of(well).problems)
    val fixes = Problem.entries.associateWith(HealthFixes::nowcast)
    assertEquals("proactive", (fixes.getValue(Problem.KEY) as HealthFix.Section).key)
    assertEquals("rainbow.channel", (fixes.getValue(Problem.CHANNEL) as HealthFix.Android).target)
    assertEquals("the notice of the Centro de salud, the same", fixes.getValue(Problem.CHANNEL), HealthFixes.fixFor("rainbow.key", HealthCode.SYSTEM))
    assertEquals(fixes.getValue(Problem.PERMISSION), HealthFixes.fixFor("rainbow.key", HealthCode.PERMISSION))
    assertEquals("system.exact_alarms", (fixes.getValue(Problem.EXACT_ALARMS) as HealthFix.Android).target)
    assertTrue(fixes.getValue(Problem.PERMISSION) is HealthFix.Permissions && fixes.getValue(Problem.LOCATION) is HealthFix.Permissions)
  }

  @Test fun `the lines say how it is going, without the place`() {
    val asked = NowcastState.Run.Result.ASKED
    val status = NowcastStatus.of(well.copy(state = well.state.copy(attentive = true, runs = listOf(
      NowcastState.Run(now - 60 * MINUTE, now - 51 * MINUTE, now - 51 * MINUTE, asked), NowcastState.Run(now - 40 * MINUTE, now - 40 * MINUTE),
      NowcastState.Run(now - 14 * MINUTE, now - 12 * MINUTE, now - 12 * MINUTE, asked)),
      usage = NowcastUsage("2026-12-31", 41, "2026-12", 1_204, 40, 6),
      radar = RadarNote(now, "RMA2", RadarNote.View.DRY, frameAt = now - 14 * MINUTE, learned = 72, quality = RadarQuality.HIGH))))
    assertEquals("a las 14:48", status.line(Line.ANSWERED))
    assertEquals("a las 15:08", status.line(Line.NEXT))
    assertEquals("la última, 2 min; la mayor de 3, 9 min", status.line(Line.DELAY))
    assertEquals("3 guardadas · 2 con consulta · 1 interrumpida", status.line(Line.RUNS))
    assertEquals("del teléfono, aproximada, de hace 20 min", status.line(Line.PLACE))
    assertEquals("hoy 41 de 200, este mes 1.204 de 9.000 · 6 de 40 trajeron los mismos datos", status.line(Line.USAGE))
    assertTrue(status.line(Line.RADAR)!!.endsWith("calidad alta, de hace 14 min"))
    assertNull(status.line(Line.ERROR))
    assertFalse("no coordinates", status.toString().let { "34.6" in it || "58.3" in it })
    assertEquals("habitual", "tu localidad habitual", NowcastStatus.of(well.copy(state = well.state.copy(last = well.state.last!!.copy(home = true)))).line(Line.PLACE))
  }

  @Test fun `it says what the radar took and what was measured of Rainbow's data`() {
    val status = NowcastStatus.of(well.copy(state = well.state.copy(radarUse = listOf(NowcastState.RadarDay("2026-12-29", 9, 9), NowcastState.RadarDay("2026-12-30", 97, 3_240_000),
      NowcastState.RadarDay("2026-12-31", 1, 34_400)), usage = NowcastUsage("2026-12-31", 41, "2026-12", 1_204, 40, 6, 31, 1, 4))))
    assertEquals("hoy 1 cuadro, 34 kB · ayer 97 cuadros, 3,2 MB", status.line(Line.DOWNLOADS))
    assertEquals("en 31 comparaciones del mes, 1 cambió con el mismo identificador y 4 siguieron iguales con otro", status.line(Line.DATA))
    assertNull(NowcastStatus.of(well).line(Line.DOWNLOADS))
  }
}
