package com.example.phone.weather

import com.example.phone.InfoAnswer
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Today's and tomorrow's forecast: source order, parallel requests and time limits, with a fake transport. */
class SmnForecastDayTest {
  private val clock = Clock(smnTime(2026, 12, 5, 10))
  private val timing = ForecastTiming(officialMillis = 300, totalMillis = 1_500)
  private val catalog = listOf(
    SmnStation("BUENOS AIRES", "CAPITAL FEDERAL", WeatherPoint(-34.58333, -58.48333)),
    SmnStation("CORDOBA OBSERVATORIO", "CORDOBA", WeatherPoint(-31.4, -64.18333)),
  )
  private val place = WeatherPlace("Capital Federal", WeatherPoint(-34.58333, -58.48333), localityId = 4864)
  /** The (unverified) ws1 fixture moved to 5 and 6 December. */
  private val official = String(fixture("forecast-4864.unverified.json"), Charsets.UTF_8)
    .replace("2026-11-20T09:00:00-03:00", "2026-12-05T09:00:00-03:00")
    .replace("2026-11-20", "2026-12-05").replace("2026-11-21", "2026-12-06")
  private val model = fixture("pron5d-20261205.zip")
  private val daily = """{"daily":{"time":["2026-12-05","2026-12-06"],"temperature_2m_max":[29.8,31.5],
    "temperature_2m_min":[14.2,null],"precipitation_probability_max":[5,40],"weather_code":[1,95]}}"""

  private fun service(handler: suspend (String) -> SmnHttpResponse): Pair<SmnWeatherService, FakeTransport> {
    val transport = FakeTransport { url, _ -> handler(url) }
    return SmnWeatherService(transport, clock::read, Dispatchers.Default, OpenMeteoFallback(transport), timing) to transport
  }

  private fun smn(url: String): SmnHttpResponse = when {
    url.startsWith(PORTAL) -> html(SmnTestSupport.portal(SmnTestSupport.jwt()))
    url.startsWith(API) -> json(official)
    url == SmnModelForecastClient.URL -> ok(model, "application/octet-stream")
    url.startsWith(OPEN_METEO) -> json(daily)
    else -> error("Solicitud inesperada: $url")
  }

  @Test fun ws1ATiempoSeMuestraConSoloLaMaximaPublicada() = runBlocking {
    val (service, transport) = service { smn(it) }
    val reply = service.forecastDay(place, ForecastDay.TODAY, catalog)
    assertEquals(WeatherSource.SMN, reply.source)
    val card = reply.display!!
    assertEquals(InfoAnswer.Kind.FORECAST, card.kind)
    // temp_min is null today: only the maximum, never an invented minimum.
    assertEquals("máx. ${InfoAnswer.celsius("30")}", card.headline)
    assertEquals("hoy, sáb 5/12 · Capital Federal", card.caption)
    assertEquals("SMN · pronóstico para Capital Federal", card.source)
    // At 10:00 the morning is still on; the early morning is over (and null anyway).
    assertEquals(listOf("Mañana", "Tarde", "Noche"), card.rows.map { it.lead })
    assertTrue(card.rows[1].text.contains("40–70"))
    // Today's sky is the first part of the day still to come («Algo nublado»).
    assertEquals(InfoAnswer.WeatherCondition.PARTLY_CLOUDY, card.weatherCondition)
    assertFalse(reply.text, reply.text.contains("mínima"))
    assertEquals(0, transport.count(OPEN_METEO))
  }

  @Test fun mananaTraeMinimaYMaxima() = runBlocking {
    val (service, _) = service { smn(it) }
    val card = service.forecastDay(place, ForecastDay.TOMORROW, catalog).display!!
    assertEquals(InfoAnswer.celsius("18–26"), card.headline)
    assertEquals("mañana, dom 6/12 · Capital Federal", card.caption)
  }

  @Test fun ws1ColgadoSeCancelaYSeMuestraElModeloDentroDelLimite() = runBlocking {
    val cancelled = AtomicBoolean(false)
    val (service, _) = service { url ->
      if (url.startsWith(API)) try { awaitCancellation() } finally { cancelled.set(true) } else smn(url)
    }
    val started = System.nanoTime()
    val reply = service.forecastDay(place, ForecastDay.TOMORROW, catalog)
    val elapsed = (System.nanoTime() - started) / 1_000_000
    assertEquals(WeatherSource.SMN_MODEL, reply.source)
    assertEquals(SmnErrorKind.TIMEOUT, reply.error)
    assertTrue("$elapsed ms", elapsed < timing.totalMillis)
    val card = reply.display!!
    assertEquals(InfoAnswer.celsius("16,7–32,2"), card.headline)
    assertEquals("Modelo del SMN (puede diferir del pronóstico oficial) · estación Buenos Aires", card.source)
    assertTrue(reply.text.startsWith("Según el modelo numérico del SMN (puede diferir del pronóstico oficial)"))
    delay(100)
    assertTrue("The ws1 request is cancelled, not awaited", cancelled.get())
  }

  /** 1.105.0: the same day does not jump to the model's numbers because ws1 was slow once. */
  @Test fun unTropiezoDeWs1ConservaElUltimoPronosticoOficial() = runBlocking {
    var down = false
    val (service, _) = service { url -> if (down && url.startsWith(API)) awaitCancellation() else smn(url) }
    val before = service.forecastDay(place, ForecastDay.TOMORROW, catalog)
    down = true
    clock.now += SmnWeatherService.FORECAST_TTL_MILLIS + 1
    val after = service.forecastDay(place, ForecastDay.TOMORROW, catalog)
    assertEquals(WeatherSource.SMN, after.source)
    assertEquals(before.forecast, after.forecast)
    clock.now += SmnWeatherService.OFFICIAL_KEPT_MILLIS
    assertEquals(WeatherSource.SMN_MODEL, service.forecastDay(place, ForecastDay.TOMORROW, catalog).source)
  }

  @Test fun ws1LentoPeroDentroDelPlazoTienePreferencia() = runBlocking {
    val (service, _) = service { url -> if (url.startsWith(API)) { delay(100); json(official) } else smn(url) }
    assertEquals(WeatherSource.SMN, service.forecastDay(place, ForecastDay.TODAY, catalog).source)
  }

  @Test fun overlappingReadersShareOneDownloadAndCancelIndependently() = runBlocking {
    withTimeout(3_000) {
      val started = CompletableDeferred<Unit>()
      val canAnswer = CompletableDeferred<Unit>()
      val (service, transport) = service { url ->
        if (url.startsWith(API)) {
          started.complete(Unit)
          canAnswer.await()
        }
        smn(url)
      }
      val leaving = async { service.forecast(4864, refresh = false) }
      started.await()
      val staying = async(start = CoroutineStart.UNDISPATCHED) { service.forecast(4864, refresh = false) }
      leaving.cancelAndJoin()
      canAnswer.complete(Unit)
      val reply = staying.await()
      assertEquals(reply, service.forecast(4864, refresh = false))
      assertEquals(1, transport.count(API))
    }
  }

  @Test fun conWs1EnEnfriamientoNiSeLoPide() = runBlocking {
    val (service, transport) = service { url -> if (url.startsWith(PORTAL)) html(CLOUDFLARE_BLOCK, 403) else smn(url) }
    val first = service.forecastDay(place, ForecastDay.TODAY, catalog)
    assertEquals(WeatherSource.SMN_MODEL, first.source)
    assertEquals(SmnErrorKind.BLOCKED, first.error)
    val requests = transport.count(PORTAL) + transport.count(API)
    val second = service.forecastDay(place, ForecastDay.TOMORROW, catalog)
    assertEquals(WeatherSource.SMN_MODEL, second.source)
    assertEquals(SmnErrorKind.BLOCKED, second.error)
    assertEquals(requests, transport.count(PORTAL) + transport.count(API))
    assertEquals("The model file is shared for 30 minutes", 1, transport.count(OPEN_DATA))
  }

  @Test fun siFallanAmbasRespondeOpenMeteoConLasCoordenadasDelLugar() = runBlocking {
    val (service, transport) = service { url ->
      when {
        url.startsWith(OPEN_METEO) -> json(daily)
        else -> html(SMN_OUTAGE_503, 503)
      }
    }
    val reply = service.forecastDay(place, ForecastDay.TOMORROW, catalog)
    assertEquals(WeatherSource.OPEN_METEO, reply.source)
    assertEquals(SmnErrorKind.UNAVAILABLE, reply.error)
    val card = reply.display!!
    assertEquals("máx. ${InfoAnswer.celsius("31,5")}", card.headline)
    assertEquals("Open-Meteo (el SMN no está respondiendo)", card.source)
    assertTrue(card.rows.any { it.text == "hasta ${InfoAnswer.percent(40)}" })
    val url = transport.calls.single { it.url.startsWith(OPEN_METEO) }.url
    assertTrue(url, url.contains("latitude=-34.5833&longitude=-58.4833") && url.contains("forecast_days=8") &&
      url.contains("daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code"))
  }

  @Test fun sinNingunaFuenteNoSeInventaNada() = runBlocking {
    val (service, _) = service { url -> if (url.startsWith(OPEN_METEO)) SmnHttpResponse(500, emptyMap(), ByteArray(0)) else html(SMN_OUTAGE_503, 503) }
    val reply = service.forecastDay(place, ForecastDay.TODAY, catalog)
    assertFalse(reply.answered)
    assertEquals(WeatherSource.NONE, reply.source)
    assertNull(reply.display)
  }

  /** 1.106.0: any day comes from the first source that covers it, on one download; a day nobody covers is not another one. */
  @Test fun unDiaCercanoVieneDeLaPrimeraFuenteQueLoCubre() = runBlocking {
    val week = """{"daily":{"time":["2026-12-05","2026-12-11","2026-12-12"],"temperature_2m_max":[29,31,33],
      "temperature_2m_min":[14,19,20],"precipitation_probability_max":[5,40,60],"weather_code":[1,95,3]}}"""
    val (service, transport) = service { if (it.startsWith(OPEN_METEO)) json(week) else smn(it) }
    suspend fun on(day: Int) = service.forecastDay(place, ForecastDay.of(SmnDate(2026, 12, day)), catalog)
    assertEquals(WeatherSource.SMN, on(6).source)
    val model = on(8)
    assertEquals(WeatherSource.SMN_MODEL, model.source)
    assertEquals(SmnDate(2026, 12, 8), model.forecast!!.date)
    assertEquals("Pronóstico del martes 8/12", model.display!!.label)
    assertEquals("mar 8/12 · Capital Federal", model.display.caption)
    assertTrue(model.text, model.text.contains("en Capital Federal, el martes 8/12: mínima"))
    assertEquals(WeatherSource.OPEN_METEO, on(12).source)
    assertEquals(SmnDate(2026, 12, 11), on(11).forecast!!.date)
    assertEquals(1, transport.count(OPEN_METEO))
    assertEquals(1, transport.count(API))
    // The 10th is in no source.
    val nobody = on(10)
    assertFalse(nobody.answered)
    assertNull(nobody.forecast)
    assertTrue(nobody.text, nobody.text.contains("del jueves 10/12"))
  }

  @Test fun elFindeEsSabadoYDomingo() {
    fun days(day: Int) = ForecastDay.WEEKEND.dates(smnTime(2026, 12, day, 10)).map { it.day }
    assertEquals(listOf(5, 6), days(1))
    assertEquals("Today included", listOf(5, 6), days(5))
    assertEquals("Only today", listOf(6), days(6))
    assertEquals(listOf(12, 13), days(7))
    assertEquals(ForecastDay.WEEKEND, ForecastDay.of("weekend"))
    assertEquals("the same command as always", "tomorrow", ForecastDay.TOMORROW.argument)
  }

  @Test fun elDiaSeCalculaEnLaZonaDelSmn() {
    assertEquals(SmnDate(2027, 1, 1), ForecastDay.TOMORROW.date(smnTime(2026, 12, 31, 23, 30)))
    assertEquals(SmnDate(2026, 12, 31), ForecastDay.TODAY.date(smnTime(2026, 12, 31, 23, 30)))
  }

  @Test fun openMeteoDiarioToleraValoresAusentes() {
    val days = OpenMeteoParser.daily(daily)
    assertEquals(listOf(SmnDate(2026, 12, 5), SmnDate(2026, 12, 6)), days.map { it.date })
    assertEquals(BigDecimal("31.5"), days[1].maxCelsius)
    assertNull("null is missing, never zero", days[1].minCelsius)
    assertEquals(40, days[1].rainPercent)
    assertEquals("Tormenta eléctrica", days[1].description)
    val odd = OpenMeteoParser.daily("""{"daily":{"time":["2026-12-05","x"],"temperature_2m_max":["30"],"precipitation_probability_max":[120]}}""")
    assertEquals(1, odd.size)
    assertNull(odd[0].maxCelsius)
    assertNull(odd[0].rainPercent)
  }
}
