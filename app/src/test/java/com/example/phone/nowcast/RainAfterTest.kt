package com.example.phone.nowcast

import com.example.phone.InfoAnswer
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RainOutlook.After
import com.example.phone.nowcast.RainOutlook.Doubts
import com.example.phone.weather.FallbackWeather
import com.example.phone.weather.OpenMeteoHour
import com.example.phone.weather.WeatherPoint
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What comes after a rain that stops: a dry window, a pause or nothing that can be said (1.120.0). JVM only. */
class RainAfterTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, 29, hour, minute).atZone(zone).toInstant().toEpochMilli()
  private val now = at(14, 10)
  private fun slots(rate: (Int) -> Double?) = List(240) { NowcastSlot(now + it * MINUTE, now + (it + 1) * MINUTE, rate(it), null) }
  /** It rains for twenty minutes and comes back [dry] minutes later. */
  private fun back(dry: Int) = slots { if (it < 20 || it >= 20 + dry) 1.0 else 0.0 }
  private fun after(slots: List<NowcastSlot>, doubts: Doubts = Doubts()) = RainOutlook.after(RainOutlook.read(slots, now) as RainOutlook.Ahead.Rain, slots, now, doubts)
  private val end = now + 20 * MINUTE

  @Test fun `half an hour is a window and less is a pause`() {
    assertEquals(After.Pause(end, end + 20 * MINUTE), after(back(20)))
    assertEquals(After.Pause(end, end + 29 * MINUTE), after(back(29)))
    assertEquals(After.Dry(end, end + 30 * MINUTE, least = false), after(back(30)))
    assertEquals(After.Dry(end, end + 40 * MINUTE, least = false), after(back(40)))
    assertNull("its end is not known", after(slots { 1.0 }))
  }

  @Test fun `a loose wet minute is not a start`() {
    assertEquals(After.Dry(end, end + 60 * MINUTE, least = false), after(slots { if (it < 20 || it == 50 || it >= 80) 1.0 else 0.0 }))
  }

  @Test fun `where the data ends it is dry at least until then`() {
    assertEquals(After.Dry(end, now + 240 * MINUTE, least = true), after(slots { if (it < 20) 1.0 else 0.0 }))
    assertEquals(After.Dry(end, now + 90 * MINUTE, least = true), after(slots { if (it < 20) 1.0 else if (it < 90) 0.0 else null }))
    assertNull("too little to tell a window from a pause", after(slots { if (it < 20) 1.0 else if (it < 45) 0.0 else null }))
    assertEquals("rain just at the end", After.Dry(end, now + 237 * MINUTE, least = true), after(slots { if (it < 20 || it >= 237) 1.0 else 0.0 }))
  }

  @Test fun `a gap that may hide a start says nothing`() {
    assertNull(after(slots { if (it < 20) 1.0 else if (it in 60 until 70) null else 0.0 }))
    assertEquals("a short one hides none", After.Dry(end, now + 240 * MINUTE, least = true), after(slots { if (it < 20) 1.0 else if (it in 60 until 64) null else 0.0 }))
  }

  @Test fun `old data, a radar or Open-Meteo against it leave it unsaid`() {
    assertNull(after(back(60), Doubts(stale = true)))
    assertNull(after(back(60), Doubts(arrival = end + 30 * MINUTE)))
    assertEquals("the next rain, which is known", After.Dry(end, end + 60 * MINUTE, least = false), after(back(60), Doubts(arrival = end + 62 * MINUTE)))
    // The window goes from 14:30 to 16:30.
    fun chance(hour: Int, percent: Int) = after(back(120), Doubts(hourly = mapOf(at(hour) to percent)))
    assertNull(chance(15, 50))
    assertEquals(After.Dry(end, end + 120 * MINUTE, least = false), chance(15, 49))
    assertEquals("that hour has the rain that ends", After.Dry(end, end + 120 * MINUTE, least = false), chance(14, 90))
    assertEquals("and that one the next", After.Dry(end, end + 120 * MINUTE, least = false), chance(16, 90))
  }

  @Test fun `once it stopped the window is as long as when it began`() {
    val dry = slots { if (it < 15) 0.0 else 1.0 }
    assertEquals(After.Dry(now - 25 * MINUTE, now + 15 * MINUTE, least = false), RainOutlook.after(dry, now - 25 * MINUTE, now))
    assertEquals(After.Pause(now - 5 * MINUTE, now + 15 * MINUTE), RainOutlook.after(dry, now - 5 * MINUTE, now))
  }

  @Test fun `the answers say it`() {
    fun answer(slots: List<NowcastSlot>, minutes: RainOutlook.Minutes = RainOutlook.Minutes(slots, now, snapshot = now / 1_000), percent: Int = 5) =
      RainOutlook.answer(true, minutes, RainOutlook.read(slots, now)!!, FallbackWeather(now, BigDecimal.TEN, null, emptyList(),
        hours = List(48) { OpenMeteoHour(at(14) + it * 60 * MINUTE, percent, null, null, null, null) }, utcOffsetSeconds = -10_800, fetchedAtMillis = now), null, "Zona de Córdoba", false, now)
    fun InfoAnswer.row() = rows.firstOrNull { it.lead == "Después" }?.text?.replace(InfoAnswer.NBSP, " ")
    val window = answer(back(40))
    assertEquals("Pararía en unos 20 minutos, cerca de las 14:30. Después, unos 40 minutos secos.", window.spoken)
    assertEquals("seco hasta ~15:10", window.row())
    val pause = answer(back(20))
    assertEquals("Pararía en unos 20 minutos, cerca de las 14:30. Volvería en unos 40 minutos, cerca de las 14:50.", pause.spoken)
    assertEquals("vuelve ~14:50", pause.row())
    assertEquals("seco al menos hasta las 18:10", answer(slots { if (it < 20) 1.0 else 0.0 }).row())
    assertNull("Open-Meteo gives rain", answer(slots { if (it < 20) 1.0 else 0.0 }, percent = 60).row())
    assertNull("data of forty minutes ago", answer(back(40), RainOutlook.Minutes(back(40), now, snapshot = (now - 40 * MINUTE) / 1_000)).row())
    assertNull("a dry window of unknown age is not promised", answer(back(40), RainOutlook.Minutes(back(40), now)).row())
    assertEquals("that it comes back is said", "vuelve ~14:50", answer(back(20), RainOutlook.Minutes(back(20), now)).row())
  }

  @Test fun `the last check says what the radar was like, and not how old other data is`() {
    val here = NowcastPlace.of(WeatherPoint(-34.604, -58.382), home = false)
    fun doubted(quality: RadarQuality, age: Int) = NowcastText.doubted(RainOutlook.Minutes(back(40), now), NowcastText.about(NowcastState(
      last = NowcastState.Check(now - 5 * MINUTE, here.point, null, snapshot = (now - age * MINUTE) / 1_000),
      radar = RadarNote(now - 5 * MINUTE, "RMA1", RadarNote.View.ARRIVAL, startAt = now + 30 * MINUTE, quality = quality)), here.point), now)
    assertEquals(now + 30 * MINUTE, doubted(RadarQuality.MEDIUM, 10).arrival)
    assertNull(doubted(RadarQuality.LOW, 10).arrival)
    assertNull(doubted(RadarQuality.LOW, 10).snapshot)
    assertNull("its own is not known", doubted(RadarQuality.LOW, 50).snapshot)
  }
}
