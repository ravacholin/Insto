package com.example.backup

import com.example.phone.ClockTime
import com.example.phone.TimeReminder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 1.94.0: the reminders at a time in Insto's backup, with a fake store and clock. */
class UserRemindersSectionTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private var now = LocalDateTime.parse("2026-12-22T10:00").atZone(zone).toInstant().toEpochMilli()

  private class Store(var timed: List<TimeReminder> = emptyList()) : UserReminderAccess {
    var state = emptyList<UserReminderBackup>()
    override fun current() = state
    override fun restore(items: List<UserReminderBackup>, replace: Boolean): List<String> {
      state = if (replace) items else state + items; return emptyList()
    }
    override fun timed() = timed
    override fun restoreTimed(items: List<TimeReminder>, replace: Boolean): List<String> {
      timed = if (replace) items else timed + items; return emptyList()
    }
  }

  private fun section(store: Store) = UserRemindersSection(store, { now }, { zone })
  private val once = TimeReminder("1", "pagar", LocalDate.parse("2026-12-23"), ClockTime.Exact(9, 0))
  private val later = TimeReminder("2", "viajar", LocalDate.parse("2027-01-15"), ClockTime.Exact(10, 0))
  private val daily = TimeReminder("3", "tomar agua", LocalDate.parse("2026-12-23"), ClockTime.Exact(9, 0), (1..7).toSet())

  @Test fun aSingleOneAlreadyPastIsNotRestored() = runTest {
    val json = JSONObject(section(Store(listOf(once, later, daily))).export()!!.toString())
    now += 5 * 86_400_000L
    val store = Store()
    val change = section(store).prepare(json, RestoreMode.REPLACE, RestoreOptions())
    change.commit()
    assertEquals(listOf(later, daily.copy(date = LocalDate.parse("2026-12-28"))), store.timed)
    assertEquals(listOf("Se restauran 2 recordatorios vigentes.", "1 ya pasaron y no se restauran."), change.changes)
  }

  @Test fun rollingBackLeavesThePhoneAsItWas() = runTest {
    val store = Store(listOf(once))
    val change = section(store).prepare(section(Store(listOf(later))).export()!!, RestoreMode.REPLACE, RestoreOptions())
    val before = change.snapshot(); change.commit()
    assertEquals(listOf(later), store.timed)
    before.restore()
    assertEquals(listOf(once), store.timed)
  }

  @Test fun anOlderBackupHasNoneAndADamagedOneIsRefused() {
    assertEquals(emptyList<TimeReminder>(), UserRemindersSection.decodeTimed(JSONObject().put("reminders", JSONArray())))
    assertThrows(IllegalArgumentException::class.java) {
      section(Store()).validate(JSONObject().put("timed", JSONArray().put(once.encode().put("time", "25:00"))))
    }
  }
}
