package com.example.assist

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistKeyboardPolicyTest {
  @Test
  fun opensKeyboardOnFreshStandardAssistLaunch() {
    assertEquals(true, eligible())
  }

  @Test
  fun eachExclusionIndependentlyPreventsAutofocus() {
    val excluded = mapOf(
      "setting disabled" to eligible(enabled = false),
      "activity recreated" to eligible(firstCreation = false),
      "hold to record, open chat or any other action" to eligible(standardAssist = false),
      "screen off at launch" to eligible(screenInteractiveAtLaunch = false),
      "history only" to eligible(historyOnly = true),
      "car or Bluetooth mode" to eligible(carMode = true),
      "proposal" to eligible(launchedForProposal = true),
      "active workflow" to eligible(workflowActive = true),
      "Gemini setup" to eligible(showGeminiSetup = true),
    )
    excluded.forEach { (reason, actual) -> assertEquals(reason, false, actual) }
  }

  private fun eligible(
    enabled: Boolean = true,
    firstCreation: Boolean = true,
    standardAssist: Boolean = true,
    screenInteractiveAtLaunch: Boolean = true,
    historyOnly: Boolean = false,
    carMode: Boolean = false,
    launchedForProposal: Boolean = false,
    workflowActive: Boolean = false,
    showGeminiSetup: Boolean = false,
  ): Boolean = shouldAutoFocusAssistText(
    enabled, firstCreation, standardAssist, screenInteractiveAtLaunch, historyOnly, carMode,
    launchedForProposal, workflowActive, showGeminiSetup,
  )
}
