package com.example.phone.nowcast

import com.example.phone.InfoAnswer
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.FallbackWeather
import com.example.phone.weather.HourlyAsk
import com.example.phone.weather.OpenMeteoHour
import com.example.phone.weather.SmnErrorKind
import com.example.phone.weather.SmnException
import com.example.phone.weather.SmnTransport
import com.example.phone.weather.SmnWeatherService
import com.example.phone.weather.WeatherFallback
import com.example.phone.weather.WeatherPlace
import com.example.phone.weather.WeatherPoint
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A question about the rain, completed with the radar (1.126.0). JVM only. */
class RainCompletedTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 14, 10).atZone(zone).toInstant().toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-31.4, -64.18), home = false)
  private fun slots(rate: (Int) -> Double?) = List(240) { NowcastSlot(now + it * MINUTE, now + (it + 1) * MINUTE, rate(it), null) }
  private fun rain(from: Int) = slots { if (it in from until from + 40) 1.0 else 0.0 }
  private fun note(view: RadarNote.View, start: Int = 0, quality: RadarQuality = RadarQuality.HIGH, age: Int = 10) =
    RadarNote(now, "RMA1", view, startAt = if (start > 0) now + start * MINUTE else 0, frameAt = now - age * MINUTE, quality = quality)
  private fun told(slots: List<NowcastSlot>, note: RadarNote?) = NowcastText.doubted(RainOutlook.Minutes(slots, now, snapshot = now / 1_000), note, now).let { minutes ->
    RainOutlook.answer(false, minutes, RainOutlook.read(slots, now)!!, null, null, "Zona de Córdoba", false, now).spoken.replace(InfoAnswer.NBSP, " ") }

  @Test fun `what the sources do not agree on is said`() {
    val dry = note(RadarNote.View.DRY)
    assertTrue(told(slots { 0.0 }, note(RadarNote.View.ARRIVAL, 20)).endsWith("El radar, en cambio, ve llegar lluvia en unos 20 minutos, cerca de las 14:30."))
    assertTrue(told(rain(20), dry).let { "El radar, en cambio, no ve lluvia hasta las 14:45." in it })
    assertFalse("past what it can see it says nothing", "radar" in told(rain(50), dry))
    assertTrue("la ve llegar antes" in told(rain(60), note(RadarNote.View.ARRIVAL, 15)))
    assertFalse("they agree", "radar" in told(rain(25), note(RadarNote.View.ARRIVAL, 20)))
    assertFalse("it cannot be trusted", "radar" in told(slots { 0.0 }, note(RadarNote.View.ARRIVAL, 20, RadarQuality.LOW)))
  }

  @Test fun `the confidence follows the radar of the question`() {
    val forecast = RainOutlook.Minutes(rain(25), now, snapshot = now / 1_000)
    fun trust(note: RadarNote?) = NowcastQuestion.trust(forecast, NowcastState(), here, now, note, emptyMap())
    assertNull("nothing was known", trust(null))
    assertNull(trust(note(RadarNote.View.ARRIVAL, 25, RadarQuality.LOW)))
    val agrees = trust(note(RadarNote.View.ARRIVAL, 25))!!
    assertTrue(NowcastConfidence.Source.RADAR in agrees.also)
    assertTrue("against is less than for", agrees.level.ordinal != trust(note(RadarNote.View.DRY))!!.level.ordinal)
  }

  @Test fun `the radar answers alone only with what it can tell`() = runBlocking<Unit> {
    var hours: FallbackWeather? = null
    val service = SmnWeatherService(SmnTransport { _, _, _ -> error("no SMN request") }, { now }, fallback = object : WeatherFallback {
      override suspend fun weather(point: WeatherPoint) = hours ?: throw SmnException(SmnErrorKind.NETWORK, "caído")
    })
    suspend fun ask(note: RadarNote?): String? {
      var moment: SmnWeatherService.RainMoment? = null
      service.hourlyRain(WeatherPlace("Zona de Córdoba", here.point), HourlyAsk.Start, refresh = true, keep = { moment = it })
      return moment!!.reply(now, sight = RainSight.of(note, now, zone)).takeIf { it.answered }?.text?.replace(InfoAnswer.NBSP, " ")
    }
    assertNull(ask(null))
    assertNull(ask(note(RadarNote.View.ARRIVAL, 20, RadarQuality.LOW)))
    assertEquals("Según el radar, la lluvia llegaría en unos 20 minutos, cerca de las 14:30. El radar no dice con qué intensidad ni cuánto dura.", ask(note(RadarNote.View.ARRIVAL, 20)))
    assertEquals("El radar no ve lluvia en camino hasta las 14:45. Más allá no alcanza a ver.", ask(note(RadarNote.View.DRY)))
    hours = FallbackWeather(now, BigDecimal.TEN, null, emptyList(), hours = List(48) { OpenMeteoHour(now - 10 * MINUTE + it * 60 * MINUTE, 5, BigDecimal.ZERO, null, null, null) },
      utcOffsetSeconds = -10_800, fetchedAtMillis = now)
    assertTrue(ask(note(RadarNote.View.ARRIVAL, 20))!!.let { it.startsWith("Según el radar") && "Open-Meteo" in it })
  }

  @Test fun `what the radar says ends with its image`() {
    val sight = RainSight.of(note(RadarNote.View.ARRIVAL, 20, age = 30), now, zone)!!
    assertEquals("its image is then thirty-five minutes old", now + 5 * MINUTE + 1, sight.endsAt)
    assertNull(RainSight.of(note(RadarNote.View.ARRIVAL, 20, age = 30), sight.endsAt, zone))
  }

  @Test fun `a completed card is the same card`() {
    val first = InfoAnswer.text("¿Cuándo llueve?", "No.")
    val second = first.copy(spoken = "No, pero el radar sí.", completes = first.card)
    val third = first.copy(spoken = "No otra vez.", completes = second.card)
    assertEquals(listOf("No.", "No."), listOf(second.card, third.card))
    assertTrue(second.completes(first) && third.completes(second))
    assertFalse("another question", first.copy().completes(second) || first.completes(null))
  }
}
