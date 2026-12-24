package com.example.phone

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.101.0: each day's briefing names that day's reminders. */
class DayBriefingRemindersTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private fun at(text: String) = LocalDateTime.parse(text).atZone(zone.toZoneId()).toInstant().toEpochMilli()
  private fun reminder(text: String, date: String, hour: Int, days: Set<Int> = emptySet(), at: Long? = null) =
    TimeReminder(text, text, LocalDate.parse(date), ClockTime.Exact(hour, 0), days, at)
  private val daily = (1..7).toSet()

  private fun said(now: String, day: BriefingDay, vararg timed: TimeReminder, byState: List<Pair<String, Long>> = emptyList()) =
    DayBriefing.reminders(day, at(now), zone, byState, timed.toList())
  private fun today(now: String, vararg timed: TimeReminder) = said(now, BriefingDay.TODAY, *timed)
  private fun tomorrow(now: String, vararg timed: TimeReminder) = said(now, BriefingDay.TOMORROW, *timed)

  @Test fun eachOneIsInItsDay() {
    val both = arrayOf(reminder("basura", "2026-12-22", 20), reminder("dentista", "2026-12-23", 9), reminder("banco", "2026-12-24", 9))
    assertEquals(listOf("basura a las 20:00"), today("2026-12-22T12:00", *both))
    assertEquals(listOf("dentista a las 09:00"), tomorrow("2026-12-22T12:00", *both))
  }

  @Test fun aDailyOneIsInBoth() {
    val pill = reminder("pastilla", "2026-12-22", 20, daily)
    assertEquals(listOf("pastilla a las 20:00"), today("2026-12-22T12:00", pill))
    assertEquals(listOf("pastilla a las 20:00"), tomorrow("2026-12-22T12:00", pill))
  }

  @Test fun anHourThatPassedIsOnlyInTomorrow() {
    // Told at 8 today: its next occurrence is tomorrow's.
    val pill = reminder("pastilla", "2026-12-23", 8, daily)
    assertEquals(emptyList<String>(), today("2026-12-22T12:00", pill, reminder("viejo", "2026-12-22", 9)))
    assertEquals(listOf("pastilla a las 08:00"), tomorrow("2026-12-22T12:00", pill))
  }

  @Test fun aWeeklyOneOnlyOnItsDay() {
    // 2026-12-23 is a Wednesday (4, with Sunday as 1).
    val garden = reminder("riego", "2026-12-23", 7, setOf(4))
    assertEquals(listOf("riego a las 07:00"), tomorrow("2026-12-22T23:30", garden))
    assertEquals(listOf("riego a las 07:00"), today("2026-12-23T00:05", garden))
    assertEquals(emptyList<String>(), tomorrow("2026-12-23T00:05", garden))
    assertEquals(emptyList<String>(), tomorrow("2026-12-21T12:00", garden))
  }

  @Test fun oneThatStartsLaterIsNotAnnouncedBefore() {
    val later = reminder("curso", "2026-12-30", 10, daily)
    assertEquals(emptyList<String>(), tomorrow("2026-12-22T12:00", later))
    assertEquals(listOf("curso a las 10:00"), tomorrow("2026-12-29T12:00", later))
  }

  @Test fun acrossMidnightAndTheYear() {
    val late = reminder("brindis", "2027-01-01", 0)
    assertEquals(emptyList<String>(), today("2026-12-31T23:59", late))
    assertEquals(listOf("brindis a las 00:00"), tomorrow("2026-12-31T23:59", late))
    assertEquals(listOf("brindis a las 00:00"), today("2027-01-01T00:00", late))
    // «Recordarme en 10 min» at 23:55 is an instant, already in the next day.
    val snoozed = reminder("horno", "2027-01-01", 0, at = at("2027-01-01T00:05"))
    assertEquals(listOf("horno a las 00:05"), tomorrow("2026-12-31T23:55", snoozed))
  }

  @Test fun inTheOrderOfTheDay() {
    // Its next occurrence is today's, later than the other's: tomorrow it still goes first.
    val early = reminder("pastilla", "2026-12-22", 13, daily)
    val single = reminder("dentista", "2026-12-23", 15)
    assertEquals(listOf("pastilla a las 13:00", "dentista a las 15:00"), tomorrow("2026-12-22T12:00", single, early))
  }

  @Test fun thoseByStateStayUnlessTheyExpireBeforeTheDay() {
    val rules = listOf("ropa" to at("2026-12-22T22:00"), "llaves" to at("2026-12-23T08:00"), "viejo" to at("2026-12-22T09:00"))
    assertEquals(listOf("ropa", "llaves"), said("2026-12-22T12:00", BriefingDay.TODAY, byState = rules))
    assertEquals(listOf("llaves"), said("2026-12-22T12:00", BriefingDay.TOMORROW, byState = rules))
  }

  @Test fun theCardOfEachDayShowsItsOwn() {
    val sources = DayBriefing.Sources(reminders = listOf("de hoy"), remindersTomorrow = listOf("de mañana"))
    fun card(day: BriefingDay) = DayBriefing.build(day, at("2026-12-22T12:00"), zone, sources).rows.single().text
    assertEquals("de hoy", card(BriefingDay.TODAY))
    assertEquals("de mañana", card(BriefingDay.TOMORROW))
  }
}
