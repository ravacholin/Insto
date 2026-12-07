package com.example.phone

import com.example.phone.weather.RainProbability
import com.example.phone.weather.SmnPeriod
import java.math.BigDecimal
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Llevá paraguas» (1.46.0): threshold, the parts of the day «afuera», one a day, no data, late after Doze. */
class RainAlertRulesTest {
  private val settings = RainSettings()

  private fun forecast(vararg slots: Pair<SmnPeriod, RainProbability>, daily: Int? = null) =
    RainAlertRules.Forecast(slots.toList(), daily, BigDecimal("14"), BigDecimal("22"), "SMN")

  @Test fun `a part of the day at the threshold warns`() {
    val outcome = RainAlertRules.decide(forecast(SmnPeriod.MORNING to RainProbability.Exact(10),
      SmnPeriod.AFTERNOON to RainProbability.Exact(70)), settings)
    assertEquals(RainAlertRules.Outcome.Warn("Llevá paraguas: 70 % de lluvia a la tarde. 14° / 22° · SMN", 70), outcome)
  }

  @Test fun `below the threshold is dry`() {
    val dry = forecast(SmnPeriod.AFTERNOON to RainProbability.Range(40, 50))
    assertEquals(RainAlertRules.Outcome.Dry, RainAlertRules.decide(dry, settings))
    assertTrue(RainAlertRules.decide(dry, settings.copy(threshold = 40)) is RainAlertRules.Outcome.Warn)
  }

  @Test fun `only the parts that overlap the span outside count`() {
    val night = forecast(SmnPeriod.EARLY_MORNING to RainProbability.Exact(90), SmnPeriod.MORNING to RainProbability.Exact(10))
    assertEquals(RainAlertRules.Outcome.Dry, RainAlertRules.decide(night, settings))
    // 8:00 to 20:00 reaches into the night (18 to 24).
    assertTrue(RainAlertRules.decide(forecast(SmnPeriod.NIGHT to RainProbability.Exact(80)), settings) is RainAlertRules.Outcome.Warn)
    assertEquals(RainAlertRules.Outcome.Dry,
      RainAlertRules.decide(forecast(SmnPeriod.AFTERNOON to RainProbability.Exact(10), SmnPeriod.NIGHT to RainProbability.Exact(80)),
        settings.copy(outUntil = 18 * 60)))
  }

  @Test fun `missing data is no data, never zero`() {
    assertEquals(RainAlertRules.Outcome.NoData, RainAlertRules.decide(null, settings))
    assertEquals(RainAlertRules.Outcome.NoData,
      RainAlertRules.decide(forecast(SmnPeriod.AFTERNOON to RainProbability.Missing), settings))
  }

  @Test fun `a whole-day value stands in without parts`() {
    assertTrue(RainAlertRules.decide(forecast(daily = 70), settings) is RainAlertRules.Outcome.Warn)
    assertEquals(RainAlertRules.Outcome.Dry, RainAlertRules.decide(forecast(daily = 20), settings))
  }

  @Test fun `one notice a day`() {
    assertEquals(RainAlertRules.Due.NOW, RainAlertRules.due(settings, Calendar.MONDAY, 7 * 60 + 30, handled = false))
    assertEquals(RainAlertRules.Due.DONE, RainAlertRules.due(settings, Calendar.MONDAY, 7 * 60 + 31, handled = true))
    assertEquals(RainAlertRules.Due.NOT_YET, RainAlertRules.due(settings, Calendar.MONDAY, 7 * 60, handled = false))
    assertEquals(RainAlertRules.Due.NOT_TODAY,
      RainAlertRules.due(settings.copy(days = setOf(Calendar.SATURDAY)), Calendar.MONDAY, 7 * 60 + 30, handled = false))
  }

  @Test fun `late after Doze only before going out`() {
    assertEquals(RainAlertRules.Due.NOW, RainAlertRules.due(settings, Calendar.MONDAY, 7 * 60 + 55, handled = false))
    assertEquals(RainAlertRules.Due.LATE_SKIP, RainAlertRules.due(settings, Calendar.MONDAY, 8 * 60, handled = false))
    assertEquals(RainAlertRules.Due.LATE_SKIP, RainAlertRules.due(settings, Calendar.MONDAY, 10 * 60, handled = false))
  }
}
