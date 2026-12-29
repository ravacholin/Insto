package com.example.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
        DictationCard(DictationController.State(DictationController.Phase.DONE, "eh hola este mundo"), {},
          onRewrite = { asked += it })
      }
    }
    composeRule.onNodeWithTag("overlay_dictation_ai").performClick()
    composeRule.onNodeWithTag("overlay_dictation_ai_apply").assertIsDisplayed()
    composeRule.onNodeWithTag("overlay_dictation_ai_field").performTextInput("sacale las muletillas")
    composeRule.onNodeWithTag("overlay_dictation_ai_field").performImeAction()
    composeRule.runOnIdle { assertEquals(listOf("sacale las muletillas"), asked) }
  }

  /** 1.86.0: editing in Insto Main, the composer steps aside (the card says when the person writes in it). */
  @Test fun editingAndAskingReportWritingAndSavingEndsIt() {
    val writing = mutableListOf<Boolean>()
    val edits = mutableListOf<String>()
    composeRule.setContent {
      PingAssistTheme {
        DictationCard(DictationController.State(DictationController.Phase.DONE, "un texto largo dictado"), {},
          onEdit = { edits += it }, onWriting = { writing += it })
      }
    }
    composeRule.runOnIdle { assertEquals(false, writing.last()) }
    composeRule.onNodeWithTag("overlay_dictation_edit").performClick()
    composeRule.runOnIdle { assertEquals(true, writing.last()) }
    // «Guardar» lives in the head, in sight above the keyboard.
    composeRule.onNodeWithTag("overlay_dictation_edit_save").assertIsDisplayed().performClick()
    composeRule.runOnIdle {
      assertEquals(false, writing.last())
      assertEquals(listOf("un texto largo dictado"), edits)
    }
    composeRule.onNodeWithTag("overlay_dictation_ai").performClick()
    composeRule.runOnIdle { assertEquals(true, writing.last()) }
  }

  /** 1.108.0: while dictating, the composer's round button is the one that ends it; «Cancelar» (1.110.0) discards it. */
  @Test fun theRoundButtonEndsTheDictation() {
    var finished = 0
    var discarded = 0
    composeRule.setContent {
      PingAssistTheme {
        AssistOverlayScreen(com.example.ui.FloatingAssistantState(), hasAudioPermission = true, autoSendEnabled = true,
          onTextFocus = {}, onTextChange = {}, onMicrophone = {}, onSend = {}, onDismissOverlay = {},
          layout = PanelLayout.FULL, fullContent = {},
          dictation = DictationController.State(DictationController.Phase.LISTENING),
          onDictation = { finished++ }, onDiscardDictation = { discarded++ })
      }
    }
    composeRule.onNodeWithTag("overlay_dictation_finish").assertIsDisplayed().performClick()
    composeRule.onNodeWithTag("overlay_dictation_discard").assertIsDisplayed().performClick()
    composeRule.runOnIdle { assertEquals(listOf(1, 1), listOf(finished, discarded)) }
  }

  /**
   * 1.110.0: back and «Cancelar» leave the dictation, also while it finishes, asking first when there are words.
   * 1.113.0: a finished one is kept, so back leaves it without asking; only one that could not be written asks.
   */
  @Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi")
  @Test fun backAndCancelLeaveTheDictation() {
    var discarded = 0
    var closed = 0
    var state by androidx.compose.runtime.mutableStateOf(DictationController.State(DictationController.Phase.LISTENING))
    lateinit var back: androidx.activity.OnBackPressedDispatcher
    composeRule.setContent {
      back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
      PingAssistTheme {
        AssistOverlayScreen(com.example.ui.FloatingAssistantState(), hasAudioPermission = true, autoSendEnabled = true,
          onTextFocus = {}, onTextChange = {}, onMicrophone = {}, onSend = {}, onDismissOverlay = {},
          layout = PanelLayout.FULL, fullContent = {}, dictation = state, onDiscardDictation = { discarded++ },
          onCloseDictation = { closed++ })
      }
    }
    composeRule.runOnIdle { back.onBackPressed() }
    composeRule.runOnIdle { assertEquals(1, discarded); state = state.copy(phase = DictationController.Phase.FINISHING, text = "hola") }
    composeRule.onNodeWithTag("overlay_dictation_discard").performClick()
    composeRule.onNodeWithTag("overlay_dictation_discard_keep").performClick()
    composeRule.runOnIdle { assertEquals(1, discarded); state = state.copy(phase = DictationController.Phase.DONE) }
    // Editing, back only returns to the text.
    composeRule.onNodeWithTag("overlay_dictation_edit").performClick()
    composeRule.onNodeWithTag("overlay_dictation_edit_field").assertIsDisplayed()
    composeRule.runOnIdle { back.onBackPressed() }
    composeRule.onNodeWithTag("overlay_dictation_edit").assertIsDisplayed()
    composeRule.runOnIdle { back.onBackPressed() }
    composeRule.runOnIdle { assertEquals(listOf(1, 1), listOf(discarded, closed)); state = state.copy(unsaved = true) }
    composeRule.runOnIdle { back.onBackPressed() }
    composeRule.onNodeWithTag("overlay_dictation_discard_confirm").performClick()
    composeRule.runOnIdle { assertEquals(listOf(2, 1), listOf(discarded, closed)) }
  }
}
