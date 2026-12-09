package com.example

import android.app.Application
import com.example.testsupport.awaitCachedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.assist.AutoSendCoordinator
import com.example.assist.AutoSendHealth
import com.example.assist.AutoSendMetrics
import com.example.assist.AutoSendMetricsStore
import com.example.data.AssistantPreferencesRepository
import com.example.testsupport.ConnectedAccessibility
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The panel's indicator and the manual path. Neither arms automatic sending. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AutoSendHealthPanelTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  @Before fun configure() {
    AutoSendCoordinator.disarm()
    AutoSendMetricsStore(app).clear()
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.phoneNumber == "+447700900123" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; versionName = "2.26.20"; longVersionCode = 262000
      applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
  }

  @After fun clear() { AutoSendMetricsStore(app).clear() }

  /** The health is read on the audio dispatcher, off the main thread; Unconfined runs that read inline here. */
  private fun panel() = MainViewModel(app, audioDispatcher = Dispatchers.Unconfined)

  private fun writeMetrics(outcome: AutoSendMetrics.Outcome) {
    val snapshot = AutoSendMetrics.record(AutoSendMetrics.Snapshot(), AutoSendMetrics.Flavor.WHATSAPP, 262000,
      AutoSendMetrics.Kind.TEXT, "send.id.send", outcome, System.currentTimeMillis())
    File(app.noBackupFilesDir, AutoSendMetricsStore.FILE_NAME).writeText(AutoSendMetrics.encode(snapshot))
  }

  @Test fun disabledReviewAndReadyFollowTheEvidence() {
    val vm = panel()
    try {
      vm.prepareFloatingAssistant()
      assertEquals(AutoSendHealth.State.DISABLED, vm.floatingAssistant.value.autoSendHealth?.state)
      val disconnect = ConnectedAccessibility.start(app)
      try {
        vm.prepareFloatingAssistant()
        assertEquals(AutoSendHealth.State.READY, vm.floatingAssistant.value.autoSendHealth?.state)
        writeMetrics(AutoSendMetrics.Outcome.NOT_FOUND)
        vm.prepareFloatingAssistant()
        assertEquals(AutoSendHealth.State.NEEDS_REVIEW, vm.floatingAssistant.value.autoSendHealth?.state)
        writeMetrics(AutoSendMetrics.Outcome.CONFIRMED)
        vm.prepareFloatingAssistant()
        assertEquals(AutoSendHealth.State.READY, vm.floatingAssistant.value.autoSendHealth?.state)
      } finally { disconnect() }
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun manualPathOpensTheDraftWithoutArming() {
    val disconnect = ConnectedAccessibility.start(app)
    val vm = panel()
    try {
      writeMetrics(AutoSendMetrics.Outcome.NOT_FOUND)
      vm.prepareFloatingAssistant()
      vm.enterFloatingTextMode()
      vm.updateFloatingText("Hola")
      var opened = false
      vm.openFloatingInstinctManually { opened = true }
      assertTrue(opened)
      val intent = shadowOf(app).nextStartedActivity
      assertEquals("Hola", intent.data?.getQueryParameter("text"))
      assertFalse("Manual path never arms", AutoSendCoordinator.isArmedFor("com.whatsapp"))
    } finally { vm.dismissFloatingAssistant(); disconnect() }
  }

  @Test fun afterAnUncertainSendItOnlyOpensTheChatToCheck() {
    val disconnect = ConnectedAccessibility.start(app)
    val vm = panel()
    try {
      writeMetrics(AutoSendMetrics.Outcome.UNCERTAIN)
      vm.prepareFloatingAssistant()
      assertTrue(vm.floatingAssistant.value.autoSendHealth!!.lastUncertain)
      vm.enterFloatingTextMode()
      vm.updateFloatingText("Hola")
      vm.openFloatingInstinctManually {}
      val intent = shadowOf(app).nextStartedActivity
      assertNull("The text is not prepared again", intent.data?.getQueryParameter("text"))
      assertEquals("Hola", vm.floatingAssistant.value.text)
      assertFalse(AutoSendCoordinator.isArmedFor("com.whatsapp"))
    } finally { vm.dismissFloatingAssistant(); disconnect() }
  }

  @Test fun theHealthArrivesAfterTheMainThreadWorkAndKeepsTheRestOfTheState() {
    val disconnect = ConnectedAccessibility.start(app)
    val scheduler = TestCoroutineScheduler()
    val vm = MainViewModel(app, audioDispatcher = StandardTestDispatcher(scheduler))
    try {
      writeMetrics(AutoSendMetrics.Outcome.NOT_FOUND)
      vm.prepareFloatingAssistant()
      // The panel opened without reading PackageManager or the metrics file: the field is empty, the UI shows nothing.
      assertNull(vm.floatingAssistant.value.autoSendHealth)
      assertEquals("Instinct", vm.floatingAssistant.value.contactName)
      vm.enterFloatingTextMode()
      vm.updateFloatingText("Hola")
      scheduler.advanceUntilIdle()
      shadowOf(android.os.Looper.getMainLooper()).idle()
      assertEquals(AutoSendHealth.State.NEEDS_REVIEW, vm.floatingAssistant.value.autoSendHealth?.state)
      assertEquals("The late health does not overwrite what the user typed", "Hola", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant(); disconnect() }
  }

  @Test fun aTapBeforeTheHealthArrivesStillHonoursAnUncertainSend() {
    val disconnect = ConnectedAccessibility.start(app)
    val scheduler = TestCoroutineScheduler()
    val vm = MainViewModel(app, audioDispatcher = StandardTestDispatcher(scheduler))
    try {
      writeMetrics(AutoSendMetrics.Outcome.UNCERTAIN)
      vm.prepareFloatingAssistant()
      assertNull(vm.floatingAssistant.value.autoSendHealth)
      vm.enterFloatingTextMode()
      vm.updateFloatingText("Hola")
      vm.openFloatingInstinctManually {}
      val intent = shadowOf(app).nextStartedActivity
      assertNull("Only the chat opens, as with the health already loaded", intent.data?.getQueryParameter("text"))
      assertEquals("Hola", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant(); disconnect() }
  }
}
