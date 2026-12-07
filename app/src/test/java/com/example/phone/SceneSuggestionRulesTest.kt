package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scene suggested by context (1.46.0): every rule with the time given, never read from a clock. */
class SceneSuggestionRulesTest {
  private val minute = 60_000L
  private val now = 1_000_000_000_000L
  private val day = "2026-12-07"
  private val noon = 12 * 60
  private val clase = SceneSuggestionRules.Scene("clase", setOf("trabajo"), listOf("clase"), defaultMinutes = 90)

  private fun event(title: String, begin: Long, end: Long = begin + 60 * minute, key: String = "1") =
    SceneSuggestionRules.CalendarRow(key, title, begin, end, allDay = false, accessLevel = 700, declined = false, canceled = false)

  private fun decide(
    presence: Map<String, Long> = emptyMap(),
    events: List<SceneSuggestionRules.CalendarRow> = emptyList(),
    active: String? = null,
    state: ProactiveState = ProactiveState(day = day),
    minuteOfDay: Int = noon,
  ) = SceneSuggestionRules.decide(now, minuteOfDay, day, listOf(clase), presence, events, active, state)

  @Test fun `a place counts after five minutes there`() {
    assertNull(decide(presence = mapOf("trabajo" to now - 4 * minute)))
    val suggestion = decide(presence = mapOf("trabajo" to now - 5 * minute))
    assertEquals("trabajo", suggestion?.place)
    assertNull(suggestion?.endsAt)
    assertEquals(90, suggestion?.defaultMinutes)
  }

  @Test fun `having left resets the stay`() {
    val there = ProactiveState(day = day).located(mapOf("trabajo" to true), now - 10 * minute)
    val left = there.located(mapOf("trabajo" to false), now - 2 * minute)
    assertNull(left.presence["trabajo"])
    val back = left.located(mapOf("trabajo" to true), now - minute)
    assertNull(decide(presence = back.presence))
  }

  @Test fun `an event from five minutes before to ten after`() {
    assertNull(decide(events = listOf(event("Clase de inglés", now + 6 * minute))))
    assertNotNull(decide(events = listOf(event("Clase de inglés", now + 5 * minute))))
    assertNotNull(decide(events = listOf(event("Clase de inglés", now - 10 * minute))))
    assertNull(decide(events = listOf(event("Clase de inglés", now - 11 * minute))))
  }

  @Test fun `the event's end is the length`() {
    val suggestion = decide(events = listOf(event("Clase", now, end = now + 50 * minute)))
    assertEquals(now + 50 * minute, suggestion?.endsAt)
    assertEquals(50 * 60, SceneSuggestionRules.seconds(suggestion?.endsAt, 90, now))
    assertEquals(90 * 60, SceneSuggestionRules.seconds(null, 90, now))
    assertEquals(0, SceneSuggestionRules.seconds(null, 0, now))
  }

  @Test fun `whole words only, and only own timed events`() {
    assertTrue(SceneSuggestionRules.titleMatches("Clase con Ana", listOf("clase")))
    assertFalse(SceneSuggestionRules.titleMatches("Clasificar fotos", listOf("clase")))
    val own = event("Clase", now)
    assertTrue(SceneSuggestionRules.own(own))
    assertFalse(SceneSuggestionRules.own(own.copy(allDay = true)))
    assertFalse(SceneSuggestionRules.own(own.copy(declined = true)))
    assertFalse(SceneSuggestionRules.own(own.copy(accessLevel = 200)))
  }

  @Test fun `both triggers at once are one suggestion`() {
    val suggestion = decide(presence = mapOf("trabajo" to now - 20 * minute), events = listOf(event("Clase", now)))
    assertEquals(2, suggestion?.keys?.size)
    val after = ProactiveState(day = day).suggestedNow(suggestion!!, day, now)
    assertEquals(1, after.sceneShown)
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), events = listOf(event("Clase", now)), state = after))
  }

  @Test fun `not when the scene is on`() {
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), active = "modo clase"))
  }

  @Test fun `not after it was ended in the last three hours`() {
    val ended = ProactiveState(day = day).ended("clase", now - 2 * 60 * minute)
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), state = ended))
    val longAgo = ProactiveState(day = day).ended("clase", now - 3 * 60 * minute - minute)
    assertNotNull(decide(presence = mapOf("trabajo" to now - 20 * minute), state = longAgo))
  }

  @Test fun `not after it was dismissed today`() {
    val dismissed = ProactiveState(day = day).dismissedNow("clase", day)
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), state = dismissed))
    assertTrue(dismissed.forDay("2026-12-08").dismissed.isEmpty())
  }

  @Test fun `at most three a day`() {
    val full = ProactiveState(day = day, sceneShown = SceneSuggestionRules.DAILY_MAX)
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), state = full))
  }

  @Test fun `never at night`() {
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), minuteOfDay = 23 * 60))
    assertNull(decide(presence = mapOf("trabajo" to now - 20 * minute), minuteOfDay = 6 * 60 + 59))
    assertNotNull(decide(presence = mapOf("trabajo" to now - 20 * minute), minuteOfDay = 7 * 60))
  }

  @Test fun `the state survives its file`() {
    val state = ProactiveState(day = day).ended("clase", now).dismissedNow("rodaje", day).copy(rainDay = day)
    assertEquals(state, ProactiveState.decode(state.encode()))
  }
}
