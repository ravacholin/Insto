package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.123.0: what a question by hand takes from a forecast and from the last check. */
class NowcastQuestionTest {
  private val now = 1_790_000_000_000L
  private val here = NowcastPlace(WeatherPoint(-34.604, -58.382), home = false)
  private val high = NowcastConfidence.Trust(NowcastConfidence.HIGH)
  private val data = now / 1_000 - 600
  private fun slots(at: Long, start: Int = 30) = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (at + it * MINUTE in now + start * MINUTE until now + (start + 40) * MINUTE) 2.0 else 0.0, null) }
  private val checked = NowcastState(last = NowcastState.Check(now, here.point, now + 30 * MINUTE, snapshot = data, trust = high), print = ForecastPrint.of(slots(now), now))

  private fun trust(snapshot: Long? = data, start: Int = 30, minute: Int = 3, place: NowcastPlace = here, state: NowcastState = checked, fetched: Long = now + minute * MINUTE) =
    NowcastQuestion.trust(RainOutlook.Minutes(slots(fetched, start), fetched, snapshot = snapshot), state, place, now + minute * MINUTE)

  @Test fun `the confidence of the last check is of its place, its rain and its forecast`() {
    assertEquals("the forecast of the check itself", high, trust(fetched = now))
    assertEquals("asked again, and the same", high, trust())
    assertEquals("without its date, the same minute by minute", high, trust(snapshot = null))
    assertNull("newer data, even if it says the same", trust(snapshot = data + 600))
    assertNull("the same rain, told otherwise", trust(snapshot = null, start = 42))
    assertNull("another rain", trust(start = 90))
    assertNull("another place", trust(place = NowcastPlace(WeatherPoint(-34.70, -58.382), home = false)))
    assertNull("half an hour later", trust(minute = 26))
    assertNull("nobody said it", trust(state = NowcastState()))
  }

  @Test fun `how old the data is counts when it answers, also if it was kept`() {
    val forecast = RainOutlook.Minutes(slots(now), now, snapshot = now / 1_000 - 28 * 60)
    fun answers(minute: Int, tapped: Boolean = false, of: RainOutlook.Minutes = forecast) = NowcastQuestion.answers(of, tapped, now + minute * MINUTE)
    assertEquals(listOf(true, false), listOf(answers(0), answers(4)))
    assertEquals("the notice has its own", true, answers(4, tapped = true))
    assertEquals("an unknown age is not an old one", true, answers(4, of = forecast.copy(snapshot = null)))
    assertNull(NowcastQuestion.trust(forecast, checked.copy(last = checked.last!!.copy(snapshot = forecast.snapshot)), here, now + 4 * MINUTE))
  }
}
