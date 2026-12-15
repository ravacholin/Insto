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

  @Test fun editorialCoverReadsTheWholeDate() {
    val thursday = LocalDate.of(2026, 12, 10)
    assertEquals("JUEVES · DICIEMBRE", InicioText.dayKicker(thursday))
    assertEquals("Jueves 10 de diciembre", InicioText.spokenDate(thursday))
    assertEquals("MIÉRCOLES · ENERO", InicioText.dayKicker(LocalDate.of(2027, 1, 6)))
    // 1.64.0's helpers keep working.
    assertEquals("Jueves 10", InicioText.dayTitle(thursday))
  }

  @Test fun sectionsAreNumberedOverWhatIsShown() {
    assertEquals(listOf(null, 1, null, 2, 3), InicioText.sectionNumbers(listOf(false, true, false, true, true)))
    assertEquals(emptyList<Int?>(), InicioText.sectionNumbers(emptyList()))
    assertEquals("01", InicioText.sectionNumber(1))
    assertEquals("12", InicioText.sectionNumber(12))
    val three = InicioText.count(3)
    assertEquals("02 — PARA DECIDIR · 3", InicioText.numberedLabel(2, "PARA DECIDIR", three))
    assertEquals("01 — AHORA", InicioText.numberedLabel(1, "AHORA", null))
    // TalkBack never hears the number.
    assertEquals("Para decidir, 3 pendientes", InicioText.spokenLabel("PARA DECIDIR", three))
  }

  @Test fun withoutAhoraParaDecidirIsFirst() {
    val rows = InicioRows()
    rows.row("day") {}
    rows.section("decisions_header") {}
    rows.row("decide:a") {}
    rows.section("log_header") {}
    assertEquals(listOf(false, true, false, true), rows.items.map { it.starts })
    assertEquals(listOf(null, 1, null, 2), InicioText.sectionNumbers(rows.items.map { it.starts }))
  }

  @Test fun longTimesHangInTwoLines() {
    assertEquals(listOf("18:05"), InicioText.hangingLines("18:05"))
    assertEquals(listOf("recién"), InicioText.hangingLines("recién"))
    assertEquals(listOf("03/12"), InicioText.hangingLines("03/12"))
    assertEquals(listOf("ayer", "18:05"), InicioText.hangingLines("ayer 18:05"))
    assertEquals(listOf("hace", "12 min"), InicioText.hangingLines("hace 12 min"))
    assertEquals(listOf("hoy", "09:15"), InicioText.hangingLines("hoy 09:15"))
  }

  @Test fun logStatesAreWordsInMonoAndRowsReadInOrder() {
    assertEquals("OK", InicioText.statusMark(com.example.ui.RecentActions.Status.DONE))
    assertEquals("ENVIADO", InicioText.statusMark(com.example.ui.RecentActions.Status.HANDED_OFF))
    assertEquals("FALLÓ", InicioText.statusMark(com.example.ui.RecentActions.Status.FAILED))
    assertEquals("SIN VERIFICAR", InicioText.statusMark(com.example.ui.RecentActions.Status.UNKNOWN))
    assertEquals("EN CURSO", InicioText.statusMark(com.example.ui.RecentActions.Status.RUNNING))
    assertEquals("Linterna encendida, 18:05, Hecho", InicioText.logRow("Linterna encendida", "18:05", "Hecho"))
    assertEquals("Alarma, 07:30, No se pudo, 3 veces, su fecha ya pasó, fijada",
      InicioText.logRow("Alarma", "07:30", "No se pudo", count = 3, stale = true, pinned = true))
    assertEquals("+ 3 ejecuciones", InicioText.runsToggle(3, expanded = false))
    assertEquals("− ocultar", InicioText.runsToggle(3, expanded = true))
  }

  @Test fun mastheadSaysTheDateShortAndWhatIsPending() {
    assertEquals("DOM 13 DIC", InicioText.mastheadDate(LocalDate.of(2026, 12, 13)))
    assertEquals("sin pendientes", InicioText.mastheadContext(0, 0))
    assertEquals("2 en curso", InicioText.mastheadContext(2, 0))
    assertEquals("2 en curso · 1 por decidir", InicioText.mastheadContext(2, 1))
    assertEquals("1 por decidir", InicioText.mastheadContext(0, 1))
  }
}
