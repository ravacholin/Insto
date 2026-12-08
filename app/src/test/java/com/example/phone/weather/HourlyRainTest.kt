package com.example.phone.weather

import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 1.50.0: Open-Meteo's hours, the start and end of the rain, the laundry rule and the SMN warnings. JVM only. */
class HourlyRainTest {
  private val nbsp = com.example.phone.InfoAnswer.NBSP

  @After fun restore() {
    HourlyRain.gustKmh = 50
    SmnAlerts.validMillis = 2 * 60 * 60_000L
  }

  /** An Open-Meteo answer from [start] (local time) at [offset], one hour per value. */
  private fun hourly(
    offset: Int = -10800,
    start: String = "2026-12-08T14:00",
    probability: List<Any?> = listOf(10, 20, 40, 70, 80, 60, 20, 10),
    millimetres: List<Any?> = listOf(0, 0, 0.1, 1.5, 3.2, 0.8, 0, 0),
    gusts: List<Any?> = probability.map { 30 },
    codes: List<Any?> = probability.map { 3 },
    zone: String = "America/Argentina/Buenos_Aires",
  ): String {
    val (day, hour) = start.split('T')
    val first = hour.substringBefore(':').toInt()
    val times = probability.indices.map { "\"${day}T%02d:00\"".format(first + it) }
    fun list(values: List<Any?>) = values.joinToString(",", "[", "]") { it?.toString() ?: "null" }
    return """{"latitude":-34.6,"longitude":-58.4,"utc_offset_seconds":$offset,"timezone":"$zone",
      "current":{"time":"$start","temperature_2m":24.0,"apparent_temperature":25.0,"weather_code":3},
      "hourly":{"time":${times.joinToString(",", "[", "]")},"precipitation_probability":${list(probability)},
      "precipitation":${list(millimetres)},"weather_code":${list(codes)},"wind_speed_10m":${list(gusts.map { 10 })},
      "wind_gusts_10m":${list(gusts)}}}"""
  }

  private val now = smnTime(2026, 12, 8, 14, 10)

  @Test fun elParserSeparaProbabilidadMilimetrosYNulosEnLaZonaDelLugar() {
    val weather = OpenMeteoParser.parse(hourly(probability = listOf(10, null, 140, 50), millimetres = listOf(0, 0.4, null, -1),
      gusts = listOf(30, null, 55, 20)))
    assertEquals(-10800, weather.utcOffsetSeconds)
    assertEquals(smnTime(2026, 12, 8, 14), weather.hours[0].atMillis)
    assertEquals(10, weather.hours[0].probability)
    assertEquals("A missing probability is null, never zero", null, weather.hours[1].probability)
    assertEquals(BigDecimal("0.4"), weather.hours[1].millimetres)
    assertNull("Out of range is missing", weather.hours[2].probability)
    assertNull(weather.hours[2].millimetres)
    assertNull("A negative amount is missing", weather.hours[3].millimetres)
    assertNull(weather.hours[1].gustKmh)
    assertEquals("The classic six-hour list keeps only published probabilities", listOf(10, 50), weather.rain.map { it.second })

    // Madrid in winter: 15:00 local is 14:00 UTC, 11:00 in Buenos Aires; its own clock shows 15.
    val madrid = OpenMeteoParser.parse(hourly(offset = 3600, start = "2026-12-08T15:00", zone = "Europe/Madrid"))
    assertEquals(smnTime(2026, 12, 8, 11), madrid.hours[0].atMillis)
    assertEquals(15, PlaceClock(madrid.utcOffsetSeconds).hour(madrid.hours[0].atMillis))
    assertEquals("Europe/Madrid", madrid.timezone)

    val noZone = runCatching { OpenMeteoParser.parse(hourly().replace("\"utc_offset_seconds\":-10800,", "")) }.exceptionOrNull()
    assertEquals("Local times without their offset cannot be read", SmnErrorKind.MALFORMED, (noZone as SmnException).kind)
  }

  @Test fun inicioYFinSonAproximados() {
    val weather = OpenMeteoParser.parse(hourly())
    val start = HourlyRain.answer(HourlyAsk.Start, weather, "Buenos Aires", now)
    assertTrue(start.spoken, start.spoken.startsWith("Según Open-Meteo, en Buenos Aires la lluvia probable empieza alrededor de las 17"))
    assertTrue(start.spoken, start.spoken.contains("hasta 80$nbsp%") && start.spoken.contains("5,5${nbsp}mm"))
    assertEquals("~17${nbsp}h", start.headline)
    val stop = HourlyRain.answer(HourlyAsk.Stop, weather, "Buenos Aires", now)
    assertTrue(stop.spoken, stop.spoken.contains("pararía alrededor de las 20"))

    // A less certain start is a span, never an exact hour.
    val unsure = OpenMeteoParser.parse(hourly(probability = listOf(10, 10, 55, 60, 10, 10, 10, 10), millimetres = List(8) { 0 }))
    assertTrue(HourlyRain.answer(HourlyAsk.Start, unsure, "Buenos Aires", now).spoken.contains("entre las 15 y las 17"))

    val dry = OpenMeteoParser.parse(hourly(probability = List(8) { 5 }, millimetres = List(8) { 0 }))
    assertTrue(HourlyRain.answer(HourlyAsk.Start, dry, "Buenos Aires", now).spoken.contains("no es probable que llueva"))
    assertNull(HourlyRain.summary(dry, now))
    assertEquals("Lluvia probable desde ~17${nbsp}h · 5,5${nbsp}mm", HourlyRain.summary(weather, now))
  }

  @Test fun laReglaDeLaRopa() {
    fun verdict(probability: List<Int?>, mm: List<Any?>, gusts: List<Any?> = List(8) { 20 }): HourlyRain.Laundry {
      val weather = OpenMeteoParser.parse(hourly(probability = probability, millimetres = mm, gusts = gusts))
      return HourlyRain.laundryVerdict(HourlyRain.totals(HourlyRain.window(weather.hours, now, now + 6 * 3_600_000L)))
    }
    val dry = List(8) { 0 }
    assertEquals(HourlyRain.Laundry.YES, verdict(List(8) { 5 }, dry))
    assertEquals(HourlyRain.Laundry.NO_RAIN, verdict(listOf(5, 5, 5, 70, 5, 5, 5, 5), dry))
    assertEquals(HourlyRain.Laundry.NO_RAIN, verdict(List(8) { 30 }, listOf(0, 0, 0.5, 0, 0, 0, 0, 0)))
    assertEquals(HourlyRain.Laundry.NO_WIND, verdict(List(8) { 5 }, dry, listOf(20, 20, 62, 20, 20, 20, 20, 20)))
    assertEquals(HourlyRain.Laundry.RISKY, verdict(List(8) { 30 }, dry))
    assertEquals("No data is not «yes»", HourlyRain.Laundry.UNKNOWN, verdict(List(8) { null }, List(8) { null }))
    HourlyRain.gustKmh = 70
    assertEquals("The gust threshold is configurable", HourlyRain.Laundry.YES, verdict(List(8) { 5 }, dry, listOf(20, 20, 62, 20, 20, 20, 20, 20)))
  }

  private val feed = String(fixture("avisocorto-20261208.xml"), Charsets.UTF_8)
  /** Inside the Bermejo–Patiño polygon (Formosa) of the 11:53 warning. */
  private val formosa = WeatherPoint(-24.3, -60.6)

  @Test fun losAvisosVencidosNoSeMuestranNunca() {
    val alerts = SmnAlertParser.parse(feed)
    assertEquals(5, alerts.size)
    val newest = alerts.first()
    assertEquals("4729", newest.number)
    assertEquals("tormentas fuertes con lluvias intensas y ocasional caida de granizo", newest.event)
    assertEquals(smnTime(2026, 12, 8, 11, 53), newest.issuedAtMillis)
    assertEquals("Formosa: Bermejo - Patino", newest.areas)

    assertEquals(listOf("4729"), SmnAlerts.active(alerts, formosa, smnTime(2026, 12, 8, 12, 0)).map { it.number })
    assertTrue("Two hours after it was issued it is not shown", SmnAlerts.active(alerts, formosa, smnTime(2026, 12, 8, 13, 54)).isEmpty())
    assertTrue("Not in force before it was issued", SmnAlerts.active(alerts, formosa, smnTime(2026, 12, 8, 9, 0)).isEmpty())
    assertTrue("Buenos Aires is outside every polygon", SmnAlerts.active(alerts, capital().point!!, smnTime(2026, 12, 8, 12, 0)).isEmpty())
  }

  @Test fun conElSmnCaidoNuncaDiceQueNoHayAlertasYOpenMeteoRespondeLoHorario() = runBlocking {
    val clock = Clock(now)
    var smnUp = false
    val transport = FakeTransport { url, _ ->
      when {
        url.startsWith(OPEN_METEO) -> json(hourly(codes = listOf(3, 3, 3, 95, 95, 61, 3, 3)))
        !smnUp -> html(SMN_OUTAGE_503, 503)
        url == SmnAlertClient.URL -> SmnHttpResponse(200, mapOf("Content-Type" to "text/xml"), feed.toByteArray())
        else -> error("Solicitud inesperada: $url")
      }
    }
    val service = SmnWeatherService(transport, clock::read, Dispatchers.Unconfined, OpenMeteoFallback(transport))
    val down = service.alertReply(capital(), storms = true)
    assertTrue(down.text, down.text.startsWith(SmnAlertText.FAILED))
    assertFalse(down.text, down.text.contains("No hay"))
    assertTrue("Open-Meteo adds its storm hours as a model", down.text.contains("Según Open-Meteo, hay chances de tormenta alrededor de las 17"))
    assertEquals(WeatherSource.OPEN_METEO, down.source)
    assertEquals(SmnErrorKind.UNAVAILABLE, down.error)
    assertEquals("Degraded, not down", WeatherSourceLog.Status.DEGRADED,
      WeatherSourceLog.status(WeatherSourceLog.Last(down.source!!, down.error, "WEATHER_ALERTS", now)))

    val start = service.hourlyRain(capital(), HourlyAsk.Start)
    assertTrue(start.answered)
    assertEquals(WeatherSource.OPEN_METEO, start.source)
    assertEquals("One Open-Meteo request serves both answers", 1, transport.count(OPEN_METEO))

    // The SMN back: a warning in force in Formosa, and none the next morning (the cache lasts ten minutes).
    smnUp = true
    val formosaPlace = WeatherPlace("Las Lomitas", formosa)
    clock.now = smnTime(2026, 12, 8, 12, 0)
    assertTrue(service.alertReply(formosaPlace, storms = false, refresh = true).text
      .startsWith("Hay un aviso a corto plazo del SMN vigente para Las Lomitas por tormentas fuertes"))
    clock.now = smnTime(2026, 12, 8, 14, 30)
    val later = service.alertReply(formosaPlace, storms = false)
    assertEquals(SmnAlertText.none("Las Lomitas"), later.text)
    assertEquals(WeatherSource.SMN, later.source)
  }
}
