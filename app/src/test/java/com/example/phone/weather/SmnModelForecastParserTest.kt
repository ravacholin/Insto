package com.example.phone.weather

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

/** `pron5d-20261205.zip` is a real download, trimmed to three stations (see resources/smn/README.md). */
class SmnModelForecastParserTest {
  private val forecast = SmnModelForecastParser.parseZip(fixture("pron5d-20261205.zip"))
  private val catalog = listOf(
    SmnStation("AEROPARQUE BUENOS AIRES AERO", "CAPITAL FEDERAL", WeatherPoint(-34.56667, -58.41667)),
    SmnStation("BUENOS AIRES", "CAPITAL FEDERAL", WeatherPoint(-34.58333, -58.48333)),
    SmnStation("CORDOBA OBSERVATORIO", "CORDOBA", WeatherPoint(-31.4, -64.18333)),
  )

  @Test fun leeLasEstacionesYSusFilasCadaTresHoras() {
    assertEquals(listOf("AEROPARQUE", "BUENOS_AIRES", "CORDOBA_OBSERVATORIO"), forecast.stations.keys.toList())
    assertEquals(smnTime(2026, 12, 5, 0), forecast.issuedAtMillis)
    val rows = forecast.stations.getValue("BUENOS_AIRES")
    assertEquals(40, rows.size)
    assertEquals(ModelSample(smnTime(2026, 12, 5, 0), BigDecimal("15.7"), 329, 12, BigDecimal("0.0")), rows.first())
    assertEquals(smnTime(2026, 12, 9, 21), rows.last().atMillis)
  }

  @Test fun minimaMaximaYMilimetrosDelDiaPedido() {
    val rows = forecast.stations.getValue("BUENOS_AIRES")
    val tomorrow = SmnModelForecastParser.day(rows, SmnDate(2026, 12, 6), smnTime(2026, 12, 5, 10), "Capital Federal", 0L)!!
    assertEquals(BigDecimal("16.7"), tomorrow.minCelsius)
    assertEquals(BigDecimal("32.2"), tomorrow.maxCelsius)
    assertEquals(0, BigDecimal("0.3").compareTo(tomorrow.rainMillimetres))
    assertEquals(SmnPeriod.entries, tomorrow.slots.map { it.period })
    val night = tomorrow.slots.last()
    assertEquals(BigDecimal("21.8"), night.minCelsius)
    assertEquals(BigDecimal("32.2"), night.maxCelsius)
    assertNull("The model publishes no probability", tomorrow.rainPercent)
    assertEquals(RainProbability.Missing, night.probability)
  }

  @Test fun hoyOmiteLasFranjasTerminadasPeroNoCambiaLosExtremos() {
    val rows = forecast.stations.getValue("BUENOS_AIRES")
    val today = SmnModelForecastParser.day(rows, SmnDate(2026, 12, 5), smnTime(2026, 12, 5, 13), "Capital Federal", 0L)!!
    assertEquals(listOf(SmnPeriod.AFTERNOON, SmnPeriod.NIGHT), today.slots.map { it.period })
    assertEquals(BigDecimal("13.4"), today.minCelsius)
    assertEquals(BigDecimal("30.0"), today.maxCelsius)
    assertNull(SmnModelForecastParser.day(rows, SmnDate(2026, 12, 11), smnTime(2026, 12, 5, 13), "x", 0L))
  }

  @Test fun eligeLaEstacionMasCercanaPorNombreNormalizado() {
    val near = SmnModelForecastParser.nearest(forecast, catalog, WeatherPoint(-34.6, -58.5), 150.0)!!
    assertEquals("BUENOS_AIRES", near.first)
    assertEquals("AEROPARQUE", SmnModelForecastParser.nearest(forecast, catalog, WeatherPoint(-34.56, -58.41), 150.0)!!.first)
    assertEquals("CORDOBA_OBSERVATORIO", SmnModelForecastParser.nearest(forecast, catalog, WeatherPoint(-31.42, -64.19), 150.0)!!.first)
    assertNull("Too far from every station", SmnModelForecastParser.nearest(forecast, catalog, WeatherPoint(-54.8, -68.3), 150.0))
    assertEquals("pcia roque saenz pena", SmnModelForecastParser.key("PCIA._ROQUE_SAENZ_PEÑA_AERO"))
    assertEquals("mercedes", SmnModelForecastParser.key("MERCEDES_AERO_(CTES)"))
    assertEquals("aeroparque buenos aires", SmnModelForecastParser.key("AEROPARQUE"))
  }

  @Test fun filasIlegiblesSeDescartanYWindows1252EsElRespaldo() {
    assertNull(SmnModelForecastParser.sample("  05/XYZ/2026 00Hs.        15.7       329 |  12         0.0"))
    assertNull(SmnModelForecastParser.sample("  05/DIC/2026 25Hs.        15.7       329 |  12         0.0"))
    assertNull(SmnModelForecastParser.sample("  05/DIC/2026 00Hs.        --.-       329 |  12         0.0"))
    val latin = "pronóstico".toByteArray(charset("windows-1252"))
    assertEquals("pronóstico", SmnModelForecastParser.decode(latin))
    assertEquals("pronóstico", SmnModelForecastParser.decode("pronóstico".toByteArray()))
  }

  @Test fun mismosResguardosQueElArchivoDeObservaciones() {
    fun rejected(bytes: ByteArray) = runCatching { SmnModelForecastParser.parseZip(bytes) }.exceptionOrNull() as SmnException
    assertEquals(SmnErrorKind.MALFORMED, rejected("<html>Attention Required</html>".toByteArray()).kind)
    assertEquals(SmnErrorKind.MALFORMED, rejected(zip("a.txt" to "x".toByteArray(), "b.txt" to "y".toByteArray())).kind)
    assertEquals(SmnErrorKind.MALFORMED, rejected(zip("../a.txt" to "x".toByteArray())).kind)
    assertEquals(SmnErrorKind.TOO_LARGE, rejected(ByteArray(SmnModelForecastParser.MAX_COMPRESSED_BYTES + 1)).kind)
    // Zeros compress to almost nothing: the inflated bytes are counted, not the declared size.
    val bomb = zip("pronostico_5dias20261205.txt" to ByteArray(SmnModelForecastParser.MAX_UNCOMPRESSED_BYTES + 1))
    assertTrue(bomb.size < SmnModelForecastParser.MAX_COMPRESSED_BYTES)
    assertEquals(SmnErrorKind.TOO_LARGE, rejected(bomb).kind)
    assertEquals(SmnErrorKind.MALFORMED, rejected(zip("pronostico_5dias20261205.txt" to "sin filas".toByteArray())).kind)
    // tiepre keeps its own, smaller limits.
    assertEquals(64 * 1024, SmnObservationParser.MAX_COMPRESSED_BYTES)
    assertEquals(256 * 1024, SmnObservationParser.MAX_UNCOMPRESSED_BYTES)
  }

  private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { archive ->
      entries.forEach { (name, bytes) -> archive.putNextEntry(ZipEntry(name)); archive.write(bytes) }
    }
    return output.toByteArray()
  }
}
