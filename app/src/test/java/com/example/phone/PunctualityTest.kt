package com.example.phone

import com.example.phone.Punctuality.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delays measured against the planned time, their percentiles and the late threshold. No Android. */
class PunctualityTest {
  @Test fun `percentiles, the exact and inexact thresholds and the verdict`() {
    val stats = Punctuality.stats((1L..100L).map { it * 1000 })!!
    assertEquals(50_000L, stats.p50)
    assertEquals(95_000L, stats.p95)
    assertEquals(100_000L, stats.max)

    var map = emptyMap<Punctuality.Kind, List<Sample>>()
    repeat(60) { map = Punctuality.record(map, Punctuality.Kind.REMINDER, Sample(-5_000, exact = true)) }
    assertEquals(Punctuality.MAX_SAMPLES, map.getValue(Punctuality.Kind.REMINDER).size)
    assertEquals(0L, map.getValue(Punctuality.Kind.REMINDER).first().delayMillis)

    val threeMinutes = List(20) { Sample(3 * 60_000L, exact = true) }
    assertTrue(Punctuality.late(threeMinutes))
    assertFalse(Punctuality.late(threeMinutes.map { it.copy(exact = false) }))
    assertTrue(Punctuality.late(List(20) { Sample(16 * 60_000L, exact = false) }))

    val onTime = Punctuality.verdict(mapOf(Punctuality.Kind.REMINDER to List(20) { Sample(20_000, true) }), Punctuality.Restrictions())
    assertEquals("Tus recordatorios llegan a tiempo (p95: 20 s)", onTime.text)
    val late = Punctuality.verdict(
      mapOf(Punctuality.Kind.REMINDER to List(20) { Sample(4 * 60_000L, true) }),
      Punctuality.Restrictions(ignoringBatteryOptimizations = false),
    )
    assertEquals("Llegan tarde: p95 de 4 min. Android tiene a Insto en ahorro de batería.", late.text)
    assertEquals(Punctuality.Action.BATTERY, late.action)
  }
}
