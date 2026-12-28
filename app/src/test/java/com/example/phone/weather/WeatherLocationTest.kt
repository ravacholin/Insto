package com.example.phone.weather

import java.math.BigDecimal
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WeatherLocationTest {
  @Test fun viajeMantieneModoAnteriorAlRenovarYLoRestaura() {
    val adaptive = WeatherModeState(WeatherLocationMode.ADAPTIVE)
    val travel = adaptive.select(WeatherLocationMode.TRAVEL, 100).select(WeatherLocationMode.TRAVEL, 200)
    assertEquals(WeatherLocationMode.TRAVEL, travel.effective(199).mode)
    assertEquals(adaptive, travel.effective(200))
    assertEquals(adaptive, travel.endTravel())
    assertEquals(WeatherModeState(), travel.select(WeatherLocationMode.HABITUAL))
  }

  @Test fun losLugaresSeEscribenConTildes() {
    assertEquals("Mar del Plata, Buenos Aires", PlaceNames.written("mar del plata, BUENOS AIRES"))
    assertEquals("Neuquén", PlaceNames.written("neuquen"))
    assertEquals("Gualeguaychú, Entre Ríos", PlaceNames.written("Gualeguaychu, Entre Rios"))
    assertEquals("La Rioja", PlaceNames.written("LA RIOJA"))
    assertEquals("Zona de Villa Gesell, Buenos Aires", PlaceNames.written("Zona de Villa Gesell, Buenos Aires"))
  }

  @Test fun hastaElMartesVenceAlInicioDelMartes() {
    val now = Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply {
      clear()
      set(2026, Calendar.DECEMBER, 5, 15, 0)
    }
    val expected = (now.clone() as Calendar).apply { set(2026, Calendar.DECEMBER, 8, 0, 0) }
    assertEquals(expected.timeInMillis, travelDeadline("martes", now))
    assertEquals(now.timeInMillis + 3_600_000L, travelDeadline("3600", now))
  }

  @Test fun usaLaUltimaUbicacionAproximadaYRecalculaSoloAlVencerOForzar() = runTest {
    val point = WeatherPoint(-31.4, -64.2)
    var now = 600_000L
    var requests = 0
    val cached = WeatherFix(point, 0, approximate = true)
    val resolver = WeatherFixResolver(WeatherLocationPolicy(), { now }, { currentTime }, { true }, { cached }) {
      requests++
      WeatherFix(point, now, approximate = true)
    }
    assertEquals(WeatherFixResolution(cached, verified = true), resolver.resolve())
    assertEquals(0, requests)
    now += 1
    assertEquals(now, resolver.resolve().fix?.time)
    advanceTimeBy(1)
    assertEquals(now, resolver.resolve(force = true).fix?.time)
    assertEquals(2, requests)
  }

  @Test fun permisoDenegadoNoConsultaUbicacionYTimeoutNoDuplicaSolicitudes() = runTest {
    var permission = false
    var requests = 0
    val policy = WeatherLocationPolicy()
    val resolver = WeatherFixResolver(policy, { 600_001 }, { currentTime }, { permission }, {
      check(permission)
      WeatherFix(WeatherPoint(-31.4, -64.2), 0, approximate = true)
    }) {
      requests++
      delay(10_000)
      error("la ubicación debe cancelarse al vencer el timeout")
    }
    assertNull(resolver.resolve(force = true).fix)
    permission = true
    val first = async { resolver.resolve(force = true) }
    val second = async { resolver.resolve(force = true) }
    assertFalse(first.await().verified)
    assertFalse(second.await().verified)
    assertEquals(policy.fixTimeoutMillis, currentTime)
    assertEquals(1, requests)
    assertFalse(resolver.resolve().verified)
    assertEquals(1, requests)
  }

  @Test fun viajeCambiaDeEstacionEntreProvinciasYSalteaEstacionesVencidas() {
    val cordoba = SmnStation("Córdoba Aero", "Córdoba", WeatherPoint(-31.3, -64.2))
    val observatorio = SmnStation("Córdoba Observatorio", "Córdoba", WeatherPoint(-31.4, -64.18))
    val rosario = SmnStation("Rosario Aero", "Santa Fe", WeatherPoint(-32.9, -60.76))
    val rows = listOf(
      SmnCurrentObservation("Córdoba", 5, BigDecimal.TEN, FeelsLike.Missing),
      SmnCurrentObservation("Córdoba Observatorio", 1, BigDecimal.ONE, FeelsLike.Missing),
      SmnCurrentObservation("Rosario", 5, BigDecimal.TEN, FeelsLike.Missing),
    )
    val directory = listOf(cordoba, observatorio, rosario)
    assertEquals(cordoba, selectStation(directory, observatorio.point, rows, { it >= 5 }, 150.0)?.first)
    assertEquals(rosario, selectStation(directory, rosario.point, rows, { it >= 5 }, 150.0, cordoba)?.first)
    assertNull(selectStation(directory, WeatherPoint(-54.8, -68.3), rows, { it >= 5 }, 150.0))
  }
}
