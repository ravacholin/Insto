package com.example.ui.screens

import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InicioForecastTest {
  @Test fun updatingOneDayKeepsTheOtherAndRetainsTheLastValidReplyOnFailure() {
    val today = InicioForecast()
    val tomorrow = InicioForecast()
    val reply = SmnWeatherReply("Máxima de 24°", answered = true, source = WeatherSource.SMN)
    val updatedToday = today.received(reply, 100)
    assertNull(tomorrow.reply)
    val failure = updatedToday.received(SmnWeatherReply("Sin conexión", answered = false), 200)
    assertEquals(reply, failure.reply)
    assertEquals("Sin conexión", failure.error)
    assertEquals(200L, failure.completedAt)
    assertNull(failure.received(reply, 300).error)
  }

  @Test fun aSavedReplyIsIdentifiedAsStaleEvenOnTheFirstLoad() {
    val saved = SmnWeatherReply("Último dato guardado", answered = true, source = WeatherSource.SAVED)
    val forecast = InicioForecast().received(saved, 100)
    assertEquals(saved, forecast.reply)
    assertNotNull(forecast.error)
  }
}
