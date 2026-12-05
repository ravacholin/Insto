package com.example.phone.weather

import com.example.phone.InfoAnswer
import com.example.phone.InfoAnswer.Row
import com.example.phone.InfoAnswer.WeatherCondition
import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

/** The panel's layout of an SMN answer: the published number big, the sentence kept word for word for TalkBack. */
class SmnWeatherAnswerTest {
  private val noon = smnTime(2026, 11, 20, 12)
  private val nb = InfoAnswer.NBSP

  private fun observation(feels: FeelsLike) = SmnCurrentObservation("Buenos Aires", noon, BigDecimal("28.3"), feels)

  @Test fun temperaturaGrandeConSensacionEnElDetalle() {
    val observation = observation(FeelsLike.Value(BigDecimal("28.4")))
    val answer = SmnWeatherText.temperatureAnswer(observation, feelsLikeOnly = false)
    assertEquals(InfoAnswer.Kind.TEMPERATURE, answer.kind)
    assertEquals("Temperatura", answer.label)
    assertEquals("28,3$nb°C", answer.headline)
    assertEquals("en Buenos Aires", answer.caption)
    assertEquals(listOf(Row("Sensación térmica", "28,4$nb°C")), answer.rows)
    assertEquals("SMN · medición de las 12:00", answer.source)
    assertEquals(SmnWeatherText.temperature(observation, false), answer.spoken)
  }

  @Test fun sensacionTermicaComoDatoPrincipal() {
    val observation = observation(FeelsLike.Value(BigDecimal("28.4")))
    val answer = SmnWeatherText.temperatureAnswer(observation, feelsLikeOnly = true)
    assertEquals("Sensación térmica", answer.label)
    assertEquals("28,4$nb°C", answer.headline)
    assertEquals(listOf(Row("Temperatura", "28,3$nb°C")), answer.rows)
    assertEquals(SmnWeatherText.temperature(observation, true), answer.spoken)
  }

  @Test fun sinSensacionNoSeInventaUnNumero() {
    val notCalculated = observation(FeelsLike.NotCalculated)
    val only = SmnWeatherText.temperatureAnswer(notCalculated, feelsLikeOnly = true)
    assertNull(only.headline)
    assertEquals(listOf(Row(null, only.spoken)), only.rows)
    assertEquals(listOf(Row("Sensación térmica", "no se calcula")),
      SmnWeatherText.temperatureAnswer(notCalculated, feelsLikeOnly = false).rows)
    assertEquals(listOf(Row("Sensación térmica", "sin dato del SMN")),
      SmnWeatherText.temperatureAnswer(observation(FeelsLike.Missing), feelsLikeOnly = false).rows)
  }

  @Test fun pictogramaSegunLaDescripcionPublicada() {
    val conditions = mapOf(
      "Despejado" to WeatherCondition.CLEAR,
      "Algo nublado" to WeatherCondition.PARTLY_CLOUDY,
      "Mayormente nublado" to WeatherCondition.CLOUDY,
      "Cubierto con chaparrones" to WeatherCondition.RAIN,
      "Tormenta eléctrica con lluvia" to WeatherCondition.THUNDERSTORM,
      "Ráfagas fuertes" to WeatherCondition.WIND,
      "Neblina" to WeatherCondition.FOG,
      "Nieve" to WeatherCondition.SNOW,
      "Estado variable" to null,
      null to null,
    )
    for ((description, expected) in conditions) {
      val observation = observation(FeelsLike.Value(BigDecimal("28.4"))).copy(description = description)
      for (feelsLikeOnly in listOf(false, true)) {
        val answer = SmnWeatherText.temperatureAnswer(observation, feelsLikeOnly)
        assertEquals(description, expected, answer.weatherCondition)
        assertEquals(description, answer.rows.find { it.lead == "Estado del tiempo" }?.text)
      }
    }
  }

  @Test fun deNocheElPictogramaLoSabe() {
    val day = observation(FeelsLike.Value(BigDecimal("28.4"))).copy(description = "Despejado")
    assertFalse(SmnWeatherText.temperatureAnswer(day, feelsLikeOnly = false).weatherAtNight)
    val night = day.copy(observedAtMillis = smnTime(2026, 11, 20, 23))
    assertTrue(SmnWeatherText.temperatureAnswer(night, feelsLikeOnly = false).weatherAtNight)
    assertTrue(SmnWeatherText.temperatureAnswer(night, feelsLikeOnly = true).weatherAtNight)
    val backup = FallbackWeather(smnTime(2026, 11, 20, 2), BigDecimal("19"), null, emptyList(), "Despejado")
    assertTrue(SmnWeatherText.fallbackTemperatureAnswer(backup, feelsLikeOnly = false, place = "Buenos Aires").weatherAtNight)
  }

  @Test fun respaldoDeOpenMeteoDiceLaFuente() {
    val weather = FallbackWeather(smnTime(2026, 11, 20, 15), BigDecimal("24.4"), BigDecimal("24.2"), emptyList())
    val answer = SmnWeatherText.fallbackTemperatureAnswer(weather, feelsLikeOnly = false, place = "Buenos Aires")
    assertEquals("24,4$nb°C", answer.headline)
    assertEquals(listOf(Row("Sensación térmica", "24,2$nb°C")), answer.rows)
    assertEquals("Open-Meteo (el SMN no está respondiendo) · dato de las 15:00", answer.source)
    assertEquals(SmnWeatherText.fallbackTemperature(weather, false, "Buenos Aires"), answer.spoken)
  }

  private fun period(day: Int, period: SmnPeriod, probability: RainProbability): SmnRainPeriod {
    val date = SmnDate(2026, 11, day)
    return SmnRainPeriod(date, period, date.atHour(period.startHour)!!, date.atHour(period.startHour)!! + 6 * 3_600_000L,
      probability, null)
  }

  @Test fun lluviaConElPrimerBloqueGrandeYElSegundoEnElDetalle() {
    val periods = listOf(period(20, SmnPeriod.AFTERNOON, RainProbability.Range(40, 70)),
      period(20, SmnPeriod.NIGHT, RainProbability.Range(10, 40)))
    val answer = SmnWeatherText.rainAnswer("Capital Federal", periods, smnTime(2026, 11, 20, 13))
    assertEquals(InfoAnswer.Kind.RAIN, answer.kind)
    assertEquals("40–70$nb%", answer.headline)
    assertEquals("esta tarde, de 12 a 18 h", answer.caption)
    assertEquals(listOf(Row("esta noche, de 18 a 24 h", "10–40$nb%")), answer.rows)
    assertEquals("SMN · pronóstico para Capital Federal", answer.source)
    assertEquals(SmnWeatherText.rain("Capital Federal", periods, smnTime(2026, 11, 20, 13)), answer.spoken)
  }

  @Test fun ceroPublicadoSeMuestraComoCero() {
    val answer = SmnWeatherText.rainAnswer("Capital Federal",
      listOf(period(20, SmnPeriod.MORNING, RainProbability.Exact(0))), smnTime(2026, 11, 20, 7))
    assertEquals("0$nb%", answer.headline)
  }

  @Test fun sinPorcentajeNoHayNumeroGrande() {
    val missing = SmnWeatherText.rainAnswer("Capital Federal",
      listOf(period(20, SmnPeriod.MORNING, RainProbability.Missing)), smnTime(2026, 11, 20, 7))
    assertNull(missing.headline)
    assertEquals(listOf(Row(null, missing.spoken)), missing.rows)
    // The first block without a number: both blocks go to the rows, never a caption alone.
    val partial = SmnWeatherText.rainAnswer("Capital Federal", listOf(period(20, SmnPeriod.MORNING, RainProbability.Missing),
      period(20, SmnPeriod.AFTERNOON, RainProbability.Exact(30))), smnTime(2026, 11, 20, 7))
    assertNull(partial.headline)
    assertNull(partial.caption)
    assertEquals(listOf(Row("esta mañana, de 6 a 12 h", "sin dato del SMN"), Row("esta tarde, de 12 a 18 h", "30$nb%")), partial.rows)
  }

  @Test fun lluviaDelRespaldoConRangoYHoraMasAlta() {
    val hour = 3_600_000L
    val start = smnTime(2026, 11, 20, 15)
    val weather = FallbackWeather(start, BigDecimal("24"), null, listOf(start to 46, start + 2 * hour to 75, start + 5 * hour to 50))
    val answer = SmnWeatherText.fallbackRainAnswer(weather, "Buenos Aires")
    assertEquals("46–75$nb%", answer.headline)
    assertEquals("entre las 15:00 y las 20:00", answer.caption)
    assertEquals(listOf(Row("La más alta", "75$nb% a las 17:00")), answer.rows)
    assertEquals(SmnWeatherText.fallbackRain(weather, "Buenos Aires"), answer.spoken)
  }

  @Test fun respuestaDeTextoUnaFilaPorLinea() {
    val answer = InfoAnswer.text("Centro de salud", "Todo anda.\n\n  Groq responde.  ")
    assertEquals(listOf(Row(null, "Todo anda."), Row(null, "Groq responde.")), answer.rows)
    assertEquals("Todo anda.\n\n  Groq responde.  ", answer.spoken)
  }
}
