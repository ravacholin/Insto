package com.example

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.assist.AutoSendCoordinator
import com.example.assist.AutoSendMetrics
import com.example.assist.AutoSendMetricsStore
import com.example.data.AssistantPreferencesRepository
import com.example.testsupport.ConnectedAccessibility
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.awaitCachedPreferences
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AutoSendHealthPanelTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val scheduler = TestCoroutineScheduler()
  private val dispatcher = StandardTestDispatcher(scheduler)
  private val transport = RecordingAgentTransport().apply { canOpenChat = true }
  private var restoreTransport: () -> Unit = {}

  @Before fun configure() {
    setMainForTest(dispatcher)
    restoreTransport = transport.install()
    AutoSendCoordinator.disarm()
    AutoSendMetricsStore(app).clear()
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Personal", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact?.displayName == "Personal" }
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"
      versionName = "2.26.20"
      longVersionCode = 262000
      applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
  }

  @After fun clear() {
    resetMainForTest()
    restoreTransport()
    AutoSendCoordinator.disarm()
    AutoSendMetricsStore(app).clear()
  }

  private fun panel() = MainViewModel(app, audioDispatcher = dispatcher)

  private fun writeMetrics(outcome: AutoSendMetrics.Outcome) {
    val snapshot = AutoSendMetrics.record(AutoSendMetrics.Snapshot(), AutoSendMetrics.Flavor.WHATSAPP, 262000,
      AutoSendMetrics.Kind.TEXT, "send.id.send", outcome, System.currentTimeMillis())
    File(app.noBackupFilesDir, AutoSendMetricsStore.FILE_NAME).writeText(AutoSendMetrics.encode(snapshot))
  }

  @Test fun personalWhatsAppHealthDoesNotAppearInTheAgentPanel() {
    val vm = panel()
    try {
      vm.prepareFloatingAssistant()
      scheduler.runCurrent()
      assertNull(vm.floatingAssistant.value.autoSendHealth)
      val disconnect = ConnectedAccessibility.start(app)
      try {
        for (outcome in listOf(AutoSendMetrics.Outcome.NOT_FOUND, AutoSendMetrics.Outcome.CONFIRMED, AutoSendMetrics.Outcome.UNCERTAIN)) {
          writeMetrics(outcome)
          vm.prepareFloatingAssistant()
          scheduler.runCurrent()
          assertNull(outcome.name, vm.floatingAssistant.value.autoSendHealth)
        }
        assertEquals(0, transport.requests)
        assertFalse(AutoSendCoordinator.isArmedFor("com.whatsapp"))
      } finally { disconnect() }
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun manualPathOpensThePreparedSlackDraftWithoutSending() {
    val vm = panel()
    try {
      vm.prepareFloatingAssistant()
      scheduler.runCurrent()
      verifyManualOpen(vm)
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun anUncertainPersonalSendNeverCausesAnAutomaticAgentSend() {
    val vm = panel()
    try {
      writeMetrics(AutoSendMetrics.Outcome.UNCERTAIN)
      vm.prepareFloatingAssistant()
      scheduler.runCurrent()
      verifyManualOpen(vm)
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun latePreparationKeepsTheTypedTextAndOmitsPersonalHealth() {
    val vm = panel()
    try {
      writeMetrics(AutoSendMetrics.Outcome.NOT_FOUND)
      vm.prepareFloatingAssistant()
      assertNull(vm.floatingAssistant.value.autoSendHealth)
      vm.updateFloatingText("Hola")
      scheduler.runCurrent()
      val state = vm.floatingAssistant.value
      assertNull(state.autoSendHealth)
      assertEquals("Hola", state.text)
      assertEquals(FloatingMode.TYPING, state.mode)
      assertTrue(transport.preparedChats.isEmpty())
      assertEquals(0, transport.requests)
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun manualOpenBeforePreparationFinishesStillSendsNothing() {
    val vm = panel()
    try {
      writeMetrics(AutoSendMetrics.Outcome.UNCERTAIN)
      vm.prepareFloatingAssistant()
      verifyManualOpen(vm)
      scheduler.runCurrent()
      assertEquals(listOf("Hola"), transport.preparedChats)
      assertEquals(0, transport.requests)
      assertEquals("Hola", vm.floatingAssistant.value.text)
    } finally { vm.dismissFloatingAssistant() }
  }

  private fun verifyManualOpen(vm: MainViewModel) {
    val disconnect = ConnectedAccessibility.start(app)
    try {
      var completed = 0
      vm.updateFloatingText("Hola")
      vm.openFloatingInstinctManually { completed++ }
      assertEquals(1, completed)
      assertEquals(listOf("Hola"), transport.preparedChats)
      assertEquals(0, transport.requests)
      assertEquals("Hola", vm.floatingAssistant.value.text)
      assertNull(vm.floatingAssistant.value.autoSendHealth)
      assertNull(shadowOf(app).nextStartedActivity)
      assertFalse(AutoSendCoordinator.isArmedFor("com.whatsapp"))
    } finally { disconnect() }
  }
}
