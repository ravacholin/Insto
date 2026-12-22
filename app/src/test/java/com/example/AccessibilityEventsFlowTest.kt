package com.example

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.assist.AutoSendCoordinator
import com.example.assist.ChatGptHandoff
import com.example.assist.PingAutoSendAccessibilityService
import com.example.testsupport.ConnectedAccessibility
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** The connected service returns to rest at every end of a send, and never while another one is armed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class AccessibilityEventsFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private var wide = true
  private lateinit var disconnect: () -> Unit

  @Before fun connect() {
    AutoSendCoordinator.disarm()
    PingAutoSendAccessibilityService.requestEvents = { _, asked -> wide = asked; true }
    disconnect = ConnectedAccessibility.start(app)
    settle()
    assertEquals(false, wide)
  }

  @After fun reset() {
    disconnect()
    AutoSendCoordinator.disarm()
    ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) }
    PingAutoSendAccessibilityService.requestEvents = PingAutoSendAccessibilityService::askAndroidForEvents
  }

  private fun settle(millis: Long = 1) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
  private fun armWhatsApp() = assertTrue(AutoSendCoordinator.arm("com.whatsapp", recipientPhone = "+447700900123", expectedText = "Hola"))
  private fun armChatGpt() = ChatGptHandoff.arm("consulta", autoSend = true, now = android.os.SystemClock.uptimeMillis())

  @Test fun armingWidensAtOnceAndEndingOrExpiringRests() {
    armWhatsApp()
    assertTrue("Before the other app opens", wide)
    AutoSendCoordinator.disarm(); settle()
    assertEquals(false, wide)

    armWhatsApp(); settle(9_000)
    assertTrue(wide)
    settle(1_100)
    assertEquals(false, wide)

    val handoff = armChatGpt()
    assertTrue(wide)
    ChatGptHandoff.end(handoff.id); settle()
    assertEquals(false, wide)
  }

  @Test fun aSecondSendKeepsItsEventsWhenTheFirstOneEnds() {
    armWhatsApp(); settle(6_000)
    armWhatsApp(); settle(6_000)
    assertTrue("The first window ran out; the second did not", wide)
    val handoff = armChatGpt()
    AutoSendCoordinator.disarm(); settle()
    assertTrue(wide)
    ChatGptHandoff.end(handoff.id); settle()
    assertEquals(false, wide)
  }

  @Test fun bankingModeRestsBeforeTheServiceLeaves() {
    armWhatsApp()
    PingAutoSendAccessibilityService.enterBankingPause {}
    settle()
    assertEquals(false, wide)
  }
}
