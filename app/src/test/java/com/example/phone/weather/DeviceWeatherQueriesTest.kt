package com.example.phone.weather

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.phone.InfoAction
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeviceWeatherQueriesTest {
  private val app = ApplicationProvider.getApplicationContext<Context>()
  private val clock = Clock(smnTime(2026, 11, 20, 12, 40))
  private val policy = WeatherLocationPolicy()
  private var point = WeatherPoint(-31.4, -64.18)
  private var lastCalls = 0
  private var currentCalls = 0
  private var permitted = true
  private var connected = true
  private var elapsed = 0L
  /** While it is not completed, the SMN's current measurements do not arrive. */
  private var measurements: kotlinx.coroutines.CompletableDeferred<Unit>? = null
  private val urls = mutableListOf<String>()
  private val temperature = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)
  private val fix get() = WeatherFix(point, clock.now, approximate = true)

  @Before fun cleanStoredState() {
    File(app.noBackupFilesDir, "weather-location.json").delete()
  }

  private var geocoder: suspend (String) -> SmnHttpResponse = { json("""{"generationtime_ms":0.1}""") }

  private var notified: com.example.phone.nowcast.NowcastState.Notified? = null
  private val asked = mutableListOf<WeatherPoint>()
  /** Where the radar was looked for. */
  private val sought = mutableListOf<WeatherPoint>()

  private var forecast: com.example.phone.nowcast.RainOutlook.Minutes? = null
  /** What the radar adds, each time it is looked at. */
  private var sights: suspend (WeatherPoint, com.example.phone.nowcast.RainOutlook.Minutes?, Boolean) -> com.example.phone.nowcast.RainSighted? = { _, _, _ -> null }

  private fun queries(fallback: WeatherFallback? = null): DeviceWeatherQueries {
    val fake = FakeTransport { url, _ ->
      urls += url
      if (!connected) throw SmnException(SmnErrorKind.NETWORK, "sin conexión")
      when {
        url == SmnOpenDataClient.URL -> { measurements?.await(); ok(fixture("tiepre-20261120.zip"), "application/zip") }
        url.startsWith(PORTAL) -> html(SmnTestSupport.portal(SmnTestSupport.jwt()))
        url == "${API}v1/weather/location/zoom/2" -> json("""[
          {"station_id":5,"location":{"id":19,"name":"Córdoba","province":"Córdoba","coord":{"lat":-31.4,"lon":-64.17}}},
          {"station_id":6,"location":{"id":33,"name":"Rosario","province":"Santa Fe","coord":{"lat":-32.95,"lon":-60.67}}}
        ]""")
        url.startsWith("${API}v1/georef/location/search?name=cordoba") -> json("""[
          {"id":19,"name":"Córdoba","province":"Córdoba","coord":{"lat":-31.4,"lon":-64.17}}
        ]""")
        url.startsWith("https://${OpenMeteoGeocoder.HOST}/") -> geocoder(url)
        url.startsWith("${API}v1/georef/location/search") -> json("""[
          {"id":33,"name":"Rosario","province":"Santa Fe","coord":{"lat":-32.95,"lon":-60.67}}
        ]""")
        url == SmnModelForecastClient.URL -> ok(fixture("pron5d-20261205.zip"), "application/zip")
        url in setOf("${API}v1/forecast/location/19", "${API}v1/forecast/location/33", "${API}v1/forecast/location/4864") -> {
          val id = url.substringAfterLast('/')
          val name = when (id) { "19" -> "Córdoba"; "33" -> "Rosario"; else -> "Capital Federal" }
          json(String(fixture("forecast-4864.unverified.json")).replace("4864", id).replace("Capital Federal", name))
        }
        else -> error("Solicitud inesperada: $url")
      }
    }
    val resolver = WeatherFixResolver(policy, clock::read, { ++elapsed }, { permitted }, { lastCalls++; fix }) {
      currentCalls++
      fix
    }
    return DeviceWeatherQueries(app, SmnWeatherService(fake, clock::read, fallback = fallback), clock::read, policy, resolver,
      minutes = { point, _, _, _ -> asked += point; forecast }, radar = { sought += it }, sighted = { at, minutes, _, wait -> sights(at, minutes, wait) }, noticeOf = { id -> notified.takeIf { id == 5L } }) { connected }
  }

  @Test fun habitualYLocalidadExplicitaNoConsultanAndroid() = runBlocking {
    val weather = queries()
    assertEquals("Buenos Aires", weather.answer(temperature).station)
    assertTrue(weather.answer(temperature.copy(content = "cordoba")).text.contains("Córdoba"))
    assertEquals("Buenos Aires", weather.answer(temperature).station)
    assertEquals(0, lastCalls)
    assertEquals(0, currentCalls)
  }

  /** 1.106.0: a city the SMN does not have, from Open-Meteo, on its own date; the habitual one stays Argentine. */
  @Test fun unaCiudadDelExteriorUsaOpenMeteoYSuFecha() = runBlocking {
    // 20/11, 22:40 in Buenos Aires is already the 21st in Madrid.
    clock.now = smnTime(2026, 11, 20, 22, 40)
    geocoder = { json("""{"results":[{"name":"Madrid","latitude":40.4165,"longitude":-3.70256,"feature_code":"PPLC","country_code":"ES","population":3255944,"country":"España"},
      {"name":"Madrid","latitude":4.73,"longitude":-74.26,"feature_code":"PPLA2","country_code":"CO","population":135000,"country":"Colombia"}]}""") }
    val asked = mutableListOf<WeatherPoint>()
    val openMeteo = object : WeatherFallback {
      override suspend fun weather(point: WeatherPoint) = FallbackWeather(clock.now, java.math.BigDecimal(9), null, emptyList(),
        utcOffsetSeconds = 3600, timezone = "Europe/Madrid").also { asked += point }
      override suspend fun daily(point: WeatherPoint) = (21..28).map { day ->
        OpenMeteoDay(SmnDate(2026, 11, day), java.math.BigDecimal(day), java.math.BigDecimal(1), 10, "Cubierto", 3600) }
    }
    val weather = queries(openMeteo)
    val now = weather.answer(temperature.copy(content = "madrid"))
    assertTrue(now.text, now.answered && "Madrid, España" in now.text)
    assertNull("Nunca se ofrece como habitual", now.display?.weatherLocation?.explicitPlace)
    assertEquals(WeatherSource.OPEN_METEO, now.source)
    assertEquals(SmnDate(2026, 11, 21), weather.answer(WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY, "madrid")).forecast?.date)
    assertEquals(SmnDate(2026, 11, 22), weather.answer(WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW, "madrid")).forecast?.date)
    assertEquals(SmnDate(2026, 11, 28), weather.answer(WeatherIntentParser.forecastCommand("2026-11-28", "madrid")).forecast?.date)
    assertEquals(setOf(WeatherPoint(40.4165, -3.70256)), asked.toSet())
    // The coordinates are kept: another start does not search again.
    geocoder = { error("Ya estaba guardada") }
    assertTrue(queries(openMeteo).answer(temperature.copy(content = "madrid")).answered)
    assertNull(weather.saveHome("madrid"))
    assertTrue("Córdoba" in weather.answer(temperature.copy(content = "cordoba")).text)
    assertTrue(urls.none { OpenMeteoGeocoder.HOST in it && "cordoba" in it })
  }

  @Test fun noEncontrarUnaCiudadNoEsLoMismoQueNoTenerConexion() = runBlocking {
    val weather = queries()
    assertTrue(weather.answer(temperature.copy(content = "madrit")).text.contains("No encontré «Madrit»"))
    geocoder = { throw SmnException(SmnErrorKind.NETWORK, "sin conexión") }
    assertTrue(weather.answer(temperature.copy(content = "oslo")).text.contains("No hay conexión"))
    connected = false
    assertTrue(queries().answer(temperature.copy(content = "berlin")).text.contains("No hay conexión"))
  }

  @Test fun viajeCambiaDeProvinciaYElVencimientoSobreviveAlReinicio() = runBlocking {
    val weather = queries()
    weather.answer(WeatherIntentParser.locationCommand("adaptive"))
    weather.answer(WeatherIntentParser.locationCommand("travel", "60"))
    point = WeatherPoint(-32.95, -60.67)
    assertEquals("Rosario", weather.answer(temperature).station)
    assertEquals("Viaje", queries().answer(WeatherIntentParser.locationCommand("status")).display?.weatherLocation?.mode)
    clock.now += 60_000
    assertEquals("Adaptativo", queries().answer(temperature).display?.weatherLocation?.mode)
    assertEquals("Buenos Aires", queries().answer(WeatherIntentParser.locationCommand("habitual")).station)
  }

  @Test fun actualizacionPuntualYRespaldoNoMezclanLocalidades() = runBlocking {
    val weather = queries()
    weather.answer(WeatherIntentParser.locationCommand("adaptive"))
    val updated = weather.answer(WeatherIntentParser.locationCommand("refresh"))
    assertEquals(1, currentCalls)
    assertNotNull(updated.station)
    connected = false
    permitted = false
    val requestsBeforeOffline = urls.size
    val offline = queries().answer(temperature)
    assertEquals(requestsBeforeOffline, urls.size)
    assertTrue(offline.text, offline.text.contains("Ubicación actual sin verificar") && offline.text.contains("Último dato guardado"))
    assertEquals(updated.station, offline.station)
    permitted = true
    point = WeatherPoint(-32.95, -60.67)
    val otherProvince = queries().answer(temperature)
    assertFalse(otherProvince.text, otherProvince.text.contains("Último dato guardado"))
    assertNull(otherProvince.station)
  }

  @Test fun pronosticoResuelveLaLocalidadSinEnviarCoordenadas() = runBlocking {
    val weather = queries()
    val rain = PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)
    weather.answer(WeatherIntentParser.locationCommand("travel"))
    val first = weather.answer(rain)
    assertTrue(first.text, first.text.contains("Córdoba"))
    val before = lastCalls
    val explicit = weather.answer(rain.copy(content = "rosario, santa fe"))
    assertTrue(explicit.text, explicit.text.contains("Rosario"))
    assertEquals(before, lastCalls)
    assertEquals("Viaje", explicit.display?.weatherLocation?.mode)
    assertTrue(urls.any { it.endsWith("/forecast/location/19") })
    assertTrue(urls.any { it.endsWith("/forecast/location/33") })
    assertFalse(urls.toString(), urls.any { it.contains("-31.4") || it.contains("-64.18") })
  }

  @Test fun condicionesDeInstinctUsanUnaUbicacionRecienteSinPedirUnaNueva() = runBlocking {
    val weather = queries()
    weather.answer(WeatherIntentParser.locationCommand("adaptive"))
    assertNotNull(weather.currentTemperature())
    assertEquals(0, currentCalls)
    permitted = false
    assertNull(weather.currentTemperature())
    assertEquals(0, currentCalls)
  }

  @Test fun guardarHabitualEsUnaAccionExplicitaQueViajeNoSobrescribe() = runBlocking {
    val weather = queries()
    val saved = weather.answer(WeatherIntentParser.locationCommand("save_home", "cordoba"))
    assertTrue(saved.text, saved.answered)
    assertTrue(weather.answer(temperature).station.orEmpty().startsWith("Córdoba"))
    point = WeatherPoint(-32.95, -60.67)
    assertEquals("Rosario", weather.answer(WeatherIntentParser.locationCommand("travel")).station)
    assertTrue(queries().answer(WeatherIntentParser.locationCommand("end")).station.orEmpty().startsWith("Córdoba"))
  }

  /** 1.105.0: the general questions end in one card, whose readings the cover gets; a new home moves them all. */
  @Test fun unaSolaTarjetaYLaPortadaRecibeSusLecturas() = runBlocking {
    val weather = queries()
    weather.saveHome("cordoba, cordoba")
    val moved = weather.locationUpdates.value
    assertTrue("Saving the home locality moves the cover", moved > 0)
    val heard = mutableListOf<Pair<PhoneCommand.Platform, SmnWeatherReply>>()
    val listener = launch(Dispatchers.Unconfined) { weather.answers.collect { heard += it } }
    val today = WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY)
    val cards = listOf(temperature, temperature.copy(argument = WeatherIntentParser.FEELS_LIKE), today).map { weather.cards(it).toList().last().display!! }
    listener.cancel()
    cards.forEach {
      assertEquals("Clima", it.label)
      assertEquals(cards[0].headline to cards[0].caption, it.headline to it.caption)
      assertEquals(cards[0].rows.map { row -> row.lead to row.text }, it.rows.map { row -> row.lead to row.text })
      assertEquals(cards[0].source, it.source)
    }
    assertTrue(heard.map { it.first }.containsAll(listOf(temperature, today, WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW))))
    val cover = heard.last { it.first == temperature }.second
    assertTrue(cards[0].caption, cards[0].caption!!.endsWith(cover.place!!))
    // A particular question keeps its own answer, once.
    assertEquals(1, weather.cards(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "hourly")).toList().size)
  }

  /** 1.105.0, on holiday: every reading says the same place, and it changes for all of them at once. */
  @Test fun deViajeTodasLasLecturasNombranElMismoLugar() = runBlocking {
    val weather = queries()
    val asked = listOf(temperature, PhoneCommand.Platform(PlatformAction.WEATHER_RAIN),
      WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW))
    suspend fun places() = asked.map { weather.answer(it).place }.distinct()
    assertEquals(1, places().size)
    // «↻ Ubicación» in Habitual used to move only the card on screen.
    val card = weather.cards(WeatherIntentParser.locationCommand("refresh")).toList().last()
    assertEquals("Adaptativo", card.display?.weatherLocation?.mode)
    assertEquals(listOf("Zona de Córdoba"), places())
    assertEquals("Zona de Córdoba", card.place)
    assertTrue(weather.answer(asked[1]).text, weather.answer(asked[1]).text.contains("Zona de Córdoba"))
    // A walk around town changes nothing; another city changes every reading and tells the cover.
    val settled = weather.locationUpdates.value
    point = WeatherPoint(-31.42, -64.2)
    assertEquals(listOf("Zona de Córdoba"), places())
    assertEquals(settled, weather.locationUpdates.value)
    point = WeatherPoint(-32.95, -60.67)
    assertEquals(listOf("Zona de Rosario, Santa Fe"), places())
    assertEquals(settled + 1, weather.locationUpdates.value)
    // The holiday's length is not a place: the card is complete and leads to tomorrow here.
    val holiday = weather.cards(WeatherIntentParser.locationCommand("travel", "604800")).toList().last().display!!
    assertEquals("Viaje", holiday.weatherLocation?.mode)
    assertEquals(WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW),
      (holiday.rows.single { it.lead == "Mañana" }.action as InfoAction.Run).command)
    // Without a verified position, the last place stays: never back home on its own.
    permitted = false
    assertEquals(listOf("Zona de Rosario, Santa Fe"), places())
  }

  /** 1.106.0: another day's card does not wait for the current temperature; it is completed when it arrives. */
  @Test fun laTarjetaDeOtroDiaNoEsperaLaTemperatura() = runBlocking {
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>().also { measurements = it }
    val weather = queries()
    val shown = kotlinx.coroutines.channels.Channel<SmnWeatherReply>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    val card = launch(Dispatchers.Default) { weather.cards(WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW)).collect(shown::send) }
    val first = kotlinx.coroutines.withTimeoutOrNull(5_000) { shown.receive() }
    val early = first?.display?.rows?.map { it.lead }
    gate.complete(Unit)
    card.join()
    assertNotNull("The card waited for the temperature", first)
    assertFalse("Ahora" in early!!)
    val complete = shown.tryReceive().getOrNull()!!
    assertTrue("Ahora" in complete.display!!.rows.map { it.lead })
    assertEquals(first!!.text, complete.text)
    assertEquals(first.display!!.spoken, complete.display.spoken)
  }

  /** 1.106.0: «en casa» is the saved locality in any mode; a day out of reach never becomes another. */
  @Test fun enCasaYLosOtrosDias() = runBlocking {
    val weather = queries()
    weather.saveHome("cordoba, cordoba")
    weather.answer(WeatherIntentParser.locationCommand("travel"))
    point = WeatherPoint(-32.95, -60.67)
    assertEquals("Zona de Rosario, Santa Fe", weather.answer(temperature).place)
    assertTrue(weather.answer(temperature.copy(content = WeatherIntentParser.HOME)).place!!.contains("Córdoba"))
    assertNull(weather.saveHome(WeatherIntentParser.HOME))
    for (day in listOf("2020-01-01", "2090-01-01")) assertFalse(weather.answer(WeatherIntentParser.forecastCommand(day)).answered)
  }

  @Test fun laLocalidadGuardadaSirveParaElPronosticoYLasCondiciones() = runBlocking {
    val weather = queries()
    assertTrue(weather.saveHome("cordoba, cordoba").orEmpty().contains("Córdoba"))
    assertEquals("Córdoba", weather.answer(temperature).station?.substringBefore(' '))
    // Instinct's conditions read the saved locality, not Capital Federal, without asking Android.
    assertNotNull(weather.currentTemperature())
    val forecast = weather.answer(PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST, WeatherIntentParser.TOMORROW))
    assertTrue(forecast.text, forecast.answered)
    assertEquals(WeatherSource.SMN, forecast.source)
    assertTrue(forecast.display!!.source.orEmpty().contains("Córdoba"))
    assertEquals(WeatherSource.SMN, WeatherSourceLog.last(app)?.source)
    assertEquals(0, lastCalls + currentCalls)
    assertNull("Not an SMN locality", weather.saveHome("ciudad inventada, ningún lado"))
  }

  /** 1.126.0: the first answer does not wait for the radar, the second asks nobody again, and the radar leaves when it is old. */
  @Test fun elRadarCompletaLaMismaTarjeta() = runBlocking {
    var hours = 0
    val weather = queries(object : WeatherFallback {
      override suspend fun weather(point: WeatherPoint) = FallbackWeather(clock.now, java.math.BigDecimal(9), null, emptyList(), utcOffsetSeconds = -10_800).also { hours++ }
      override suspend fun daily(point: WeatherPoint) = emptyList<OpenMeteoDay>()
    })
    val start = clock.now
    val near = com.example.phone.nowcast.RainOutlook.Minutes(List(240) { com.example.phone.nowcast.NowcastSlot(start + it * 60_000L, start + (it + 1) * 60_000L, 0.0, null) }, start, snapshot = start / 1_000)
    forecast = near
    val radar = kotlinx.coroutines.CompletableDeferred<Unit>()
    sights = { _, minutes, wait ->
      if (wait) {
        radar.await()
        com.example.phone.nowcast.RainSighted(clock.now, minutes!!.copy(radar = "ve lluvia", arrival = start + 25 * 60_000L),
          com.example.phone.nowcast.RainSight("ve lluvia", start + 25 * 60_000L, null, endsAt = clock.now))
      } else com.example.phone.nowcast.RainSighted(clock.now, minutes, null)
    }
    val shown = kotlinx.coroutines.channels.Channel<SmnWeatherReply>(8)
    val job = launch(Dispatchers.Default) { weather.cards(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument = "start")).collect(shown::send); shown.close() }
    val first = shown.receive()
    assertFalse(first.text, "radar" in first.text)
    radar.complete(Unit)
    val second = shown.receive()
    assertTrue(second.text, "El radar, en cambio, ve llegar lluvia" in second.text)
    assertTrue("the same picture", first.display!!.radar != null && first.display?.radar === second.display?.radar)
    val third = shown.receive()
    assertEquals("what it said leaves with its image", first.text, third.text)
    assertNull("nothing else", shown.receiveCatching().getOrNull())
    job.join()
    assertEquals("nobody is asked again", 1 to 1, asked.size to hours)

    // With nothing new there is one card.
    sights = { _, minutes, _ -> com.example.phone.nowcast.RainSighted(clock.now, minutes, null) }
    assertEquals(1, weather.cards(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument = "start")).toList().size)
  }

  /** 1.118.0: the rain notice is answered for its place, also from another city; when it is not kept any more, that is said. */
  @Test fun elAvisoSeRespondePorSuLugar() = runBlocking {
    val weather = queries(object : WeatherFallback {
      override suspend fun weather(point: WeatherPoint) = FallbackWeather(clock.now, java.math.BigDecimal(9), null, emptyList(), utcOffsetSeconds = -10_800)
      override suspend fun daily(point: WeatherPoint) = emptyList<OpenMeteoDay>()
    })
    val tapped = PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument = WeatherIntentParser.startHere(5))
    val given = WeatherPoint(-32.95, -60.67)
    notified = com.example.phone.nowcast.NowcastState.Notified(given, home = false)
    val far = weather.answer(tapped)
    assertEquals(listOf(given), asked)
    assertEquals("Zona de Rosario, Santa Fe", far.place)
    assertEquals("the radar is the one of there", given, far.display?.radar?.point)
    assertEquals("and is looked for with the rest", listOf(given), sought)
    clock.now += 60_000
    assertFalse("asking again looks for it again", weather.refresh(tapped).display?.radar == far.display?.radar)
    assertTrue(far.display?.weatherLocation?.observationAge, far.display?.weatherLocation?.observationAge.orEmpty().startsWith("Consultado hace 0 min; la fuente no informa"))
    assertTrue(far.display?.source, "datos de las" !in far.display?.source.orEmpty() && "consultado a las" in far.display?.source.orEmpty())
    assertTrue(far.text, far.text.startsWith(DeviceWeatherQueries.NOTICE_ELSEWHERE))
    point = WeatherPoint(-32.951, -60.671)
    assertFalse(weather.answer(tapped).text.contains("lugar del aviso"))
    notified = null
    val forgotten = weather.answer(tapped)
    assertEquals(point, asked.last())
    assertTrue(forgotten.text, forgotten.text.contains(DeviceWeatherQueries.NOTICE_FORGOTTEN))
  }
}
