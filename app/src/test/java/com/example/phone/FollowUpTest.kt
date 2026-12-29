package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpTest {
  private fun facts(headphones: Boolean = false, locked: Boolean = false, streak: Int = 0, excluded: Boolean = false) =
    FollowUpPolicy.Facts(headphones, locked, alarm = false, error = false, excluded = excluded, streak = streak)

  @Test fun privateModeNeedsHeadphonesOrLock() {
    val answer = FollowUpPolicy.Trigger.SPOKEN_ANSWER
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.PRIVATE, answer, facts()))
    assertTrue(FollowUpPolicy.reopen(FollowUpMode.PRIVATE, answer, facts(headphones = true)))
    assertTrue(FollowUpPolicy.reopen(FollowUpMode.PRIVATE, answer, facts(locked = true)))
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.NEVER, answer, facts(headphones = true)))
    assertEquals(FollowUpMode.PRIVATE, FollowUpMode.of(null))
  }

  @Test fun neverAfterAMessageNorMoreThanThreeInARow() {
    val answer = FollowUpPolicy.Trigger.SPOKEN_ANSWER
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.ALWAYS, answer, facts(excluded = true)))
    assertFalse(FollowUpPolicy.reopen(FollowUpMode.ALWAYS, answer, facts(streak = FollowUpPolicy.MAX_STREAK)))
    assertTrue(FollowUpPolicy.reopen(FollowUpMode.ALWAYS, answer, facts(streak = FollowUpPolicy.MAX_STREAK - 1)))
  }

  @Test fun agendaFollowUps() {
    val agenda = FollowUpContext.agenda(0)
    assertEquals(FollowUp.Request("¿qué tengo manana?"), FollowUpResolver.resolve("¿y mañana?", agenda, 1_000))
    assertEquals(FollowUp.Request("¿qué tengo el lunes?"), FollowUpResolver.resolve("¿y el lunes?", agenda, 1_000))
  }

  /** 1.106.0: the place just asked stays, whatever the day. */
  @Test fun weatherFollowUps() {
    val asked = FollowUpContext.weather(WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY, "rosario"), 0)
    val saturday = java.util.Calendar.getInstance().apply { while (get(java.util.Calendar.DAY_OF_WEEK) != java.util.Calendar.THURSDAY) add(java.util.Calendar.DAY_OF_MONTH, 1) }
    val now = saturday.timeInMillis
    saturday.add(java.util.Calendar.DAY_OF_MONTH, 2)
    val context = asked.copy(at = now)
    fun day(argument: String, place: String = "rosario") = FollowUp.Weather(WeatherIntentParser.forecastCommand(argument, place))
    assertEquals(day("tomorrow"), FollowUpResolver.resolve("¿y mañana?", context, now))
    assertEquals(day("weekend"), FollowUpResolver.resolve("¿y el finde?", context, now))
    assertEquals(day(CalendarSelection.iso(saturday)), FollowUpResolver.resolve("¿y para el sábado?", context, now))
    assertEquals(day("today", "cordoba"), FollowUpResolver.resolve("¿y en Córdoba?", context, now))
    assertNull(FollowUpResolver.resolve("¿y en la noche?", context, now))
  }

  /** 1.111.0: without the rain it may be about anything. */
  @Test fun whenItStopsIsAboutTheRainOnlyAfterIt() {
    fun rain(argument: String?, place: String? = "rosario") = PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument, content = place)
    fun resolve(asked: PhoneCommand.Platform?, text: String = "¿Falta mucho para que pare?") =
      FollowUpResolver.resolve(text, asked?.let { FollowUpContext.weather(it, 0) }, 1_000)
    assertEquals(FollowUp.Weather(rain("stop")), resolve(rain("start")))
    assertEquals(FollowUp.Weather(rain("stop")), resolve(rain(null), "¿y cuánto falta para que pare?"))
    assertEquals(FollowUp.Weather(rain("stop_here", null)), resolve(rain("start_here", null)))
    assertEquals(FollowUp.Weather(rain("start")), resolve(rain("start_here", null), "¿y en Rosario?"))
    for (other in listOf(rain("laundry"), rain("alerts"), PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE), null)) assertNull(resolve(other))
    assertNull(FollowUpResolver.resolve("¿falta mucho para que pare?", FollowUpContext.agenda(0), 1_000))
  }

  @Test fun contextExpiresAndOtherPhrasesFollowTheUsualPath() {
    val agenda = FollowUpContext.agenda(0)
    assertNull(FollowUpResolver.resolve("¿y mañana?", agenda, FollowUpResolver.CONTEXT_MILLIS + 1))
    assertNull(FollowUpResolver.resolve("poné una alarma", agenda, 1_000))
    assertNull(FollowUpResolver.resolve("¿y mañana?", null, 1_000))
  }
}
