package com.example.ui.screens

import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayPrimaryRoleTest {
  @Test fun `nothing to send makes the microphone the primary button`() {
    assertEquals(PrimaryRole.TALK, primaryRole(FloatingAssistantState(), canSend = false))
    assertEquals(PrimaryRole.TALK,
      primaryRole(FloatingAssistantState(mode = FloatingMode.TYPING), canSend = false))
  }

  @Test fun `something to send keeps the usual jobs`() {
    assertEquals(PrimaryRole.SEND,
      primaryRole(FloatingAssistantState(mode = FloatingMode.TYPING, text = "Hola"), canSend = true))
    assertEquals(PrimaryRole.DONE,
      primaryRole(FloatingAssistantState(mode = FloatingMode.RECORDING), canSend = true))
    assertEquals(PrimaryRole.DONE,
      primaryRole(FloatingAssistantState(mode = FloatingMode.LISTENING), canSend = false))
    assertEquals(PrimaryRole.RETRY,
      primaryRole(FloatingAssistantState(mode = FloatingMode.AUDIO_READY), canSend = true))
  }

  @Test fun `a selected capture or work in progress do not offer the microphone as primary`() {
    assertEquals(PrimaryRole.SEND_SCREENSHOT,
      primaryRole(FloatingAssistantState(screenshotSelected = true), canSend = false))
    assertEquals(PrimaryRole.SEND,
      primaryRole(FloatingAssistantState(mode = FloatingMode.SENDING), canSend = false))
  }

  @Test fun `a dictation in progress always has the primary button, to end it`() {
    listOf(FloatingAssistantState(), FloatingAssistantState(mode = FloatingMode.TYPING, text = "Hola"),
      FloatingAssistantState(screenshotSelected = true)).forEach {
      assertEquals(PrimaryRole.FINISH_DICTATION, primaryRole(it, canSend = true, dictating = true))
    }
  }
}
