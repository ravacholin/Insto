package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.phone.MusicChoices
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.screens.AssistOverlayScreen
import com.example.ui.theme.PingAssistTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
    // Nothing to send: the primary button is the microphone.
    composeRule.onNodeWithTag("overlay_send_button").assertDoesNotExist()
    composeRule.onNodeWithTag("overlay_microphone").assertIsEnabled()
  }

  @get:Rule val composeRule = createComposeRule()

  private fun revealNoticeAction(tag: String): SemanticsNodeInteraction {
    val action = composeRule.onNodeWithTag(tag)
    val notices = composeRule.onNode(
      SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag(tag)),
      useUnmergedTree = true,
    )
    repeat(10) {
      if (action.isDisplayed()) return action
      notices.performTouchInput { swipeUp(durationMillis = 500) }
    }
    throw AssertionError("$tag is outside the scrollable viewport.\n${composeRule.onRoot(useUnmergedTree = true).printToString()}")
  }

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

  @Test fun pillOpensHomeFromItsIconAndTopEdge() {
    var opened = 0
    composeRule.setContent {
      PingAssistTheme {
        Box(Modifier.size(width = 320.dp, height = 540.dp)) {
          AssistOverlayScreen(FloatingAssistantState(contactName = "Contacto con un nombre muy largo de Instinct"),
            true, true, {}, {}, {}, {}, {}, onExpand = { opened++ })
        }
      }
    }
    composeRule.onNodeWithTag("overlay_expand_button").assertIsDisplayed().performClick()
    composeRule.onNodeWithTag("overlay_header", useUnmergedTree = true).performTouchInput {
      swipe(start = topCenter + Offset(0f, 2f), end = topCenter - Offset(0f, height * 1.5f))
    }
    composeRule.runOnIdle { assertEquals(2, opened) }
  }

  @Test fun spotifyChoicesAreReachableWhileAWorkflowIsStillRunning() {
    runBlocking {
      val answer = async(start = CoroutineStart.UNDISPATCHED) {
        MusicChoices.ask(listOf(MusicChoices.Option("Tema elegido", "Artista")), waitMillis = 60_000)
      }
      try {
        composeRule.setContent {
          PingAssistTheme {
            AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.SENDING, workflowActive = true),
              true, true, {}, {}, {}, {}, {})
          }
        }
        composeRule.onNodeWithText("Tema elegido · Artista").assertIsDisplayed().performClick()
        assertEquals(0, answer.await())
      } finally {
        answer.cancel()
      }
    }
  }

  @Test fun `enabled but disconnected auto send service still exposes accessibility settings`() {
    composeRule.setContent {
      PingAssistTheme {
        Box(Modifier.size(width = 320.dp, height = 360.dp)) {
          AssistOverlayScreen(FloatingAssistantState(mode = FloatingMode.TYPING,
            needsWhatsAppAccessibility = true), true, true, {}, {}, {}, {}, {})
        }
      }
    }
    val setup = composeRule.onNodeWithTag("overlay_setup_chip")
    composeRule.mainClock.advanceTimeBy(500)
    setup.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Contraído"))
      .performTouchInput { click() }
    // Let both the strip and the enclosing pill finish resizing before scrolling the expanded content.
    composeRule.mainClock.advanceTimeBy(500)
    setup.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expandido"))
    revealNoticeAction("overlay_enable_auto_send").assertHasClickAction()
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

  @Test fun `idle blank text offers the microphone as the primary button`() {
    var restarted = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(), false, false, {}, {}, { restarted = true }, {}, {})
      }
    }
    composeRule.onNodeWithTag("overlay_send_button").assertDoesNotExist()
    // The input row is fixed at the bottom of the panel, outside the scrolling area.
    composeRule.onNodeWithTag("overlay_microphone").assert(hasText("Hablar")).performClick()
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
  @Test fun `a failing auto send opens the notices strip with the manual way out`() {
    var manual = false
    composeRule.setContent {
      PingAssistTheme {
        Box(Modifier.size(width = 320.dp, height = 360.dp)) {
          AssistOverlayScreen(FloatingAssistantState(proposalsWaiting = 1, geminiConfigured = true,
            autoSendHealth = com.example.assist.AutoSendHealth.Status(
              com.example.assist.AutoSendHealth.State.NEEDS_REVIEW, "No se confirmó el último envío")),
            true, true, {}, {}, {}, {}, {}, onManualSend = { manual = true })
        }
      }
    }
    composeRule.mainClock.advanceTimeBy(500)
    composeRule.onNodeWithTag("overlay_setup_chip").assert(hasText("2 avisos"))
    composeRule.onNodeWithTag("overlay_proposals_waiting", useUnmergedTree = true).assertExists()
    revealNoticeAction("overlay_manual_send").performTouchInput { click() }
    composeRule.runOnIdle { assertTrue(manual) }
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
    send.assertIsNotEnabled().assert(hasText("Enviar a ChatGPT"))
    composeRule.runOnIdle { state.value = state.value.copy(text = "Describí la imagen") }
    send.assertIsEnabled().performClick()
    composeRule.runOnIdle { assertEquals(1, sends) }
    capture.performClick().assertIsNotEnabled()
    composeRule.onNodeWithTag("overlay_screenshot_attached").assertDoesNotExist()
  }

  @Test fun `a weather answer shows its number big and closes the panel`() {
    val answer = com.example.phone.weather.SmnWeatherText.temperatureAnswer(com.example.phone.weather.SmnCurrentObservation(
      "Buenos Aires", 0L, java.math.BigDecimal("28.3"), com.example.phone.weather.FeelsLike.Value(java.math.BigDecimal("28.4"))), false)
    var closed = false
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(status = answer.spoken, answer = answer), true, true,
          {}, {}, {}, {}, { closed = true })
      }
    }
    // TalkBack hears the whole sentence once; the pieces are drawn but not read one by one.
    composeRule.onNodeWithContentDescription(answer.spoken).assertExists()
    composeRule.onNodeWithTag("overlay_answer_headline", useUnmergedTree = true).assertTextEquals("28,3\u00A0°C")
    composeRule.onNodeWithText("Sensación térmica", useUnmergedTree = true).assertExists()
    composeRule.onNodeWithTag("overlay_answer", useUnmergedTree = true).assertExists()
    composeRule.onNodeWithTag("overlay_answer_close").performScrollTo().performClick()
    composeRule.runOnIdle { assertTrue(closed) }
  }

  @Test fun `a newer status hides an earlier answer`() {
    val answer = com.example.phone.InfoAnswer.text("Clima", "Según el SMN, hay 5 grados.")
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(FloatingAssistantState(status = "Consulta cancelada.", answer = answer), true, true,
          {}, {}, {}, {}, {})
      }
    }
    composeRule.onNodeWithTag("overlay_answer", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test fun `a tall answer scrolls in the pill and never hides the microphone`() {
    val answer = com.example.phone.InfoAnswer.text("¿Cuándo llueve?", (1..40).joinToString("\n") { "Línea $it de la respuesta." })
    composeRule.setContent {
      PingAssistTheme {
        Box(Modifier.size(width = 360.dp, height = 640.dp)) {
          AssistOverlayScreen(FloatingAssistantState(status = answer.spoken, answer = answer), true, true,
            {}, {}, {}, {}, {}, onExpand = {})
        }
      }
    }
    composeRule.mainClock.advanceTimeBy(1_000)
    composeRule.onNodeWithTag("overlay_microphone").assertIsDisplayed()
    composeRule.onNodeWithTag("overlay_text_input").assertIsDisplayed()
    composeRule.onNodeWithTag("overlay_answer_close").assertIsNotDisplayed()
    val card = composeRule.onNodeWithTag("overlay_status_scroll", useUnmergedTree = true)
    repeat(20) {
      if (!composeRule.onNodeWithTag("overlay_answer_close").isDisplayed()) card.performTouchInput { swipeUp(durationMillis = 300) }
      composeRule.mainClock.advanceTimeBy(500)
    }
    composeRule.onNodeWithTag("overlay_answer_close").assertIsDisplayed()
    composeRule.onNodeWithTag("overlay_microphone").assertIsDisplayed()
  }
}
