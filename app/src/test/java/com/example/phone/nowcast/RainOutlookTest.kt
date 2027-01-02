package com.example.phone.nowcast

import com.example.phone.InfoAnswer
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.FallbackWeather
import com.example.phone.weather.HourlyAsk
import com.example.phone.weather.OpenMeteoDay
import com.example.phone.weather.OpenMeteoHour
import com.example.phone.weather.SmnDate
import com.example.phone.weather.SmnErrorKind
import com.example.phone.weather.SmnException
import com.example.phone.weather.SmnTransport
import com.example.phone.weather.SmnWeatherService
import com.example.phone.weather.WeatherFallback
import com.example.phone.weather.WeatherPlace
import com.example.phone.weather.WeatherPoint
import com.example.phone.weather.WeatherSource
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «¿Cuándo llueve?» and «¿Cuándo para?» with Rainbow's minutes and Open-Meteo's hours (1.111.0). JVM only. */
class RainOutlookTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(hour: Int, minute: Int = 0, day: Int = 29) = LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
  private val now = at(14, 10)

  private fun slots(rate: (Int) -> Double?) = List(240) { NowcastSlot(now + it * MINUTE, now + (it + 1) * MINUTE, rate(it), null) }
  private fun rain(from: Int, until: Int = 240, mm: Double = 0.5) = slots { if (it in from until until) mm else 0.0 }
  private val dry = slots { 0.0 }

  /** 48 hours from 14:00; the chance of rain by hours from then. */
  private fun hours(offset: Int? = -10_800, chance: (Int) -> Int?) = FallbackWeather(now, BigDecimal.TEN, null, emptyList(),
    hours = List(48) { OpenMeteoHour(at(14) + it * 60 * MINUTE, chance(it), chance(it)?.let { p -> if (p >= 50) BigDecimal.ONE else BigDecimal.ZERO }, null, null, null) },
    utcOffsetSeconds = offset, fetchedAtMillis = now)
  private val calm = hours { 5 }

  private fun answer(slots: List<NowcastSlot>, stop: Boolean = false, weather: FallbackWeather? = calm, days: List<OpenMeteoDay>? = null,
    place: String? = null, minutes: RainOutlook.Minutes = RainOutlook.Minutes(slots, now, snapshot = now / 1_000)) =
    RainOutlook.answer(stop, minutes, RainOutlook.read(slots, now)!!, weather, days, place ?: "Zona de Córdoba", place != null, now)
  private fun said(answer: InfoAnswer) = answer.spoken.replace(InfoAnswer.NBSP, " ")
  private fun row(answer: InfoAnswer, lead: String) = answer.rows.firstOrNull { it.lead == lead }?.text?.replace(InfoAnswer.NBSP, " ")

  @Test fun `the farther the rain the less precise the answer`() {
    for ((from, expected) in listOf(
      25 to "En unos 25 minutos, cerca de las 14:35. Lluvia débil, unos 40 minutos.",
      28 to "En unos 30 minutos, cerca de las 14:40. Lluvia débil, unos 40 minutos.",
      60 to "En unos 60 minutos, cerca de las 15:10. Lluvia débil, unos 40 minutos.",
      61 to "Cerca de las 15:10. Lluvia débil, unos 40 minutos.",
      88 to "Cerca de las 15:40. Lluvia débil, unos 40 minutos.",
      120 to "Cerca de las 16:10. Lluvia débil, unos 40 minutos.",
      121 to "Entre las 16 y las 17. Lluvia débil, unos 40 minutos.",
    )) assertEquals(expected, said(answer(rain(from, from + 40))))
    assertEquals("a longer rain has its end", "En unos 25 minutos, cerca de las 14:35. Lluvia moderada. Pararía cerca de las 16:10.",
      said(answer(rain(25, 115, mm = 4.0))))
    val card = answer(rain(25, 65))
    assertEquals(listOf("Desde" to "~14:35", "Hasta" to "~15:20", "Después" to "seco al menos hasta las 18:10", "Intensidad" to "débil", "Cantidad" to "0,3 mm"),
      card.rows.map { it.lead to it.text.replace(InfoAnswer.NBSP, " ") })
    assertEquals("Rainbow Weather, datos de las 14:10", card.source)
  }

  @Test fun `it says when it stops only when the data shows it`() {
    assertEquals("Ya está lloviendo. Pararía en unos 20 minutos, cerca de las 14:30.", said(answer(rain(0, 20))))
    assertEquals("Pararía en unos 20 minutos, cerca de las 14:30.", said(answer(rain(0, 20), stop = true)))
    assertEquals("a pause of fourteen minutes is not the end", "Pararía cerca de las 15:20.",
      said(answer(slots { if (it < 20 || it in 34 until 70) 0.5 else 0.0 }, stop = true)))
    val open = answer(rain(0), stop = true)
    assertEquals("Sigue al menos hasta las 18:10.", said(open))
    assertEquals("al menos 2 mm", row(open, "Cantidad"))
    assertEquals("Ahora no llueve. Empezaría en unos 25 minutos, cerca de las 14:35, y duraría unos 40 minutos.", said(answer(rain(25, 65), stop = true)))
    assertEquals("Ahora no llueve. Empezaría cerca de las 15:40, y pararía entre las 17 y las 18.", said(answer(rain(90, 200), stop = true)))
  }

  @Test fun `missing minutes are neither dry nor an end`() {
    val gap = answer(slots { when (it) { in 0 until 20 -> 0.5; in 20 until 30 -> null; else -> 0.0 } }, stop = true)
    assertEquals("No hay datos suficientes para decir cuándo para.", said(gap))
    assertNull(row(gap, "Cantidad"))
    assertNull(gap.headline)
    // The data ends in the middle of the rain.
    assertEquals("Sigue al menos hasta las 15:10.", said(answer(slots { if (it < 60) 0.5 else null }, stop = true)))
    assertEquals(RainOutlook.End.Unknown, (RainOutlook.read(slots { if (it < 50) 0.0 else if (it < 57) 0.5 else null }, now) as RainOutlook.Ahead.Rain).end)
    // Dry only as far as it is known.
    assertEquals(RainOutlook.Ahead.Dry(now + 90 * MINUTE), RainOutlook.read(slots { if (it < 90) 0.0 else null }, now))
    assertTrue(said(answer(slots { if (it < 60) 0.0 else null })).startsWith("En la próxima hora, no."))
    assertNull(RainOutlook.read(slots { if (it < 40) 0.0 else null }, now))
    assertNull(RainOutlook.read(slots { null }, now))
  }

  @Test fun `after four dry hours Open-Meteo says when`() {
    val evening = answer(dry, weather = hours { if (it in 6..8) 60 else 5 })
    assertEquals("En las próximas 4 horas, no. Después, es probable entre las 19 y las 21 (60 %).", said(evening))
    assertTrue(evening.source!!, evening.source!!.contains("Open-Meteo"))
    val against = answer(dry, weather = hours { if (it == 2) 60 else 5 })
    assertEquals("Rainbow no ve lluvia en las próximas 4 horas, pero Open-Meteo la da como probable cerca de las 16 (60 %).", said(against))
    assertNull("two sources, no single datum", against.headline)
    assertNull(against.weatherCondition)
    assertTrue("a two-hour span would go back into the dry hours",
      said(answer(dry, weather = hours { if (it == 4) 60 else 5 })).contains("Después, es probable alrededor de las 18 (60 %)."))
    assertTrue(said(answer(dry, weather = null)).contains("Open-Meteo no dio datos"))
  }

  @Test fun `beyond two days there is a day and never an hour`() {
    fun day(number: Int, percent: Int?) = OpenMeteoDay(if (number > 31) SmnDate(2027, 1, number - 31) else SmnDate(2026, 12, number), null, null, percent, null)
    val days = listOf(day(29, 90), day(30, 80), day(31, 20), day(32, 40), day(33, 70), day(34, 90))
    assertEquals("En las próximas 4 horas, no. El primer día con lluvia probable es el sábado 2/1 (70 %), según Open-Meteo.", said(answer(dry, days = days)))
    assertEquals("En las próximas 4 horas, no. Según Open-Meteo, tampoco es probable hasta el viernes 1/1.", said(answer(dry, days = days.take(4))))
    assertEquals("a day without data ends what is known", "En las próximas 4 horas, no. Según Open-Meteo, tampoco es probable hasta el jueves 31/12.",
      said(answer(dry, days = listOf(day(31, 20), day(32, null), day(33, 10)))))
    val alone = RainOutlook.answer(stop = false, calm, days, "Zona de Córdoba", now)
    assertTrue(alone.spoken, said(alone).endsWith("El primer día con lluvia probable es el sábado 2/1 (70 %), según Open-Meteo."))
  }

  @Test fun `a place said by name has its name and its own hour`() {
    // Madrid, four hours ahead of Buenos Aires.
    assertEquals("En Madrid, en unos 25 minutos, cerca de las 18:35. Lluvia débil, unos 40 minutos.",
      said(answer(rain(25, 65), weather = hours(offset = 3_600) { 5 }, place = "Madrid")))
    assertTrue(said(answer(dry, weather = hours { if (it == 2) 60 else 5 }, place = "Rosario")).startsWith("En Rosario, Rainbow no ve lluvia"))
  }

  @Test fun `the radar and the score are rows only when there is something to say`() {
    val here = NowcastPlace.of(WeatherPoint(-34.604, -58.382), home = false)
    fun seen(view: RadarNote.View, minutesAgo: Int = 10, lat: Double = -34.604) = NowcastText.seen(NowcastText.about(NowcastState(
      last = NowcastState.Check(now - minutesAgo * MINUTE, WeatherPoint(lat, -58.382), null),
      radar = RadarNote(now - minutesAgo * MINUTE, "RMA1", view, startAt = now + 25 * MINUTE)), here.point), now, zone)
    assertEquals("a las 14:00 veía llegar lluvia cerca de las 14:35", seen(RadarNote.View.ARRIVAL))
    assertEquals("a las 14:00 no veía lluvia en camino hasta las 14:35", seen(RadarNote.View.DRY))
    assertNull(seen(RadarNote.View.NONE))
    assertNull(seen(RadarNote.View.DRY, minutesAgo = 16))
    assertNull(seen(RadarNote.View.DRY, lat = -34.63))
    fun said(imageAge: Int) = NowcastText.seen(RadarNote(now - 10 * MINUTE, "RMA1", RadarNote.View.DRY, frameAt = now - imageAge * MINUTE), now, zone)
    assertEquals("the time is that of the image", "en la imagen de las 13:45 no veía lluvia en camino hasta las 14:35", said(25))
    assertNull("an image that became too old says nothing, though the check is recent", said(36))
    val card = answer(dry, minutes = RainOutlook.Minutes(dry, now, seen(RadarNote.View.DRY), "acertó 14 de 18 (78 %)", snapshot = now / 1_000))
    assertEquals("a las 14:00 no veía lluvia en camino hasta las 14:35", row(card, "Radar"))
    assertEquals("acertó 14 de 18 (78 %)", row(card, "Aciertos"))
    assertTrue(card.source!!, card.source!!.endsWith("radar SINARAME"))
  }

  @Test fun `each source answers when the other does not`() = runBlocking<Unit> {
    var openMeteo: FallbackWeather? = calm
    val service = SmnWeatherService(SmnTransport { _, _, _ -> error("no SMN request") }, { now }, fallback = object : WeatherFallback {
      override suspend fun weather(point: WeatherPoint) = openMeteo ?: throw SmnException(SmnErrorKind.NETWORK, "caído")
    })
    val here = WeatherPlace("Zona de Córdoba", WeatherPoint(-31.4, -64.18))
    suspend fun ask(slots: List<NowcastSlot>?, place: WeatherPlace = here) = service.hourlyRain(place, HourlyAsk.Start, refresh = true) {
      slots?.let { RainOutlook.Minutes(it, now, snapshot = now / 1_000) }
    }
    assertTrue(ask(rain(25, 65)).text.startsWith("En unos 25 minutos"))
    val without = ask(null)
    assertEquals(WeatherSource.OPEN_METEO, without.source)
    assertTrue(without.text, without.text.startsWith("Según Open-Meteo, no es probable que llueva"))
    assertEquals("a forecast that says nothing is no answer", without.text, ask(slots { null }).text)
    assertEquals(without.text, service.hourlyRain(here, HourlyAsk.Start, refresh = true) { error("roto") }.text)
    openMeteo = null
    assertTrue(ask(rain(25, 65)).let { it.answered && it.source == null })
    assertFalse(ask(null).answered)
    assertFalse("abroad only Open-Meteo knows the local time", ask(rain(25, 65), here.copy(abroad = true)).answered)
  }

  @Test fun `a dry answer is no surer than its data`() {
    fun told(snapshot: Long?) = said(answer(dry, minutes = RainOutlook.Minutes(dry, now, snapshot = snapshot)))
    assertTrue(told((now - 10 * MINUTE) / 1_000), "no." in told((now - 10 * MINUTE) / 1_000))
    for (snapshot in listOf(null, (now - 45 * MINUTE) / 1_000)) assertFalse(told(snapshot), told(snapshot).startsWith("En las próximas 4 horas, no."))
    assertTrue(told(null), told(null).startsWith("Rainbow no marca lluvia en las próximas 4 horas, pero no se sabe de qué hora son sus datos."))
  }

  @Test fun `the forecast of a notice that is too old is not told as a current one`() {
    val card = answer(rain(25, 65), minutes = RainOutlook.Minutes(rain(25, 65), now, snapshot = (now - 45 * MINUTE) / 1_000, trust = NowcastConfidence.Trust(NowcastConfidence.HIGH)))
    assertEquals("Con datos de las 13:25, que ya no son actuales: en unos 25 minutos, cerca de las 14:35. Lluvia débil, unos 40 minutos.", said(card))
    assertEquals("de las 13:25: ya no son actuales", row(card, "Datos"))
    assertEquals(null to null, card.headline to row(card, "Confianza"))
    assertEquals("Rainbow Weather, datos de las 13:25", card.source)
    assertEquals("Rainbow Weather, consultado a las 14:10", answer(rain(25, 65), minutes = RainOutlook.Minutes(rain(25, 65), now)).source)
  }
}
