package com.example.backup

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.phone.ClockTime
import com.example.phone.InstinctContextScheduler
import com.example.phone.InstinctExecutionJournal
import com.example.phone.InstinctExecutions
import com.example.phone.InstinctStatePublisher
import com.example.phone.NotesBook
import com.example.phone.NotesStore
import com.example.phone.TimeReminder
import com.example.phone.TimeReminders
import com.example.phone.UserReminders
import java.io.File
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.98.0: what Android's backup brought to a new installation, with the phone's stores: the journal and the alarm. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AndroidCopyRestoreFlowTest {
  private val app: Application = ApplicationProvider.getApplicationContext()
  private val savedBackground = InstinctStatePublisher.background

  @Before fun setUp() { InstinctExecutionJournal.resetAll(); InstinctExecutions.reset(); InstinctStatePublisher.background = {} }
  @After fun tearDown() { InstinctStatePublisher.background = savedBackground; InstinctExecutionJournal.resetAll(); InstinctExecutions.reset() }

  @Test fun `the first use of a new installation finds everything back, waiting for its permissions`() {
    val now = System.currentTimeMillis()
    val dated = TimeReminder("1", "pagar", LocalDate.now().plusDays(2), ClockTime.Exact(9, 0))
    val line = "cuando al desbloquear por 7 días: avisarme sacar la ropa"
    File(app.filesDir, AndroidCopies.MIRROR_FILE).writeText(JSONObject()
      .put("notes", JSONObject(NotesBook.encode(NotesBook().addNote("leche", now).book)))
      .put("reminders", JSONObject().put("timed", JSONArray().put(dated.encode()))
        .put("reminders", JSONArray().put(JSONObject().put("line", line).put("expiresAt", now + 86_400_000L).put("enabled", true).put("once", true))))
      .toString())

    assertEquals("whichever store is used first", listOf(dated), TimeReminders.all(app))
    assertEquals(listOf("leche"), NotesStore.of(app).read().notes.map { it.text })
    assertTrue(shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isNotEmpty())
    assertTrue(UserReminders.rules(app).single().enabled)

    // Without notifications the reminder is not spent; with them it is told.
    InstinctContextScheduler.evaluate(app, unlock = true)
    assertTrue(!UserReminders.rules(app).single().completed)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    InstinctContextScheduler.evaluate(app, unlock = true)
    assertTrue(UserReminders.rules(app).single().completed)

    AndroidCopies.of(app).sync()
    val mirror = JSONObject(File(app.filesDir, AndroidCopies.MIRROR_FILE).readText()).getJSONObject("reminders")
    assertEquals(0, mirror.getJSONArray("reminders").length())
    assertEquals(1, mirror.getJSONArray("timed").length())
  }
}
