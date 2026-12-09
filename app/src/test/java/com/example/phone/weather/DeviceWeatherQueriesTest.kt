package com.example.phone.weather

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import java.io.File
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
  private val urls = mutableListOf<String>()
  private val temperature = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)
  private val fix get() = WeatherFix(point, clock.now, approximate = true)

  @Before fun cleanStoredState() {
    File(app.noBackupFilesDir, "weather-location.json").delete()
  }

  private fun queries(): DeviceWeatherQueries {
    val fake = FakeTransport { url, _ ->
      urls += url
      if (!connected) throw SmnException(SmnErrorKind.NETWORK, "sin conexión")
      when {
        url == SmnOpenDataClient.URL -> ok(fixture("tiepre-20261120.zip"), "application/zip")
        url.startsWith(PORTAL) -> html(SmnTestSupport.portal(SmnTestSupport.jwt()))
        url == "${API}v1/weather/location/zoom/2" -> json("""[
          {"station_id":5,"location":{"id":19,"name":"Córdoba","province":"Córdoba","coord":{"lat":-31.4,"lon":-64.17}}},
          {"station_id":6,"location":{"id":33,"name":"Rosario","province":"Santa Fe","coord":{"lat":-32.95,"lon":-60.67}}}
        ]""")
        url.startsWith("${API}v1/georef/location/search?name=cordoba") -> json("""[
          {"id":19,"name":"Córdoba","province":"Córdoba","coord":{"lat":-31.4,"lon":-64.17}}
        ]""")
        url.startsWith("${API}v1/georef/location/search") -> json("""[
          {"id":33,"name":"Rosario","province":"Santa Fe","coord":{"lat":-32.95,"lon":-60.67}}
        ]""")
        url == SmnModelForecastClient.URL -> ok(fixture("pron5d-20261205.zip"), "application/zip")
        url in setOf("${API}v1/forecast/location/19", "${API}v1/forecast/location/33") -> {
          val id = url.substringAfterLast('/')
          val name = if (id == "19") "Córdoba" else "Rosario"
          json(String(fixture("forecast-4864.unverified.json")).replace("4864", id).replace("Capital Federal", name))
        }
        else -> error("Solicitud inesperada: $url")
      }
    }
    val resolver = WeatherFixResolver(policy, clock::read, { ++elapsed }, { permitted }, { lastCalls++; fix }) {
      currentCalls++
      fix
    }
    return DeviceWeatherQueries(app, SmnWeatherService(fake, clock::read, fallback = null), clock::read, policy, resolver) { connected }
  }

  @Test fun habitualYLocalidadExplicitaNoConsultanAndroid() = runBlocking {
    val weather = queries()
    assertEquals("Buenos Aires", weather.answer(temperature).station)
    assertTrue(weather.answer(temperature.copy(content = "cordoba")).text.contains("Córdoba"))
    assertEquals("Buenos Aires", weather.answer(temperature).station)
    assertEquals(0, lastCalls)
    assertEquals(0, currentCalls)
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

  @Test fun laLocalidadGuardadaSirveParaElPronosticoYLasCondiciones() = runBlocking {
    val weather = queries()
    assertTrue(weather.saveHome("cordoba, cordoba").orEmpty().contains("ordoba"))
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
}
