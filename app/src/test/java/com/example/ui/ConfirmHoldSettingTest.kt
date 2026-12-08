package com.example.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmHoldSettingTest {
  @Test fun theSwitchIsFoundAndOnByDefault() {
    assertTrue(SettingsIndex.search("mantener").any { it.setting?.section == "panel" })
    assertTrue(com.example.data.AssistantPreferences().confirmHold)
    assertFalse(FloatingAssistantState().confirmHold)
  }
}
