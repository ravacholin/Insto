package com.example.banking

import android.app.Application
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.AssistSurfaceHost
import com.example.ui.FloatingAssistantState
import com.example.ui.MainViewModel
import com.example.ui.screens.AssistOverlayScreen
import com.example.ui.screens.InicioScreen
import com.example.ui.screens.PanelMotion
import com.example.ui.theme.PingAssistTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Modo bancario's one flow test: the pill's money key and Insto Main's, drawn together on the same manager (on fakes),
 * start the pause, show it, take the person to Android's page, and both come back once the service reconnects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w400dp-h1400dp")
class BankingModeFlowTest {
  @get:Rule val compose = createComposeRule()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val storage = FakeBankingStorage()
  private val service = FakeBankingService().also { it.storage = storage }
  private val alarms = FakeBankingAlarms()
  private val notices = FakeBankingNotices()
  private val clock = VirtualBankingClock()
  private val manager = BankingModeManager(storage, service, alarms, notices, { clock.now }, clock)
  private lateinit var vm: MainViewModel

  @Before fun install() {
    BankingModeAndroid.installForTest(manager)
    vm = MainViewModel(app)
  }

  @After fun restore() {
    BankingModeAndroid.installForTest(null)
    compose.runOnIdle { vm.dismissFloatingAssistant() }
  }

  private fun showBoth() = compose.setContent {
    PingAssistTheme {
      Column {
        Box(Modifier.size(width = 360.dp, height = 540.dp)) {
          AssistOverlayScreen(FloatingAssistantState(), true, true, {}, {}, {}, {}, {})
        }
        Box(Modifier.size(width = 400.dp, height = 760.dp)) {
          InicioScreen(viewModel = vm, host = remember { AssistSurfaceHost({}, {}, {}, {}, {}, {}, {}) },
            ownerId = "test", hasMic = remember { mutableStateOf(true) }, autoSendEnabled = false,
            motion = remember { PanelMotion(expanded = 1f) }, canCollapse = false,
            onCollapse = {}, onOpenSettings = {}, resumed = 1, tabRequest = remember { mutableStateOf(null) })
        }
      }
    }
  }

  private val pill: SemanticsNodeInteraction get() = compose.onNodeWithTag("overlay_banking_button")
  private val main: SemanticsNodeInteraction get() = compose.onNodeWithTag("inicio_banking_button")

  private fun bothSay(button: BankingButton) {
    val description = BankingModeText.description(button)
    compose.waitUntil(timeoutMillis = 5_000) {
      listOf(pill, main).all { node ->
        runCatching { node.assert(hasContentDescription(description, substring = true)) }.isSuccess
      }
    }
  }

  @Test fun pillStartsThePauseMainShowsItAndBothRecoverOnReconnection() {
    showBoth()
    bothSay(BankingButton.AVAILABLE)

    pill.performClick()
    compose.runOnIdle {
      assertEquals(1, service.calls.size)
      assertEquals(BankingPhase.DEACTIVATING, storage.record?.phase)
    }
    bothSay(BankingButton.DEACTIVATING)
    compose.runOnIdle {
      service.answer()
      clock.advance(BankingModeManager.VERIFY_STEP_MS)
    }
    bothSay(BankingButton.PAUSED)
    compose.runOnIdle {
      assertNotNull(alarms.at)
      assertNotNull(notices.shown)
    }

    // Main's key now takes the person to Insto's entry in Android's accessibility settings.
    main.performClick()
    compose.runOnIdle {
      assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(app).nextStartedActivity?.action)
    }
    bothSay(BankingButton.REACTIVATING)

    // The person turned it on: Android connects the service again.
    compose.runOnIdle {
      service.status = AccessibilityStatus(enabled = true, connected = true)
      manager.onServiceConnected()
    }
    bothSay(BankingButton.AVAILABLE)
    compose.runOnIdle {
      assertNull(storage.record)
      assertNull(alarms.at)
      assertNull(notices.shown)
    }
  }

  @Test fun aServiceAlreadyOffIsShownOnBothKeysAndExplained() {
    service.status = AccessibilityStatus(enabled = false, connected = false)
    showBoth()
    bothSay(BankingButton.SERVICE_OFF)
    main.performClick()
    compose.runOnIdle {
      assertEquals(BankingModeText.explanation(BankingButton.SERVICE_OFF), ShadowToast.getTextOfLatestToast())
      assertEquals(0, service.calls.size)
      assertNull(storage.record)
    }
  }
}
