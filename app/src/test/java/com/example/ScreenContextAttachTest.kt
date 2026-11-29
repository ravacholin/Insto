package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.*
import com.example.context.ScreenContext
import com.example.context.ScreenContextBridge
import com.example.context.ScreenEntities
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** «Insto mira»: the screen joins the panel without touching what is in progress. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScreenContextAttachTest {
  private class Capture : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    var cancelled = 0
    var started = 0
    override fun start(): Result<Unit> { started++; return Result.success(Unit) }
    override fun finish(): RecordedAudio? = null
    override fun cancel() { cancelled++ }
  }

  private fun screen(text: String, now: Long) =
    ScreenContext("Chrome", "com.android.chrome", "Nota", null, text, ScreenEntities.extract(text), false, now)

  private fun read(id: String, text: String, now: Long) =
    ScreenContextBridge.Delivery(id, ScreenContextBridge.Capture.Read(screen(text, now)), now)

  @Test fun attachingWhileListeningKeepsTheMicrophoneAndTheRequest() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val capture = Capture()
    val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), capture, StandardTestDispatcher(testScheduler))
    try {
      vm.expectScreenContext("inv-1")
      vm.startFloatingListening { fail("Attaching the screen must not dispatch anything") }
      capture.snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 1200)
      advanceTimeBy(80); runCurrent()
      assertEquals(FloatingMode.RECORDING, vm.floatingAssistant.value.mode)
      val cancelledBefore = capture.cancelled

      vm.attachScreenContext(read("inv-1", "Turno el 5 de diciembre a las 18:00", 1_000), now = 1_000)
      advanceTimeBy(80); runCurrent()

      val state = vm.floatingAssistant.value
      assertEquals("Chrome", state.screenContext?.appLabel)
      assertEquals(FloatingMode.RECORDING, state.mode)
      assertEquals(cancelledBefore, capture.cancelled)
      assertEquals(1, capture.started)
      assertNull(state.error)
      assertNull(state.sourceContext)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun attachingKeepsATypedDraft() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), Capture(), StandardTestDispatcher(testScheduler))
    try {
      vm.expectScreenContext("inv-2")
      vm.updateFloatingText("Recordame comprar pan")
      vm.attachScreenContext(read("inv-2", "Texto de la página", 5_000), now = 5_000)
      assertEquals("Recordame comprar pan", vm.floatingAssistant.value.text)
      assertEquals(FloatingMode.TYPING, vm.floatingAssistant.value.mode)
      assertNotNull(vm.floatingAssistant.value.screenContext)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun otherInvocationsAndOldScreensAreIgnored() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>(), Capture(), StandardTestDispatcher(testScheduler))
    try {
      vm.attachScreenContext(read("nadie", "Sin invocación", 0), now = 0)
      assertNull(vm.floatingAssistant.value.screenContext)
      vm.expectScreenContext("inv-3")
      vm.attachScreenContext(read("otra", "De otra invocación", 0), now = 0)
      assertNull(vm.floatingAssistant.value.screenContext)
      vm.attachScreenContext(read("inv-3", "Vieja", 0), now = ScreenContextBridge.MAX_AGE_MS + 1)
      assertNull(vm.floatingAssistant.value.screenContext)
      vm.attachScreenContext(ScreenContextBridge.Delivery("inv-3", ScreenContextBridge.Capture.Unavailable, 10), now = 10)
      assertTrue(vm.floatingAssistant.value.screenHint)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun forwardingTheScreenToInstinctPreviewsWhatLeavesThePhoneAndClosingForgetsIt() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val vm = MainViewModel(app, Capture(), StandardTestDispatcher(testScheduler))
    try {
      vm.expectScreenContext("inv-4")
      vm.attachScreenContext(read("inv-4", "La nota dice que el tren sale a las 9.", 0), now = 0)
      // Only a request that names Instinct keeps the 1.30.0 path; «resumime esto» is answered in the panel.
      vm.updateFloatingText("Mandale esto a Instinct")
      vm.sendFloatingText { fail("Nothing leaves before the preview is confirmed") }
      advanceUntilIdle()
      val state = vm.floatingAssistant.value
      assertTrue(state.queryPreview)
      assertTrue(state.needsConfirmation)
      assertEquals("La nota dice que el tren sale a las 9.", state.queryOutgoing)
      assertNull(shadowOf(app).nextStartedActivity)

      vm.dismissFloatingAssistant()
      assertNull(vm.floatingAssistant.value.screenContext)
      assertNull(vm.floatingAssistant.value.queryOutgoing)
      assertNull(ScreenContextBridge.deliveries.value)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }

  @Test fun severalPhonesAskToTapAChip() = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val app = ApplicationProvider.getApplicationContext<Application>()
    val vm = MainViewModel(app, Capture(), StandardTestDispatcher(testScheduler))
    try {
      vm.expectScreenContext("inv-5")
      vm.attachScreenContext(read("inv-5", "Sucursal centro 11 4000-1234\nSucursal norte 11 4000-5678", 0), now = 0)
      vm.updateFloatingText("Llamá a ese")
      vm.sendFloatingText { fail("An ambiguous call never dials") }
      advanceUntilIdle()
      assertTrue(vm.floatingAssistant.value.error.orEmpty().contains("2 teléfonos"))
      assertNull(shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); Dispatchers.resetMain() }
  }
}
