package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.screens.AssistOverlayScreen
import com.example.ui.theme.PingAssistTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FloatingOverlayTest {
  @Test fun `reference preview can be removed without sending`() {
    var removed = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(sourceContext = com.example.context.SharedTextContext(
          "Documento compartido", com.example.context.SharedTextContext.Source.SHARED)), true, true,
          {}, {}, {}, {}, {}, onRemoveContext = { removed = true })
      }
    }
    composeRule.onNodeWithText("Documento compartido").assertExists()
    composeRule.onNodeWithTag("overlay_remove_context").performClick()
    composeRule.runOnIdle { assertTrue(removed) }
    composeRule.onNodeWithTag("overlay_send_button").assertIsNotEnabled()
  }

  @get:Rule val composeRule = createComposeRule()

  @Test fun instinctIconCallsTheDirectActionInsteadOfAutomaticRouting() {
    var instinctOpened = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.TYPING, text = "Abrí Spotify"),
          true, true, {}, {}, {}, { fail("The automatic route should not run") }, {},
          onInstinct = { instinctOpened = true })
      }
    }
    composeRule.onNodeWithTag("overlay_instinct_button").performClick()
    composeRule.runOnIdle { assertTrue(instinctOpened) }
  }

  @Test fun `enabled but disconnected auto send service still exposes accessibility settings`() {
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.TYPING,
          needsWhatsAppAccessibility = true), true, true, {}, {}, {}, {}, {})
      }
    }
    // Pending setup is grouped in one chip that expands.
    composeRule.onNodeWithTag("overlay_setup_chip").performScrollTo().performClick()
    composeRule.onNodeWithTag("overlay_enable_auto_send").performScrollTo().assertIsDisplayed()
  }

  @Test fun `text remains editable while Gemini decides but sending stays disabled`() {
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.SENDING, deciding = true), true, true,
          {}, {}, {}, {}, {})
      }
    }
    composeRule.onNodeWithTag("overlay_text_input").assertIsEnabled()
    composeRule.onNodeWithTag("overlay_send_button").assertIsNotEnabled()
  }

  @Test fun `text focus cancels voice before any characters are entered`() {
    var focused = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.LISTENING), true, true,
          { focused = true }, {}, {}, {}, {})
      }
    }
    composeRule.onNodeWithTag("overlay_text_input").performClick()
    composeRule.runOnIdle { assertTrue(focused) }
  }

  @Test fun `idle blank text cannot send but microphone can restart`() {
    var restarted = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(), false, false, {}, {}, { restarted = true }, {}, {})
      }
    }
    composeRule.onNodeWithTag("overlay_send_button").assertIsNotEnabled()
    // The input row is fixed at the bottom of the panel, outside the scrolling area.
    composeRule.onNodeWithTag("overlay_microphone").performClick()
    composeRule.runOnIdle { assertTrue(restarted) }
  }

  @Test fun `recording has immediate manual send`() {
    var sent = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.RECORDING), true, true,
          {}, {}, {}, { sent = true }, {})
      }
    }
    composeRule.onNodeWithTag("overlay_send_button").performClick()
    composeRule.runOnIdle { assertTrue(sent) }
  }
  @Test fun `tapping outside with written text asks before discarding`() {
    var dismissed = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.TYPING, text = "Llamá a Ana"), true, true,
          {}, {}, {}, {}, { dismissed = true })
      }
    }
    composeRule.onRoot().performTouchInput { click(topCenter) }
    composeRule.onNodeWithTag("overlay_discard_keep").assertIsDisplayed().performClick()
    composeRule.runOnIdle { assertFalse(dismissed) }
    composeRule.onRoot().performTouchInput { click(topCenter) }
    composeRule.onNodeWithTag("overlay_discard_confirm").performClick()
    composeRule.runOnIdle { assertTrue(dismissed) }
  }

  @Test fun `written text turns the microphone into send`() {
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.TYPING, text = "Pausá la música"), true, true,
          {}, {}, {}, {}, {})
      }
    }
    composeRule.onNodeWithTag("overlay_microphone").assertDoesNotExist()
    composeRule.onNodeWithTag("overlay_send_button").assertIsEnabled().assert(hasText("Enviar"))
  }
  @Test fun `screenshot control shows availability attachment and explicit send`() {
    val state = mutableStateOf(FloatingAssistantState(mode = FloatingMode.TYPING))
    var sends = 0
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(state.value, true, true, {}, {}, {}, { sends++ }, {}, onScreenshot = {
          state.value = if (state.value.screenshotSelected) state.value.copy(screenshotAvailable = false,
            screenshotSelected = false, text = "") else state.value.copy(screenshotSelected = true)
        })
      }
    }
    val capture = composeRule.onNodeWithTag("overlay_screenshot")
    capture.assertIsNotEnabled().assertIsOff()
    composeRule.runOnIdle { state.value = state.value.copy(screenshotAvailable = true) }
    capture.assertIsEnabled().performClick().assertIsOn()
    composeRule.mainClock.advanceTimeBy(300)
    composeRule.onNodeWithText("¿Qué querés hacer con esta imagen?").assertExists()
    composeRule.onNodeWithTag("overlay_screenshot_attached", useUnmergedTree = true).assertExists()
    val send = composeRule.onNodeWithTag("overlay_send_button")
    send.assertIsNotEnabled().assert(hasText("Enviar a Instinct"))
    composeRule.runOnIdle { state.value = state.value.copy(text = "Describí la imagen") }
    send.assertIsEnabled().performClick()
    composeRule.runOnIdle { assertEquals(1, sends) }
    capture.performClick().assertIsNotEnabled()
    composeRule.onNodeWithTag("overlay_screenshot_attached").assertDoesNotExist()
  }

}
