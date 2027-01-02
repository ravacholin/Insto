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
    assertEquals(HealthCode.PAUSED to "En pausa por horario: lo que preguntes se consulta igual.", night.code to night.headline)
    assertFalse(night.code.state.isProblem)
  }

  @Test fun `the radar in use says what it published and what went wrong, each by its name`() {
    val day = now.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    val slot = now - 20 * MINUTE
    val report = RadarReport("RMA6", now - 5 * MINUTE, listOf(RadarReport.Image(slot, 20_000, slot + 11 * MINUTE, usable = true)), listOf(slot + 10 * MINUTE),
      listOf(RadarReport.Failure(RadarError.TIMEOUT), RadarReport.Failure(RadarError.SERVER, 503)), skipped = mapOf(RadarSkip.BUDGET to 2))
    val state = well.state.copy(radar = RadarNote(now - 5 * MINUTE, "RMA6", RadarNote.View.DRY, frameAt = slot)).reported(RadarReport("RMA2", now), day, false).reported(report, day, metered = true)
    val shown = NowcastStatus.of(well.copy(state = state))
    assertEquals("la de las 14:40, de hace 20 min; apareció 11 min después", shown.line(Line.PUBLISHED))
    assertEquals("1 pedido de una imagen todavía no publicada · 1 sin respuesta a tiempo · 1 con error HTTP 503", shown.line(Line.FAULTS))
    assertEquals("2: ${RadarSkip.BUDGET.text}", shown.line(Line.SKIPS))
    assertEquals("nothing is made up before the first look", null, NowcastStatus.of(well).line(Line.PUBLISHED))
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

  @Test fun `the category of the rain about to stop counts only with its switch on`() {
    val blocked = well.copy(stopGate = NoticeGate.CHANNEL)
    assertEquals(emptyList<Problem>() to "apagado", NowcastStatus.of(blocked).let { it.problems to it.line(Line.STOP) })
    val on = NowcastStatus.of(blocked.copy(stopAlerts = true))
    assertEquals(listOf(Problem.STOP_CHANNEL) to "encendido, pero no se puede mostrar", on.problems to on.line(Line.STOP))
    assertEquals("the notices of rain still work", HealthCode.VERIFIED, on.code)
    assertEquals("rainbow.stop_channel", (HealthFixes.nowcast(Problem.STOP_CHANNEL) as HealthFix.Android).target)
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

  @Test fun `with Rainbow down and the radar working it says exactly that`() {
    val radar = RadarNote(now - 5 * MINUTE, "RMA2", RadarNote.View.DRY, frameAt = now - 14 * MINUTE, learned = 72, quality = RadarQuality.HIGH)
    val base = NowcastState(nextCheckAt = now + 8 * MINUTE, radarCheckAt = now + 15 * MINUTE).heard(radar)
    val down = listOf(base.failed(NowcastReply.Failed(NowcastError.KEY), now) to HealthCode.CREDENTIAL_REJECTED, base.failed(NowcastReply.Failed(NowcastError.QUOTA, 90 * MINUTE), now) to HealthCode.RATE_LIMIT,
      base.failed(NowcastReply.Failed(NowcastError.SERVER), now) to HealthCode.PROVIDER_DOWN)
    for ((state, code) in down) {
      val status = NowcastStatus.of(well.copy(state = state))
      assertEquals(code, status.code)
      assertTrue(status.headline, status.headline.endsWith("El radar sí funciona, pero solo avisa si encendés «Avisar también solo con el radar»."))
      assertTrue(NowcastStatus.of(well.copy(state = state, radarAlerts = true)).headline.endsWith("El radar sí funciona, y avisa solo cuando su calidad es alta."))
      assertFalse("too long ago", "radar" in NowcastStatus.of(well.copy(state = state.copy(radarAnsweredAt = now - 61 * MINUTE))).headline)
      assertEquals("a las 14:55", status.line(Line.RADAR_ANSWERED))
      assertEquals("a las 15:15", status.line(Line.RADAR_NEXT))
    }
    assertEquals(listOf("ninguna hasta que cambies la clave", "a las 16:30", "a las 15:08"), down.map { NowcastStatus.of(well.copy(state = it.first)).line(Line.NEXT) })
    assertEquals(NowcastState.decode(base.encode()), base)
    assertEquals("a failure is no answer", now - 5 * MINUTE, base.heard(RadarNote(now, "RMA2", error = RadarError.NETWORK, errorAt = now)).radarAnsweredAt)
  }

  @Test fun `what was asked by hand does not say that it works`() {
    val byHand = NowcastStatus.of(well.copy(state = NowcastState(nextCheckAt = now).answeredByHand(now - 2 * MINUTE)))
    assertEquals(HealthCode.PREFLIGHT, byHand.code)
    assertEquals("todavía ninguna", byHand.line(Line.ANSWERED))
    assertTrue(byHand.line(Line.MANUAL)!!.startsWith("a las 14:58"))
  }

  @Test fun `the notices that were not delivered are told for a day`() {
    fun record(hours: Int, delivery: NowcastLog.Delivery, posted: Long? = null) = (now - hours * 60 * MINUTE).let { NowcastLog.Record(it, it + 20 * MINUTE, delivery = delivery, postedAt = posted) }
    val log = NowcastLog(listOf(record(30, NowcastLog.Delivery.BLOCKED), record(5, NowcastLog.Delivery.BLOCKED), record(4, NowcastLog.Delivery.ABANDONED), record(3, NowcastLog.Delivery.BLOCKED),
      record(2, NowcastLog.Delivery.POSTED, now), record(1, NowcastLog.Delivery.SILENCED).copy(withdrawn = true)))
    val undelivered = log.undelivered(now - NowcastStatus.TOLD)
    assertEquals("3 en las últimas 24 horas: 2 con las notificaciones bloqueadas, 1 descartado porque ya estabas en otro lugar", NowcastStatus.of(well.copy(undelivered = undelivered)).line(Line.UNDELIVERED))
    assertNull(NowcastStatus.of(well).line(Line.UNDELIVERED))
  }
}
