package com.example.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.example.speech.DictationController
import com.example.ui.theme.PingAssistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «IA» on a finished dictation: «Aplicar» is in the card's header, and the keyboard's Enter applies too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DictationCardTest {
  @get:Rule val composeRule = createComposeRule()

  @Test fun theKeyboardsEnterAppliesTheInstruction() {
    val asked = mutableListOf<String>()
    composeRule.setContent {
      PingAssistTheme {
        DictationCard(DictationController.State(DictationController.Phase.DONE, "eh hola este mundo"), {}, {},
          onRewrite = { asked += it })
      }
    }
    composeRule.onNodeWithTag("overlay_dictation_ai").performClick()
    composeRule.onNodeWithTag("overlay_dictation_ai_apply").assertIsDisplayed()
    composeRule.onNodeWithTag("overlay_dictation_ai_field").performTextInput("sacale las muletillas")
    composeRule.onNodeWithTag("overlay_dictation_ai_field").performImeAction()
    composeRule.runOnIdle { assertEquals(listOf("sacale las muletillas"), asked) }
  }
}
