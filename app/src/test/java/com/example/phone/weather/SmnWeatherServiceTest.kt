package com.example.phone.weather

import com.example.phone.InfoAnswer
import com.example.phone.PercentRange
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import com.example.phone.weather.SmnTestSupport.jwt
import com.example.phone.weather.SmnTestSupport.portal
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The service answering for one place, as the panel asks it through [DeviceWeatherQueries]. */
internal class FixedPlace(private val service: SmnWeatherService, private val place: WeatherPlace) {
  suspend fun answer(command: PhoneCommand.Platform, refresh: Boolean = false): SmnWeatherReply = when (command.action) {
    PlatformAction.WEATHER_TEMPERATURE -> service.temperature(place, command.argument == WeatherIntentParser.FEELS_LIKE, refresh)
    PlatformAction.WEATHER_RAIN -> service.rain(place, refresh)
    else -> error("No es una consulta del SMN")
  }
  suspend fun refresh(command: PhoneCommand.Platform) = answer(command, refresh = true)
  suspend fun currentTemperature() = service.currentTemperature(place)
  suspend fun rainChance() = service.rainChance(place)
  fun window(periods: List<SmnRainPeriod>, now: Long) = service.window(periods, now)
}

/** Capital Federal as the panel resolves it: the «Buenos Aires» station, locality 4864 and its coordinates. */
internal fun capital(station: String = "Buenos Aires") = WeatherPlace("Buenos Aires", WeatherPoint(-34.58333, -58.48333), station, 4864)

class SmnWeatherServiceTest {
  private val zip = fixture("tiepre-20261120.zip")
  private val forecastJson = String(fixture("forecast-4864.unverified.json"), Charsets.UTF_8)
  private val temperature = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)
  private val feelsLike = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE)
  private val rain = PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)

  private fun service(clock: Clock, station: String = "Buenos Aires",
                      forecast: String = forecastJson, fallback: Boolean = false,
                      handler: (suspend (String) -> SmnHttpResponse)? = null): Pair<FixedPlace, FakeTransport> {
    val transport = FakeTransport { url, _ ->
      handler?.invoke(url) ?: when {
        url.startsWith(OPEN_DATA) -> ok(zip, "application/octet-stream")
        url.startsWith(PORTAL) -> html(portal(jwt("""{"exp":${clock.now / 1000 + 3600}}""")))
        url.startsWith(OPEN_METEO) -> json(OPEN_METEO_SAMPLE)
        else -> json(forecast)
      }
    }
    return FixedPlace(SmnWeatherService(transport, clock::read, Dispatchers.Unconfined,
      fallback = if (fallback) OpenMeteoFallback(transport) else null), capital(station)) to transport
  }

  @Test fun temperaturaConSensacionTermica() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 12, 40)))
    val reply = service.answer(temperature)
    assertTrue(reply.answered)
    assertEquals("Según el SMN, en Buenos Aires hay 28,3 grados (medición de las 12:00). La sensación térmica es de 28,4. Estado del tiempo: Parcialmente nublado.", reply.text)
    assertEquals("Según el SMN, la sensación térmica en Buenos Aires es de 28,4 grados (medición de las 12:00). Estado del tiempo: Parcialmente nublado.", service.answer(feelsLike).text)
  }

  @Test fun noSeCalculaNoSeInventa() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 12, 40)), station = "Aeroparque Buenos Aires")
    assertEquals("Según el SMN, en Aeroparque Buenos Aires hay 25,5 grados (medición de las 12:00). Estado del tiempo: Parcialmente nublado.", service.answer(temperature).text)
    assertEquals("El SMN no calcula la sensación térmica para Aeroparque Buenos Aires en la medición de las 12:00. Estado del tiempo: Parcialmente nublado.", service.answer(feelsLike).text)
  }

  @Test fun unaMedicionDeMasDeTresHorasNoSePresentaComoActual() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 15, 1)))
    val reply = service.answer(temperature)
    assertEquals("La última medición del SMN para Buenos Aires es de hace más de tres horas; no la informo como temperatura actual.", reply.text)
    assertFalse(reply.text.contains("28,3"))
    val (pigue, _) = service(Clock(smnTime(2026, 11, 20, 12, 40)), station = "Pigué")
    assertTrue(pigue.answer(temperature).text.startsWith("La última medición del SMN para Pigué"))
  }

  @Test fun estacionAusenteYBloqueoSeInformanSinReintentar() = runBlocking {
    val (missing, _) = service(Clock(smnTime(2026, 11, 20, 12, 40)), station = "Observatorio Inexistente")
    assertFalse(missing.answer(temperature).answered)
    val (blocked, transport) = service(Clock(smnTime(2026, 11, 20, 12, 40))) { html(CLOUDFLARE_BLOCK, 403) }
    repeat(2) {
      val reply = blocked.answer(temperature)
      assertFalse(reply.answered)
      assertEquals(SmnWeatherText.temperatureFailure, reply.text)
    }
    assertEquals(1, transport.calls.size)
  }

  @Test fun cacheDeCincoMinutosQueNoCruzaLaHoraSiguiente() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 12, 40))
    val (service, transport) = service(clock)
    service.answer(temperature); service.answer(feelsLike)
    assertEquals(1, transport.calls.size)
    clock.now += 4 * 60_000L
    service.answer(temperature)
    assertEquals(1, transport.calls.size)
    clock.now += 2 * 60_000L
    service.answer(temperature)
    assertEquals(2, transport.calls.size)
    clock.now = smnTime(2026, 11, 20, 12, 58)
    service.answer(temperature)
    assertEquals(3, transport.calls.size)
    clock.now = smnTime(2026, 11, 20, 13, 0)
    service.answer(temperature)
    assertEquals("A new hourly file may exist after 13:00", 4, transport.calls.size)
  }

  @Test fun panelYRutinaCompartenLaEstacionHastaQueVenceLaCache() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 12, 40))
    var download = zip
    val (service, transport) = service(clock, station = "BUENOS ÁIRES") {
      ok(download, "application/zip")
    }
    val rows = SmnObservationParser.unzip(zip)
    val firstMatch = rows.lineSequence().first { it.trimStart().startsWith("Buenos Aires;") }
    val revised = firstMatch.replace(";28.3;", ";27.1;")

    assertEquals(InfoAnswer.celsius("28,3"), service.answer(temperature).display?.headline)
    download = stationArchive("$revised\r\n$rows")
    clock.now += 5 * 60_000L - 1
    assertEquals(BigDecimal("28.3"), service.currentTemperature())
    assertEquals(1, transport.count(OPEN_DATA))

    clock.now++
    assertEquals(BigDecimal("27.1"), service.currentTemperature())
    assertEquals(InfoAnswer.celsius("27,1"), service.answer(temperature).display?.headline)
    assertEquals(2, transport.count(OPEN_DATA))
  }

  @Test fun panelYRutinaCompartenLaAusenciaDeEstacionHastaQueVenceLaCache() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 12, 58))
    val rows = SmnObservationParser.unzip(zip)
    var download = stationArchive(rows.lineSequence()
      .filterNot { it.trimStart().startsWith("Buenos Aires;") }.joinToString("\r\n"))
    val (service, transport) = service(clock) { ok(download, "application/zip") }

    assertFalse(service.answer(temperature).answered)
    download = zip
    clock.now = smnTime(2026, 11, 20, 13) - 1
    assertNull(service.currentTemperature())
    assertEquals(1, transport.count(OPEN_DATA))

    clock.now++
    assertEquals(BigDecimal("28.3"), service.currentTemperature())
    assertNotNull(service.answer(temperature).display)
    assertEquals(2, transport.count(OPEN_DATA))
  }

  @Test fun actualizarDescargaLaMedicionMasRecienteConSuDescripcion() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 12, 40))
    val older = "Buenos Aires;20-noviembre-2026;12:00;Parcialmente nublado;10 km;28.3;28.4;46;Oeste 5;1006.2"
    val newer = older.replace("12:00", "12:30").replace("28.3", "27.1")
      .replace("Parcialmente nublado", "Ligeramente nublado")
    var download = stationArchive(older)
    val (service, transport) = service(clock) { ok(download, "application/zip") }

    assertEquals(InfoAnswer.celsius("28,3"), service.answer(temperature).display?.headline)
    download = stationArchive("$older\r\n$newer")
    assertEquals(InfoAnswer.celsius("28,3"), service.answer(temperature).display?.headline)

    val reply = service.refresh(temperature)
    assertEquals(InfoAnswer.celsius("27,1"), reply.display?.headline)
    assertTrue(reply.display!!.rows.contains(InfoAnswer.Row("Estado del tiempo", "Ligeramente nublado")))
    assertTrue(reply.text.contains("Ligeramente nublado"))
    assertEquals(BigDecimal("27.1"), service.currentTemperature())
    assertEquals(2, transport.count(OPEN_DATA))
    assertEquals("no-cache", transport.calls.last().headers["Cache-Control"])
  }

  @Test fun temperaturaSmnSinDescripcionUsaEstadoActualDelRespaldo() = runBlocking {
    val row = "Buenos Aires;20-noviembre-2026;15:00;s/d;10 km;23;No se calcula;46;Oeste 5;1006.2"
    val response = OPEN_METEO_SAMPLE.replace("24.2}", """24.2,"weather_code":2}""")
    val (service, transport) = service(Clock(smnTime(2026, 11, 20, 15, 10)), fallback = true) { url ->
      if (url.startsWith(OPEN_METEO)) json(response) else ok(stationArchive(row), "application/zip")
    }

    val answer = requireNotNull(service.answer(temperature).display)
    assertEquals(InfoAnswer.celsius("23"), answer.headline)
    assertEquals("SMN · medición de las 15:00", answer.source)
    assertEquals(InfoAnswer.WeatherCondition.PARTLY_CLOUDY, answer.weatherCondition)
    assertTrue(answer.rows.any { it.text == "Parcialmente nublado · Open-Meteo, 15:00" })
    assertTrue(answer.spoken.contains("Según Open-Meteo"))
    assertEquals(1, transport.count(OPEN_METEO))
  }

  @Test fun descripcionSmnTienePrioridadSobreElRespaldo() = runBlocking {
    val (service, transport) = service(Clock(smnTime(2026, 11, 20, 12, 40)), fallback = true)
    val answer = requireNotNull(service.answer(temperature).display)
    assertEquals(InfoAnswer.WeatherCondition.PARTLY_CLOUDY, answer.weatherCondition)
    assertEquals(0, transport.count(OPEN_METEO))
  }

  private fun stationArchive(rows: String): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { archive ->
      archive.putNextEntry(ZipEntry("estado_tiempo20261120.txt"))
      archive.write(rows.toByteArray(charset("windows-1252")))
    }
    return output.toByteArray()
  }

  @Test fun ambasFuentesAplicanLosMismosLimitesInclusivosDeTemperatura() = runBlocking {
    val cases = listOf(
      -15 * 60_000L - 1 to false,
      -15 * 60_000L to true,
      3 * 60 * 60_000L to true,
      3 * 60 * 60_000L + 1 to false,
    )
    for ((elapsed, valid) in cases) {
      val (smn, _) = service(Clock(smnTime(2026, 11, 20, 12) + elapsed))
      assertEquals("SMN, $elapsed ms", valid, smn.answer(temperature).display != null)
      assertEquals(if (valid) BigDecimal("28.3") else null, smn.currentTemperature())

      val (backup, _) = openMeteoService(Clock(smnTime(2026, 11, 20, 15) + elapsed), OPEN_METEO_SAMPLE)
      assertEquals("Open-Meteo, $elapsed ms", valid, backup.answer(temperature).display != null)
      assertEquals(valid, backup.answer(feelsLike).display != null)
      assertEquals(if (valid) BigDecimal("24.4") else null, backup.currentTemperature())
    }
  }

  @Test fun laRutinaCompruebaLaHoraAlRecibirLaTemperaturaDeRespaldo() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 18))
    val (service, _) = service(clock, fallback = true) { url ->
      if (url.startsWith(OPEN_METEO)) {
        clock.now++
        json(OPEN_METEO_SAMPLE)
      } else html(SMN_OUTAGE_503, 503)
    }

    assertNull(service.currentTemperature())
  }

  @Test fun lluviaDeRespaldoConservaLosPorcentajesValidosYSusHoras() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 15, 10))
    val response = OPEN_METEO_SAMPLE.replace("[63,71,75,73,62,46]", "[-1,0,12.5,100,120,2.5]")
    val (service, _) = openMeteoService(clock, response)

    val display = checkNotNull(service.answer(rain).display)
    assertEquals(InfoAnswer.percentRange(0, 100), display.headline)
    assertEquals("entre las 16:00 y las 18:00", display.caption)
    assertEquals(PercentRange(100, 100), service.rainChance())
  }

  @Test fun lluviaDeRespaldoAceptaUnCeroPublicado() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 15, 10))
    val response = OPEN_METEO_SAMPLE.replace("[63,71,75,73,62,46]", "[null,-1,0,120,2.5,\"40\"]")
    val (service, _) = openMeteoService(clock, response)

    assertEquals(InfoAnswer.percent(0), service.answer(rain).display?.headline)
    assertEquals(PercentRange(0, 0), service.rainChance())
  }

  @Test fun lluviaDeRespaldoSinHorasValidasEnLaVentanaQuedaSinDato() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 15))
    val response = OPEN_METEO_SAMPLE.replace("[63,71,75,73,62,46]", "[-1,120,12.5,null,100.000000000000000001,100]")
      .replace("2026-11-20T20:00", "2026-11-20T21:00")
    val (service, _) = openMeteoService(clock, response)

    val display = checkNotNull(service.answer(rain).display)
    assertNull(display.headline)
    assertTrue(display.spoken.contains("no hay probabilidad de lluvia publicada"))
    assertNull(service.rainChance())
  }

  private fun openMeteoService(clock: Clock, response: String) = service(clock, fallback = true) { url ->
    if (url.startsWith(OPEN_METEO)) json(response) else html(SMN_OUTAGE_503, 503)
  }

  @Test fun pedidosConcurrentesCompartenUnaDescarga() = runBlocking {
    val gate = CompletableDeferred<Unit>()
    val clock = Clock(smnTime(2026, 11, 20, 12, 40))
    val transport = FakeTransport { _, _ -> gate.await(); ok(zip, "application/octet-stream") }
    val service = FixedPlace(SmnWeatherService(transport, clock::read, Dispatchers.Default), capital())
    val replies = (1..4).map { async(Dispatchers.Default) { service.answer(temperature) } }
    kotlinx.coroutines.delay(50)
    gate.complete(Unit)
    assertTrue(replies.awaitAll().all { it.answered })
    assertEquals(1, transport.calls.size)
  }

  @Test fun lluviaParaLaTardeYLaNoche() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 13)))
    val reply = service.answer(rain)
    assertTrue(reply.answered)
    assertEquals("Según el SMN, en Capital Federal, para esta tarde (12 a 18) hay entre un 40 y un 70 por ciento de probabilidad de precipitaciones. " +
      "Para la noche (18 a 24), entre un 10 y un 40 por ciento.", reply.text)
  }

  @Test fun ceroPublicadoSeDiceComoCero() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 7)))
    assertEquals("En Capital Federal, para esta mañana (6 a 12), el SMN indica un cero por ciento de probabilidad de precipitaciones. " +
      "Para la tarde (12 a 18), entre un 40 y un 70 por ciento.", service.answer(rain).text)
  }

  @Test fun laVentanaQueCruzaLaMedianocheNombraElDiaSiguiente() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 21)))
    assertEquals("Según el SMN, en Capital Federal, para esta noche (18 a 24) hay entre un 10 y un 40 por ciento de probabilidad de precipitaciones. " +
      "Para mañana a la madrugada (0 a 6), entre un cero y un 10 por ciento.", service.answer(rain).text)
  }

  @Test fun sinPorcentajeNoSeDeduceNiSeTrataComoCero() = runBlocking {
    // 21/11 06:00–12:00 has rain06h but no rain_prob_range; 12–18 is null; 18–24 has rain_prob_range null.
    val (service, _) = service(Clock(smnTime(2026, 11, 21, 8)))
    val reply = service.answer(rain)
    assertEquals("El SMN no informa una probabilidad de precipitaciones para Capital Federal en las próximas horas.", reply.text)
    assertFalse(reply.text.contains("cero"))
    assertFalse(reply.text.contains("no va a llover"))
  }

  @Test fun pronosticoViejoBloqueoYCache() = runBlocking {
    val (stale, _) = service(Clock(smnTime(2026, 11, 21, 9, 1)))
    assertFalse(stale.answer(rain).answered)

    val clock = Clock(smnTime(2026, 11, 20, 13))
    val (service, transport) = service(clock)
    service.answer(rain)
    clock.now += 14 * 60_000L
    service.answer(rain)
    assertEquals(1, transport.count(API))
    clock.now += 2 * 60_000L
    service.answer(rain)
    assertEquals(2, transport.count(API))
    service.refresh(rain)
    assertEquals(3, transport.count(API))
    assertEquals("Token reused", 1, transport.count(PORTAL))

    val (blocked, blockedTransport) = service(Clock(smnTime(2026, 11, 20, 13))) { url ->
      if (url.startsWith(PORTAL)) html(CLOUDFLARE_BLOCK, 403) else json(forecastJson)
    }
    repeat(2) { assertEquals(SmnWeatherText.rainFailure, blocked.answer(rain).text) }
    assertEquals(1, blockedTransport.calls.size)

    val (failing, _) = service(Clock(smnTime(2026, 11, 20, 13))) { url ->
      if (url.startsWith(PORTAL)) throw SmnException(SmnErrorKind.TIMEOUT, "lento") else json(forecastJson)
    }
    assertEquals(SmnWeatherText.rainFailure, failing.answer(rain).text)
  }

  @Test fun laVentanaTomaComoMaximoDosBloquesYDescartaLosTerminados() {
    val (service, _) = service(Clock(0))
    val periods = SmnForecastParser.parse(forecastJson, 4864).periods
    val at = smnTime(2026, 11, 20, 17, 59)
    assertEquals(listOf(SmnPeriod.AFTERNOON, SmnPeriod.NIGHT), service.window(periods, at).map { it.period })
    assertEquals(listOf(SmnPeriod.NIGHT), service.window(periods, smnTime(2026, 11, 20, 18)).map { it.period })
    assertTrue(service.window(periods, smnTime(2026, 11, 22, 0)).isEmpty())
  }

  @Test fun conElSmnCaidoRespondeOpenMeteoYReintentaElSmnEnLaProximaConsulta() = runBlocking {
    val clock = Clock(smnTime(2026, 11, 20, 15, 10))
    val (service, transport) = service(clock, fallback = true) { url ->
      if (url.startsWith(OPEN_METEO)) json(OPEN_METEO_SAMPLE) else html(SMN_OUTAGE_503, 503)
    }
    val reply = service.answer(temperature)
    assertTrue(reply.answered)
    assertEquals("Según Open-Meteo (el SMN no está respondiendo), en Buenos Aires hay 24,4 grados (dato de las 15:00). " +
      "La sensación térmica es de 24,2.", reply.text)
    assertEquals("Según Open-Meteo (el SMN no está respondiendo), la sensación térmica en Buenos Aires es de 24,2 grados (dato de las 15:00).",
      service.answer(feelsLike).text)
    assertEquals("An outage is not a block: no cooldown", 2, transport.count(OPEN_DATA))
    assertEquals("Backup cached", 1, transport.count(OPEN_METEO))

    val rainReply = service.answer(rain)
    assertTrue(rainReply.answered)
    assertEquals("Según Open-Meteo (el SMN no está respondiendo), en Buenos Aires entre las 15:00 y las 20:00 la probabilidad " +
      "de lluvia va de un 46 a un 75 por ciento; la más alta es a las 17:00.", rainReply.text)
    assertFalse(rainReply.text.contains("no permitió"))
  }

  @Test fun unaMedicionViejaDelSmnUsaElRespaldo() = runBlocking {
    val (service, _) = service(Clock(smnTime(2026, 11, 20, 15, 30)), fallback = true)
    assertTrue(service.answer(temperature).text.startsWith("Según Open-Meteo"))
  }
}
