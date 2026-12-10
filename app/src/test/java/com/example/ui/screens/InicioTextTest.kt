package com.example.ui.screens

import com.example.phone.ExecutionTransport
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InicioTextTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

  @Test fun countsShowOnlyAboveZeroAndReadAsPending() {
    assertNull(InicioText.count(0))
    assertNull(InicioText.count(null))
    val three = InicioText.count(3)
    assertEquals("PARA DECIDIR · 3", InicioText.label("PARA DECIDIR", three))
    assertEquals("Para decidir, 3 pendientes", InicioText.spokenLabel("PARA DECIDIR", three))
    assertEquals("1 pendiente", InicioText.count(1)!!.spoken)
    val today = InicioText.count(24, "HOY") { "$it hoy" }
    assertEquals("BITÁCORA · 24 HOY", InicioText.label("BITÁCORA", today))
    assertEquals("Bitácora, 24 hoy", InicioText.spokenLabel("BITÁCORA", today))
    assertEquals("NOTAS Y LISTAS", InicioText.label("NOTAS Y LISTAS", null))
  }

  @Test fun relativeTimesGoFromMinutesToDaysToDates() {
    val now = at("2026-12-10T18:00")
    assertEquals("recién", InicioText.relative(at("2026-12-10T17:59:30"), now, zone))
    assertEquals("recién", InicioText.relative(at("2026-12-10T18:05"), now, zone))
    assertEquals("hace 4 min", InicioText.relative(at("2026-12-10T17:56"), now, zone))
    assertEquals("hace 59 min", InicioText.relative(at("2026-12-10T17:01"), now, zone))
    assertEquals("hoy 09:15", InicioText.relative(at("2026-12-10T09:15"), now, zone))
    assertEquals("ayer 18:30", InicioText.relative(at("2026-12-09T18:30"), now, zone))
    assertEquals("lun 18:30", InicioText.relative(at("2026-12-07T18:30"), now, zone))
    assertEquals("03/12", InicioText.relative(at("2026-12-03T18:30"), now, zone))
  }

  @Test fun theDayAndTheCompactLine() {
    val thursday = LocalDate.of(2026, 12, 10)
    assertEquals("Jueves 10", InicioText.dayTitle(thursday))
    assertEquals("Jue 10", InicioText.dayShort(thursday))
    assertEquals("Mié 9", InicioText.dayShort(thursday.minusDays(1)))
    assertEquals("Jue 10 · 28° · 2 en curso", InicioText.compactLine(thursday, "28°", 2))
    assertEquals("Jue 10", InicioText.compactLine(thursday, null, 0))
  }

  @Test fun temperatureIsRoundedToWholeDegrees() {
    assertEquals("24°", InicioText.temperature("24,3 °C"))
    assertEquals("25°", InicioText.temperature("24,5 °C"))
    assertEquals("−3°", InicioText.temperature("-2,6 °C"))
    assertEquals("0°", InicioText.temperature("−0,4 °C"))
    assertNull(InicioText.temperature("Sin datos"))
    assertNull(InicioText.temperature(null))
    assertEquals("Temperatura actual, 24 grados", InicioText.spokenTemperature("24°"))
    assertEquals("Temperatura actual, -3 grados", InicioText.spokenTemperature("−3°"))
  }

  @Test fun clockAndInstinctStatus() {
    val now = at("2026-12-10T18:05")
    assertEquals("18:05", InicioText.clock(now, zone))
    assertEquals("Insto, son las 18:05", InicioText.clockDescription("18:05"))
    assertEquals("timbre activo · órdenes activadas · última hace 4 min",
      InicioText.instinctStatus(doorbell = true, doorbellError = false, orders = true, lastAt = at("2026-12-10T18:01"), now = now, zone = zone))
    assertEquals("timbre con error · órdenes desactivadas",
      InicioText.instinctStatus(doorbell = false, doorbellError = true, orders = false, lastAt = null, now = now, zone = zone))
    assertEquals("1 pregunta esperando", InicioText.questionsWaiting(1))
    assertEquals("TIMBRE", InicioText.transport(ExecutionTransport.PUSH))
    assertEquals("BUZÓN", InicioText.transport(ExecutionTransport.POLL))
  }

  @Test fun theFirstTabReadsHoyAndKeepsItsName() {
    assertEquals("Hoy", InicioTab.INICIO.label)
    assertEquals("INICIO", InicioTab.INICIO.name)
  }
}
