package com.example.phone

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.101.0: when the scenes look at the calendar again, with the clock given. */
class SceneCalendarCheckTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private val clase = SceneSuggestionRules.Scene("clase", emptySet(), listOf("clase"))
  private val casa = SceneSuggestionRules.Scene("noche", setOf("casa"), emptyList())
  private val night = at("2026-12-22T21:00")
  private val reread = at("2026-12-23T09:00")

  private fun event(begin: String, title: String = "Clase de español", canceled: Boolean = false) =
    SceneSuggestionRules.CalendarRow("1", title, at(begin), at(begin) + 3_600_000, allDay = false, accessLevel = 700,
      declined = false, canceled = canceled)
  private fun next(vararg events: SceneSuggestionRules.CalendarRow, now: Long = night) =
    SceneSuggestionRules.nextCheck(now, listOf(clase), emptyMap(), events.filter(SceneSuggestionRules::own))

  @Test fun tomorrowMorningsClassIsScheduledTheNightBefore() =
    assertEquals(at("2026-12-23T08:55"), next(event("2026-12-23T09:00")))

  @Test fun withoutAMatchingEventItReadsAgainInTwelveHours() {
    assertEquals(reread, next())
    assertEquals(reread, next(event("2026-12-23T07:00", title = "Dentista")))
    // Beyond what is read.
    assertEquals(reread, next(event("2026-12-24T09:00")))
    // The last class of the day already began: the chain goes on.
    assertEquals(at("2026-12-23T09:01"), next(event("2026-12-22T21:00"), now = at("2026-12-22T21:01")))
  }

  @Test fun anEventAddedMovedOrCancelledChangesTheCheck() {
    assertEquals(at("2026-12-23T07:55"), next(event("2026-12-23T09:00"), event("2026-12-23T08:00")))
    assertEquals(at("2026-12-23T10:55"), next(event("2026-12-23T11:00")))
    assertEquals(reread, next(event("2026-12-23T09:00", canceled = true)))
  }

  @Test fun withoutTheCalendarNothingIsReadAgain() {
    assertNull(SceneSuggestionRules.nextCheck(night, listOf(clase), emptyMap(), null))
    assertNull(SceneSuggestionRules.nextCheck(night, listOf(casa), emptyMap(), null))
    // A stay goes on as before.
    assertEquals(night + 60_000, SceneSuggestionRules.nextCheck(night, listOf(casa),
      mapOf("casa" to night + 60_000 - SceneSuggestionRules.DWELL_MILLIS), null))
  }

  @Test fun onlyScenesWithWordsReadTheCalendar() {
    assertTrue(SceneSuggestionRules.readsCalendar(on = true, listOf(casa, clase), allowed = true))
    assertFalse(SceneSuggestionRules.readsCalendar(on = false, listOf(clase), allowed = true))
    assertFalse(SceneSuggestionRules.readsCalendar(on = true, listOf(casa), allowed = true))
    assertFalse(SceneSuggestionRules.readsCalendar(on = true, listOf(clase), allowed = false))
  }
}
