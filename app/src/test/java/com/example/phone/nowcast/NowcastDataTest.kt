package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.123.0: when two checks are one observation, and that every decision asks the same. */
class NowcastDataTest {
  private val now = 1_790_000_000_000L
  private val place = NowcastPlace(WeatherPoint(-34.6, -58.38), home = false)

  @Test fun `the date of the data says it, and the content only helps without it`() {
    fun repeated(before: Long?, snapshot: Long?, same: Boolean?, minutes: Int = 10) = NowcastData.repeated(now, before, now + minutes * MINUTE, snapshot, same)
    for (same in listOf(true, false, null)) {
      assertEquals("the same data, whatever it says", true, repeated(5, 5, same))
      assertEquals("other data, even if it says the same", false, repeated(5, 6, same, minutes = 1))
      assertEquals("at the usual pace each check counts", false, repeated(null, null, same))
    }
    assertEquals(listOf(true, true, false, false), listOf(repeated(null, null, true, 4), repeated(5, null, true, 4), repeated(null, null, false, 4), repeated(null, null, null, 4)))
  }

  private fun input(minute: Int, startMinute: Int, snapshot: Long?, rate: Double = 0.5) = (now + minute * MINUTE).let { at ->
    val slots = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (minute + it in startMinute until startMinute + 60) rate else 0.0, null) }
    NowcastInput(at, place, NowcastRules.read(slots, at), snapshot = snapshot, slots = slots) }
  private fun run(vararg inputs: NowcastInput) = inputs.fold(NowcastState() to null as NowcastRules.Decision?) { (state, _), input ->
    NowcastStep.run(state, input, radarConfirms = false).let { it.state to it.decision } }.second!!

  @Test fun `a light rain is confirmed by another observation`() {
    val data = now / 1_000 - 300
    assertNotNull("steady", run(input(0, 24, data), input(10, 24, data + 600)).notice)
    assertNull("the same data, moved", run(input(0, 24, data), input(5, 22, data)).notice)
    assertNull("without dates, at the usual pace", run(input(0, 24, null), input(10, 24, null)).notice)
    assertNull("with only one of them", run(input(0, 24, data), input(10, 24, null)).notice)
    assertNull("dated ahead of the clock, which is no date", run(input(0, 24, data), input(10, 24, now / 1_000 + 3_600)).notice)
    assertNull("without dates, two minutes later and word for word", run(input(0, 24, null), input(2, 24, null)).notice)
    assertNull("without dates, two minutes later and something else", run(input(0, 24, null), input(2, 23, null)).notice)
  }

  @Test fun `a date still to come is no date, but the clocks may differ a little`() {
    val at = now / 1_000
    assertEquals(listOf(at - 300, at + 120, null, null, null), listOf(at - 300, at + 120, at + 121, 0L, null).map { NowcastData.known(it, now) })
    val state = NowcastStep.run(NowcastState(), input(0, 24, at + 3_600), radarConfirms = false).state
    assertNull("it does not set the pace either", state.latest)
    assertEquals(NowcastState.Renewal(), state.renewal)
  }

  @Test fun `without dates what is strong is still announced and a notice taken back`() {
    assertEquals(NowcastLog.Reason.STRONG, run(input(0, 24, null, rate = 3.0)).notice?.reason)
    assertNotNull(run(input(0, 24, null, rate = 3.0), input(10, 300, null), input(20, 300, null)).retract)
  }
}
