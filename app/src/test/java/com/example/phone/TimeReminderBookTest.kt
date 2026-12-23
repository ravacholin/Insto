package com.example.phone

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.94.0: when each reminder at a time is told, with a fake clock, zone, alarm and notices over a real file. */
class TimeReminderBookTest {
  @get:Rule val folder = TemporaryFolder()
  private val baires = ZoneId.of("America/Argentina/Buenos_Aires")
  private var zone = baires
  private var now = 0L
  private var armed: Long? = null
  private lateinit var file: File

  private class Shown(val text: String, val due: Long)
  private val told = ArrayList<Shown>()
  private val screen = HashMap<String, Long>()
  private var allowed = true
  private var dies = false

  private val notices = object : TimeReminderBook.Notices {
    override fun showing(reminder: TimeReminder, due: Long) = screen[reminder.id] == due
    override fun show(reminder: TimeReminder, due: Long): Boolean {
      if (!allowed) return false
      told += Shown(reminder.text, due); screen[reminder.id] = due
      if (dies) throw Killed()
      return true
    }
  }
  private class Killed : Error()

  /** A new one each time, as after the process died. */
  private val book get() = TimeReminderBook(file, notices, { armed = it }, { now }, { zone })

  private fun at(text: String, zone: ZoneId = baires) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private fun reminder(id: String, date: String, hour: Int, days: Set<Int> = emptySet(), text: String = id) =
    TimeReminder(id, text, LocalDate.parse(date), ClockTime.Exact(hour, 0), days)
  private val daily = (1..7).toSet()

  @Before fun setUp() { file = File(folder.root, TimeReminderBook.FILE); now = at("2026-12-22T10:00") }

  @Test fun oneAlarmForTheNextOneAndEachIsToldOnce() {
    book.add(reminder("b", "2026-12-23", 9)); book.add(reminder("a", "2026-12-22", 20))
    assertEquals(at("2026-12-22T20:00"), armed)
    now = armed!!
    assertEquals(1, book.refresh()); assertEquals(0, book.refresh())
    assertEquals(listOf("a"), told.map { it.text })
    assertEquals(at("2026-12-23T09:00"), armed)
    now = armed!!; book.refresh()
    assertNull(armed); assertEquals(emptyList<TimeReminder>(), book.all())
  }

  @Test fun aRepeatedOneCrossesTheYear() {
    now = at("2026-12-31T08:00"); book.add(reminder("agua", "2026-12-31", 9, daily))
    now = at("2026-12-31T09:00"); book.refresh()
    assertEquals(at("2027-01-01T09:00"), armed)
    now = armed!!; book.refresh()
    assertEquals(2, told.size); assertEquals(at("2027-01-02T09:00"), armed)
  }

  @Test fun onlyItsDays() {
    book.add(reminder("agua", "2026-12-25", 9, (2..6).toSet()))
    now = at("2026-12-25T09:00"); book.refresh()
    assertEquals(at("2026-12-28T09:00"), armed)
  }

  @Test fun theLocalHourSurvivesAChangeOfZone() {
    book.add(reminder("a", "2026-12-22", 20))
    zone = ZoneId.of("Europe/Madrid"); book.refresh()
    assertEquals(at("2026-12-22T20:00", zone), armed); assertTrue(told.isEmpty())
    zone = ZoneId.of("America/Los_Angeles"); book.refresh()
    assertEquals(at("2026-12-22T20:00", zone), armed)
  }

  @Test fun aRestartArmsAgainWithoutTelling() {
    book.add(reminder("a", "2026-12-22", 20)); armed = null
    assertEquals(0, book.refresh()); assertEquals(at("2026-12-22T20:00"), armed)
  }

  @Test fun aPhoneThatWasOffTellsOnceWithTheOriginalHour() {
    book.add(reminder("una", "2026-12-22", 20)); book.add(reminder("agua", "2026-12-23", 9, daily))
    now = at("2026-12-26T12:00"); screen.clear(); book.refresh(); book.refresh()
    assertEquals(listOf("una" to at("2026-12-22T20:00"), "agua" to at("2026-12-26T09:00")), told.map { it.text to it.due })
    assertEquals(at("2026-12-27T09:00"), armed)
  }

  @Test fun aProcessThatDiesAfterShowingDoesNotRepeatNorLoseIt() {
    book.add(reminder("a", "2026-12-22", 20)); book.add(reminder("b", "2026-12-22", 20))
    now = at("2026-12-22T20:00"); dies = true
    try { book.refresh() } catch (_: Killed) {}
    dies = false
    assertEquals(2, book.all().size)
    book.refresh()
    assertEquals(listOf("a", "b"), told.map { it.text }); assertTrue(book.all().isEmpty())
  }

  @Test fun closingTheNoticeAfterTheProcessDiedCountsAsTold() {
    book.add(reminder("a", "2026-12-22", 20)); now = at("2026-12-22T20:00"); dies = true
    try { book.refresh() } catch (_: Killed) {}
    dies = false; screen.clear()
    book.told("a", now); book.refresh()
    assertEquals(1, told.size)
  }

  @Test fun withoutPermissionItWaits() {
    book.add(reminder("a", "2026-12-22", 20)); now = at("2026-12-22T20:00"); allowed = false
    assertEquals(0, book.refresh()); assertEquals(1, book.all().size)
    allowed = true; now += 3_600_000
    assertEquals(1, book.refresh()); assertEquals(at("2026-12-22T20:00"), told.single().due)
  }

  @Test fun aDamagedRecordDoesNotTakeTheOthers() {
    book.add(reminder("a", "2026-12-22", 20)); book.add(reminder("b", "2026-12-23", 20))
    val array = JSONArray(file.readText()); array.getJSONObject(0).put("date", "nunca")
    file.writeText(array.toString())
    assertEquals(listOf("b"), book.all().map { it.id })
    assertTrue(book.add(reminder("c", "2026-12-24", 20)))
    assertEquals(listOf("b", "c"), book.all().map { it.id })
  }

  @Test fun theSameTextTwiceIsTwoReminders() {
    book.add(reminder("1", "2026-12-22", 20, text = "pan")); book.add(reminder("2", "2026-12-22", 20, text = "pan"))
    now = at("2026-12-22T20:00")
    assertEquals(2, book.refresh()); assertEquals(setOf("1", "2"), screen.keys)
  }

  @Test fun snoozingTwiceSavesOneAndKeepsTheRepetition() {
    book.add(reminder("agua", "2026-12-23", 9, daily)); now = at("2026-12-23T09:00"); book.refresh()
    val due = now; now += 60_000
    book.snooze("agua", "agua", due, 10); book.snooze("agua", "agua", due, 10)
    assertEquals(2, book.all().size); assertEquals(at("2026-12-23T09:11"), armed)
    zone = ZoneId.of("Europe/Madrid"); book.refresh()
    assertEquals("ten minutes are ten minutes in every zone", at("2026-12-23T09:11"), armed)
    now = armed!!; assertEquals(1, book.refresh())
    assertEquals(listOf("agua"), book.all().map { it.id })
  }

  @Test fun removingTheNextOneMovesTheAlarm() {
    book.add(reminder("a", "2026-12-22", 20)); book.add(reminder("b", "2026-12-23", 9))
    assertTrue(book.remove("a")); assertFalse(book.remove("a"))
    assertEquals(at("2026-12-23T09:00"), armed)
  }

  @Test fun aBackupIsNotRepeated() {
    val items = listOf(reminder("a", "2026-12-22", 20), reminder("agua", "2026-12-23", 9, daily))
    book.put(items, replace = false); book.put(items, replace = false)
    assertEquals(items, book.all())
    book.put(items.take(1), replace = true)
    assertEquals(items.take(1), book.all())
  }
}
