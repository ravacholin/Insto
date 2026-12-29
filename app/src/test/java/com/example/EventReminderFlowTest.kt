package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.HybridPhoneRouter
import com.example.phone.TimeReminders
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** 1.106.0: a reminder on an event, from the panel to its notice, over a calendar that changes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EventReminderFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}
  private val calendar = Calendar()

  @Before fun install() { restoreTransport = transport.install(); ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, calendar) }
  @After fun restore() { restoreTransport(); TimeReminders.clock = System::currentTimeMillis }

  @Test fun itAsksForTheCalendarShowsTheHourFollowsTheEventAndSaysWhenItIsGone() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(),
      hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { awaitCancellation() }))
    fun until(what: String, done: () -> Boolean) {
      val deadline = System.nanoTime() + 5_000_000_000L
      while (!done() && System.nanoTime() < deadline) { Thread.sleep(10); runCurrent() }
      assertTrue("$what: ${vm.floatingAssistant.value.status} / ${vm.floatingAssistant.value.error}", done())
    }
    fun say(text: String) { vm.updateFloatingText(text); vm.sendFloatingText { fail("A reminder is not sent") }; runCurrent() }
    try {
      shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
      shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
      calendar.begin = System.currentTimeMillis() / 60_000 * 60_000 + 3 * 3_600_000L
      say("Recordame mandar la tarea 15 minutos antes de la clase con Juliana")
      until("permission") { vm.floatingAssistant.value.needsCalendarRead }
      shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
      vm.onFloatingCalendarPermission(true); runCurrent()
      until("card") { vm.floatingAssistant.value.reminderPreview }
      assertTrue(vm.floatingAssistant.value.status!!.contains("15 minutos antes de que empiece «Clase con Juliana»"))
      say("sí")
      until("saved") { TimeReminders.all(app).size == 1 }
      assertEquals(calendar.begin!! - 15 * 60_000L, TimeReminders.all(app).single().at)

      calendar.begin = calendar.begin!! + 86_400_000L
      TimeReminders.refresh(app)
      val due = calendar.begin!! - 15 * 60_000L
      assertEquals(due, TimeReminders.all(app).single().at)

      // Read and not there: told at its hour, and it says so.
      calendar.begin = null
      TimeReminders.clock = { due }
      TimeReminders.refresh(app)
      val notice = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single()
      assertTrue(notice.extras.getCharSequence("android.text").toString().contains("ya no está en tu calendario"))
      assertEquals(emptyList<Any>(), TimeReminders.all(app))
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /** One event, at [begin]; null when it was deleted. */
  private class Calendar : ContentProvider() {
    var begin: Long? = null
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
      MatrixCursor(projection!!).apply {
        val at = begin ?: return@apply
        if (uri.pathSegments[0] == "events" && uri.lastPathSegment != "5") return@apply
        addRow(projection.map { when (it) {
          "_id", "event_id" -> 5L; "title" -> "Clase con Juliana"; "begin", "dtstart" -> at; "end", "dtend" -> at + 3_600_000L
          "allDay", "deleted" -> 0; "calendar_id" -> 1L; "calendar_displayName" -> "Mío"; "calendar_access_level" -> 700
          else -> null
        } }.toTypedArray())
      }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
  }
}
