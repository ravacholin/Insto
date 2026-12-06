package com.example.ui.screens

import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayPrimaryRoleTest {
  @Test fun `nothing to send makes the microphone the primary button`() {
    assertEquals(PrimaryRole.TALK, primaryRole(FloatingAssistantState(), canSend = false, simpleMode = false))
    assertEquals(PrimaryRole.TALK,
      primaryRole(FloatingAssistantState(mode = FloatingMode.TYPING), canSend = false, simpleMode = false))
  }

  @Test fun `something to send keeps the usual jobs`() {
    assertEquals(PrimaryRole.SEND,
      primaryRole(FloatingAssistantState(mode = FloatingMode.TYPING, text = "Hola"), canSend = true, simpleMode = false))
    assertEquals(PrimaryRole.DONE,
      primaryRole(FloatingAssistantState(mode = FloatingMode.RECORDING), canSend = true, simpleMode = false))
    assertEquals(PrimaryRole.DONE,
      primaryRole(FloatingAssistantState(mode = FloatingMode.LISTENING), canSend = false, simpleMode = false))
    assertEquals(PrimaryRole.RETRY,
      primaryRole(FloatingAssistantState(mode = FloatingMode.AUDIO_READY), canSend = true, simpleMode = false))
  }

  @Test fun `capture working and car mode do not offer the microphone as primary`() {
    assertEquals(PrimaryRole.SEND_SCREENSHOT,
      primaryRole(FloatingAssistantState(screenshotSelected = true), canSend = false, simpleMode = false))
    assertEquals(PrimaryRole.SEND,
      primaryRole(FloatingAssistantState(mode = FloatingMode.SENDING), canSend = false, simpleMode = false))
    assertEquals(PrimaryRole.SEND, primaryRole(FloatingAssistantState(), canSend = false, simpleMode = true))
  }
}
