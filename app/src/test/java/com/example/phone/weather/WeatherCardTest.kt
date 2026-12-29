package com.example.phone.weather

import com.example.phone.InfoAction
import com.example.phone.InfoAnswer
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Today's and tomorrow's card (1.105.0): the same numbers and words whatever was asked; only the sentence changes. */
class WeatherCardTest {
  private val temperature = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)
  private val feelsAsked = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE)
  private val todayAsked = WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY)
  private val tomorrowAsked = WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW)

  private val now = run {
    val row = SmnCurrentObservation("Buenos Aires", smnTime(2026, 12, 28, 14), BigDecimal("27.6"), FeelsLike.Value(BigDecimal("28.2")), "Algo nublado")
    val card = SmnWeatherText.temperatureAnswer(row, false)
    SmnWeatherReply(card.spoken, true, card, row.observedAtMillis, row.stationName, WeatherSource.SMN,
      reading = CurrentReading(row.temperatureCelsius, BigDecimal("28.2"), row.description), place = "Capital Federal")
  }

  private fun forecast(day: ForecastDay, date: Int, min: String?, max: String, rain: RainProbability, source: WeatherSource = WeatherSource.SMN): SmnWeatherReply {
    val value = DayForecast(SmnDate(2026, 12, date), source, "Ciudad de Buenos Aires", minCelsius = min?.let(::BigDecimal),
      maxCelsius = BigDecimal(max), description = "Nublado", issuedAtMillis = 0,
      slots = listOf(DaySlot(SmnPeriod.NIGHT, BigDecimal("22"), BigDecimal("22"), "Cubierto", rain)))
    val card = SmnWeatherText.forecastAnswer(value, day, smnTime(2026, 12, 28, 14))
    return SmnWeatherReply(card.spoken, true, card, 0, source = source, forecast = value, place = "Capital Federal")
  }

  private val today = forecast(ForecastDay.TODAY, 28, "17.5", "30.4", RainProbability.Range(10, 40))
  private val tomorrow = forecast(ForecastDay.TOMORROW, 29, "18", "26", RainProbability.Exact(0))
  private val parts = WeatherCard.Parts(now, today, tomorrow)

  @Test fun everyGeneralQuestionShowsTheSameCard() {
    assertTrue("The rain keeps its card", !WeatherCard.covers(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)))
    val feels = SmnWeatherReply("La sensación térmica es de 28,2.", true, source = WeatherSource.SMN)
    val cards = listOf(temperature to now, feelsAsked to feels, todayAsked to today).map { (asked, reply) -> WeatherCard.build(asked, reply, parts) }
    val card = cards[0].display!!
    assertEquals("Clima", card.label)
    assertEquals(InfoAnswer.celsius("28"), card.headline)
    assertEquals("Algo nublado · Capital Federal", card.caption)
    assertEquals(listOf("Sensación térmica", "Hoy", "Esta noche", "Mañana"), card.rows.map { it.lead })
    assertEquals(WeatherCard.dayText(today.forecast!!, sky = false), card.rows[1].text)
    assertEquals(WeatherCard.dayText(tomorrow.forecast!!), card.rows[3].text)
    assertEquals(tomorrowAsked, (card.rows[3].action as InfoAction.Run).command)
    assertEquals("SMN · medición de las 14:00 (${InfoAnswer.celsius("27,6")}) · pronóstico: SMN", card.source)
    cards.forEach { assertEquals(card.copy(spoken = ""), it.display!!.copy(spoken = "")) }
    // What was asked is what is said.
    assertEquals(now.text, card.spoken)
    assertEquals(feels.text, cards[1].text)
    assertEquals("Ahora hay 27,6 grados. ${today.text}", cards[2].display!!.spoken)
  }

  @Test fun tomorrowIsTheSameCardWithTomorrowFirst() {
    val card = WeatherCard.build(tomorrowAsked, tomorrow, parts).display!!
    assertEquals(InfoAnswer.celsius("18–26"), card.headline)
    assertEquals("mar 29/12 · Capital Federal", card.caption)
    assertEquals(listOf("A la noche", "Ahora", "Hoy"), card.rows.map { it.lead })
    assertEquals(InfoAnswer.celsius("28"), card.rows[1].text)
    assertEquals(todayAsked, (card.rows[2].action as InfoAction.Run).command)
  }

  /** 1.106.0: tomorrow's card with another day, named with its date. */
  @Test fun anotherDayAndTheWeekendNameTheirDates() {
    val saturday = ForecastDay.of(SmnDate(2027, 1, 2))
    val reply = forecast(ForecastDay.TODAY, 28, "19", "31", RainProbability.Range(40, 70)).let { base ->
      base.copy(forecast = base.forecast!!.copy(date = SmnDate(2027, 1, 2))) }
    val card = WeatherCard.build(WeatherIntentParser.forecastCommand(saturday.argument), reply, parts).display!!
    assertEquals("Clima del sábado 2/1", card.label)
    assertEquals(InfoAnswer.celsius("19–31"), card.headline)
    assertEquals("Capital Federal", card.caption)
    assertEquals(listOf("A la noche", "Ahora", "Hoy"), card.rows.map { it.lead })

    val days = listOf(SmnDate(2027, 1, 2) to reply.forecast, SmnDate(2027, 1, 3) to null)
    val answer = SmnWeatherText.weekendAnswer("Capital Federal", days)
    val weekend = SmnWeatherReply(answer.spoken, true, answer, 0, source = WeatherSource.SMN, weekend = days, place = "Capital Federal")
    val both = WeatherCard.build(WeatherIntentParser.forecastCommand("weekend"), weekend, parts).display!!
    assertEquals("Clima del fin de semana", both.label)
    assertEquals(listOf("Sábado 2/1", "Domingo 3/1", "Ahora", "Hoy"), both.rows.map { it.lead })
    assertTrue(both.rows[0].text, both.rows[0].text.endsWith("lluvia hasta ${InfoAnswer.percent(70)}"))
    assertEquals("sin datos publicados", both.rows[1].text)
    assertTrue(both.spoken, both.spoken.startsWith("Según el SMN, en Capital Federal: el sábado 2/1, mínima de 19 grados") && both.spoken.contains("el domingo 3/1, sin datos"))
  }

  @Test fun whatIsMissingIsLeftOutAndAnOldReadingKeepsSayingSo() {
    val alone = WeatherCard.build(temperature, now, WeatherCard.Parts(now)).display!!
    assertEquals(listOf("Sensación térmica"), alone.rows.map { it.lead })
    val noStation = WeatherCard.build(todayAsked, today, WeatherCard.Parts(today = today)).display!!
    assertEquals(InfoAnswer.celsius("18–30"), noStation.headline)
    assertEquals("Ahora" to "sin medición", noStation.rows[0].let { it.lead to it.text })
    val saved = now.copy(source = WeatherSource.SAVED, reading = null)
    assertSame(saved, WeatherCard.build(temperature, saved, parts))
    val failed = SmnWeatherReply("Sin conexión", false, source = WeatherSource.NONE)
    assertSame(failed, WeatherCard.build(todayAsked, failed, parts))
  }

  @Test fun theRainIsAskedApartOnlyWhenTodaysForecastHasNone() {
    assertTrue(!WeatherCard.needsRain(today))
    val model = forecast(ForecastDay.TODAY, 28, "17", "30", RainProbability.Missing, WeatherSource.SMN_MODEL)
    assertTrue(WeatherCard.needsRain(model))
    val rain = SmnWeatherReply("", true, InfoAnswer(InfoAnswer.Kind.RAIN, "Probabilidad de lluvia", "20 %", "entre las 14:00 y las 19:00", spoken = ""),
      source = WeatherSource.OPEN_METEO)
    val card = WeatherCard.build(temperature, now, WeatherCard.Parts(now, model, null, rain)).display!!
    assertEquals("20 %", card.rows.single { it.lead == "Lluvia" }.text)
    assertTrue(card.source!!.endsWith("pronóstico: Modelo del SMN"))
    assertNull(card.rows.firstOrNull { it.lead == "Mañana" })
  }
}
